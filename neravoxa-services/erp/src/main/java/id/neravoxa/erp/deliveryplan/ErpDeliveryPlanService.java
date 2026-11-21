package id.neravoxa.erp.deliveryplan;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.deliveryplan.ErpDeliveryScheduleService.Line;
import id.neravoxa.erp.deliveryplan.ScheduleMath.Slot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static id.neravoxa.erp.deliveryplan.ErpDeliveryScheduleService.qty;

/**
 * Halaman Jadwal Kirim: rencana kirim terbuka lintas Sales Order (padanan IFS "Customer Order Lines to Deliver") dengan
 * ketersediaan stok, dan ketepatan kirim (on-time delivery) per periode.
 *
 * <pre>
 *   Rencana     : jadwal yang belum terkirim penuh dari SO Submitted/PartiallyDelivered. Status per hari ini: Terlambat,
 *                 Hari ini, Segera (1–7 hari), Akan datang, Tanpa tanggal.
 *   Stok        : stok saat ini (semua gudang) dibagikan ke jadwal terbuka barang itu menurut tanggal rencana (tanpa
 *                 tanggal paling akhir); kekurangan = sisa jadwal yang tidak tertutup stok. Pasokan masuk tidak dihitung.
 *   Ketepatan   : jadwal bertanggal rencana dalam periode (SO tidak draft/batal). Tepat waktu = terkirim penuh paling lambat
 *                 tanggal rencana + toleransi; terlambat = terkirim penuh sesudahnya; belum terkirim & lewat = masih terbuka
 *                 setelah tanggal rencana + toleransi. Persentase tepat waktu = tepat / (tepat + terlambat + belum & lewat).
 * </pre>
 */
@Service
@RequiredArgsConstructor
public class ErpDeliveryPlanService {

    static final List<String> PLAN_STATUSES = List.of("Overdue", "DueToday", "Soon", "Upcoming", "Unscheduled", "Short");

    private final ErpDeliveryScheduleService schedules;

    private record Row(Line line, Slot slot, String status, BigDecimal shortage) {
    }

    private static LocalDate dateParam(Map<String, String> query, String key, String label) {
        String raw = ListQuery.str(query, key);
        if (raw == null) {
            return null;
        }
        try {
            return LocalDate.parse(raw.substring(0, Math.min(10, raw.length())));
        } catch (DateTimeParseException e) {
            throw ErpException.business(label + ": format tanggal harus YYYY-MM-DD.");
        }
    }

    private static final Comparator<Row> ROW_ORDER = Comparator
            .comparing((Row r) -> r.slot().date(), Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(r -> r.line().soNumber())
            .thenComparingInt(r -> r.line().seq());

    private static boolean matches(Line l, String partyId, String itemId, String search) {
        if (partyId != null && !partyId.equals(l.partyId())) {
            return false;
        }
        if (itemId != null && !itemId.equals(l.inventoryItemId())) {
            return false;
        }
        if (search == null) {
            return true;
        }
        for (String v : new String[]{l.soNumber(), l.partyName(), l.itemName(), l.itemCode(), l.customerRefNo()}) {
            if (v != null && v.toLowerCase(Locale.ROOT).contains(search)) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> bucket() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rows", 0);
        m.put("orders", 0);
        return m;
    }

    /**
     * GET /delivery-schedule — query: status (Overdue|DueToday|Soon|Upcoming|Unscheduled|Short), partyId, itemId, from, to
     * (tanggal rencana), search, page, limit (≤200) → {@code { asOf, summary, data, total, page, limit }}. Ringkasan mengikuti
     * filter pelanggan/barang/pencarian, tidak mengikuti filter status & tanggal.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> plan(Map<String, String> query) {
        LocalDate today = ErpDates.businessToday();
        String status = ListQuery.str(query, "status");
        if (status != null && !PLAN_STATUSES.contains(status)) {
            throw ErpException.business("Status jadwal tidak dikenal.");
        }
        LocalDate from = dateParam(query, "from", "Dari tanggal");
        LocalDate to = dateParam(query, "to", "Sampai tanggal");
        String partyId = ListQuery.str(query, "partyId");
        String itemId = ListQuery.str(query, "itemId");
        String rawSearch = ListQuery.str(query, "search");
        String search = rawSearch == null ? null : rawSearch.toLowerCase(Locale.ROOT);
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);

        // Semua jadwal terbuka (untuk pembagian stok lintas pelanggan), urut tanggal rencana.
        List<Row> open = new ArrayList<>();
        for (Line l : schedules.load("so.status IN ('Submitted', 'PartiallyDelivered')", Map.of())) {
            for (Slot s : l.slots()) {
                if (!s.complete()) {
                    open.add(new Row(l, s, ScheduleMath.status(s, today), BigDecimal.ZERO));
                }
            }
        }
        open.sort(ROW_ORDER);
        Map<String, BigDecimal> used = new HashMap<>();
        List<Row> rows = new ArrayList<>(open.size());
        for (Row r : open) {
            Line l = r.line();
            BigDecimal shortage = null;
            if (l.inventoryItemId() != null && l.onHand() != null) {
                BigDecimal before = used.getOrDefault(l.inventoryItemId(), BigDecimal.ZERO);
                BigDecimal available = l.onHand().subtract(before).max(BigDecimal.ZERO);
                shortage = r.slot().remaining().subtract(available).max(BigDecimal.ZERO);
                used.put(l.inventoryItemId(), before.add(r.slot().remaining()));
            }
            rows.add(new Row(l, r.slot(), r.status(), shortage));
        }

        Map<String, Map<String, Object>> summary = new LinkedHashMap<>();
        for (String k : List.of("overdue", "dueToday", "soon", "upcoming", "unscheduled")) {
            summary.put(k, bucket());
        }
        Map<String, Set<String>> orders = new HashMap<>();
        int shortRows = 0;
        List<Row> filtered = new ArrayList<>();
        for (Row r : rows) {
            if (!matches(r.line(), partyId, itemId, search)) {
                continue;
            }
            String key = Character.toLowerCase(r.status().charAt(0)) + r.status().substring(1);
            Map<String, Object> b = summary.get(key);
            b.put("rows", (int) b.get("rows") + 1);
            orders.computeIfAbsent(key, k -> new HashSet<>()).add(r.line().soId());
            boolean isShort = r.shortage() != null && r.shortage().signum() > 0;
            if (isShort) {
                shortRows++;
            }
            if (status != null && !("Short".equals(status) ? isShort : status.equals(r.status()))) {
                continue;
            }
            LocalDate d = r.slot().date();
            if ((from != null || to != null) && (d == null || (from != null && d.isBefore(from)) || (to != null && d.isAfter(to)))) {
                continue;
            }
            filtered.add(r);
        }
        orders.forEach((k, ids) -> summary.get(k).put("orders", ids.size()));
        Map<String, Object> sum = new LinkedHashMap<>(summary);
        sum.put("short", Map.of("rows", shortRows));

        List<Map<String, Object>> data = new ArrayList<>();
        int end = Math.min(filtered.size(), paging.skip() + paging.limit());
        for (int i = paging.skip(); i < end; i++) {
            data.add(rowJson(filtered.get(i), today));
        }
        Map<String, Object> out = new LinkedHashMap<>(ListQuery.result(data, filtered.size(), paging));
        out.put("asOf", today.toString());
        out.put("summary", sum);
        return out;
    }

    private static Map<String, Object> rowJson(Row r, LocalDate today) {
        Line l = r.line();
        Slot s = r.slot();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", s.id() != null ? s.id() : l.id() + ":default");
        m.put("slotId", s.id());
        m.put("explicit", s.id() != null);
        m.put("salesOrderId", l.soId());
        m.put("soNumber", l.soNumber());
        m.put("soDate", l.soDate() == null ? null : l.soDate().toString());
        m.put("customerRefNo", l.customerRefNo());
        m.put("partyId", l.partyId());
        m.put("partyName", l.partyName());
        m.put("salesOrderItemId", l.id());
        m.put("inventoryItemId", l.inventoryItemId());
        m.put("itemCode", l.itemCode());
        m.put("itemName", l.itemName());
        m.put("unit", l.unit());
        m.put("plannedDate", s.date() == null ? null : s.date().toString());
        m.put("quantity", qty(s.quantity()));
        m.put("delivered", qty(s.delivered()));
        m.put("remaining", qty(s.remaining()));
        m.put("status", r.status());
        m.put("partial", s.partial());
        m.put("daysLate", ScheduleMath.daysLate(s, today));
        m.put("onHand", l.onHand() == null ? null : qty(l.onHand()));
        m.put("shortage", r.shortage() == null ? null : qty(r.shortage()));
        m.put("notes", s.notes());
        return m;
    }

    // ───────────────────────────── ketepatan kirim ─────────────────────────────

    private static final class Tally {
        int rows;
        int onTime;
        int late;
        int openLate;
        int notDue;
        long lateDays;
        String name;

        void add(String outcome, long daysLate) {
            rows++;
            switch (outcome) {
                case "OnTime" -> onTime++;
                case "Late" -> {
                    late++;
                    lateDays += daysLate;
                }
                case "OpenLate" -> {
                    openLate++;
                    lateDays += daysLate;
                }
                default -> notDue++;
            }
        }

        Map<String, Object> json() {
            int measured = onTime + late + openLate;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rows", rows);
            m.put("onTime", onTime);
            m.put("late", late);
            m.put("openLate", openLate);
            m.put("notDue", notDue);
            m.put("onTimePct", measured == 0 ? null
                    : BigDecimal.valueOf(onTime * 100L).divide(BigDecimal.valueOf(measured), 1, RoundingMode.HALF_UP));
            m.put("avgDaysLate", late + openLate == 0 ? null
                    : BigDecimal.valueOf(lateDays).divide(BigDecimal.valueOf(late + openLate), 1, RoundingMode.HALF_UP));
            return m;
        }
    }

    /**
     * GET /delivery-schedule/performance — query: from, to (tanggal rencana; bawaan tiga bulan kalender terakhir s.d. hari
     * ini), partyId, toleranceDays (0–30) → total, per pelanggan, per bulan, dan jadwal terlambat (maks. 100, terlama dulu).
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> performance(Map<String, String> query) {
        LocalDate today = ErpDates.businessToday();
        LocalDate to = dateParam(query, "to", "Sampai tanggal");
        if (to == null) {
            to = today;
        }
        LocalDate from = dateParam(query, "from", "Dari tanggal");
        if (from == null) {
            from = to.withDayOfMonth(1).minusMonths(2);
        }
        if (from.isAfter(to)) {
            throw ErpException.business("Tanggal awal tidak boleh setelah tanggal akhir.");
        }
        if (ChronoUnit.DAYS.between(from, to) > 731) {
            throw ErpException.business("Rentang ketepatan kirim maksimal dua tahun.");
        }
        int tolerance = 0;
        String rawTol = ListQuery.str(query, "toleranceDays");
        if (rawTol != null) {
            try {
                tolerance = Integer.parseInt(rawTol.trim());
            } catch (NumberFormatException e) {
                tolerance = -1;
            }
            if (tolerance < 0 || tolerance > 30) {
                throw ErpException.business("Toleransi keterlambatan harus 0 sampai 30 hari.");
            }
        }
        String partyId = ListQuery.str(query, "partyId");
        Map<String, Object> params = new HashMap<>();
        params.put("from", from.toString());
        params.put("to", to.toString());
        String where = "so.status IN ('Submitted', 'PartiallyDelivered', 'FullyDelivered') AND (EXISTS (SELECT 1 FROM sales_order_schedules s2 "
                + "WHERE s2.sales_order_id = so.id AND s2.planned_date BETWEEN CAST(:from AS date) AND CAST(:to AS date)) "
                + "OR (so.expected_delivery >= CAST(:from AS date) AND so.expected_delivery < CAST(:to AS date) + 1))";
        if (partyId != null) {
            where += " AND so.party_id = :partyId";
            params.put("partyId", partyId);
        }

        Tally total = new Tally();
        Map<String, Tally> byCustomer = new LinkedHashMap<>();
        Map<String, Tally> byMonth = new TreeMap<>();
        List<Map<String, Object>> lateRows = new ArrayList<>();
        for (Line l : schedules.load(where, params)) {
            for (Slot s : l.slots()) {
                LocalDate d = s.date();
                if (d == null || d.isBefore(from) || d.isAfter(to)) {
                    continue;
                }
                LocalDate deadline = d.plusDays(tolerance);
                String outcome;
                long daysLate;
                if (s.complete()) {
                    daysLate = Math.max(0, ChronoUnit.DAYS.between(d, s.completedOn()));
                    outcome = s.completedOn().isAfter(deadline) ? "Late" : "OnTime";
                } else {
                    daysLate = Math.max(0, ChronoUnit.DAYS.between(d, today));
                    outcome = today.isAfter(deadline) ? "OpenLate" : "NotDue";
                }
                total.add(outcome, daysLate);
                Tally c = byCustomer.computeIfAbsent(l.partyId(), k -> new Tally());
                c.name = l.partyName();
                c.add(outcome, daysLate);
                byMonth.computeIfAbsent(d.toString().substring(0, 7), k -> new Tally()).add(outcome, daysLate);
                if ("Late".equals(outcome) || "OpenLate".equals(outcome)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("key", s.id() != null ? s.id() : l.id() + ":default");
                    m.put("salesOrderId", l.soId());
                    m.put("soNumber", l.soNumber());
                    m.put("partyName", l.partyName());
                    m.put("itemName", l.itemName());
                    m.put("unit", l.unit());
                    m.put("plannedDate", d.toString());
                    m.put("quantity", qty(s.quantity()));
                    m.put("delivered", qty(s.delivered()));
                    m.put("completedOn", s.completedOn() == null ? null : s.completedOn().toString());
                    m.put("completedBy", s.completedBy());
                    m.put("daysLate", daysLate);
                    m.put("outcome", outcome);
                    lateRows.add(m);
                }
            }
        }
        lateRows.sort(Comparator.comparingLong((Map<String, Object> m) -> (long) m.get("daysLate")).reversed()
                .thenComparing(m -> (String) m.get("plannedDate")));
        List<Map<String, Object>> customers = new ArrayList<>();
        byCustomer.forEach((id, t) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("partyId", id);
            m.put("partyName", t.name);
            m.putAll(t.json());
            customers.add(m);
        });
        customers.sort(Comparator.comparingInt((Map<String, Object> m) -> -((int) m.get("onTime") + (int) m.get("late") + (int) m.get("openLate")))
                .thenComparing(m -> String.valueOf(m.get("partyName"))));
        List<Map<String, Object>> months = new ArrayList<>();
        byMonth.forEach((month, t) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("month", month);
            m.putAll(t.json());
            months.add(m);
        });
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("toleranceDays", tolerance);
        out.put("asOf", today.toString());
        out.put("totals", total.json());
        out.put("byCustomer", customers);
        out.put("byMonth", months);
        out.put("lateRows", lateRows.size() > 100 ? lateRows.subList(0, 100) : lateRows);
        out.put("lateRowCount", lateRows.size());
        return out;
    }
}
