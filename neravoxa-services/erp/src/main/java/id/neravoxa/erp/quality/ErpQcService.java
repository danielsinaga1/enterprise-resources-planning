package id.neravoxa.erp.quality;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.quality.QcRequests.InspectionInput;
import id.neravoxa.erp.quality.QcRequests.ParamInput;
import id.neravoxa.erp.quality.QcRequests.PlanInput;
import id.neravoxa.erp.quality.QcRequests.SettingsInput;
import id.neravoxa.erp.quality.QcRequests.ValueInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.quality.QcSql.blankToNull;
import static id.neravoxa.erp.quality.QcSql.day;
import static id.neravoxa.erp.quality.QcSql.has;
import static id.neravoxa.erp.quality.QcSql.iso;
import static id.neravoxa.erp.quality.QcSql.map;
import static id.neravoxa.erp.quality.QcSql.num;
import static id.neravoxa.erp.quality.QcSql.qty;
import static id.neravoxa.erp.quality.QcSql.utc;

/**
 * Pemeriksaan mutu (QC).
 *
 * <pre>
 *   Rencana   : per item × tahap (Receipt = penerimaan STT, Production = hasil produksi), parameter angka (batas min/maks),
 *               lolos/gagal, atau teks; wajib/tidak.
 *   Antrian   : gerakan stok masuk sejak tanggal mulai dari STT / data produksi untuk item yang punya rencana aktif di
 *               tahap itu dan belum diperiksa (pemeriksaan aktif).
 *   Hasil     : otomatis Passed bila semua nilai yang diisi sesuai spesifikasi, Failed bila ada yang di luar batas /
 *               gagal. Penguji boleh menetapkan Failed walau semua sesuai, atau Conditional (diterima bersyarat) untuk
 *               hasil Failed — keduanya wajib catatan. Kuantitas diterima + ditolak = kuantitas gerakan.
 *   Tindak    : hasil Failed / Conditional diberi disposisi (retur pemasok, pengerjaan ulang, dimusnahkan, dipakai apa
 *               adanya); pemindahan stoknya dicatat di modul terkait.
 * </pre>
 */
@Slf4j
@Service
public class ErpQcService {

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpQcService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers) {
        this.jdbc = jdbc;
        this.numbers = numbers;
    }

    // ───────────────────────────── pengaturan ─────────────────────────────

    record Settings(boolean enabled, LocalDate startDate, boolean holdEnabled) {
        String startInstant() {
            return enabled && startDate != null ? ErpDates.businessStartOfDay(startDate.toString()).toString() : null;
        }
    }

    Settings settingsRef() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT is_enabled, hold_enabled, " + day("start_date") + " AS start_date FROM qc_settings "
                + "WHERE id = 'default'", map());
        if (rows.isEmpty()) {
            return new Settings(false, null, false);
        }
        Map<String, Object> r = rows.get(0);
        return new Settings(Boolean.TRUE.equals(r.get("is_enabled")), r.get("start_date") == null ? null : LocalDate.parse((String) r.get("start_date")),
                Boolean.TRUE.equals(r.get("hold_enabled")));
    }

    @ErpTx(readOnly = true)
    public Map<String, Object> settings() {
        Settings s = settingsRef();
        return map("isEnabled", s.enabled(), "startDate", s.startDate() == null ? null : s.startDate().toString(), "holdEnabled", s.holdEnabled(),
                "activePlans", jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM qc_plans WHERE is_active = TRUE", map(), Integer.class));
    }

    @ErpTx
    public Map<String, Object> updateSettings(SettingsInput b, String userId) {
        LocalDate start = QcSql.optionalDate(b.startDate(), "Tanggal mulai pemeriksaan");
        // start_at = awal tanggal mulai di zona bisnis (UTC) — dipakai trigger penahanan stok di database.
        String startAt = start == null ? null : ErpDates.businessStartOfDay(start.toString()).toString();
        jdbc.update("UPDATE qc_settings SET is_enabled = :en, start_date = CAST(:start AS date), start_at = " + utcOrNull("startAt")
                + ", hold_enabled = :hold, updated_by_id = :uid, updated_at = " + QcSql.NOW_UTC + " WHERE id = 'default'",
                map("en", Boolean.TRUE.equals(b.isEnabled()), "start", start == null ? null : start.toString(), "startAt", startAt,
                        "hold", Boolean.TRUE.equals(b.holdEnabled()), "uid", userId));
        return settings();
    }

    private static String utcOrNull(String param) {
        return "CASE WHEN CAST(:" + param + " AS text) IS NULL THEN NULL ELSE " + utc(param) + " END";
    }

    /**
     * GET /quality/holds — stok yang ditahan QC per item × gudang (menunggu pemeriksaan + ditolak tanpa tindak lanjut),
     * dibanding stok gudang. Kosong bila penahanan tidak aktif.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> holds() {
        Settings s = settingsRef();
        if (!s.enabled() || !s.holdEnabled() || s.startInstant() == null) {
            return map("data", List.of(), "holdEnabled", s.enabled() && s.holdEnabled());
        }
        em.flush();
        Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT m.item_id, m.warehouse_id, SUM(m.quantity) AS qty" + MOVEMENT_FROM
                + " WHERE" + SOURCE + "AND m.is_cancelled = FALSE AND m.warehouse_id IS NOT NULL AND m.date >= " + utc("start")
                + " AND NOT EXISTS (SELECT 1 FROM qc_inspections q WHERE q.stock_movement_id = m.id AND q.is_cancelled = FALSE) "
                + "GROUP BY m.item_id, m.warehouse_id", map("start", s.startInstant()))) {
            rows.computeIfAbsent(r.get("item_id") + "|" + r.get("warehouse_id"), k -> new LinkedHashMap<>(r)).put("pending", num(r.get("qty")));
        }
        for (Map<String, Object> r : jdbc.queryForList("SELECT q.item_id, q.warehouse_id, SUM(q.rejected_qty) AS qty FROM qc_inspections q "
                + "JOIN stock_movements sm ON sm.id = q.stock_movement_id AND sm.is_cancelled = FALSE WHERE q.is_cancelled = FALSE "
                + "AND q.disposition IS NULL AND q.rejected_qty > 0 AND q.warehouse_id IS NOT NULL GROUP BY q.item_id, q.warehouse_id", map())) {
            rows.computeIfAbsent(r.get("item_id") + "|" + r.get("warehouse_id"), k -> new LinkedHashMap<>(r)).put("rejected", num(r.get("qty")));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows.values()) {
            Map<String, Object> info = jdbc.queryForMap("SELECT i.code, i.name, i.unit, w.name AS wh, COALESCE((SELECT st.current_stock FROM inventory_stocks st "
                    + "WHERE st.item_id = i.id AND st.warehouse_id = w.id), 0) AS stock FROM inventory_items i, warehouses w WHERE i.id = :i AND w.id = :w",
                    map("i", r.get("item_id"), "w", r.get("warehouse_id")));
            BigDecimal pendingQty = r.get("pending") == null ? BigDecimal.ZERO : (BigDecimal) r.get("pending");
            BigDecimal rejectedQty = r.get("rejected") == null ? BigDecimal.ZERO : (BigDecimal) r.get("rejected");
            BigDecimal held = pendingQty.add(rejectedQty);
            BigDecimal stock = num(info.get("stock"));
            out.add(map("itemId", r.get("item_id"), "itemCode", info.get("code"), "itemName", info.get("name"), "unit", info.get("unit"),
                    "warehouseId", r.get("warehouse_id"), "warehouseName", info.get("wh"), "stock", qty(stock), "pendingQty", qty(pendingQty),
                    "rejectedQty", qty(rejectedQty), "heldQty", qty(held), "freeQty", qty(stock.subtract(held).max(BigDecimal.ZERO))));
        }
        out.sort((a, b) -> ((String) a.get("itemName")).compareToIgnoreCase((String) b.get("itemName")));
        return map("data", out, "holdEnabled", true);
    }

    // ───────────────────────────── rencana ─────────────────────────────

    private static final String PLAN_COLUMNS = "p.id, p.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, p.stage, p.name, "
            + "p.sample_note AS \"sampleNote\", p.is_active AS \"isActive\", "
            + "(SELECT CAST(count(*) AS int) FROM qc_plan_params pp WHERE pp.plan_id = p.id) AS \"paramCount\", " + iso("p.updated_at") + " AS \"updatedAt\"";

    /** GET /quality/plans (?stage, search). */
    @ErpTx(readOnly = true)
    public Map<String, Object> plans(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String stage = ListQuery.str(query, "stage");
        if (stage != null) {
            where.append(" AND p.stage = :stage");
            p.put("stage", stage);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (i.code ILIKE :like OR i.name ILIKE :like OR p.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        String from = " FROM qc_plans p JOIN inventory_items i ON i.id = p.item_id";
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + from + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + PLAN_COLUMNS + from + where + " ORDER BY i.name, p.stage LIMIT :limit OFFSET :offset", p);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    private List<Map<String, Object>> params(String planId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, sort_order AS \"sortOrder\", name, kind, min_value AS \"minValue\", "
                + "max_value AS \"maxValue\", unit, is_required AS \"isRequired\" FROM qc_plan_params WHERE plan_id = :id ORDER BY sort_order, name",
                map("id", planId));
        rows.forEach(r -> {
            r.put("minValue", QcSql.value(r.get("minValue")));
            r.put("maxValue", QcSql.value(r.get("maxValue")));
        });
        return rows;
    }

    /** GET /quality/plans/:id. */
    @ErpTx(readOnly = true)
    public Map<String, Object> plan(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + PLAN_COLUMNS + " FROM qc_plans p JOIN inventory_items i ON i.id = p.item_id "
                + "WHERE p.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Rencana pemeriksaan tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        r.put("params", params(id));
        return r;
    }

    private void writeParams(String planId, PlanInput b) {
        jdbc.update("DELETE FROM qc_plan_params WHERE plan_id = :id", map("id", planId));
        int sort = 0;
        for (ParamInput p : b.params()) {
            boolean numeric = "Numeric".equals(p.kind());
            jdbc.update("INSERT INTO qc_plan_params (id, plan_id, sort_order, name, kind, min_value, max_value, unit, is_required) "
                    + "VALUES (:id, :plan, :sort, :name, :kind, :min, :max, :unit, :req)",
                    map("id", UUID.randomUUID().toString(), "plan", planId, "sort", sort++, "name", p.name().trim(), "kind", p.kind(),
                            "min", numeric ? p.minValue() : null, "max", numeric ? p.maxValue() : null, "unit", numeric ? blankToNull(p.unit()) : null,
                            "req", p.isRequired() == null || p.isRequired()));
        }
    }

    private void assertItem(String itemId) {
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_items WHERE id = :id", map("id", itemId), Integer.class);
        if (n == null || n == 0) {
            throw ErpException.business("Item tidak ditemukan.");
        }
    }

    private void assertUniquePlan(String itemId, String stage, String selfId) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM qc_plans WHERE item_id = :i AND stage = :s AND id <> :self",
                map("i", itemId, "s", stage, "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Item ini sudah punya rencana pemeriksaan untuk tahap tersebut; ubah rencana yang ada.");
        }
    }

    @ErpTx
    public Map<String, Object> createPlan(PlanInput b, String userId) {
        assertItem(b.itemId());
        assertUniquePlan(b.itemId(), b.stage(), null);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO qc_plans (id, item_id, stage, name, sample_note, is_active, created_by_id, created_at, updated_at) VALUES (:id, :i, :s, "
                + ":name, :sample, :active, :uid, " + QcSql.NOW_UTC + ", " + QcSql.NOW_UTC + ")",
                map("id", id, "i", b.itemId(), "s", b.stage(), "name", blankToNull(b.name()), "sample", blankToNull(b.sampleNote()),
                        "active", b.isActive() == null || b.isActive(), "uid", userId));
        writeParams(id, b);
        return plan(id);
    }

    /** PUT /quality/plans/:id — pemeriksaan yang sudah ada menyimpan salinan spesifikasinya sendiri. */
    @ErpTx
    public Map<String, Object> updatePlan(String id, PlanInput b) {
        plan(id);
        assertItem(b.itemId());
        assertUniquePlan(b.itemId(), b.stage(), id);
        jdbc.update("UPDATE qc_plans SET item_id = :i, stage = :s, name = :name, sample_note = :sample, is_active = :active, updated_at = " + QcSql.NOW_UTC
                + " WHERE id = :id", map("id", id, "i", b.itemId(), "s", b.stage(), "name", blankToNull(b.name()), "sample", blankToNull(b.sampleNote()),
                "active", b.isActive() == null || b.isActive()));
        writeParams(id, b);
        return plan(id);
    }

    @ErpTx
    public void deletePlan(String id) {
        plan(id);
        jdbc.update("DELETE FROM qc_plans WHERE id = :id", map("id", id));
    }

    // ───────────────────────────── antrian ─────────────────────────────

    private static final String MOVEMENT_COLUMNS = "m.id, m.movement_number AS \"movementNumber\", " + iso("m.date") + " AS \"date\", "
            + QcSql.STAGE_OF + " AS stage, m.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, m.quantity, "
            + "m.warehouse_id AS \"warehouseId\", w.name AS \"warehouseName\", m.reference_type AS \"referenceType\", m.reference_id AS \"referenceId\", "
            + "m.reference_number AS \"referenceNumber\", " + QcSql.SUPPLIER + " AS \"partyName\", m.is_cancelled AS \"isCancelled\", p.id AS \"planId\"";
    private static final String MOVEMENT_FROM = " FROM stock_movements m JOIN inventory_items i ON i.id = m.item_id "
            + "LEFT JOIN warehouses w ON w.id = m.warehouse_id "
            + "JOIN qc_plans p ON p.item_id = m.item_id AND p.is_active = TRUE AND p.stage = " + QcSql.STAGE_OF;
    private static final String SOURCE = " m.movement_type = 'In' AND m.reference_type IN ('GoodsReceipt', 'ProductionRun') ";

    /** GET /quality/pending (?stage, search, warehouseId) — gerakan masuk yang menunggu pemeriksaan. */
    @ErpTx(readOnly = true)
    public Map<String, Object> pending(Map<String, String> query) {
        Settings s = settingsRef();
        if (s.startInstant() == null) {
            return map("data", List.of(), "counts", map("Receipt", 0, "Production", 0), "enabled", false);
        }
        em.flush();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("start", s.startInstant());
        StringBuilder where = new StringBuilder(" WHERE" + SOURCE + "AND m.is_cancelled = FALSE AND m.date >= " + utc("start")
                + " AND NOT EXISTS (SELECT 1 FROM qc_inspections q WHERE q.stock_movement_id = m.id AND q.is_cancelled = FALSE)");
        String warehouseId = ListQuery.str(query, "warehouseId");
        if (warehouseId != null) {
            where.append(" AND m.warehouse_id = :wh");
            p.put("wh", warehouseId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (m.movement_number ILIKE :like OR m.reference_number ILIKE :like OR i.name ILIKE :like OR i.code ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Map<String, Object> counts = jdbc.queryForMap("SELECT CAST(count(*) FILTER (WHERE m.reference_type = 'GoodsReceipt') AS int) AS \"Receipt\", "
                + "CAST(count(*) FILTER (WHERE m.reference_type = 'ProductionRun') AS int) AS \"Production\"" + MOVEMENT_FROM + where, p);
        String stage = ListQuery.str(query, "stage");
        if (stage != null) {
            where.append(" AND m.reference_type = :ref");
            p.put("ref", QcSql.sourceType(stage));
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + MOVEMENT_COLUMNS + MOVEMENT_FROM + where + " ORDER BY m.date, m.movement_number LIMIT 500",
                p);
        rows.forEach(r -> r.put("quantity", qty(num(r.get("quantity")))));
        return map("data", rows, "counts", counts, "enabled", true);
    }

    private Map<String, Object> movementRow(String movementId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + MOVEMENT_COLUMNS.replace(", p.id AS \"planId\"", "") + ", "
                + "(SELECT pl.id FROM qc_plans pl WHERE pl.item_id = m.item_id AND pl.is_active = TRUE AND pl.stage = " + QcSql.STAGE_OF + ") AS \"planId\" "
                + "FROM stock_movements m JOIN inventory_items i ON i.id = m.item_id LEFT JOIN warehouses w ON w.id = m.warehouse_id WHERE m.id = :id",
                map("id", movementId));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Gerakan stok tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        r.put("quantity", qty(num(r.get("quantity"))));
        return r;
    }

    /** Lot pada gerakan (dari alokasi Lot & Rak), bila ada. */
    private List<Map<String, Object>> movementLots(String movementId) {
        return jdbc.queryForList("SELECT DISTINCT l.id, l.lot_number AS \"lotNumber\", " + day("l.expiry_date") + " AS \"expiryDate\" "
                + "FROM stock_allocations a JOIN inventory_lots l ON l.id = a.lot_id WHERE a.stock_movement_id = :id AND a.is_cancelled = FALSE "
                + "ORDER BY 2", map("id", movementId));
    }

    /** GET /quality/movements/:id/form — data form pemeriksaan: gerakan, parameter rencana, lot. */
    @ErpTx(readOnly = true)
    public Map<String, Object> form(String movementId) {
        em.flush();
        Map<String, Object> m = movementRow(movementId);
        String planId = (String) m.get("planId");
        m.put("plan", planId == null ? null : plan(planId));
        m.put("lots", movementLots(movementId));
        List<String> existing = jdbc.queryForList("SELECT inspection_number FROM qc_inspections WHERE stock_movement_id = :id AND is_cancelled = FALSE",
                map("id", movementId), String.class);
        m.put("inspectionNumber", existing.isEmpty() ? null : existing.get(0));
        return m;
    }

    // ───────────────────────────── pemeriksaan ─────────────────────────────

    /** Baris hasil yang sudah dievaluasi terhadap spesifikasi. */
    private record Evaluated(Map<String, Object> param, BigDecimal numeric, Boolean pass, String text, Boolean passed) {
    }

    private static Evaluated evaluate(Map<String, Object> param, ValueInput v) {
        String kind = (String) param.get("kind");
        boolean required = Boolean.TRUE.equals(param.get("isRequired"));
        String name = (String) param.get("name");
        BigDecimal numeric = v == null ? null : v.valueNumeric();
        Boolean pass = v == null ? null : v.valuePass();
        String text = v == null ? null : blankToNull(v.valueText());
        switch (kind) {
            case "Numeric" -> {
                if (numeric == null) {
                    if (required) {
                        throw ErpException.business("Nilai " + name + " wajib diisi.");
                    }
                    return new Evaluated(param, null, null, null, null);
                }
                BigDecimal min = param.get("minValue") == null ? null : num(param.get("minValue"));
                BigDecimal max = param.get("maxValue") == null ? null : num(param.get("maxValue"));
                boolean ok = (min == null || numeric.compareTo(min) >= 0) && (max == null || numeric.compareTo(max) <= 0);
                return new Evaluated(param, numeric, null, null, ok);
            }
            case "PassFail" -> {
                if (pass == null) {
                    if (required) {
                        throw ErpException.business("Hasil " + name + " (lolos/gagal) wajib diisi.");
                    }
                    return new Evaluated(param, null, null, null, null);
                }
                return new Evaluated(param, null, pass, null, pass);
            }
            default -> {
                if (text == null && required) {
                    throw ErpException.business("Isian " + name + " wajib diisi.");
                }
                return new Evaluated(param, null, null, text, text == null ? null : Boolean.TRUE);
            }
        }
    }

    /** POST /quality/inspections — satu pemeriksaan aktif per gerakan. */
    @ErpTx
    public Map<String, Object> createInspection(InspectionInput b, String userId) {
        Settings s = settingsRef();
        if (!s.enabled()) {
            throw ErpException.business("Pemeriksaan mutu belum diaktifkan. Atur di menu Mutu (QC) → Pengaturan.");
        }
        jdbc.queryForList("SELECT id FROM stock_movements WHERE id = :id FOR UPDATE", map("id", b.stockMovementId()));
        Map<String, Object> m = movementRow(b.stockMovementId());
        if (Boolean.TRUE.equals(m.get("isCancelled"))) {
            throw ErpException.business("Gerakan stok sudah dibatalkan.");
        }
        String refType = (String) m.get("referenceType");
        if (!"GoodsReceipt".equals(refType) && !"ProductionRun".equals(refType)) {
            throw ErpException.business("Hanya penerimaan barang (STT) dan hasil produksi yang diperiksa lewat modul ini.");
        }
        String planId = (String) m.get("planId");
        if (planId == null) {
            throw ErpException.business(m.get("itemName") + " belum punya rencana pemeriksaan aktif untuk tahap ini.");
        }
        Integer existing = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM qc_inspections WHERE stock_movement_id = :id AND is_cancelled = FALSE",
                map("id", b.stockMovementId()), Integer.class);
        if (existing != null && existing > 0) {
            throw ErpException.business("Gerakan " + m.get("movementNumber") + " sudah diperiksa. Batalkan pemeriksaan lama untuk memeriksa ulang.");
        }
        String lotId = blankToNull(b.lotId());
        if (lotId != null && movementLots(b.stockMovementId()).stream().noneMatch(l -> lotId.equals(l.get("id")))) {
            throw ErpException.business("Lot tidak tercatat pada gerakan ini.");
        }

        Map<String, ValueInput> values = new HashMap<>();
        if (b.values() != null) {
            b.values().stream().filter(v -> v != null && has(v.paramId())).forEach(v -> values.put(v.paramId(), v));
        }
        List<Evaluated> evaluated = new ArrayList<>();
        for (Map<String, Object> param : params(planId)) {
            evaluated.add(evaluate(param, values.get((String) param.get("id"))));
        }
        boolean auto = evaluated.stream().noneMatch(e -> Boolean.FALSE.equals(e.passed()));
        String result = b.result() == null ? (auto ? "Passed" : "Failed") : b.result();
        if ("Passed".equals(result) && !auto) {
            throw ErpException.business("Ada parameter di luar spesifikasi; hasil tidak bisa Lolos. Pilih Gagal atau Diterima bersyarat.");
        }
        if ("Conditional".equals(result) && auto) {
            throw ErpException.business("Semua parameter sesuai spesifikasi; pilih Lolos.");
        }
        boolean overridden = !result.equals(auto ? "Passed" : "Failed");
        if (overridden && (!has(b.notes()) || b.notes().trim().length() < 5)) {
            throw ErpException.business("Hasil yang berbeda dari evaluasi otomatis wajib diberi catatan (minimal 5 karakter).");
        }

        BigDecimal quantity = num(m.get("quantity"));
        BigDecimal accepted;
        BigDecimal rejected;
        if (b.acceptedQty() == null && b.rejectedQty() == null) {
            accepted = "Failed".equals(result) ? BigDecimal.ZERO : quantity;
            rejected = quantity.subtract(accepted);
        } else {
            accepted = b.acceptedQty() == null ? quantity.subtract(num(b.rejectedQty())) : b.acceptedQty();
            rejected = b.rejectedQty() == null ? quantity.subtract(accepted) : b.rejectedQty();
        }
        if (accepted.signum() < 0 || rejected.signum() < 0 || accepted.add(rejected).subtract(quantity).abs().compareTo(new BigDecimal("0.0005")) > 0) {
            throw ErpException.business("Kuantitas diterima + ditolak harus sama dengan kuantitas " + qty(quantity).toPlainString() + " " + m.get("unit") + ".");
        }
        if ("Passed".equals(result) && rejected.signum() > 0) {
            throw ErpException.business("Hasil Lolos tidak boleh punya kuantitas ditolak; pilih Diterima bersyarat atau Gagal.");
        }

        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("QC", Instant.now(), "qc_inspections", "inspection_number");
        jdbc.update("INSERT INTO qc_inspections (id, inspection_number, stage, stock_movement_id, item_id, warehouse_id, lot_id, quantity, sample_qty, result, "
                + "accepted_qty, rejected_qty, notes, inspected_at, inspected_by_id, created_at, updated_at) VALUES (:id, :no, :stage, :mv, :item, :wh, :lot, "
                + ":q, :sample, :result, :acc, :rej, :notes, " + QcSql.NOW_UTC + ", :uid, " + QcSql.NOW_UTC + ", " + QcSql.NOW_UTC + ")",
                map("id", id, "no", number, "stage", m.get("stage"), "mv", b.stockMovementId(), "item", m.get("itemId"), "wh", m.get("warehouseId"),
                        "lot", lotId, "q", quantity, "sample", b.sampleQty(), "result", result, "acc", accepted.setScale(3, RoundingMode.HALF_UP),
                        "rej", rejected.setScale(3, RoundingMode.HALF_UP), "notes", blankToNull(b.notes()), "uid", userId));
        int sort = 0;
        for (Evaluated e : evaluated) {
            Map<String, Object> pr = e.param();
            jdbc.update("INSERT INTO qc_inspection_results (id, inspection_id, sort_order, param_id, name, kind, min_value, max_value, unit, is_required, "
                    + "value_numeric, value_pass, value_text, passed) VALUES (:id, :insp, :sort, :param, :name, :kind, :min, :max, :unit, :req, :num, :pass, "
                    + ":text, :passed)",
                    map("id", UUID.randomUUID().toString(), "insp", id, "sort", sort++, "param", pr.get("id"), "name", pr.get("name"), "kind", pr.get("kind"),
                            "min", pr.get("minValue"), "max", pr.get("maxValue"), "unit", pr.get("unit"), "req", pr.get("isRequired"),
                            "num", e.numeric(), "pass", e.pass(), "text", e.text(), "passed", e.passed()));
        }
        log.info("QC inspection {} movement={} result={} accepted={} rejected={}", number, m.get("movementNumber"), result, accepted, rejected);
        return inspection(id);
    }

    private static final String INSPECTION_COLUMNS = "q.id, q.inspection_number AS \"inspectionNumber\", q.stage, q.stock_movement_id AS \"stockMovementId\", "
            + "m.movement_number AS \"movementNumber\", m.reference_type AS \"referenceType\", m.reference_id AS \"referenceId\", "
            + "m.reference_number AS \"referenceNumber\", " + QcSql.SUPPLIER + " AS \"partyName\", m.is_cancelled AS \"sourceCancelled\", "
            + iso("m.date") + " AS \"movementDate\", q.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, "
            + "w.name AS \"warehouseName\", q.lot_id AS \"lotId\", l.lot_number AS \"lotNumber\", q.quantity, q.sample_qty AS \"sampleQty\", q.result, "
            + "q.accepted_qty AS \"acceptedQty\", q.rejected_qty AS \"rejectedQty\", q.disposition, q.disposition_note AS \"dispositionNote\", q.notes, "
            + iso("q.inspected_at") + " AS \"inspectedAt\", u.full_name AS \"inspectedByName\", q.is_cancelled AS \"isCancelled\", "
            + "q.cancel_reason AS \"cancelReason\"";
    private static final String INSPECTION_FROM = " FROM qc_inspections q JOIN stock_movements m ON m.id = q.stock_movement_id "
            + "JOIN inventory_items i ON i.id = q.item_id LEFT JOIN warehouses w ON w.id = q.warehouse_id LEFT JOIN inventory_lots l ON l.id = q.lot_id "
            + "LEFT JOIN users u ON u.id = q.inspected_by_id";

    private static void shapeInspection(Map<String, Object> r) {
        for (String k : List.of("quantity", "sampleQty", "acceptedQty", "rejectedQty")) {
            r.put(k, r.get(k) == null ? null : qty(num(r.get(k))));
        }
    }

    /** GET /quality/inspections/:id — dengan nilai per parameter. */
    @ErpTx(readOnly = true)
    public Map<String, Object> inspection(String id) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + INSPECTION_COLUMNS + INSPECTION_FROM + " WHERE q.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Pemeriksaan tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        shapeInspection(r);
        List<Map<String, Object>> results = jdbc.queryForList("SELECT name, kind, min_value AS \"minValue\", max_value AS \"maxValue\", unit, "
                + "is_required AS \"isRequired\", value_numeric AS \"valueNumeric\", value_pass AS \"valuePass\", value_text AS \"valueText\", passed "
                + "FROM qc_inspection_results WHERE inspection_id = :id ORDER BY sort_order", map("id", id));
        results.forEach(x -> {
            x.put("minValue", QcSql.value(x.get("minValue")));
            x.put("maxValue", QcSql.value(x.get("maxValue")));
            x.put("valueNumeric", QcSql.value(x.get("valueNumeric")));
        });
        r.put("results", results);
        return r;
    }

    /** GET /quality/inspections (?stage, result, search, startDate, endDate, itemId, open=true → gagal/bersyarat tanpa disposisi). */
    @ErpTx(readOnly = true)
    public Map<String, Object> inspections(Map<String, String> query) {
        em.flush();
        ListQuery.Paging paging = ListQuery.paging(query, 25, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String stage = ListQuery.str(query, "stage");
        if (stage != null) {
            where.append(" AND q.stage = :stage");
            p.put("stage", stage);
        }
        String result = ListQuery.str(query, "result");
        if (result != null) {
            where.append(" AND q.result = :result AND q.is_cancelled = FALSE");
            p.put("result", result);
        }
        String itemId = ListQuery.str(query, "itemId");
        if (itemId != null) {
            where.append(" AND q.item_id = :item");
            p.put("item", itemId);
        }
        if (ListQuery.bool(query, "open")) {
            where.append(" AND q.is_cancelled = FALSE AND q.result IN ('Failed', 'Conditional') AND q.disposition IS NULL");
        }
        Instant[] range = ErpDates.localDayRange(ListQuery.dateParam(query, "startDate", "Tanggal awal tidak valid."),
                ListQuery.dateParam(query, "endDate", "Tanggal akhir tidak valid."));
        if (range[0] != null) {
            where.append(" AND q.inspected_at >= ").append(utc("from"));
            p.put("from", range[0].toString());
        }
        if (range[1] != null) {
            where.append(" AND q.inspected_at < ").append(utc("to"));
            p.put("to", range[1].toString());
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (q.inspection_number ILIKE :like OR m.movement_number ILIKE :like OR m.reference_number ILIKE :like OR i.name ILIKE :like "
                    + "OR i.code ILIKE :like OR l.lot_number ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + INSPECTION_FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + INSPECTION_COLUMNS + INSPECTION_FROM + where
                + " ORDER BY q.inspected_at DESC, q.inspection_number DESC LIMIT :limit OFFSET :offset", p);
        rows.forEach(ErpQcService::shapeInspection);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** PUT /quality/inspections/:id/disposition — tindak lanjut hasil gagal / bersyarat. */
    @ErpTx
    public Map<String, Object> disposition(String id, String disposition, String note) {
        Map<String, Object> q = inspection(id);
        if (Boolean.TRUE.equals(q.get("isCancelled"))) {
            throw ErpException.business("Pemeriksaan sudah dibatalkan.");
        }
        if ("Passed".equals(q.get("result"))) {
            throw ErpException.business("Hasil Lolos tidak memerlukan tindak lanjut.");
        }
        if ("ReturnToSupplier".equals(disposition) && !QcSql.RECEIPT.equals(q.get("stage"))) {
            throw ErpException.business("Retur ke pemasok hanya untuk pemeriksaan penerimaan barang.");
        }
        jdbc.update("UPDATE qc_inspections SET disposition = :d, disposition_note = :n, updated_at = " + QcSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "d", disposition, "n", blankToNull(note)));
        return inspection(id);
    }

    /** POST /quality/inspections/:id/cancel — gerakannya kembali ke antrian pemeriksaan. */
    @ErpTx
    public Map<String, Object> cancel(String id, String reason) {
        Map<String, Object> q = inspection(id);
        if (Boolean.TRUE.equals(q.get("isCancelled"))) {
            throw ErpException.business("Pemeriksaan sudah dibatalkan.");
        }
        jdbc.update("UPDATE qc_inspections SET is_cancelled = TRUE, cancel_reason = :r, updated_at = " + QcSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "r", reason.trim()));
        return inspection(id);
    }

    // ───────────────────────────── laporan ─────────────────────────────

    /**
     * GET /quality/reports/summary (?startDate, endDate) — mutu per pemasok (penerimaan) dan per item (penerimaan & produksi):
     * jumlah pemeriksaan, lolos, gagal, bersyarat, tingkat lolos, kuantitas ditolak.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> summary(Map<String, String> query) {
        em.flush();
        Instant[] range = ErpDates.localDayRange(ListQuery.dateParam(query, "startDate", "Tanggal awal tidak valid."),
                ListQuery.dateParam(query, "endDate", "Tanggal akhir tidak valid."));
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE q.is_cancelled = FALSE");
        if (range[0] != null) {
            where.append(" AND q.inspected_at >= ").append(utc("from"));
            p.put("from", range[0].toString());
        }
        if (range[1] != null) {
            where.append(" AND q.inspected_at < ").append(utc("to"));
            p.put("to", range[1].toString());
        }
        String aggregates = "CAST(count(*) AS int) AS inspections, CAST(count(*) FILTER (WHERE q.result = 'Passed') AS int) AS passed, "
                + "CAST(count(*) FILTER (WHERE q.result = 'Failed') AS int) AS failed, CAST(count(*) FILTER (WHERE q.result = 'Conditional') AS int) AS conditional, "
                + "COALESCE(SUM(q.quantity), 0) AS quantity, COALESCE(SUM(q.rejected_qty), 0) AS rejected";
        List<Map<String, Object>> suppliers = jdbc.queryForList("SELECT pt.id AS \"partyId\", pt.name AS \"partyName\", " + aggregates
                + " FROM qc_inspections q JOIN stock_movements m ON m.id = q.stock_movement_id JOIN goods_receipts g ON g.id = m.reference_id "
                + "AND m.reference_type = 'GoodsReceipt' JOIN parties pt ON pt.id = g.party_id" + where + " GROUP BY pt.id, pt.name ORDER BY pt.name", p);
        List<Map<String, Object>> items = jdbc.queryForList("SELECT i.id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, q.stage, "
                + aggregates + " FROM qc_inspections q JOIN inventory_items i ON i.id = q.item_id" + where
                + " GROUP BY i.id, i.code, i.name, i.unit, q.stage ORDER BY i.name, q.stage", p);
        for (List<Map<String, Object>> list : List.of(suppliers, items)) {
            for (Map<String, Object> r : list) {
                int n = ((Number) r.get("inspections")).intValue();
                int passed = ((Number) r.get("passed")).intValue();
                int accepted = passed + ((Number) r.get("conditional")).intValue();
                // Tingkat lolos = hanya hasil Lolos; tingkat diterima = Lolos + diterima bersyarat.
                r.put("passRate", n == 0 ? null : BigDecimal.valueOf(passed * 100L).divide(BigDecimal.valueOf(n), 1, RoundingMode.HALF_UP));
                r.put("acceptRate", n == 0 ? null : BigDecimal.valueOf(accepted * 100L).divide(BigDecimal.valueOf(n), 1, RoundingMode.HALF_UP));
                r.put("quantity", qty(num(r.get("quantity"))));
                r.put("rejected", qty(num(r.get("rejected"))));
            }
        }
        return map("suppliers", suppliers, "items", items);
    }

    /** GET /quality/reports/trend?itemId&param= — nilai parameter angka per pemeriksaan (untuk grafik tren). */
    @ErpTx(readOnly = true)
    public Map<String, Object> trend(String itemId, String param) {
        if (!has(itemId) || !has(param)) {
            throw ErpException.business("Item dan parameter wajib dipilih.");
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT q.inspection_number AS \"inspectionNumber\", " + iso("q.inspected_at") + " AS \"inspectedAt\", "
                + "q.stage, r.value_numeric AS value, r.min_value AS \"minValue\", r.max_value AS \"maxValue\", r.unit, r.passed "
                + "FROM qc_inspection_results r JOIN qc_inspections q ON q.id = r.inspection_id WHERE q.item_id = :item AND q.is_cancelled = FALSE "
                + "AND r.kind = 'Numeric' AND lower(r.name) = lower(:param) AND r.value_numeric IS NOT NULL ORDER BY q.inspected_at LIMIT 500",
                map("item", itemId, "param", param.trim()));
        rows.forEach(r -> {
            r.put("value", QcSql.value(r.get("value")));
            r.put("minValue", QcSql.value(r.get("minValue")));
            r.put("maxValue", QcSql.value(r.get("maxValue")));
        });
        List<String> params = jdbc.queryForList("SELECT DISTINCT r.name FROM qc_inspection_results r JOIN qc_inspections q ON q.id = r.inspection_id "
                + "WHERE q.item_id = :item AND r.kind = 'Numeric' ORDER BY 1", map("item", itemId), String.class);
        return map("data", rows, "params", params);
    }

    /** Pemeriksaan sebuah lot (untuk pelacakan lot). */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> lotInspections(String lotId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + INSPECTION_COLUMNS + INSPECTION_FROM + " WHERE q.lot_id = :lot AND q.is_cancelled = FALSE "
                + "ORDER BY q.inspected_at", map("lot", lotId));
        rows.forEach(ErpQcService::shapeInspection);
        return rows;
    }
}
