package id.neravoxa.erp.bonded;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.bonded.ErpKbMasterService.Scope;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.core.accounting.ErpSystemAccountService;
import id.neravoxa.erp.core.accounting.SystemAccountRole;
import id.neravoxa.erp.inventory.ErpStockMovementService;
import id.neravoxa.erp.inventory.StockMovementCreateRequest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.bonded.KbSql.blankToNull;
import static id.neravoxa.erp.bonded.KbSql.day;
import static id.neravoxa.erp.bonded.KbSql.has;
import static id.neravoxa.erp.bonded.KbSql.iso;
import static id.neravoxa.erp.bonded.KbSql.map;
import static id.neravoxa.erp.bonded.KbSql.num;
import static id.neravoxa.erp.bonded.KbSql.qty;
import static id.neravoxa.erp.bonded.KbSql.utc;

/**
 * Input scrap Kawasan Berikat (padanan IFS "Scrap Data Entry").
 *
 * <pre>
 *   Generate (scrap timbul): sumber Produksi (opsional tautan data produksi), Barang rusak/reject (barang asal keluar dari
 *            persediaan, wajib barang asal + jumlah), Sisa proses, Lainnya. Barang scrap (kelompok KB Sisa & Scrap) masuk ke
 *            gudang berikat dengan nilai taksiran per satuan (boleh 0).
 *   Dispose (pemusnahan/pengeluaran): barang scrap keluar pada harga rata-rata. Dicatat di dokumen pabean (mis. BA Pemusnahan)
 *            lewat menu Dokumen pabean — jenis sumber "Dokumen scrap"; tanpa dokumen pabean muncul di Pemeriksaan.
 *   Jurnal   : nilai gerakan dibukukan lawan akun yang dipilih (bawaan akun Selisih Persediaan): barang asal keluar = beban,
 *              scrap masuk bernilai = mengurangi beban, pemusnahan = beban.
 *   Batal    : membalik semua gerakan dokumen (wajib alasan); pemusnahan yang sudah tercatat di dokumen pabean aktif ditolak.
 * </pre>
 * Gerakan stok ber-reference_type {@code KbScrap} sehingga laporan mutasi KB (pemasukan/pengeluaran) ikut menghitungnya.
 */
@Slf4j
@Service
public class ErpKbScrapService {

    static final String GENERATE = "Generate";
    static final String DISPOSE = "Dispose";
    static final List<String> GENERATE_SOURCES = List.of("Production", "Damaged", "Process", "Other");
    static final List<String> DISPOSE_SOURCES = List.of("Destruction", "Other");
    private static final int MAX_LINES = 200;

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpKbMasterService master;
    private final ErpKbGuard guard;
    private final ErpStockMovementService movements;
    private final ErpDocumentNumberService numbers;
    private final ErpSystemAccountService systemAccounts;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpKbScrapService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpKbMasterService master, ErpKbGuard guard,
                             ErpStockMovementService movements, ErpDocumentNumberService numbers, ErpSystemAccountService systemAccounts) {
        this.jdbc = jdbc;
        this.master = master;
        this.guard = guard;
        this.movements = movements;
        this.numbers = numbers;
        this.systemAccounts = systemAccounts;
    }

    private static final String CUSTOMS = "(SELECT t.code || ' No. ' || d.registration_number FROM kb_document_links lk "
            + "JOIN kb_documents d ON d.id = lk.kb_document_id JOIN kb_document_types t ON t.id = d.doc_type_id "
            + "WHERE lk.source_type = 'KbScrap' AND lk.source_id = e.id AND d.status = 'Active' LIMIT 1)";

    private static final String SELECT = "SELECT e.id, e.entry_number AS \"entryNumber\", " + day("e.date") + " AS \"date\", e.kind, e.source, "
            + "e.status, e.warehouse_id AS \"warehouseId\", w.name AS \"warehouseName\", e.production_run_id AS \"productionRunId\", "
            + "r.run_number AS \"productionRunNumber\", e.offset_account_id AS \"offsetAccountId\", a.account_number AS \"offsetAccountNumber\", "
            + "a.name AS \"offsetAccountName\", e.notes, e.cancel_reason AS \"cancelReason\", cu.full_name AS \"createdByName\", "
            + iso("e.created_at") + " AS \"createdAt\", xu.full_name AS \"cancelledByName\", " + iso("e.cancelled_at") + " AS \"cancelledAt\", "
            + CUSTOMS + " AS \"customsDocument\", "
            + "(SELECT CAST(count(*) AS int) FROM kb_scrap_lines l WHERE l.entry_id = e.id) AS \"lineCount\", "
            + "(SELECT string_agg(DISTINCT i.name, ', ') FROM kb_scrap_lines l JOIN inventory_items i ON i.id = l.scrap_item_id "
            + "WHERE l.entry_id = e.id) AS \"items\", "
            + "(SELECT COALESCE(SUM(l.quantity), 0) FROM kb_scrap_lines l WHERE l.entry_id = e.id) AS \"totalQty\" "
            + "FROM kb_scrap_entries e JOIN warehouses w ON w.id = e.warehouse_id LEFT JOIN production_runs r ON r.id = e.production_run_id "
            + "LEFT JOIN accounts a ON a.id = e.offset_account_id LEFT JOIN users cu ON cu.id = e.created_by_id "
            + "LEFT JOIN users xu ON xu.id = e.cancelled_by_id";

    private static Map<String, Object> shape(Map<String, Object> r) {
        r.put("totalQty", qty(num(r.get("totalQty"))));
        return r;
    }

    /** GET /bonded/scrap (?kind, status, source, startDate, endDate, search, page, limit). */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        em.flush();
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        for (String[] f : new String[][]{{"kind", "e.kind"}, {"status", "e.status"}, {"source", "e.source"}}) {
            String v = ListQuery.str(query, f[0]);
            if (v != null) {
                where.append(" AND ").append(f[1]).append(" = :").append(f[0]);
                p.put(f[0], v);
            }
        }
        String start = ListQuery.str(query, "startDate");
        if (start != null) {
            where.append(" AND e.date >= CAST(:start AS date)");
            p.put("start", KbSql.date(start, "Tanggal awal").toString());
        }
        String end = ListQuery.str(query, "endDate");
        if (end != null) {
            where.append(" AND e.date <= CAST(:end AS date)");
            p.put("end", KbSql.date(end, "Tanggal akhir").toString());
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (e.entry_number ILIKE :like OR e.notes ILIKE :like OR EXISTS (SELECT 1 FROM kb_scrap_lines l "
                    + "JOIN inventory_items i ON i.id = l.scrap_item_id WHERE l.entry_id = e.id AND (i.name ILIKE :like OR i.code ILIKE :like)))");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM kb_scrap_entries e" + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList(SELECT + where + " ORDER BY e.date DESC, e.entry_number DESC LIMIT :limit OFFSET :offset", p);
        rows.forEach(ErpKbScrapService::shape);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** GET /bonded/scrap/:id — dokumen + baris (barang scrap, barang asal, gerakan stok). */
    @ErpTx(readOnly = true)
    public Map<String, Object> detail(String id) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList(SELECT + " WHERE e.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Dokumen scrap tidak ditemukan.");
        }
        Map<String, Object> out = shape(rows.get(0));
        List<Map<String, Object>> lines = jdbc.queryForList("SELECT l.line_no AS \"lineNo\", l.scrap_item_id AS \"scrapItemId\", "
                + "i.code AS \"scrapItemCode\", i.name AS \"scrapItemName\", i.unit, k.category AS \"kbCategory\", k.hs_code AS \"hsCode\", "
                + "l.quantity, l.unit_value AS \"unitValue\", l.source_item_id AS \"sourceItemId\", si.code AS \"sourceItemCode\", "
                + "si.name AS \"sourceItemName\", si.unit AS \"sourceUnit\", l.source_quantity AS \"sourceQuantity\", l.reason, "
                + "sm.movement_number AS \"scrapMovementNumber\", sm.total_value AS \"scrapValue\", om.movement_number AS \"sourceMovementNumber\", "
                + "om.total_value AS \"sourceValue\" FROM kb_scrap_lines l JOIN inventory_items i ON i.id = l.scrap_item_id "
                + "LEFT JOIN kb_item_profiles k ON k.item_id = l.scrap_item_id LEFT JOIN inventory_items si ON si.id = l.source_item_id "
                + "LEFT JOIN stock_movements sm ON sm.id = l.scrap_movement_id LEFT JOIN stock_movements om ON om.id = l.source_movement_id "
                + "WHERE l.entry_id = :id ORDER BY l.line_no", map("id", id));
        for (Map<String, Object> l : lines) {
            l.put("quantity", qty(num(l.get("quantity"))));
            l.put("unitValue", Money.round2(num(l.get("unitValue"))));
            l.put("sourceQuantity", l.get("sourceQuantity") == null ? null : qty(num(l.get("sourceQuantity"))));
            l.put("scrapValue", l.get("scrapValue") == null ? null : Money.round2(num(l.get("scrapValue"))));
            l.put("sourceValue", l.get("sourceValue") == null ? null : Money.round2(num(l.get("sourceValue"))));
        }
        out.put("lines", lines);
        return out;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LineInput(String scrapItemId, BigDecimal quantity, BigDecimal unitValue, String sourceItemId, BigDecimal sourceQuantity,
                            String reason) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EntryInput(String kind, String date, String warehouseId, String source, String productionRunId, String offsetAccountId,
                             String notes, List<LineInput> lines) {
    }

    private record Line(int no, String scrapItemId, String scrapName, BigDecimal qty, BigDecimal unitValue, String sourceItemId,
                        BigDecimal sourceQty, String reason) {
    }

    private static BigDecimal q3(BigDecimal v) {
        return v.setScale(3, RoundingMode.HALF_UP);
    }

    /** POST /bonded/scrap — catat scrap timbul atau pemusnahan; gerakan stok + jurnal dibuat saat itu juga. */
    @ErpTx(timeout = 60)
    public Map<String, Object> create(JsonNode raw, String userId) {
        if (raw == null || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        EntryInput in;
        try {
            in = ErpJson.convert(raw, EntryInput.class);
        } catch (IllegalArgumentException e) {
            throw ErpException.business("Format data tidak valid: periksa angka dan tanggal.");
        }
        String kind = has(in.kind()) ? in.kind().trim() : GENERATE;
        if (!GENERATE.equals(kind) && !DISPOSE.equals(kind)) {
            throw ErpException.business("Jenis dokumen scrap harus Generate atau Dispose.");
        }
        boolean generate = GENERATE.equals(kind);
        String source = has(in.source()) ? in.source().trim() : (generate ? "Process" : "Destruction");
        if (!(generate ? GENERATE_SOURCES : DISPOSE_SOURCES).contains(source)) {
            throw ErpException.business(generate ? "Asal scrap tidak valid." : "Cara pengeluaran scrap tidak valid.");
        }
        LocalDate date = KbSql.date(in.date(), "Tanggal");
        String warehouseId = blankToNull(in.warehouseId());
        if (warehouseId == null) {
            throw ErpException.business("Gudang wajib dipilih.");
        }
        Integer wh = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM warehouses WHERE id = :id AND " + master.scope().warehouse("id"),
                map("id", warehouseId), Integer.class);
        if (wh == null || wh == 0) {
            throw ErpException.business("Gudang tidak ditemukan atau bukan gudang berikat.");
        }
        String runId = blankToNull(in.productionRunId());
        if (runId != null) {
            if (!"Production".equals(source)) {
                throw ErpException.business("Data produksi hanya bisa ditautkan untuk scrap dari produksi.");
            }
            List<Boolean> run = jdbc.queryForList("SELECT is_cancelled FROM production_runs WHERE id = :id", map("id", runId), Boolean.class);
            if (run.isEmpty()) {
                throw ErpException.business("Data produksi tidak ditemukan.");
            }
            if (Boolean.TRUE.equals(run.get(0))) {
                throw ErpException.business("Data produksi sudah dibatalkan.");
            }
        }
        String notes = blankToNull(in.notes());
        if (notes != null && notes.length() > 1000) {
            throw ErpException.business("Catatan maksimal 1000 karakter.");
        }
        List<LineInput> rawLines = in.lines() == null ? List.of() : in.lines();
        if (rawLines.isEmpty()) {
            throw ErpException.business("Isi minimal satu barang scrap.");
        }
        if (rawLines.size() > MAX_LINES) {
            throw ErpException.business("Maksimal " + MAX_LINES + " baris.");
        }
        List<Line> lines = new ArrayList<>();
        boolean valued = false;
        for (int i = 0; i < rawLines.size(); i++) {
            LineInput l = rawLines.get(i);
            String at = "Baris " + (i + 1) + ": ";
            String itemId = blankToNull(l.scrapItemId());
            if (itemId == null) {
                throw ErpException.business(at + "barang scrap wajib dipilih.");
            }
            List<Map<String, Object>> item = jdbc.queryForList("SELECT i.name, i.is_active, k.category FROM inventory_items i "
                    + "LEFT JOIN kb_item_profiles k ON k.item_id = i.id WHERE i.id = :id", map("id", itemId));
            if (item.isEmpty()) {
                throw ErpException.business(at + "barang scrap tidak ditemukan.");
            }
            String name = (String) item.get(0).get("name");
            if (!Boolean.TRUE.equals(item.get(0).get("is_active"))) {
                throw ErpException.business(at + name + " nonaktif.");
            }
            if (!"BarangSisa".equals(item.get(0).get("category"))) {
                throw ErpException.business(at + name + " belum dikelompokkan sebagai Sisa & Scrap (Kawasan Berikat → Master → Barang).");
            }
            if (l.quantity() == null || l.quantity().signum() <= 0) {
                throw ErpException.business(at + "jumlah scrap harus lebih dari 0.");
            }
            BigDecimal unitValue = !generate || l.unitValue() == null ? BigDecimal.ZERO : Money.round2(l.unitValue());
            if (unitValue.signum() < 0) {
                throw ErpException.business(at + "nilai per satuan tidak boleh negatif.");
            }
            String sourceItemId = blankToNull(l.sourceItemId());
            BigDecimal sourceQty = l.sourceQuantity();
            if ("Damaged".equals(source)) {
                if (sourceItemId == null || sourceQty == null || sourceQty.signum() <= 0) {
                    throw ErpException.business(at + "scrap dari barang rusak wajib mengisi barang asal dan jumlahnya.");
                }
                if (sourceItemId.equals(itemId)) {
                    throw ErpException.business(at + "barang asal tidak boleh sama dengan barang scrap.");
                }
                Integer exists = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_items WHERE id = :id", map("id", sourceItemId),
                        Integer.class);
                if (exists == null || exists == 0) {
                    throw ErpException.business(at + "barang asal tidak ditemukan.");
                }
                valued = true;
            } else {
                sourceItemId = null;
                sourceQty = null;
            }
            if (unitValue.signum() > 0 || !generate) {
                valued = true;
            }
            String reason = blankToNull(l.reason());
            lines.add(new Line(i + 1, itemId, name, q3(l.quantity()), unitValue, sourceItemId, sourceQty == null ? null : q3(sourceQty),
                    reason == null ? null : reason.substring(0, Math.min(300, reason.length()))));
        }
        String offset = blankToNull(in.offsetAccountId());
        if (offset != null) {
            Integer acc = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM accounts WHERE id = :id AND is_group = FALSE", map("id", offset),
                    Integer.class);
            if (acc == null || acc == 0) {
                throw ErpException.business("Akun lawan harus akun detail (bukan akun induk).");
            }
        } else if (valued) {
            List<ErpSystemAccountService.MappedAccount> variance = systemAccounts.getAccounts(SystemAccountRole.INVENTORY_VARIANCE);
            if (variance.isEmpty()) {
                throw ErpException.business("Pilih akun lawan untuk nilai scrap (akun sistem Selisih Persediaan belum dipetakan).");
            }
            offset = variance.get(0).id();
        }

        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("KBS", ErpDates.utcStartOfDay(date), "kb_scrap_entries", "entry_number");
        jdbc.update("INSERT INTO kb_scrap_entries (id, entry_number, kind, date, warehouse_id, source, production_run_id, offset_account_id, "
                + "status, notes, created_by_id, created_at) VALUES (:id, :no, :kind, CAST(:d AS date), :wh, :src, :run, :acc, 'Posted', :notes, :u, "
                + KbSql.NOW_UTC + ")", map("id", id, "no", number, "kind", kind, "d", date.toString(), "wh", warehouseId, "src", source,
                "run", runId, "acc", offset, "notes", notes, "u", userId));
        Map<String, BigDecimal> avgCost = new HashMap<>();
        for (Line l : lines) {
            String sourceMovement = null;
            String label = (generate ? "Scrap " : "Pemusnahan scrap ") + number + (l.reason() == null ? "" : " - " + l.reason());
            if (l.sourceItemId() != null) {
                BigDecimal cost = avgCost.computeIfAbsent(l.sourceItemId(), this::averageCost);
                sourceMovement = move(l.sourceItemId(), warehouseId, "Out", l.sourceQty(), cost, date, offset, id, number, label, userId);
            }
            BigDecimal unitCost = generate ? l.unitValue() : avgCost.computeIfAbsent(l.scrapItemId(), this::averageCost);
            String scrapMovement = move(l.scrapItemId(), warehouseId, generate ? "In" : "Out", l.qty(), unitCost, date, offset, id, number, label,
                    userId);
            jdbc.update("INSERT INTO kb_scrap_lines (id, entry_id, line_no, scrap_item_id, quantity, unit_value, source_item_id, source_quantity, "
                    + "reason, scrap_movement_id, source_movement_id) VALUES (:id, :e, :no, :item, :q, :v, :src, :sq, :reason, :sm, :om)",
                    map("id", UUID.randomUUID().toString(), "e", id, "no", l.no(), "item", l.scrapItemId(), "q", l.qty(),
                            "v", generate ? l.unitValue() : unitCost, "src", l.sourceItemId(), "sq", l.sourceQty(), "reason", l.reason(),
                            "sm", scrapMovement, "om", sourceMovement));
        }
        log.info("KB scrap recorded id={} number={} kind={} source={} lines={}", id, number, kind, source, lines.size());
        return detail(id);
    }

    private BigDecimal averageCost(String itemId) {
        List<BigDecimal> rows = jdbc.queryForList("SELECT average_cost FROM inventory_items WHERE id = :id", map("id", itemId), BigDecimal.class);
        return rows.isEmpty() || rows.get(0) == null ? BigDecimal.ZERO : rows.get(0);
    }

    private String move(String itemId, String warehouseId, String type, BigDecimal quantity, BigDecimal unitCost, LocalDate date, String offset,
                        String entryId, String number, String notes, String userId) {
        Map<String, Object> m = movements.create(new StockMovementCreateRequest(itemId, warehouseId, type, quantity, unitCost, date.toString(),
                offset, KbSql.SRC_SCRAP, entryId, number, notes, null), userId);
        return (String) m.get("id");
    }

    /** POST /bonded/scrap/:id/cancel — wajib alasan; gerakan stok dibalik (urutan terbalik). */
    @ErpTx(timeout = 60)
    public Map<String, Object> cancel(String id, String reason, String userId) {
        Map<String, Object> current = detail(id);
        String number = (String) current.get("entryNumber");
        if ("Cancelled".equals(current.get("status"))) {
            throw ErpException.business("Dokumen scrap " + number + " sudah dibatalkan.");
        }
        String r = blankToNull(reason);
        if (r == null) {
            throw ErpException.business("Alasan pembatalan wajib diisi.");
        }
        guard.assertNotLinked(KbSql.SRC_SCRAP, id, "Dokumen scrap " + number);
        List<Map<String, Object>> lines = jdbc.queryForList("SELECT scrap_movement_id, source_movement_id FROM kb_scrap_lines WHERE entry_id = :id "
                + "ORDER BY line_no DESC", map("id", id));
        for (Map<String, Object> l : lines) {
            if (l.get("scrap_movement_id") != null) {
                movements.cancelDocumentMovement((String) l.get("scrap_movement_id"), KbSql.SRC_SCRAP);
            }
            if (l.get("source_movement_id") != null) {
                movements.cancelDocumentMovement((String) l.get("source_movement_id"), KbSql.SRC_SCRAP);
            }
        }
        jdbc.update("UPDATE kb_scrap_entries SET status = 'Cancelled', cancel_reason = :r, cancelled_by_id = :u, cancelled_at = " + KbSql.NOW_UTC
                + " WHERE id = :id", map("id", id, "r", r.substring(0, Math.min(500, r.length())), "u", userId));
        log.info("KB scrap cancelled id={} number={}", id, number);
        return detail(id);
    }

    /**
     * GET /bonded/scrap/summary?startDate&endDate — per barang Sisa & Scrap di gudang berikat: asal scrap (dokumen scrap per
     * asal, hasil data produksi, lainnya), tujuan (pemusnahan lewat dokumen scrap, penjualan lewat surat jalan, lainnya), saldo akhir.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> summary(String startDate, String endDate) {
        LocalDate end = has(endDate) ? KbSql.date(endDate, "Tanggal akhir") : ErpDates.businessToday();
        LocalDate start = has(startDate) ? KbSql.date(startDate, "Tanggal awal") : end.withDayOfMonth(1);
        if (start.isAfter(end)) {
            throw ErpException.business("Tanggal awal tidak boleh setelah tanggal akhir.");
        }
        em.flush();
        java.time.Instant[] range = ErpDates.localDayRange(start.toString(), end.toString());
        Map<String, Object> p = map("gte", range[0].toString(), "lt", range[1].toString());
        Scope scope = master.scope();
        String inRange = "m.date >= " + utc("gte") + " AND m.date < " + utc("lt");
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT i.id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, "
                + "k.hs_code AS \"hsCode\", "
                + "COALESCE(SUM(m.quantity) FILTER (WHERE " + inRange + " AND m.movement_type = 'In' AND m.reference_type = 'KbScrap' "
                + "AND e.source = 'Production'), 0) AS \"fromProductionEntry\", "
                + "COALESCE(SUM(m.quantity) FILTER (WHERE " + inRange + " AND m.movement_type = 'In' AND m.reference_type = 'KbScrap' "
                + "AND e.source = 'Damaged'), 0) AS \"fromDamaged\", "
                + "COALESCE(SUM(m.quantity) FILTER (WHERE " + inRange + " AND m.movement_type = 'In' AND m.reference_type = 'KbScrap' "
                + "AND e.source IN ('Process', 'Other')), 0) AS \"fromProcess\", "
                + "COALESCE(SUM(m.quantity) FILTER (WHERE " + inRange + " AND m.movement_type = 'In' AND m.reference_type = 'ProductionRun'), 0) "
                + "AS \"fromProductionRun\", "
                + "COALESCE(SUM(m.quantity) FILTER (WHERE " + inRange + " AND m.movement_type IN ('In', 'AdjustmentIn', 'TransferIn') "
                + "AND m.reference_type IS DISTINCT FROM 'KbScrap' AND m.reference_type IS DISTINCT FROM 'ProductionRun'), 0) AS \"otherIn\", "
                + "COALESCE(SUM(m.quantity) FILTER (WHERE " + inRange + " AND m.movement_type = 'Out' AND m.reference_type = 'KbScrap' "
                + "AND e.source = 'Destruction'), 0) AS \"destroyed\", "
                + "COALESCE(SUM(m.quantity) FILTER (WHERE " + inRange + " AND m.movement_type = 'Out' AND m.reference_type = 'DeliveryOrder'), 0) "
                + "AS \"sold\", "
                + "COALESCE(SUM(m.quantity) FILTER (WHERE " + inRange + " AND m.movement_type IN ('Out', 'AdjustmentOut', 'TransferOut') "
                + "AND NOT (m.reference_type = 'KbScrap' AND e.source = 'Destruction') AND m.reference_type IS DISTINCT FROM 'DeliveryOrder'), 0) "
                + "AS \"otherOut\", "
                + "COALESCE(SUM(CASE WHEN m.movement_type IN " + KbSql.IN_TYPES + " THEN m.quantity ELSE -m.quantity END), 0) AS \"closing\" "
                + "FROM inventory_items i JOIN kb_item_profiles k ON k.item_id = i.id AND k.category = 'BarangSisa' "
                + "JOIN stock_movements m ON m.item_id = i.id AND m.is_cancelled = FALSE AND m.date < " + utc("lt") + " AND "
                + scope.warehouse("m.warehouse_id") + " AND " + scope.notInternalTransfer("m") + " "
                + "LEFT JOIN kb_scrap_entries e ON m.reference_type = 'KbScrap' AND e.id = m.reference_id "
                + "GROUP BY i.id, i.code, i.name, i.unit, k.hs_code ORDER BY i.code", p);
        List<String> keys = List.of("fromProductionEntry", "fromDamaged", "fromProcess", "fromProductionRun", "otherIn", "destroyed", "sold",
                "otherOut", "closing");
        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        keys.forEach(k -> totals.put(k, BigDecimal.ZERO));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            boolean any = false;
            for (String k : keys) {
                BigDecimal v = num(r.get(k));
                r.put(k, qty(v));
                totals.merge(k, v, BigDecimal::add);
                any |= v.signum() != 0;
            }
            if (any) {
                out.add(r);
            }
        }
        Map<String, Object> t = new LinkedHashMap<>();
        totals.forEach((k, v) -> t.put(k, qty(v)));
        return map("startDate", start.toString(), "endDate", end.toString(), "data", out, "totals", t);
    }
}
