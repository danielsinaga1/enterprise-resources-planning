package id.neravoxa.erp.cyclecount;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.inventory.ErpStockOpnameService;
import id.neravoxa.erp.inventory.StockOpnameRequest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Hitung siklus berbasis kelas ABC.
 *
 * <pre>
 *   Kelas      : otomatis dari nilai barang keluar (Out/TransferOut) selama periode dasar — A sampai batas A% kumulatif,
 *                B sampai batas B%, sisanya C; bisa ditimpa manual per barang.
 *   Jatuh tempo: per gudang, barang bersaldo; terakhir dihitung = Stok Opname Submitted terakhir yang memuat barang itu
 *                di gudang tersebut; jatuh tempo = terakhir + frekuensi kelas (belum pernah = jatuh tempo).
 *   Lembar     : Open (hitung buta; hasil disimpan bertahap) → Submitted: membuat Stok Opname dari hasil hitung (selisih
 *                disesuaikan & dijurnal seperti opname biasa) | Cancelled.
 *   Akurasi    : baris akurat bila |selisih| ≤ toleransi% stok sistem (stok sistem 0 → harus 0).
 * </pre>
 */
@Service
public class ErpCycleCountService {

    private static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final ErpStockOpnameService opnames;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpCycleCountService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers,
                                ErpStockOpnameService opnames) {
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.opnames = opnames;
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static boolean has(String s) {
        return s != null && !s.isBlank();
    }

    static BigDecimal num(Object v) {
        return v == null ? BigDecimal.ZERO : Money.of(v);
    }

    static BigDecimal qty(Object v) {
        BigDecimal q = Money.round(num(v), 3).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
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

    // ───────────────────────────── pengaturan ─────────────────────────────

    public record Settings(BigDecimal classAPct, BigDecimal classBPct, int basisDays, int freqA, int freqB, int freqC, BigDecimal tolerancePct) {
        int freq(String cls) {
            return "A".equals(cls) ? freqA : "B".equals(cls) ? freqB : freqC;
        }
    }

    Settings settingsRef() {
        Map<String, Object> r = jdbc.queryForMap("SELECT * FROM cycle_count_settings WHERE id = 'default'", map());
        return new Settings(num(r.get("class_a_pct")), num(r.get("class_b_pct")), ((Number) r.get("basis_days")).intValue(),
                ((Number) r.get("freq_a_days")).intValue(), ((Number) r.get("freq_b_days")).intValue(), ((Number) r.get("freq_c_days")).intValue(),
                num(r.get("tolerance_pct")));
    }

    @ErpTx(readOnly = true)
    public Map<String, Object> settings() {
        Settings s = settingsRef();
        return map("classAPct", s.classAPct(), "classBPct", s.classBPct(), "basisDays", s.basisDays(), "freqADays", s.freqA(), "freqBDays", s.freqB(),
                "freqCDays", s.freqC(), "tolerancePct", s.tolerancePct());
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SettingsInput(BigDecimal classAPct, BigDecimal classBPct, Integer basisDays, Integer freqADays, Integer freqBDays, Integer freqCDays,
                                BigDecimal tolerancePct) {
    }

    @ErpTx
    public Map<String, Object> updateSettings(JsonNode raw, String userId) {
        SettingsInput b = bind(raw, SettingsInput.class);
        if (b.classAPct() == null || b.classBPct() == null || b.classAPct().signum() <= 0 || b.classAPct().compareTo(b.classBPct()) >= 0
                || b.classBPct().compareTo(BigDecimal.valueOf(100)) > 0) {
            throw ErpException.business("Batas kelas harus 0 < A < B ≤ 100 persen.");
        }
        for (Integer d : new Integer[]{b.basisDays(), b.freqADays(), b.freqBDays(), b.freqCDays()}) {
            if (d == null || d < 1 || d > 3650) {
                throw ErpException.business("Periode dan frekuensi harus 1–3650 hari.");
            }
        }
        if (b.tolerancePct() == null || b.tolerancePct().signum() < 0 || b.tolerancePct().compareTo(BigDecimal.valueOf(100)) > 0) {
            throw ErpException.business("Toleransi akurasi harus 0–100 persen.");
        }
        jdbc.update("UPDATE cycle_count_settings SET class_a_pct = :a, class_b_pct = :b, basis_days = :basis, freq_a_days = :fa, freq_b_days = :fb, "
                + "freq_c_days = :fc, tolerance_pct = :tol, updated_by_id = :uid, updated_at = " + NOW_UTC + " WHERE id = 'default'",
                map("a", b.classAPct(), "b", b.classBPct(), "basis", b.basisDays(), "fa", b.freqADays(), "fb", b.freqBDays(), "fc", b.freqCDays(),
                        "tol", b.tolerancePct(), "uid", userId));
        return settings();
    }

    // ───────────────────────────── kelas ABC ─────────────────────────────

    record ClassInfo(String itemId, String code, String name, String unit, BigDecimal value, BigDecimal sharePct, BigDecimal cumulativePct,
                     String autoClass, String manualClass) {
        String effective() {
            return manualClass != null ? manualClass : autoClass;
        }
    }

    /** Kelas ABC semua barang aktif, diurutkan dari nilai keluar terbesar. */
    List<ClassInfo> classify(Settings s) {
        em.flush();
        String since = LocalDate.now().minusDays(s.basisDays()).toString();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT i.id, i.code, i.name, i.unit, COALESCE(v.val, 0) AS val, m.abc_class AS manual "
                + "FROM inventory_items i LEFT JOIN (SELECT sm.item_id, SUM(COALESCE(NULLIF(abs(sm.total_value), 0), sm.quantity * ii.average_cost)) AS val "
                + "FROM stock_movements sm JOIN inventory_items ii ON ii.id = sm.item_id WHERE sm.movement_type IN ('Out', 'TransferOut') "
                + "AND sm.is_cancelled = FALSE AND sm.date >= CAST(:since AS date) GROUP BY sm.item_id) v ON v.item_id = i.id "
                + "LEFT JOIN item_cycle_classes m ON m.item_id = i.id WHERE i.is_active = TRUE ORDER BY val DESC, i.name", map("since", since));
        BigDecimal total = rows.stream().map(r -> num(r.get("val"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        List<ClassInfo> out = new ArrayList<>();
        BigDecimal cum = BigDecimal.ZERO;
        for (Map<String, Object> r : rows) {
            BigDecimal val = Money.round2(num(r.get("val")));
            BigDecimal share = total.signum() == 0 ? BigDecimal.ZERO : val.multiply(BigDecimal.valueOf(100)).divide(total, 2, RoundingMode.HALF_UP);
            String auto = val.signum() == 0 ? "C" : cum.compareTo(s.classAPct()) < 0 ? "A" : cum.compareTo(s.classBPct()) < 0 ? "B" : "C";
            cum = cum.add(share);
            out.add(new ClassInfo((String) r.get("id"), (String) r.get("code"), (String) r.get("name"), (String) r.get("unit"), val, share,
                    cum.min(BigDecimal.valueOf(100)), auto, r.get("manual") == null ? null : String.valueOf(r.get("manual")).trim()));
        }
        return out;
    }

    /** GET /cycle-counts/classes (?search, class) — kelas ABC per barang. */
    @ErpTx(readOnly = true)
    public Map<String, Object> classes(Map<String, String> query) {
        Settings s = settingsRef();
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        String search = ListQuery.str(query, "search");
        String cls = ListQuery.str(query, "class");
        Map<String, Integer> counts = new LinkedHashMap<>(Map.of("A", 0, "B", 0, "C", 0));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ClassInfo c : classify(s)) {
            counts.merge(c.effective(), 1, Integer::sum);
            if (cls != null && !cls.equals(c.effective())) {
                continue;
            }
            if (search != null && !(c.code() + " " + c.name()).toLowerCase().contains(search.toLowerCase())) {
                continue;
            }
            rows.add(map("itemId", c.itemId(), "itemCode", c.code(), "itemName", c.name(), "unit", c.unit(), "value", c.value(), "sharePct", c.sharePct(),
                    "cumulativePct", c.cumulativePct(), "autoClass", c.autoClass(), "manualClass", c.manualClass(), "abcClass", c.effective(),
                    "frequencyDays", s.freq(c.effective())));
        }
        int from = Math.min(paging.skip(), rows.size());
        Map<String, Object> out = ListQuery.result(rows.subList(from, Math.min(from + paging.limit(), rows.size())), rows.size(), paging);
        out.put("counts", counts);
        return out;
    }

    /** PUT /cycle-counts/classes/:itemId {abcClass|null}. */
    @ErpTx
    public Map<String, Object> setClass(String itemId, String cls, String userId) {
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_items WHERE id = :id", map("id", itemId), Integer.class);
        if (n == null || n == 0) {
            throw ErpException.notFound("Barang tidak ditemukan.");
        }
        if (!has(cls)) {
            jdbc.update("DELETE FROM item_cycle_classes WHERE item_id = :id", map("id", itemId));
        } else {
            if (!List.of("A", "B", "C").contains(cls)) {
                throw ErpException.business("Kelas harus A, B, atau C.");
            }
            jdbc.update("INSERT INTO item_cycle_classes (item_id, abc_class, updated_by_id, updated_at) VALUES (:id, :c, :uid, " + NOW_UTC + ") "
                    + "ON CONFLICT (item_id) DO UPDATE SET abc_class = EXCLUDED.abc_class, updated_by_id = EXCLUDED.updated_by_id, updated_at = EXCLUDED.updated_at",
                    map("id", itemId, "c", cls, "uid", userId));
        }
        return map("itemId", itemId, "manualClass", has(cls) ? cls : null);
    }

    // ───────────────────────────── jatuh tempo ─────────────────────────────

    /** GET /cycle-counts/due?warehouseId (&onlyDue) — barang bersaldo di gudang, kapan terakhir & berikutnya dihitung. */
    @ErpTx(readOnly = true)
    public Map<String, Object> due(Map<String, String> query) {
        String wh = ListQuery.str(query, "warehouseId");
        if (wh == null) {
            throw ErpException.business("Gudang wajib dipilih.");
        }
        Settings s = settingsRef();
        Map<String, ClassInfo> classes = new HashMap<>();
        classify(s).forEach(c -> classes.put(c.itemId(), c));
        Map<String, LocalDate> last = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT soi.item_id, to_char(MAX(so.date), 'YYYY-MM-DD') AS d FROM stock_opname_items soi "
                + "JOIN stock_opnames so ON so.id = soi.stock_opname_id WHERE so.status = 'Submitted' AND COALESCE(soi.warehouse_id, so.warehouse_id) = :wh "
                + "GROUP BY soi.item_id", map("wh", wh))) {
            last.put((String) r.get("item_id"), LocalDate.parse((String) r.get("d")));
        }
        Map<String, String> openIn = new HashMap<>();
        jdbc.queryForList("SELECT l.item_id, c.count_number FROM cycle_count_lines l JOIN cycle_counts c ON c.id = l.cycle_count_id WHERE c.warehouse_id = :wh "
                + "AND c.status = 'Open'", map("wh", wh)).forEach(r -> openIn.put((String) r.get("item_id"), (String) r.get("count_number")));
        LocalDate today = ErpDates.businessToday();
        boolean onlyDue = ListQuery.bool(query, "onlyDue");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT st.item_id, st.current_stock FROM inventory_stocks st JOIN inventory_items i ON i.id = st.item_id "
                + "WHERE st.warehouse_id = :wh AND i.is_active = TRUE AND st.current_stock <> 0", map("wh", wh))) {
            ClassInfo c = classes.get((String) r.get("item_id"));
            if (c == null) {
                continue;
            }
            String cls = c.effective();
            LocalDate lastCount = last.get(c.itemId());
            LocalDate next = lastCount == null ? today : lastCount.plusDays(s.freq(cls));
            long overdue = ChronoUnit.DAYS.between(next, today);
            boolean isDue = lastCount == null || !next.isAfter(today);
            if (onlyDue && !isDue) {
                continue;
            }
            rows.add(map("itemId", c.itemId(), "itemCode", c.code(), "itemName", c.name(), "unit", c.unit(), "abcClass", cls, "stock", qty(r.get("current_stock")),
                    "lastCounted", lastCount == null ? null : lastCount.toString(), "nextDue", next.toString(), "daysOverdue", isDue ? overdue : null,
                    "isDue", isDue, "openCount", openIn.get(c.itemId())));
        }
        rows.sort(Comparator.<Map<String, Object>, Boolean>comparing(r -> !(Boolean) r.get("isDue"))
                .thenComparing(r -> (String) r.get("abcClass"))
                .thenComparing(r -> (String) r.get("nextDue"))
                .thenComparing(r -> (String) r.get("itemName")));
        long dueCount = rows.stream().filter(r -> (Boolean) r.get("isDue")).count();
        return map("data", rows, "dueCount", dueCount, "total", rows.size());
    }

    // ───────────────────────────── lembar hitung ─────────────────────────────

    private static final String COLUMNS = "c.id, c.count_number AS \"countNumber\", to_char(c.date, 'YYYY-MM-DD') AS date, c.warehouse_id AS \"warehouseId\", "
            + "w.name AS \"warehouseName\", c.status, c.notes, c.counted_by AS \"countedBy\", c.stock_opname_id AS \"stockOpnameId\", so.opname_number AS \"opnameNumber\", "
            + "cu.full_name AS \"createdByName\", to_char(c.submitted_at, 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"') AS \"submittedAt\", c.cancel_reason AS \"cancelReason\", "
            + "(SELECT CAST(count(*) AS int) FROM cycle_count_lines l WHERE l.cycle_count_id = c.id) AS \"lineCount\", "
            + "(SELECT CAST(count(*) AS int) FROM cycle_count_lines l WHERE l.cycle_count_id = c.id AND l.counted_qty IS NOT NULL) AS \"countedCount\"";
    private static final String FROM = " FROM cycle_counts c JOIN warehouses w ON w.id = c.warehouse_id LEFT JOIN stock_opnames so ON so.id = c.stock_opname_id "
            + "LEFT JOIN users cu ON cu.id = c.created_by_id";

    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 25, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        for (String[] f : new String[][]{{"status", "c.status"}, {"warehouseId", "c.warehouse_id"}}) {
            String v = ListQuery.str(query, f[0]);
            if (v != null) {
                where.append(" AND ").append(f[1]).append(" = :").append(f[0]);
                p.put(f[0], v);
            }
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        return ListQuery.result(jdbc.queryForList("SELECT " + COLUMNS + FROM + where + " ORDER BY c.created_at DESC LIMIT :limit OFFSET :offset", p),
                total == null ? 0 : total, paging);
    }

    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE c.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Lembar hitung tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        BigDecimal tol = settingsRef().tolerancePct();
        List<Map<String, Object>> lines = jdbc.queryForList("SELECT l.id, l.line_no AS \"lineNo\", l.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", "
                + "i.unit, l.abc_class AS \"abcClass\", l.snapshot_stock AS \"snapshotStock\", l.counted_qty AS \"countedQty\", l.system_stock AS \"systemStock\", "
                + "l.difference, l.unit_cost AS \"unitCost\", l.notes FROM cycle_count_lines l JOIN inventory_items i ON i.id = l.item_id "
                + "WHERE l.cycle_count_id = :id ORDER BY l.line_no", map("id", id));
        for (Map<String, Object> l : lines) {
            l.put("abcClass", String.valueOf(l.get("abcClass")).trim());
            l.put("snapshotStock", qty(l.get("snapshotStock")));
            l.put("countedQty", l.get("countedQty") == null ? null : qty(l.get("countedQty")));
            l.put("systemStock", l.get("systemStock") == null ? null : qty(l.get("systemStock")));
            l.put("difference", l.get("difference") == null ? null : qty(l.get("difference")));
            l.put("varianceValue", l.get("difference") == null ? null : Money.round2(num(l.get("difference")).multiply(num(l.get("unitCost")))));
            l.put("isAccurate", l.get("difference") == null ? null : accurate(num(l.get("systemStock")), num(l.get("difference")), tol));
        }
        r.put("lines", lines);
        return r;
    }

    static boolean accurate(BigDecimal system, BigDecimal diff, BigDecimal tolPct) {
        if (system.signum() == 0) {
            return diff.abs().compareTo(new BigDecimal("0.0005")) < 0;
        }
        return diff.abs().multiply(BigDecimal.valueOf(100)).compareTo(system.abs().multiply(tolPct)) <= 0;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CreateInput(String warehouseId, String date, List<String> itemIds, Integer limit, String notes, String countedBy) {
    }

    /** POST /cycle-counts — tanpa {@code itemIds}: barang jatuh tempo teratas (bawaan 20). */
    @ErpTx
    public Map<String, Object> create(JsonNode raw, String userId) {
        CreateInput b = bind(raw, CreateInput.class);
        if (!has(b.warehouseId())) {
            throw ErpException.business("Gudang wajib dipilih.");
        }
        LocalDate date;
        try {
            date = has(b.date()) ? LocalDate.parse(b.date().substring(0, 10)) : ErpDates.businessToday();
        } catch (DateTimeParseException | StringIndexOutOfBoundsException e) {
            throw ErpException.business("Tanggal: format tanggal harus YYYY-MM-DD.");
        }
        Map<String, Object> dueList = due(Map.of("warehouseId", b.warehouseId()));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) dueList.get("data");
        Map<String, Map<String, Object>> byItem = new LinkedHashMap<>();
        rows.forEach(r -> byItem.put((String) r.get("itemId"), r));
        List<Map<String, Object>> picked = new ArrayList<>();
        if (b.itemIds() != null && !b.itemIds().isEmpty()) {
            for (String itemId : new java.util.LinkedHashSet<>(b.itemIds())) {
                Map<String, Object> r = byItem.get(itemId);
                if (r == null) {
                    throw ErpException.business("Ada barang yang tidak bersaldo di gudang ini.");
                }
                picked.add(r);
            }
        } else {
            int limit = b.limit() == null ? 20 : Math.max(1, Math.min(200, b.limit()));
            rows.stream().filter(r -> (Boolean) r.get("isDue") && r.get("openCount") == null).limit(limit).forEach(picked::add);
        }
        if (picked.isEmpty()) {
            throw ErpException.business("Tidak ada barang yang jatuh tempo dihitung di gudang ini.");
        }
        for (Map<String, Object> r : picked) {
            if (r.get("openCount") != null) {
                throw ErpException.business(r.get("itemName") + " sudah ada di lembar hitung " + r.get("openCount") + " yang belum selesai.");
            }
        }
        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("CC", ErpDates.utcStartOfDay(date), "cycle_counts", "count_number");
        jdbc.update("INSERT INTO cycle_counts (id, count_number, date, warehouse_id, status, notes, counted_by, created_by_id, created_at, updated_at) "
                + "VALUES (:id, :n, CAST(:d AS date), :wh, 'Open', :notes, :by, :uid, " + NOW_UTC + ", " + NOW_UTC + ")",
                map("id", id, "n", number, "d", date.toString(), "wh", b.warehouseId(), "notes", has(b.notes()) ? b.notes().trim() : null,
                        "by", has(b.countedBy()) ? b.countedBy().trim() : null, "uid", userId));
        int no = 1;
        for (Map<String, Object> r : picked) {
            jdbc.update("INSERT INTO cycle_count_lines (id, cycle_count_id, line_no, item_id, abc_class, snapshot_stock) VALUES (:id, :c, :no, :i, :cls, :s)",
                    map("id", UUID.randomUUID().toString(), "c", id, "no", no++, "i", r.get("itemId"), "cls", r.get("abcClass"), "s", r.get("stock")));
        }
        return get(id);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PreviousCount(BigDecimal countedQty, String notes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CountLine(String id, BigDecimal countedQty, String notes, PreviousCount previous) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CountsInput(List<CountLine> lines, String countedBy) {
    }

    private Map<String, Object> lockOpen(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, status, count_number, warehouse_id, to_char(date, 'YYYY-MM-DD') AS d FROM cycle_counts "
                + "WHERE id = :id FOR UPDATE", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Lembar hitung tidak ditemukan.");
        }
        if (!"Open".equals(rows.get(0).get("status"))) {
            throw ErpException.business("Lembar hitung ini sudah selesai atau dibatalkan.");
        }
        return rows.get(0);
    }

    /** PUT /cycle-counts/:id/counts — simpan hasil hitung (boleh bertahap; kosong = belum dihitung). */
    @ErpTx
    public Map<String, Object> saveCounts(String id, JsonNode raw) {
        lockOpen(id);
        CountsInput b = bind(raw, CountsInput.class);
        if (b.lines() != null) {
            for (CountLine l : b.lines()) {
                if (l == null || !has(l.id())) {
                    continue;
                }
                if (l.countedQty() != null && l.countedQty().signum() < 0) {
                    throw ErpException.business("Hasil hitung tidak boleh negatif.");
                }
                // Klien lama tidak mengirim previous. Objek dengan countedQty null berarti belum dihitung, berbeda dari nol.
                String sql = "UPDATE cycle_count_lines SET counted_qty = :q, notes = :notes WHERE id = :id AND cycle_count_id = :c";
                Map<String, Object> params = map("q", l.countedQty(), "notes", has(l.notes()) ? l.notes().trim() : null, "id", l.id(), "c", id);
                if (l.previous() != null) {
                    sql += " AND counted_qty IS NOT DISTINCT FROM :oldQty AND notes IS NOT DISTINCT FROM :oldNotes";
                    params.put("oldQty", l.previous().countedQty());
                    params.put("oldNotes", l.previous().notes());
                }
                if (jdbc.update(sql, params) == 0) {
                    if (l.previous() != null) {
                        throw ErpException.conflict("Hasil hitung atau catatan sudah berubah. Buka kembali lembar dan periksa hasil terbaru.")
                                .with("lineId", l.id());
                    }
                    throw ErpException.business("Baris tidak ada di lembar hitung ini.");
                }
            }
        }
        if (has(b.countedBy())) {
            jdbc.update("UPDATE cycle_counts SET counted_by = :by, updated_at = " + NOW_UTC + " WHERE id = :id", map("by", b.countedBy().trim(), "id", id));
        }
        return get(id);
    }

    /** POST /cycle-counts/:id/submit — semua baris wajib dihitung; membuat Stok Opname penyesuaian dari hasil hitung. */
    @ErpTx(timeout = 60)
    public Map<String, Object> submit(String id, String userId) {
        Map<String, Object> h = lockOpen(id);
        List<Map<String, Object>> lines = jdbc.queryForList("SELECT l.id, l.item_id, l.counted_qty, l.notes, i.name FROM cycle_count_lines l "
                + "JOIN inventory_items i ON i.id = l.item_id WHERE l.cycle_count_id = :id ORDER BY l.line_no", map("id", id));
        List<String> missing = lines.stream().filter(l -> l.get("counted_qty") == null).map(l -> (String) l.get("name")).toList();
        if (!missing.isEmpty()) {
            throw ErpException.business("Belum dihitung: " + String.join(", ", missing.subList(0, Math.min(5, missing.size())))
                    + (missing.size() > 5 ? " dan " + (missing.size() - 5) + " lainnya" : "") + ".");
        }
        String wh = (String) h.get("warehouse_id");
        em.flush();
        // Stok sistem saat submit + biaya rata-rata (nilai selisih).
        for (Map<String, Object> l : lines) {
            Map<String, Object> st = jdbc.queryForMap("SELECT COALESCE((SELECT current_stock FROM inventory_stocks WHERE item_id = :i AND warehouse_id = :w), 0) AS s, "
                    + "(SELECT average_cost FROM inventory_items WHERE id = :i) AS c", map("i", l.get("item_id"), "w", wh));
            BigDecimal system = num(st.get("s"));
            BigDecimal counted = num(l.get("counted_qty"));
            jdbc.update("UPDATE cycle_count_lines SET system_stock = :s, difference = :d, unit_cost = :c WHERE id = :id",
                    map("s", system, "d", counted.subtract(system), "c", Money.round2(num(st.get("c"))), "id", l.get("id")));
        }
        List<StockOpnameRequest.Item> items = new ArrayList<>();
        for (Map<String, Object> l : lines) {
            items.add(new StockOpnameRequest.Item((String) l.get("item_id"), num(l.get("counted_qty")), null, (String) l.get("notes")));
        }
        Map<String, Object> opname = opnames.create(new StockOpnameRequest((String) h.get("d"), wh, "Hitung siklus " + h.get("count_number"), items), userId);
        jdbc.update("UPDATE cycle_counts SET status = 'Submitted', stock_opname_id = :o, submitted_by_id = :uid, submitted_at = " + NOW_UTC + ", updated_at = "
                + NOW_UTC + " WHERE id = :id", map("o", opname.get("id"), "uid", userId, "id", id));
        return get(id);
    }

    @ErpTx
    public Map<String, Object> cancel(String id, String reason) {
        lockOpen(id);
        if (!has(reason) || reason.trim().length() < 3) {
            throw ErpException.business("Alasan pembatalan wajib diisi.");
        }
        jdbc.update("UPDATE cycle_counts SET status = 'Cancelled', cancel_reason = :r, updated_at = " + NOW_UTC + " WHERE id = :id", map("r", reason.trim(), "id", id));
        return get(id);
    }

    // ───────────────────────────── akurasi ─────────────────────────────

    /** GET /cycle-counts/accuracy (?days=90, warehouseId) — akurasi hitungan per kelas pada lembar yang sudah disubmit. */
    @ErpTx(readOnly = true)
    public Map<String, Object> accuracy(Map<String, String> query) {
        int days = 90;
        String raw = ListQuery.str(query, "days");
        if (raw != null) {
            try {
                days = Math.max(1, Math.min(3650, Integer.parseInt(raw)));
            } catch (NumberFormatException ignored) {
                // pakai bawaan
            }
        }
        BigDecimal tol = settingsRef().tolerancePct();
        Map<String, Object> p = map("since", LocalDate.now().minusDays(days).toString());
        String whFilter = "";
        String wh = ListQuery.str(query, "warehouseId");
        if (wh != null) {
            whFilter = " AND c.warehouse_id = :wh";
            p.put("wh", wh);
        }
        Map<String, int[]> byClass = new LinkedHashMap<>();
        for (String k : List.of("A", "B", "C")) {
            byClass.put(k, new int[2]);
        }
        BigDecimal absValue = BigDecimal.ZERO;
        BigDecimal netValue = BigDecimal.ZERO;
        int counts = 0;
        for (Map<String, Object> r : jdbc.queryForList("SELECT l.abc_class, l.system_stock, l.difference, l.unit_cost FROM cycle_count_lines l "
                + "JOIN cycle_counts c ON c.id = l.cycle_count_id WHERE c.status = 'Submitted' AND c.date >= CAST(:since AS date)" + whFilter, p)) {
            int[] acc = byClass.get(String.valueOf(r.get("abc_class")).trim());
            acc[0]++;
            if (accurate(num(r.get("system_stock")), num(r.get("difference")), tol)) {
                acc[1]++;
            }
            BigDecimal v = num(r.get("difference")).multiply(num(r.get("unit_cost")));
            absValue = absValue.add(v.abs());
            netValue = netValue.add(v);
            counts++;
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        int lines = 0;
        int ok = 0;
        for (Map.Entry<String, int[]> e : byClass.entrySet()) {
            int[] a = e.getValue();
            lines += a[0];
            ok += a[1];
            rows.add(map("abcClass", e.getKey(), "lines", a[0], "accurate", a[1],
                    "accuracyPct", a[0] == 0 ? null : BigDecimal.valueOf(a[1] * 100.0 / a[0]).setScale(1, RoundingMode.HALF_UP)));
        }
        return map("days", days, "tolerancePct", tol, "byClass", rows, "lines", lines, "accurate", ok,
                "accuracyPct", lines == 0 ? null : BigDecimal.valueOf(ok * 100.0 / lines).setScale(1, RoundingMode.HALF_UP),
                "absVarianceValue", Money.round2(absValue), "netVarianceValue", Money.round2(netValue), "countedLines", counts);
    }
}
