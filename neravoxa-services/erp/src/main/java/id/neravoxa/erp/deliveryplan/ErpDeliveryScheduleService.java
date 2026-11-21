package id.neravoxa.erp.deliveryplan;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.deliveryplan.ScheduleMath.Plan;
import id.neravoxa.erp.deliveryplan.ScheduleMath.Shipment;
import id.neravoxa.erp.deliveryplan.ScheduleMath.Slot;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Jadwal kirim baris Sales Order (tabel {@code 27_delivery_schedule.sql}, SQL native).
 *
 * <pre>
 *   Jadwal    : tanggal rencana × kuantitas per baris barang; total = kuantitas pesanan. Baris tanpa jadwal memakai jadwal
 *               bawaan (seluruh kuantitas pada tanggal kirim SO, atau tanpa tanggal).
 *   Terkirim  : baris Surat Jalan non-batal dialokasikan FIFO menurut tanggal rencana ({@link ScheduleMath#allocate}).
 *   Ubah      : selama SO Draft / Submitted / PartiallyDelivered; setelah submit wajib alasan. Setiap perubahan dicatat
 *               (sebelum → sesudah per baris).
 *   Edit Draft: jadwal ikut baris baru lewat sourceItemId dan disesuaikan ke kuantitas baru ({@link ScheduleMath#fitTo}).
 * </pre>
 */
@Service
public class ErpDeliveryScheduleService {

    static final Set<String> OPEN = Set.of("Submitted", "PartiallyDelivered");
    static final Set<String> EDITABLE = Set.of("Draft", "Submitted", "PartiallyDelivered");
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final NamedParameterJdbcTemplate jdbc;

    public ErpDeliveryScheduleService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Baris barang SO beserta jadwal teralokasi. {@code explicit} = punya jadwal sendiri. */
    record Line(String id, int seq, String soId, String soNumber, String soStatus, LocalDate soDate, LocalDate expected,
                String partyId, String partyName, String customerRefNo, String inventoryItemId, String itemCode,
                String itemName, String unit, BigDecimal quantity, BigDecimal delivered, BigDecimal onHand, boolean explicit,
                List<Slot> slots) {
    }

    // ───────────────────────────── baca ─────────────────────────────

    static String day(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD')";
    }

    static LocalDate parseDay(Object v) {
        return v == null ? null : LocalDate.parse(String.valueOf(v));
    }

    static BigDecimal num(Object v) {
        return v == null ? BigDecimal.ZERO : Money.of(v);
    }

    /** Kuantitas tanpa nol di belakang koma (maks. 3 desimal). */
    static BigDecimal qty(BigDecimal v) {
        BigDecimal q = Money.round(Money.nz(v), 3).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
    }

    static String dmy(LocalDate d) {
        return d == null ? "-" : d.format(DMY);
    }

    /** Jadwal eksplisit per baris SO untuk SO yang memenuhi {@code where} (alias {@code so}). */
    private Map<String, List<Plan>> explicitPlans(String where, Map<String, Object> params) {
        Map<String, List<Plan>> out = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT s.id, s.sales_order_item_id, " + day("s.planned_date") + " AS d, s.quantity, s.notes "
                + "FROM sales_order_schedules s JOIN sales_orders so ON so.id = s.sales_order_id WHERE (" + where + ") "
                + "ORDER BY s.planned_date, s.id", params)) {
            out.computeIfAbsent((String) r.get("sales_order_item_id"), k -> new ArrayList<>())
                    .add(new Plan((String) r.get("id"), parseDay(r.get("d")), num(r.get("quantity")), (String) r.get("notes")));
        }
        return out;
    }

    /**
     * Baris barang (bukan jasa) SO yang memenuhi {@code where} (alias {@code so}) dengan jadwal teralokasi FIFO, urut nomor SO
     * lalu urutan baris.
     */
    List<Line> load(String where, Map<String, Object> params) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT soi.id, soi.sales_order_id, so.so_number, so.status, "
                + day("so.date") + " AS so_date, " + day("so.expected_delivery") + " AS expected, so.party_id, pt.name AS party_name, "
                + "so.customer_ref_no, soi.inventory_item_id, ii.code AS item_code, soi.item_name, soi.unit, soi.quantity, "
                + "soi.delivered_qty, ii.current_stock "
                + "FROM sales_order_items soi JOIN sales_orders so ON so.id = soi.sales_order_id JOIN parties pt ON pt.id = so.party_id "
                + "LEFT JOIN inventory_items ii ON ii.id = soi.inventory_item_id "
                + "WHERE soi.item_type <> 'service' AND (" + where + ") ORDER BY so.so_number, soi.created_at, soi.id", params);
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, List<Plan>> plans = explicitPlans(where, params);
        Map<String, List<Shipment>> shipments = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT doi.sales_order_item_id, " + day("d.date") + " AS d, d.do_number, doi.quantity "
                + "FROM delivery_order_items doi JOIN delivery_orders d ON d.id = doi.delivery_order_id "
                + "JOIN sales_order_items soi ON soi.id = doi.sales_order_item_id JOIN sales_orders so ON so.id = soi.sales_order_id "
                + "WHERE d.status <> 'Cancelled' AND (" + where + ")", params)) {
            shipments.computeIfAbsent((String) r.get("sales_order_item_id"), k -> new ArrayList<>())
                    .add(new Shipment(parseDay(r.get("d")), (String) r.get("do_number"), num(r.get("quantity"))));
        }
        List<Line> out = new ArrayList<>();
        String lastSo = null;
        int seq = 0;
        for (Map<String, Object> r : rows) {
            String soId = (String) r.get("sales_order_id");
            seq = soId.equals(lastSo) ? seq + 1 : 1;
            lastSo = soId;
            String id = (String) r.get("id");
            BigDecimal quantity = num(r.get("quantity"));
            LocalDate expected = parseDay(r.get("expected"));
            List<Plan> explicit = plans.getOrDefault(id, List.of());
            List<Plan> effective = new ArrayList<>(explicit);
            BigDecimal planned = explicit.stream().map(Plan::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (quantity.subtract(planned).compareTo(ScheduleMath.EPS) > 0) {
                // Tanpa jadwal (atau jadwal kurang dari kuantitas): sisanya pada tanggal kirim SO.
                effective.add(new Plan(null, expected, quantity.subtract(planned), null));
            }
            List<Slot> slots = ScheduleMath.allocate(effective, shipments.getOrDefault(id, List.of()));
            out.add(new Line(id, seq, soId, (String) r.get("so_number"), (String) r.get("status"), parseDay(r.get("so_date")), expected,
                    (String) r.get("party_id"), (String) r.get("party_name"), (String) r.get("customer_ref_no"),
                    (String) r.get("inventory_item_id"), (String) r.get("item_code"), (String) r.get("item_name"), (String) r.get("unit"),
                    quantity, num(r.get("delivered_qty")), r.get("current_stock") == null ? null : num(r.get("current_stock")),
                    !explicit.isEmpty(), slots));
        }
        return out;
    }

    static Map<String, Object> slotJson(Slot s, LocalDate today) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.id());
        m.put("date", s.date() == null ? null : s.date().toString());
        m.put("quantity", qty(s.quantity()));
        m.put("notes", s.notes());
        m.put("delivered", qty(s.delivered()));
        m.put("remaining", qty(s.remaining()));
        m.put("status", ScheduleMath.status(s, today));
        m.put("partial", s.partial());
        m.put("completedOn", s.completedOn() == null ? null : s.completedOn().toString());
        m.put("completedBy", s.completedBy());
        m.put("daysLate", ScheduleMath.daysLate(s, today));
        m.put("onTime", s.complete() && s.date() != null && s.completedOn() != null ? !s.completedOn().isAfter(s.date()) : null);
        return m;
    }

    /** GET /sales-orders/{id}/schedule — jadwal per baris barang + riwayat perubahan. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String soId) {
        List<Map<String, Object>> head = jdbc.queryForList("SELECT so.id, so.so_number, so.status, " + day("so.date") + " AS so_date, "
                + day("so.expected_delivery") + " AS expected FROM sales_orders so WHERE so.id = :id", Map.of("id", soId));
        if (head.isEmpty()) {
            throw ErpException.notFound("Sales Order tidak ditemukan.");
        }
        Map<String, Object> h = head.get(0);
        LocalDate today = ErpDates.businessToday();
        String status = (String) h.get("status");
        List<Map<String, Object>> lines = new ArrayList<>();
        for (Line l : load("so.id = :soId", Map.of("soId", soId))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("salesOrderItemId", l.id());
            m.put("itemName", l.itemName());
            m.put("itemCode", l.itemCode());
            m.put("unit", l.unit());
            m.put("quantity", qty(l.quantity()));
            m.put("delivered", qty(l.delivered()));
            m.put("explicit", l.explicit());
            m.put("slots", l.slots().stream().map(s -> slotJson(s, today)).toList());
            lines.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("salesOrderId", soId);
        out.put("soNumber", h.get("so_number"));
        out.put("status", status);
        out.put("soDate", h.get("so_date"));
        out.put("expectedDelivery", h.get("expected"));
        out.put("asOf", today.toString());
        out.put("editable", EDITABLE.contains(status));
        out.put("reasonRequired", !"Draft".equals(status));
        out.put("lines", lines);
        out.put("logs", logs(soId));
        return out;
    }

    private List<Map<String, Object>> logs(String soId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT l.id, to_char(l.created_at, 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"') AS at, "
                + "u.full_name, l.reason, CAST(l.changes AS text) AS changes FROM sales_order_schedule_logs l "
                + "LEFT JOIN users u ON u.id = l.changed_by_id WHERE l.sales_order_id = :id ORDER BY l.created_at DESC, l.id LIMIT 30",
                Map.of("id", soId))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("createdAt", r.get("at"));
            m.put("changedBy", r.get("full_name"));
            m.put("reason", r.get("reason"));
            m.put("changes", ErpJson.parse((String) r.get("changes")));
            out.add(m);
        }
        return out;
    }

    /**
     * Ringkasan jadwal untuk daftar SO (hanya SO Submitted/PartiallyDelivered): tanggal kirim berikutnya, jumlah jadwal
     * terlambat, dan jadwal tanpa tanggal.
     */
    @ErpTx(readOnly = true)
    public Map<String, Map<String, Object>> orderFlags(Collection<String> soIds) {
        if (soIds.isEmpty()) {
            return Map.of();
        }
        LocalDate today = ErpDates.businessToday();
        Map<String, Map<String, Object>> out = new HashMap<>();
        for (Line l : load("so.id IN (:ids) AND so.status IN ('Submitted', 'PartiallyDelivered')", Map.of("ids", soIds))) {
            Map<String, Object> f = out.computeIfAbsent(l.soId(), k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("nextDelivery", null);
                m.put("overdue", 0);
                m.put("unscheduled", 0);
                return m;
            });
            for (Slot s : l.slots()) {
                String st = ScheduleMath.status(s, today);
                if ("Delivered".equals(st)) {
                    continue;
                }
                if ("Unscheduled".equals(st)) {
                    f.put("unscheduled", (int) f.get("unscheduled") + 1);
                    continue;
                }
                if ("Overdue".equals(st)) {
                    f.put("overdue", (int) f.get("overdue") + 1);
                }
                String next = (String) f.get("nextDelivery");
                if (next == null || s.date().toString().compareTo(next) < 0) {
                    f.put("nextDelivery", s.date().toString());
                }
            }
        }
        return out;
    }

    // ───────────────────────────── ubah jadwal ─────────────────────────────

    private record SoHead(String id, String status, LocalDate date) {
    }

    private SoHead lockOrder(String soId) {
        List<Map<String, Object>> head = jdbc.queryForList("SELECT so.id, so.status, " + day("so.date") + " AS so_date FROM sales_orders so "
                + "WHERE so.id = :id FOR UPDATE", Map.of("id", soId));
        if (head.isEmpty()) {
            throw ErpException.notFound("Sales Order tidak ditemukan.");
        }
        Map<String, Object> h = head.get(0);
        return new SoHead(soId, (String) h.get("status"), parseDay(h.get("so_date")));
    }

    private static LocalDate rowDate(JsonNode row, String where) {
        String raw = row.path("date").isTextual() ? row.path("date").asText().trim() : "";
        if (raw.isEmpty()) {
            throw ErpException.business(where + ": tanggal kirim wajib diisi.");
        }
        try {
            return LocalDate.parse(raw.substring(0, Math.min(10, raw.length())));
        } catch (DateTimeParseException e) {
            throw ErpException.business(where + ": format tanggal harus YYYY-MM-DD.");
        }
    }

    private static BigDecimal rowQty(JsonNode row, String where) {
        JsonNode q = row.path("quantity");
        BigDecimal v;
        try {
            v = q.isNumber() ? q.decimalValue() : q.isTextual() && !q.asText().isBlank() ? new BigDecimal(q.asText().trim()) : null;
        } catch (NumberFormatException e) {
            v = null;
        }
        if (v == null || v.compareTo(ScheduleMath.EPS) < 0) {
            throw ErpException.business(where + ": kuantitas harus lebih dari 0.");
        }
        return Money.round(v, 3);
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        if (!v.isTextual()) {
            return null;
        }
        String s = v.asText().trim();
        return s.isEmpty() ? null : s;
    }

    /** Ringkas jadwal untuk log: [{date, quantity, notes}] (bawaan = null). */
    private static List<Map<String, Object>> describe(List<Plan> plans) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Plan p : plans) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", p.date() == null ? null : p.date().toString());
            m.put("quantity", qty(p.quantity()));
            if (p.notes() != null) {
                m.put("notes", p.notes());
            }
            out.add(m);
        }
        return out;
    }

    private static boolean samePlans(List<Plan> a, List<Plan> b) {
        if (a.size() != b.size()) {
            return false;
        }
        List<Plan> x = new ArrayList<>(a);
        List<Plan> y = new ArrayList<>(b);
        x.sort(ScheduleMath.PLAN_ORDER);
        y.sort(ScheduleMath.PLAN_ORDER);
        for (int i = 0; i < x.size(); i++) {
            if (!Objects.equals(x.get(i).date(), y.get(i).date()) || x.get(i).quantity().compareTo(y.get(i).quantity()) != 0
                    || !Objects.equals(x.get(i).notes(), y.get(i).notes())) {
                return false;
            }
        }
        return true;
    }

    private void insert(String soId, String itemId, List<Plan> plans, String userId) {
        for (Plan p : plans) {
            Map<String, Object> params = new HashMap<>();
            params.put("id", UUID.randomUUID().toString());
            params.put("so", soId);
            params.put("item", itemId);
            params.put("d", p.date().toString());
            params.put("q", p.quantity());
            params.put("notes", p.notes());
            params.put("u", userId);
            jdbc.update("INSERT INTO sales_order_schedules (id, sales_order_id, sales_order_item_id, planned_date, quantity, notes, created_by_id) "
                    + "VALUES (:id, :so, :item, CAST(:d AS date), :q, :notes, :u)", params);
        }
    }

    /**
     * PUT /sales-orders/{id}/schedule — body {@code { reason?, lines: [{ salesOrderItemId, rows: [{ date, quantity, notes? }] }] }}.
     * Baris yang tidak dikirim tidak berubah; {@code rows} kosong = kembali ke jadwal bawaan (tanggal kirim SO).
     */
    @ErpTx
    public Map<String, Object> replan(String soId, JsonNode body, String userId) {
        SoHead so = lockOrder(soId);
        if (!EDITABLE.contains(so.status())) {
            throw ErpException.business("Jadwal kirim hanya bisa diubah selama Sales Order belum selesai dikirim atau dibatalkan.");
        }
        JsonNode linesNode = body == null ? null : body.get("lines");
        if (linesNode == null || !linesNode.isArray() || linesNode.isEmpty()) {
            throw ErpException.business("Tidak ada baris jadwal yang dikirim.");
        }
        Map<String, Line> lines = new LinkedHashMap<>();
        for (Line l : load("so.id = :soId", Map.of("soId", soId))) {
            lines.put(l.id(), l);
        }
        Map<String, List<Plan>> current = explicitPlans("so.id = :soId", Map.of("soId", soId));
        Set<String> seenLines = new HashSet<>();
        Map<String, List<Plan>> changed = new LinkedHashMap<>();
        for (JsonNode ln : linesNode) {
            String itemId = text(ln, "salesOrderItemId");
            Line line = itemId == null ? null : lines.get(itemId);
            if (line == null) {
                boolean service = itemId != null && Boolean.TRUE.equals(jdbc.queryForObject(
                        "SELECT EXISTS (SELECT 1 FROM sales_order_items WHERE id = :id AND sales_order_id = :so AND item_type = 'service')",
                        Map.of("id", itemId, "so", soId), Boolean.class));
                throw ErpException.business(service ? "Baris jasa tidak punya jadwal kirim; jasa ditagih langsung di invoice."
                        : "Baris Sales Order tidak ditemukan di pesanan ini.");
            }
            String name = line.itemName();
            if (!seenLines.add(itemId)) {
                throw ErpException.business("Baris " + name + " dikirim dua kali.");
            }
            JsonNode rowsNode = ln.get("rows");
            List<Plan> next = new ArrayList<>();
            Set<LocalDate> dates = new HashSet<>();
            BigDecimal total = BigDecimal.ZERO;
            if (rowsNode != null && rowsNode.isArray()) {
                int k = 0;
                for (JsonNode row : rowsNode) {
                    k++;
                    String where = "Baris " + name + ", jadwal " + k;
                    LocalDate d = rowDate(row, where);
                    BigDecimal q = rowQty(row, where);
                    if (so.date() != null && d.isBefore(so.date())) {
                        throw ErpException.business(where + ": tanggal kirim tidak boleh sebelum tanggal Sales Order (" + dmy(so.date()) + ").");
                    }
                    if (!dates.add(d)) {
                        throw ErpException.business("Baris " + name + ": tanggal kirim " + dmy(d) + " dipakai dua kali; gabungkan kuantitasnya.");
                    }
                    String notes = text(row, "notes");
                    if (notes != null && notes.length() > 200) {
                        throw ErpException.business(where + ": catatan maksimal 200 karakter.");
                    }
                    next.add(new Plan(null, d, q, notes));
                    total = total.add(q);
                }
            }
            if (!next.isEmpty() && total.subtract(line.quantity()).abs().compareTo(ScheduleMath.EPS) > 0) {
                throw ErpException.business("Baris " + name + ": total jadwal " + qty(total).toPlainString() + " " + line.unit()
                        + " harus sama dengan kuantitas pesanan " + qty(line.quantity()).toPlainString() + " " + line.unit() + ".");
            }
            next.sort(ScheduleMath.PLAN_ORDER);
            if (!samePlans(current.getOrDefault(itemId, List.of()), next)) {
                changed.put(itemId, next);
            }
        }
        if (changed.isEmpty()) {
            return get(soId);
        }
        String reason = body.path("reason").isTextual() ? body.path("reason").asText().trim() : "";
        if (!"Draft".equals(so.status()) && reason.isEmpty()) {
            throw ErpException.business("Alasan perubahan jadwal wajib diisi karena Sales Order sudah disubmit.");
        }
        if (reason.length() > 500) {
            throw ErpException.business("Alasan maksimal 500 karakter.");
        }
        List<Map<String, Object>> log = new ArrayList<>();
        for (Map.Entry<String, List<Plan>> e : changed.entrySet()) {
            Line line = lines.get(e.getKey());
            List<Plan> before = current.getOrDefault(e.getKey(), List.of());
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("salesOrderItemId", line.id());
            c.put("itemName", line.itemName());
            c.put("unit", line.unit());
            c.put("before", before.isEmpty() ? null : describe(before));
            c.put("after", e.getValue().isEmpty() ? null : describe(e.getValue()));
            log.add(c);
            jdbc.update("DELETE FROM sales_order_schedules WHERE sales_order_item_id = :item", Map.of("item", e.getKey()));
            insert(soId, e.getKey(), e.getValue(), userId);
        }
        Map<String, Object> params = new HashMap<>();
        params.put("id", UUID.randomUUID().toString());
        params.put("so", soId);
        params.put("reason", reason.isEmpty() ? null : reason);
        params.put("changes", ErpJson.stringify(log));
        params.put("u", userId);
        jdbc.update("INSERT INTO sales_order_schedule_logs (id, sales_order_id, reason, changes, changed_by_id, created_at) "
                + "VALUES (:id, :so, :reason, CAST(:changes AS jsonb), :u, (now() AT TIME ZONE 'UTC'))", params);
        return get(soId);
    }

    // ───────────────────────────── edit SO Draft ─────────────────────────────

    /** Jadwal eksplisit SO sebelum baris-barisnya diganti (edit Draft). */
    public static final class Snapshot {
        private final Map<String, List<Plan>> plans;

        private Snapshot(Map<String, List<Plan>> plans) {
            this.plans = plans;
        }
    }

    /** Baris baru hasil edit Draft: {@code sourceItemId} = id baris lama yang diteruskan form. */
    public record CarriedLine(String itemId, String sourceItemId, BigDecimal quantity, boolean service) {
    }

    @ErpTx(readOnly = true)
    public Snapshot snapshot(String soId) {
        return new Snapshot(explicitPlans("so.id = :soId", Map.of("soId", soId)));
    }

    /**
     * Pasang kembali jadwal baris lama ke baris barunya (dicocokkan lewat sourceItemId, satu kali per baris lama) dan sesuaikan
     * ke kuantitas baru. Baris jasa dan baris tanpa padanan memakai jadwal bawaan.
     */
    @ErpTx
    public void carryOver(String soId, Snapshot snapshot, List<CarriedLine> lines, String userId) {
        if (snapshot == null || snapshot.plans.isEmpty()) {
            return;
        }
        Set<String> used = new HashSet<>();
        for (CarriedLine l : lines) {
            if (l.service() || l.sourceItemId() == null || !used.add(l.sourceItemId())) {
                continue;
            }
            List<Plan> old = snapshot.plans.get(l.sourceItemId());
            if (old == null || old.isEmpty()) {
                continue;
            }
            insert(soId, l.itemId(), ScheduleMath.fitTo(old, l.quantity()), userId);
        }
    }
}
