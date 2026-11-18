package id.neravoxa.erp.routing;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.Money;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Routing, pusat kerja, dan kapasitas produksi.
 *
 * <pre>
 *   Pusat kerja : kapasitas harian = jam per hari × unit paralel × efisiensi %, pada hari kerjanya; tanggal pengecualian
 *                 (libur/perawatan) mengganti jam per hari pada tanggal itu (khusus pusat kerja menang atas yang umum).
 *   Routing BOM : operasi berurutan; jam rencana operasi SPK = (setup + proses per unit × kuantitas) / 60.
 *   Jadwal SPK  : maju dari rencana mulai SPK (atau tanggal SPK), operasi demi operasi memakai kapasitas harian pusat
 *                 kerjanya; operasi berikutnya paling cepat mulai di hari operasi sebelumnya selesai. Tanpa memperhitungkan
 *                 beban SPK lain (kapasitas tak terbatas) — beban itu terlihat di laporan kapasitas.
 *   Kapasitas   : sisa jam operasi terbuka (rencana − realisasi) SPK Dirilis/Dikerjakan (opsional Draft) dibebankan mulai
 *                 maks(rencana mulai, hari ini) mengikuti kapasitas harian; dibandingkan dengan kapasitas tersedia per hari.
 * </pre>
 */
@Slf4j
@Service
public class ErpRoutingService {

    private static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal SIXTY = BigDecimal.valueOf(60);
    static final int MAX_SCHEDULE_DAYS = 730;
    static final int MAX_RANGE_DAYS = 92;

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpRoutingService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ───────────────────────────── helper ─────────────────────────────

    static boolean has(String s) {
        return s != null && !s.isBlank();
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static BigDecimal num(Object v) {
        return v == null ? BigDecimal.ZERO : Money.of(v);
    }

    static BigDecimal h2(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    static LocalDate date(String raw, String label) {
        if (!has(raw)) {
            throw ErpException.business(label + " wajib diisi.");
        }
        String s = raw.trim();
        try {
            return LocalDate.parse(s.substring(0, Math.min(10, s.length())));
        } catch (DateTimeParseException e) {
            throw ErpException.business(label + ": format tanggal harus YYYY-MM-DD.");
        }
    }

    static LocalDate localDate(Object v) {
        if (v == null) {
            return null;
        }
        return v instanceof java.sql.Date d ? d.toLocalDate() : v instanceof LocalDate l ? l : LocalDate.parse(String.valueOf(v).substring(0, 10));
    }

    static <T> T bind(JsonNode raw, Class<T> type) {
        if (raw == null || raw.isNull() || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        try {
            return ErpJson.convert(raw, type);
        } catch (IllegalArgumentException e) {
            throw ErpException.business("Format data tidak valid: periksa angka dan tanggal.");
        }
    }

    static String day(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD')";
    }

    static String iso(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"')";
    }

    /** Realisasi jam operasi {@code a} (Σ laporan aktif). */
    static String actual(String a, String column) {
        return "(SELECT COALESCE(SUM(r." + column + "), 0) FROM operation_reports r WHERE r.operation_id = " + a + ".id AND r.is_cancelled = FALSE)";
    }

    // ───────────────────────────── kalender & kapasitas harian ─────────────────────────────

    /** Pusat kerja untuk perhitungan kalender. */
    record Wc(String id, String code, String name, BigDecimal hoursPerDay, int units, BigDecimal efficiency, String days, BigDecimal rate) {
        BigDecimal factor() {
            return BigDecimal.valueOf(units).multiply(efficiency).divide(HUNDRED, 6, RoundingMode.HALF_UP);
        }

        BigDecimal dailyCapacity() {
            return h2(hoursPerDay.multiply(factor()));
        }
    }

    private static Wc wc(Map<String, Object> r) {
        return new Wc((String) r.get("id"), (String) r.get("code"), (String) r.get("name"), num(r.get("hours_per_day")),
                ((Number) r.get("units")).intValue(), num(r.get("efficiency_pct")), (String) r.get("working_days"), num(r.get("hourly_cost")));
    }

    private Map<String, Wc> loadWcs(boolean activeOnly) {
        Map<String, Wc> out = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT id, code, name, hours_per_day, units, efficiency_pct, working_days, hourly_cost FROM work_centers"
                + (activeOnly ? " WHERE is_active = TRUE" : "") + " ORDER BY code", map())) {
            out.put((String) r.get("id"), wc(r));
        }
        return out;
    }

    /** Pengecualian kalender: kunci pusat kerja (atau "*") → tanggal → jam per hari. */
    private Map<String, Map<LocalDate, BigDecimal>> downtimeMap(LocalDate from, LocalDate to) {
        Map<String, Map<LocalDate, BigDecimal>> out = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT COALESCE(work_center_id, '*') AS k, date, hours FROM work_center_downtime "
                + "WHERE date BETWEEN CAST(:f AS date) AND CAST(:t AS date)", map("f", from.toString(), "t", to.toString()))) {
            out.computeIfAbsent((String) r.get("k"), k -> new HashMap<>()).put(localDate(r.get("date")), num(r.get("hours")));
        }
        return out;
    }

    /** Jam kapasitas pusat kerja pada satu hari. */
    static BigDecimal capacity(Wc w, LocalDate d, Map<String, Map<LocalDate, BigDecimal>> dt) {
        Map<LocalDate, BigDecimal> own = dt.get(w.id());
        Map<LocalDate, BigDecimal> all = dt.get("*");
        BigDecimal base;
        if (own != null && own.containsKey(d)) {
            base = own.get(d);
        } else if (all != null && all.containsKey(d)) {
            base = all.get(d);
        } else {
            base = w.days().charAt(d.getDayOfWeek().getValue() - 1) == '1' ? w.hoursPerDay() : BigDecimal.ZERO;
        }
        return base.multiply(w.factor());
    }

    /** Pakai kapasitas harian mulai {@code start} sampai {@code hours} habis; isi {@code perDay} bila diberikan. Hasil: [mulai, selesai]. */
    static LocalDate[] consume(Wc w, LocalDate start, BigDecimal hours, Map<String, Map<LocalDate, BigDecimal>> dt, Map<LocalDate, BigDecimal> perDay) {
        if (hours.signum() <= 0) {
            return new LocalDate[]{start, start};
        }
        BigDecimal left = hours;
        LocalDate first = null;
        LocalDate last = start;
        LocalDate d = start;
        for (int i = 0; i < MAX_SCHEDULE_DAYS && left.signum() > 0; i++, d = d.plusDays(1)) {
            BigDecimal cap = capacity(w, d, dt);
            if (cap.signum() <= 0) {
                continue;
            }
            BigDecimal use = left.min(cap);
            if (perDay != null) {
                perDay.merge(d, use, BigDecimal::add);
            }
            if (first == null) {
                first = d;
            }
            last = d;
            left = left.subtract(use);
        }
        if (left.signum() > 0) {
            throw ErpException.business("Pusat kerja " + w.code() + " tidak punya kapasitas dalam " + MAX_SCHEDULE_DAYS
                    + " hari ke depan. Periksa hari kerja dan hari liburnya.");
        }
        return new LocalDate[]{first, last};
    }

    // ───────────────────────────── pusat kerja ─────────────────────────────

    private static final String WC_SELECT = "SELECT w.id, w.code, w.name, w.hours_per_day AS \"hoursPerDay\", w.units, w.efficiency_pct AS \"efficiencyPct\", "
            + "w.working_days AS \"workingDays\", w.hourly_cost AS \"hourlyCost\", w.cost_center_id AS \"costCenterId\", cc.code AS \"costCenterCode\", "
            + "cc.name AS \"costCenterName\", w.is_active AS \"isActive\", w.notes, "
            + "(SELECT CAST(count(*) AS int) FROM bom_operations bo WHERE bo.work_center_id = w.id) AS \"routingCount\", "
            + "(SELECT COALESCE(SUM(GREATEST(o.planned_hours - " + actual("o", "hours") + ", 0)), 0) FROM production_order_operations o "
            + "JOIN production_orders po ON po.id = o.production_order_id WHERE o.work_center_id = w.id AND o.status <> 'Done' "
            + "AND po.status IN ('Released', 'InProgress')) AS \"openHours\" FROM work_centers w LEFT JOIN ga_cost_centers cc ON cc.id = w.cost_center_id";

    private static void shapeWc(Map<String, Object> r) {
        BigDecimal daily = num(r.get("hoursPerDay")).multiply(BigDecimal.valueOf(((Number) r.get("units")).intValue()))
                .multiply(num(r.get("efficiencyPct"))).divide(HUNDRED, 2, RoundingMode.HALF_UP);
        r.put("dailyCapacity", daily);
        r.put("openHours", h2(num(r.get("openHours"))));
    }

    /** GET /routing/work-centers (?active) */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> workCenters(boolean activeOnly) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList(WC_SELECT + (activeOnly ? " WHERE w.is_active = TRUE" : "") + " ORDER BY w.is_active DESC, w.code", map());
        rows.forEach(ErpRoutingService::shapeWc);
        return rows;
    }

    private Map<String, Object> workCenter(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList(WC_SELECT + " WHERE w.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Pusat kerja tidak ditemukan.");
        }
        shapeWc(rows.get(0));
        return rows.get(0);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WorkCenterInput(String code, String name, BigDecimal hoursPerDay, Integer units, BigDecimal efficiencyPct, String workingDays,
                                  BigDecimal hourlyCost, String costCenterId, Boolean isActive, String notes) {
    }

    /** POST /routing/work-centers, PUT /routing/work-centers/:id */
    @ErpTx
    public Map<String, Object> saveWorkCenter(String id, JsonNode raw) {
        WorkCenterInput b = bind(raw, WorkCenterInput.class);
        String code = has(b.code()) ? b.code().trim().toUpperCase() : "";
        if (code.isEmpty() || code.length() > 20) {
            throw ErpException.business("Kode pusat kerja wajib diisi (maksimal 20 karakter).");
        }
        if (!has(b.name())) {
            throw ErpException.business("Nama pusat kerja wajib diisi.");
        }
        BigDecimal hours = b.hoursPerDay() == null ? BigDecimal.valueOf(8) : b.hoursPerDay();
        if (hours.signum() <= 0 || hours.compareTo(BigDecimal.valueOf(24)) > 0) {
            throw ErpException.business("Jam kerja per hari harus lebih dari 0 dan paling banyak 24.");
        }
        int units = b.units() == null ? 1 : b.units();
        if (units < 1 || units > 100) {
            throw ErpException.business("Jumlah unit paralel harus 1–100.");
        }
        BigDecimal eff = b.efficiencyPct() == null ? HUNDRED : b.efficiencyPct();
        if (eff.signum() <= 0 || eff.compareTo(BigDecimal.valueOf(200)) > 0) {
            throw ErpException.business("Efisiensi harus lebih dari 0% dan paling banyak 200%.");
        }
        String days = has(b.workingDays()) ? b.workingDays().trim() : "1111100";
        if (!days.matches("[01]{7}") || !days.contains("1")) {
            throw ErpException.business("Pilih minimal satu hari kerja.");
        }
        BigDecimal rate = b.hourlyCost() == null ? BigDecimal.ZERO : b.hourlyCost();
        if (rate.signum() < 0) {
            throw ErpException.business("Tarif per jam tidak boleh negatif.");
        }
        String costCenter = has(b.costCenterId()) ? b.costCenterId() : null;
        if (costCenter != null) {
            Integer cc = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM ga_cost_centers WHERE id = :id", map("id", costCenter), Integer.class);
            if (cc == null || cc == 0) {
                throw ErpException.business("Pusat biaya tidak ditemukan.");
            }
        }
        String key = id == null ? UUID.randomUUID().toString() : id;
        List<String> dup = jdbc.queryForList("SELECT code FROM work_centers WHERE upper(code) = :c AND id <> :id", map("c", code, "id", key), String.class);
        if (!dup.isEmpty()) {
            throw ErpException.business("Kode pusat kerja " + code + " sudah dipakai.");
        }
        Map<String, Object> p = map("id", key, "code", code, "name", b.name().trim(), "h", hours, "u", units, "e", eff, "d", days, "r", rate,
                "cc", costCenter, "a", b.isActive() == null || b.isActive(), "n", has(b.notes()) ? b.notes().trim() : null);
        if (id == null) {
            jdbc.update("INSERT INTO work_centers (id, code, name, hours_per_day, units, efficiency_pct, working_days, hourly_cost, cost_center_id, is_active, "
                    + "notes, created_at, updated_at) VALUES (:id, :code, :name, :h, :u, :e, :d, :r, :cc, :a, :n, " + NOW_UTC + ", " + NOW_UTC + ")", p);
        } else if (jdbc.update("UPDATE work_centers SET code = :code, name = :name, hours_per_day = :h, units = :u, efficiency_pct = :e, working_days = :d, "
                + "hourly_cost = :r, cost_center_id = :cc, is_active = :a, notes = :n, updated_at = " + NOW_UTC + " WHERE id = :id", p) == 0) {
            throw ErpException.notFound("Pusat kerja tidak ditemukan.");
        }
        return workCenter(key);
    }

    /** DELETE /routing/work-centers/:id — hanya yang belum dipakai routing/operasi SPK. */
    @ErpTx
    public void deleteWorkCenter(String id) {
        Integer used = jdbc.queryForObject("SELECT CAST((SELECT count(*) FROM bom_operations WHERE work_center_id = :id) "
                + "+ (SELECT count(*) FROM production_order_operations WHERE work_center_id = :id) AS int)", map("id", id), Integer.class);
        if (used != null && used > 0) {
            throw ErpException.business("Pusat kerja sudah dipakai di routing BOM atau operasi SPK; nonaktifkan saja.");
        }
        if (jdbc.update("DELETE FROM work_centers WHERE id = :id", map("id", id)) == 0) {
            throw ErpException.notFound("Pusat kerja tidak ditemukan.");
        }
    }

    // ───────────────────────────── hari libur / perawatan ─────────────────────────────

    /** GET /routing/downtime?from&to */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> downtime(String from, String to) {
        LocalDate f = has(from) ? date(from, "Dari tanggal") : ErpDates.businessToday().minusDays(30);
        LocalDate t = has(to) ? date(to, "Sampai tanggal") : f.plusDays(395);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT d.id, d.work_center_id AS \"workCenterId\", w.code AS \"workCenterCode\", "
                + "w.name AS \"workCenterName\", " + day("d.date") + " AS \"date\", d.hours, d.reason FROM work_center_downtime d "
                + "LEFT JOIN work_centers w ON w.id = d.work_center_id WHERE d.date BETWEEN CAST(:f AS date) AND CAST(:t AS date) "
                + "ORDER BY d.date, w.code NULLS FIRST", map("f", f.toString(), "t", t.toString()));
        rows.forEach(r -> r.put("hours", h2(num(r.get("hours")))));
        return rows;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DowntimeInput(String workCenterId, String date, String toDate, BigDecimal hours, String reason) {
    }

    /** POST /routing/downtime — satu tanggal atau rentang (maks. 62 hari); tanggal yang sama ditimpa. */
    @ErpTx
    public List<Map<String, Object>> saveDowntime(JsonNode raw, String userId) {
        DowntimeInput b = bind(raw, DowntimeInput.class);
        LocalDate from = date(b.date(), "Tanggal");
        LocalDate to = has(b.toDate()) ? date(b.toDate(), "Sampai tanggal") : from;
        if (to.isBefore(from)) {
            throw ErpException.business("Sampai tanggal tidak boleh sebelum tanggal mulai.");
        }
        if (ChronoUnit.DAYS.between(from, to) > 61) {
            throw ErpException.business("Rentang hari libur maksimal 62 hari sekali simpan.");
        }
        BigDecimal hours = b.hours() == null ? BigDecimal.ZERO : b.hours();
        if (hours.signum() < 0 || hours.compareTo(BigDecimal.valueOf(24)) > 0) {
            throw ErpException.business("Jam tersedia harus 0–24.");
        }
        String wcId = has(b.workCenterId()) ? b.workCenterId() : null;
        if (wcId != null) {
            Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM work_centers WHERE id = :id", map("id", wcId), Integer.class);
            if (n == null || n == 0) {
                throw ErpException.business("Pusat kerja tidak ditemukan.");
            }
        }
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            jdbc.update("INSERT INTO work_center_downtime (id, work_center_id, date, hours, reason, created_by_id, created_at) VALUES (:id, :w, CAST(:d AS date), "
                    + ":h, :r, :u, " + NOW_UTC + ") ON CONFLICT ((COALESCE(work_center_id, '*')), date) DO UPDATE SET hours = EXCLUDED.hours, reason = EXCLUDED.reason",
                    map("id", UUID.randomUUID().toString(), "w", wcId, "d", d.toString(), "h", hours, "r", has(b.reason()) ? b.reason().trim() : null, "u", userId));
        }
        rescheduleOpenOrders();
        return downtime(from.minusDays(1).toString(), to.plusDays(1).toString());
    }

    /** DELETE /routing/downtime/:id */
    @ErpTx
    public void deleteDowntime(String id) {
        if (jdbc.update("DELETE FROM work_center_downtime WHERE id = :id", map("id", id)) == 0) {
            throw ErpException.notFound("Hari libur tidak ditemukan.");
        }
        rescheduleOpenOrders();
    }

    /** Kalender berubah: jadwal ulang SPK Draft/Dirilis yang belum dikerjakan. */
    private void rescheduleOpenOrders() {
        for (String id : jdbc.queryForList("SELECT DISTINCT po.id FROM production_orders po JOIN production_order_operations o ON o.production_order_id = po.id "
                + "WHERE po.status IN ('Draft', 'Released') AND o.status = 'Pending'", map(), String.class)) {
            schedule(id);
        }
    }

    // ───────────────────────────── routing BOM ─────────────────────────────

    /** GET /routing/boms/:bomId — operasi routing + total jam & biaya konversi standar per batch hasil BOM. */
    @ErpTx(readOnly = true)
    public Map<String, Object> bomRouting(String bomId) {
        List<Map<String, Object>> b = jdbc.queryForList("SELECT bm.id, bm.bom_number AS \"bomNumber\", bm.version, bm.output_qty AS \"outputQty\", "
                + "i.name AS \"itemName\", i.unit FROM boms bm JOIN inventory_items i ON i.id = bm.item_id WHERE bm.id = :id", map("id", bomId));
        if (b.isEmpty()) {
            throw ErpException.notFound("BOM tidak ditemukan.");
        }
        Map<String, Object> bom = b.get(0);
        BigDecimal output = num(bom.get("outputQty"));
        List<Map<String, Object>> ops = jdbc.queryForList("SELECT bo.id, bo.op_no AS \"opNo\", bo.name, bo.work_center_id AS \"workCenterId\", "
                + "w.code AS \"workCenterCode\", w.name AS \"workCenterName\", w.hourly_cost AS \"hourlyCost\", bo.setup_minutes AS \"setupMinutes\", "
                + "bo.run_minutes AS \"runMinutes\", bo.notes FROM bom_operations bo JOIN work_centers w ON w.id = bo.work_center_id WHERE bo.bom_id = :id "
                + "ORDER BY bo.op_no", map("id", bomId));
        BigDecimal hours = BigDecimal.ZERO;
        BigDecimal cost = BigDecimal.ZERO;
        for (Map<String, Object> o : ops) {
            BigDecimal h = num(o.get("setupMinutes")).add(num(o.get("runMinutes")).multiply(output)).divide(SIXTY, 4, RoundingMode.HALF_UP);
            o.put("batchHours", h2(h));
            o.put("batchCost", Money.round2(h.multiply(num(o.get("hourlyCost")))));
            hours = hours.add(h);
            cost = cost.add(h.multiply(num(o.get("hourlyCost"))));
        }
        bom.put("operations", ops);
        bom.put("batchHours", h2(hours));
        bom.put("batchCost", Money.round2(cost));
        bom.put("unitCost", output.signum() > 0 ? cost.divide(output, 2, RoundingMode.HALF_UP) : BigDecimal.ZERO);
        bom.put("draftOrders", jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM production_orders WHERE bom_id = :id AND status = 'Draft'",
                map("id", bomId), Integer.class));
        return bom;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OperationInput(Integer opNo, String name, String workCenterId, BigDecimal setupMinutes, BigDecimal runMinutes, String notes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RoutingInput(List<OperationInput> operations) {
    }

    /** PUT /routing/boms/:bomId — ganti seluruh routing; SPK Draft yang memakai BOM ini ikut diperbarui. */
    @ErpTx
    public Map<String, Object> saveBomRouting(String bomId, JsonNode raw) {
        RoutingInput b = bind(raw, RoutingInput.class);
        if (jdbc.queryForList("SELECT id FROM boms WHERE id = :id FOR UPDATE", map("id", bomId)).isEmpty()) {
            throw ErpException.notFound("BOM tidak ditemukan.");
        }
        List<OperationInput> ops = b.operations() == null ? List.of() : b.operations();
        if (ops.size() > 50) {
            throw ErpException.business("Routing maksimal 50 operasi.");
        }
        Set<Integer> seen = new HashSet<>();
        Map<String, Wc> wcs = loadWcs(false);
        Set<String> active = new HashSet<>(jdbc.queryForList("SELECT id FROM work_centers WHERE is_active = TRUE", map(), String.class));
        for (OperationInput o : ops) {
            if (o.opNo() == null || o.opNo() < 1 || o.opNo() > 9999) {
                throw ErpException.business("Nomor operasi harus 1–9999.");
            }
            if (!seen.add(o.opNo())) {
                throw ErpException.business("Nomor operasi " + o.opNo() + " dipakai dua kali.");
            }
            if (!has(o.name()) || o.name().trim().length() > 80) {
                throw ErpException.business("Nama operasi " + o.opNo() + " wajib diisi (maksimal 80 karakter).");
            }
            if (!has(o.workCenterId()) || !wcs.containsKey(o.workCenterId())) {
                throw ErpException.business("Pilih pusat kerja untuk operasi " + o.opNo() + ".");
            }
            if (!active.contains(o.workCenterId())) {
                throw ErpException.business("Pusat kerja " + wcs.get(o.workCenterId()).code() + " tidak aktif.");
            }
            BigDecimal setup = o.setupMinutes() == null ? BigDecimal.ZERO : o.setupMinutes();
            BigDecimal run = o.runMinutes() == null ? BigDecimal.ZERO : o.runMinutes();
            if (setup.signum() < 0 || run.signum() < 0 || setup.compareTo(BigDecimal.valueOf(100000)) > 0 || run.compareTo(BigDecimal.valueOf(100000)) > 0) {
                throw ErpException.business("Waktu operasi " + o.opNo() + " harus 0–100.000 menit.");
            }
        }
        jdbc.update("DELETE FROM bom_operations WHERE bom_id = :id", map("id", bomId));
        for (OperationInput o : ops) {
            jdbc.update("INSERT INTO bom_operations (id, bom_id, op_no, name, work_center_id, setup_minutes, run_minutes, notes) VALUES (:id, :b, :no, :n, :w, :s, :r, :notes)",
                    map("id", UUID.randomUUID().toString(), "b", bomId, "no", o.opNo(), "n", o.name().trim(), "w", o.workCenterId(),
                            "s", o.setupMinutes() == null ? BigDecimal.ZERO : o.setupMinutes(), "r", o.runMinutes() == null ? BigDecimal.ZERO : o.runMinutes(),
                            "notes", has(o.notes()) ? o.notes().trim() : null));
        }
        for (String orderId : jdbc.queryForList("SELECT id FROM production_orders WHERE bom_id = :id AND status = 'Draft'", map("id", bomId), String.class)) {
            regenerate(orderId);
        }
        return bomRouting(bomId);
    }

    /** Salin routing BOM (dipakai saat BOM disalin ke versi baru). */
    public void copyRouting(String fromBomId, String toBomId) {
        jdbc.update("INSERT INTO bom_operations (id, bom_id, op_no, name, work_center_id, setup_minutes, run_minutes, notes) SELECT CAST(gen_random_uuid() AS text), "
                + ":to, op_no, name, work_center_id, setup_minutes, run_minutes, notes FROM bom_operations WHERE bom_id = :from", map("from", fromBomId, "to", toBomId));
    }

    // ───────────────────────────── operasi SPK ─────────────────────────────

    /** SPK Draft dibuat/diubah: operasi disalin ulang dari routing BOM lalu dijadwalkan. */
    public void regenerate(String orderId) {
        List<Map<String, Object>> o = jdbc.queryForList("SELECT bom_id, planned_qty FROM production_orders WHERE id = :id", map("id", orderId));
        if (o.isEmpty()) {
            return;
        }
        jdbc.update("DELETE FROM production_order_operations WHERE production_order_id = :id", map("id", orderId));
        jdbc.update("INSERT INTO production_order_operations (id, production_order_id, op_no, name, work_center_id, setup_minutes, run_minutes, planned_qty, "
                + "planned_hours) SELECT CAST(gen_random_uuid() AS text), :o, b.op_no, b.name, b.work_center_id, b.setup_minutes, b.run_minutes, :q, "
                + "ROUND((b.setup_minutes + b.run_minutes * :q) / 60.0, 2) FROM bom_operations b WHERE b.bom_id = :bom",
                map("o", orderId, "q", num(o.get(0).get("planned_qty")), "bom", o.get(0).get("bom_id")));
        schedule(orderId);
    }

    /** Jadwal maju operasi yang belum selesai mulai rencana mulai SPK (atau tanggal SPK). */
    public void schedule(String orderId) {
        List<Map<String, Object>> o = jdbc.queryForList("SELECT date, planned_start FROM production_orders WHERE id = :id", map("id", orderId));
        if (o.isEmpty()) {
            return;
        }
        LocalDate cursor = o.get(0).get("planned_start") != null ? localDate(o.get(0).get("planned_start")) : localDate(o.get(0).get("date"));
        List<Map<String, Object>> ops = jdbc.queryForList("SELECT o.id, o.status, o.planned_hours, o.planned_end, w.id AS wid, w.code, w.name, w.hours_per_day, "
                + "w.units, w.efficiency_pct, w.working_days, w.hourly_cost FROM production_order_operations o JOIN work_centers w ON w.id = o.work_center_id "
                + "WHERE o.production_order_id = :id ORDER BY o.op_no", map("id", orderId));
        if (ops.isEmpty()) {
            return;
        }
        Map<String, Map<LocalDate, BigDecimal>> dt = downtimeMap(cursor, cursor.plusDays(MAX_SCHEDULE_DAYS));
        for (Map<String, Object> op : ops) {
            if ("Done".equals(op.get("status"))) {
                LocalDate end = localDate(op.get("planned_end"));
                if (end != null && end.isAfter(cursor)) {
                    cursor = end;
                }
                continue;
            }
            Map<String, Object> w = new HashMap<>(op);
            w.put("id", op.get("wid"));
            LocalDate[] span = consume(wc(w), cursor, num(op.get("planned_hours")), dt, null);
            jdbc.update("UPDATE production_order_operations SET planned_start = CAST(:s AS date), planned_end = CAST(:e AS date) WHERE id = :id",
                    map("s", span[0].toString(), "e", span[1].toString(), "id", op.get("id")));
            cursor = span[1];
        }
    }

    private static final String OP_SELECT = "SELECT o.id, o.production_order_id AS \"productionOrderId\", o.op_no AS \"opNo\", o.name, "
            + "o.work_center_id AS \"workCenterId\", w.code AS \"workCenterCode\", w.name AS \"workCenterName\", w.hourly_cost AS \"hourlyCost\", "
            + "o.setup_minutes AS \"setupMinutes\", o.run_minutes AS \"runMinutes\", o.planned_qty AS \"plannedQty\", o.planned_hours AS \"plannedHours\", "
            + day("o.planned_start") + " AS \"plannedStart\", " + day("o.planned_end") + " AS \"plannedEnd\", o.status, "
            + actual("o", "hours") + " AS \"actualHours\", " + actual("o", "good_qty") + " AS \"goodQty\", " + actual("o", "scrap_qty") + " AS \"scrapQty\", "
            + iso("o.started_at") + " AS \"startedAt\", " + iso("o.finished_at") + " AS \"finishedAt\" "
            + "FROM production_order_operations o JOIN work_centers w ON w.id = o.work_center_id";

    private static void shapeOp(Map<String, Object> r) {
        BigDecimal rate = num(r.get("hourlyCost"));
        BigDecimal planned = num(r.get("plannedHours"));
        BigDecimal act = num(r.get("actualHours"));
        r.put("plannedHours", h2(planned));
        r.put("actualHours", h2(act));
        r.put("goodQty", Money.round(num(r.get("goodQty")), 3).stripTrailingZeros().toPlainString());
        r.put("scrapQty", Money.round(num(r.get("scrapQty")), 3).stripTrailingZeros().toPlainString());
        r.put("standardCost", Money.round2(planned.multiply(rate)));
        r.put("actualCost", Money.round2(act.multiply(rate)));
        LocalDate end = r.get("plannedEnd") == null ? null : LocalDate.parse((String) r.get("plannedEnd"));
        r.put("isLate", end != null && !"Done".equals(r.get("status")) && end.isBefore(ErpDates.businessToday()));
    }

    /** Operasi SPK beserta laporan pengerjaannya. */
    public List<Map<String, Object>> operationsOf(String orderId) {
        List<Map<String, Object>> ops = jdbc.queryForList(OP_SELECT + " WHERE o.production_order_id = :id ORDER BY o.op_no", map("id", orderId));
        Map<String, List<Map<String, Object>>> reports = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT r.id, r.operation_id, " + day("r.date") + " AS \"date\", r.hours, r.good_qty AS \"goodQty\", "
                + "r.scrap_qty AS \"scrapQty\", r.operator, r.notes, u.full_name AS \"createdByName\" FROM operation_reports r JOIN production_order_operations o "
                + "ON o.id = r.operation_id LEFT JOIN users u ON u.id = r.created_by_id WHERE o.production_order_id = :id AND r.is_cancelled = FALSE "
                + "ORDER BY r.date, r.created_at", map("id", orderId))) {
            reports.computeIfAbsent((String) r.remove("operation_id"), k -> new ArrayList<>()).add(r);
        }
        for (Map<String, Object> op : ops) {
            shapeOp(op);
            op.put("reports", reports.getOrDefault((String) op.get("id"), List.of()));
        }
        return ops;
    }

    /** Ringkasan routing SPK: jam & biaya konversi rencana vs realisasi, perkiraan selesai menurut jadwal operasi. */
    public Map<String, Object> summaryOf(String orderId, List<Map<String, Object>> ops) {
        BigDecimal planned = BigDecimal.ZERO;
        BigDecimal act = BigDecimal.ZERO;
        BigDecimal stdCost = BigDecimal.ZERO;
        BigDecimal actCost = BigDecimal.ZERO;
        int done = 0;
        String end = null;
        for (Map<String, Object> op : ops) {
            planned = planned.add(num(op.get("plannedHours")));
            act = act.add(num(op.get("actualHours")));
            stdCost = stdCost.add(num(op.get("standardCost")));
            actCost = actCost.add(num(op.get("actualCost")));
            done += "Done".equals(op.get("status")) ? 1 : 0;
            String e = (String) op.get("plannedEnd");
            if (e != null && (end == null || e.compareTo(end) > 0)) {
                end = e;
            }
        }
        List<String> orderEnd = jdbc.queryForList("SELECT " + day("planned_end") + " FROM production_orders WHERE id = :id", map("id", orderId), String.class);
        String due = orderEnd.isEmpty() ? null : orderEnd.get(0);
        return map("operations", ops.size(), "done", done, "plannedHours", h2(planned), "actualHours", h2(act), "standardCost", Money.round2(stdCost),
                "actualCost", Money.round2(actCost), "scheduledEnd", end, "lateVsPlan", end != null && due != null && end.compareTo(due) > 0);
    }

    private Map<String, Object> lockOperation(String opId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT o.id, o.production_order_id, o.op_no, o.name, o.status, po.status AS order_status, "
                + "po.order_number FROM production_order_operations o JOIN production_orders po ON po.id = o.production_order_id WHERE o.id = :id FOR UPDATE OF o",
                map("id", opId));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Operasi tidak ditemukan.");
        }
        Map<String, Object> op = rows.get(0);
        String st = (String) op.get("order_status");
        if (!"Released".equals(st) && !"InProgress".equals(st)) {
            throw ErpException.business("SPK " + op.get("order_number") + " belum dirilis atau sudah ditutup; operasi hanya bisa dilaporkan pada SPK yang sedang berjalan.");
        }
        return op;
    }

    private Map<String, Object> orderOps(String orderId) {
        List<Map<String, Object>> ops = operationsOf(orderId);
        return map("operations", ops, "summary", summaryOf(orderId, ops));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ReportInput(String date, BigDecimal hours, BigDecimal goodQty, BigDecimal scrapQty, String operator, String notes, Boolean finish) {
    }

    /** POST /routing/operations/:id/reports — laporan pengerjaan; finish=true menutup operasi. */
    @ErpTx
    public Map<String, Object> report(String opId, JsonNode raw, String userId) {
        ReportInput b = bind(raw, ReportInput.class);
        Map<String, Object> op = lockOperation(opId);
        String label = op.get("op_no") + " · " + op.get("name");
        if ("Done".equals(op.get("status"))) {
            throw ErpException.business("Operasi " + label + " sudah selesai. Buka kembali dulu bila ada pekerjaan tambahan.");
        }
        LocalDate d = date(b.date(), "Tanggal");
        if (d.isAfter(ErpDates.businessToday())) {
            throw ErpException.business("Tanggal laporan tidak boleh di masa depan.");
        }
        BigDecimal hours = b.hours() == null ? BigDecimal.ZERO : b.hours();
        BigDecimal good = b.goodQty() == null ? BigDecimal.ZERO : b.goodQty();
        BigDecimal scrap = b.scrapQty() == null ? BigDecimal.ZERO : b.scrapQty();
        if (hours.signum() < 0 || good.signum() < 0 || scrap.signum() < 0) {
            throw ErpException.business("Jam dan jumlah tidak boleh negatif.");
        }
        if (hours.compareTo(BigDecimal.valueOf(1000)) > 0) {
            throw ErpException.business("Jam kerja satu laporan maksimal 1.000 jam.");
        }
        boolean finish = Boolean.TRUE.equals(b.finish());
        if (hours.signum() == 0 && good.signum() == 0 && scrap.signum() == 0 && !finish) {
            throw ErpException.business("Isi jam kerja atau jumlah hasil.");
        }
        if (hours.signum() > 0 || good.signum() > 0 || scrap.signum() > 0) {
            jdbc.update("INSERT INTO operation_reports (id, operation_id, date, hours, good_qty, scrap_qty, operator, notes, created_by_id, created_at) "
                    + "VALUES (:id, :op, CAST(:d AS date), :h, :g, :s, :who, :n, :u, " + NOW_UTC + ")",
                    map("id", UUID.randomUUID().toString(), "op", opId, "d", d.toString(), "h", hours, "g", good, "s", scrap,
                            "who", has(b.operator()) ? b.operator().trim() : null, "n", has(b.notes()) ? b.notes().trim() : null, "u", userId));
        }
        jdbc.update("UPDATE production_order_operations SET status = :st, started_at = COALESCE(started_at, " + NOW_UTC + "), finished_at = "
                + (finish ? NOW_UTC : "NULL") + " WHERE id = :id", map("st", finish ? "Done" : "InProgress", "id", opId));
        return orderOps((String) op.get("production_order_id"));
    }

    /** DELETE /routing/reports/:id — batalkan laporan; operasi tanpa laporan aktif kembali Menunggu. */
    @ErpTx
    public Map<String, Object> cancelReport(String reportId) {
        List<String> opIds = jdbc.queryForList("SELECT operation_id FROM operation_reports WHERE id = :id AND is_cancelled = FALSE", map("id", reportId), String.class);
        if (opIds.isEmpty()) {
            throw ErpException.notFound("Laporan operasi tidak ditemukan.");
        }
        Map<String, Object> op = lockOperation(opIds.get(0));
        jdbc.update("UPDATE operation_reports SET is_cancelled = TRUE WHERE id = :id", map("id", reportId));
        jdbc.update("UPDATE production_order_operations o SET status = 'Pending', started_at = NULL WHERE o.id = :id AND o.status = 'InProgress' "
                + "AND NOT EXISTS (SELECT 1 FROM operation_reports r WHERE r.operation_id = o.id AND r.is_cancelled = FALSE)", map("id", opIds.get(0)));
        return orderOps((String) op.get("production_order_id"));
    }

    /** POST /routing/operations/:id/reopen — operasi selesai dibuka lagi. */
    @ErpTx
    public Map<String, Object> reopen(String opId) {
        Map<String, Object> op = lockOperation(opId);
        if (!"Done".equals(op.get("status"))) {
            throw ErpException.business("Operasi " + op.get("op_no") + " · " + op.get("name") + " belum selesai.");
        }
        jdbc.update("UPDATE production_order_operations o SET finished_at = NULL, status = CASE WHEN EXISTS (SELECT 1 FROM operation_reports r "
                + "WHERE r.operation_id = o.id AND r.is_cancelled = FALSE) THEN 'InProgress' ELSE 'Pending' END WHERE o.id = :id", map("id", opId));
        return orderOps((String) op.get("production_order_id"));
    }

    /** POST /routing/production-orders/:id/reschedule — jadwal ulang dari rencana mulai SPK. */
    @ErpTx
    public Map<String, Object> reschedule(String orderId) {
        List<String> st = jdbc.queryForList("SELECT status FROM production_orders WHERE id = :id FOR UPDATE", map("id", orderId), String.class);
        if (st.isEmpty()) {
            throw ErpException.notFound("SPK tidak ditemukan.");
        }
        if ("Draft".equals(st.get(0))) {
            regenerate(orderId);
        } else if ("Released".equals(st.get(0)) || "InProgress".equals(st.get(0))) {
            schedule(orderId);
        } else {
            throw ErpException.business("SPK yang sudah selesai atau batal tidak dijadwal ulang.");
        }
        return orderOps(orderId);
    }

    // ───────────────────────────── antrian & kapasitas ─────────────────────────────

    private static final String OPEN_OPS = OP_SELECT.replace("FROM production_order_operations o JOIN work_centers w ON w.id = o.work_center_id",
            ", po.order_number AS \"orderNumber\", po.status AS \"orderStatus\", " + day("po.planned_end") + " AS \"orderPlannedEnd\", "
                    + "i.name AS \"itemName\", i.unit FROM production_order_operations o JOIN work_centers w ON w.id = o.work_center_id "
                    + "JOIN production_orders po ON po.id = o.production_order_id JOIN inventory_items i ON i.id = po.item_id");

    /** GET /routing/queue?workCenterId — antrian kerja: operasi terbuka SPK Dirilis/Dikerjakan, urut rencana mulai. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> queue(String workCenterId) {
        em.flush();
        Map<String, Object> p = map();
        String where = " WHERE o.status <> 'Done' AND po.status IN ('Released', 'InProgress')";
        if (has(workCenterId)) {
            where += " AND o.work_center_id = :w";
            p.put("w", workCenterId);
        }
        List<Map<String, Object>> rows = jdbc.queryForList(OPEN_OPS + where + " ORDER BY o.planned_start NULLS LAST, po.order_number, o.op_no LIMIT 500", p);
        rows.forEach(ErpRoutingService::shapeOp);
        return rows;
    }

    /** GET /routing/capacity?from&to&workCenterId&includeDraft — beban vs kapasitas per pusat kerja per hari. */
    @ErpTx(readOnly = true)
    public Map<String, Object> capacity(String fromRaw, String toRaw, String workCenterId, boolean includeDraft) {
        em.flush();
        LocalDate today = ErpDates.businessToday();
        LocalDate from = has(fromRaw) ? date(fromRaw, "Dari tanggal") : today;
        LocalDate to = has(toRaw) ? date(toRaw, "Sampai tanggal") : from.plusDays(13);
        if (to.isBefore(from)) {
            throw ErpException.business("Sampai tanggal tidak boleh sebelum dari tanggal.");
        }
        if (ChronoUnit.DAYS.between(from, to) >= MAX_RANGE_DAYS) {
            throw ErpException.business("Rentang laporan kapasitas maksimal " + MAX_RANGE_DAYS + " hari.");
        }
        Map<String, Wc> wcs = loadWcs(true);
        if (has(workCenterId)) {
            Wc only = wcs.get(workCenterId);
            wcs = new LinkedHashMap<>();
            if (only != null) {
                wcs.put(only.id(), only);
            }
        }
        LocalDate calFrom = from.isBefore(today) ? from : today;
        Map<String, Map<LocalDate, BigDecimal>> dt = downtimeMap(calFrom, to.plusDays(MAX_SCHEDULE_DAYS));
        Map<String, Map<LocalDate, BigDecimal>> load = new HashMap<>();
        List<Map<String, Object>> opsOut = new ArrayList<>();
        String statuses = includeDraft ? "('Draft', 'Released', 'InProgress')" : "('Released', 'InProgress')";
        for (Map<String, Object> op : jdbc.queryForList(OPEN_OPS + " WHERE o.status <> 'Done' AND po.status IN " + statuses
                + " ORDER BY o.planned_start NULLS LAST, po.order_number, o.op_no", map())) {
            Wc w = wcs.get((String) op.get("workCenterId"));
            if (w == null) {
                continue;
            }
            shapeOp(op);
            BigDecimal remaining = num(op.get("plannedHours")).subtract(num(op.get("actualHours"))).max(BigDecimal.ZERO);
            LocalDate start = op.get("plannedStart") == null ? today : LocalDate.parse((String) op.get("plannedStart"));
            if (start.isBefore(today)) {
                start = today;
            }
            Map<LocalDate, BigDecimal> perDay = load.computeIfAbsent(w.id(), k -> new TreeMap<>());
            LocalDate[] span = consume(w, start, remaining, dt, perDay);
            op.put("remainingHours", h2(remaining));
            op.put("loadStart", span[0].toString());
            op.put("loadEnd", span[1].toString());
            String due = (String) op.get("orderPlannedEnd");
            op.put("lateVsOrder", due != null && span[1].toString().compareTo(due) > 0);
            if (!span[1].isBefore(from) && !span[0].isAfter(to)) {
                opsOut.add(op);
            }
        }
        List<String> days = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            days.add(d.toString());
        }
        List<Map<String, Object>> centers = new ArrayList<>();
        for (Wc w : wcs.values()) {
            Map<LocalDate, BigDecimal> l = load.getOrDefault(w.id(), Map.of());
            List<Map<String, Object>> cells = new ArrayList<>();
            BigDecimal avail = BigDecimal.ZERO;
            BigDecimal used = BigDecimal.ZERO;
            int overloaded = 0;
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                BigDecimal a = h2(capacity(w, d, dt));
                BigDecimal u = h2(l.getOrDefault(d, BigDecimal.ZERO));
                avail = avail.add(a);
                used = used.add(u);
                overloaded += u.compareTo(a.add(new BigDecimal("0.005"))) > 0 ? 1 : 0;
                cells.add(map("date", d.toString(), "available", a, "load", u));
            }
            BigDecimal beyond = BigDecimal.ZERO;
            for (Map.Entry<LocalDate, BigDecimal> e : l.entrySet()) {
                if (e.getKey().isAfter(to)) {
                    beyond = beyond.add(e.getValue());
                }
            }
            centers.add(map("id", w.id(), "code", w.code(), "name", w.name(), "dailyCapacity", w.dailyCapacity(), "days", cells, "available", h2(avail),
                    "load", h2(used), "utilizationPct", avail.signum() > 0 ? used.multiply(HUNDRED).divide(avail, 1, RoundingMode.HALF_UP) : null,
                    "overloadDays", overloaded, "loadAfterRange", h2(beyond)));
        }
        return map("from", from.toString(), "to", to.toString(), "days", days, "workCenters", centers, "operations", opsOut, "includeDraft", includeDraft);
    }
}
