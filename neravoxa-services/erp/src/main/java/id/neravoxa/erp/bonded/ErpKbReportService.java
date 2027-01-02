package id.neravoxa.erp.bonded;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.bonded.ErpKbMasterService.Scope;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static id.neravoxa.erp.bonded.KbSql.iso;
import static id.neravoxa.erp.bonded.KbSql.map;
import static id.neravoxa.erp.bonded.KbSql.num;
import static id.neravoxa.erp.bonded.KbSql.qty;
import static id.neravoxa.erp.bonded.KbSql.utc;

/**
 * Laporan IT Inventory Kawasan Berikat:
 * <ul>
 *   <li>Pemasukan / Pengeluaran per dokumen pabean (baris barang dari gerakan stok dokumen tertaut).</li>
 *   <li>Pertanggungjawaban mutasi per kelompok (bahan baku & penolong, barang jadi, sisa & scrap, mesin & peralatan):
 *       saldo awal, pemasukan, pengeluaran, penyesuaian, saldo akhir, hasil stock opname, selisih.</li>
 *   <li>Konversi produksi (pemakaian bahan → hasil, produk samping/scrap) per data produksi.</li>
 *   <li>Pemeriksaan kelengkapan: dokumen barang tanpa dokumen pabean & item tanpa kelompok KB.</li>
 * </ul>
 * Mutasi dihitung dari stock_movements item ber-profil KB di gudang berikat; pindah gudang antar-gudang berikat tidak
 * dihitung sebagai pemasukan/pengeluaran.
 */
@Service
public class ErpKbReportService {

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpKbMasterService master;
    private final ErpKbDocumentService documents;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpKbReportService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpKbMasterService master,
                              ErpKbDocumentService documents) {
        this.jdbc = jdbc;
        this.master = master;
        this.documents = documents;
    }

    /** Rentang tanggal laporan; gte/lt = batas hari zona bisnis (ISO instant) untuk kolom timestamp. */
    private record Range(LocalDate start, LocalDate end) {
        Map<String, Object> params() {
            java.time.Instant[] r = ErpDates.localDayRange(start.toString(), end.toString());
            return map("start", start.toString(), "end", end.toString(), "gte", r[0].toString(), "lt", r[1].toString());
        }
    }

    private static Range range(String startDate, String endDate) {
        LocalDate start = KbSql.date(startDate, "Tanggal awal");
        LocalDate end = KbSql.date(endDate, "Tanggal akhir");
        if (end.isBefore(start)) {
            throw ErpException.business("Tanggal akhir tidak boleh sebelum tanggal awal.");
        }
        if (start.plusYears(5).isBefore(end)) {
            throw ErpException.business("Rentang laporan maksimal 5 tahun.");
        }
        return new Range(start, end);
    }

    // ───────────────────────────── pemasukan / pengeluaran ─────────────────────────────

    /** GET /bonded/reports/inbound|outbound — baris barang per dokumen pabean aktif bertanggal daftar di rentang. */
    @ErpTx(readOnly = true)
    public Map<String, Object> movementsByDocument(String direction, String startDate, String endDate) {
        KbRequests.requireDirection(direction);
        Range range = range(startDate, endDate);
        em.flush();
        Map<String, Object> p = range.params();
        p.put("dir", direction);
        List<Map<String, Object>> headers = jdbc.queryForList("SELECT " + ErpKbDocumentService.HEADER_COLUMNS + ErpKbDocumentService.HEADER_FROM
                + " WHERE d.direction = :dir AND d.status = 'Active' AND d.registration_date >= CAST(:start AS date) "
                + "AND d.registration_date <= CAST(:end AS date) ORDER BY d.registration_date, t.sort_order, d.registration_number", p);
        documents.attachLines(headers);
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal totalIdr = BigDecimal.ZERO;
        Map<String, BigDecimal> qtyByUnit = new LinkedHashMap<>();
        for (Map<String, Object> h : headers) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> lines = (List<Map<String, Object>>) h.get("lines");
            for (Map<String, Object> l : lines) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("documentId", h.get("id"));
                r.put("docTypeCode", h.get("docTypeCode"));
                r.put("registrationNumber", h.get("registrationNumber"));
                r.put("registrationDate", h.get("registrationDate"));
                r.put("ajuNumber", h.get("ajuNumber"));
                r.put("sourceNumber", l.get("sourceNumber"));
                r.put("sourceDate", l.get("date"));
                r.put("partyName", h.get("partyName"));
                r.put("countryCode", h.get("countryCode"));
                r.put("itemCode", l.get("itemCode"));
                r.put("itemName", l.get("itemName"));
                r.put("unit", l.get("unit"));
                r.put("hsCode", l.get("hsCode"));
                r.put("kbCategory", l.get("kbCategory"));
                r.put("warehouseName", l.get("warehouseName"));
                r.put("quantity", qty(num(l.get("quantity"))));
                r.put("currency", l.get("currency"));
                r.put("value", l.get("value"));
                r.put("valueIdr", l.get("valueIdr"));
                rows.add(r);
                totalIdr = totalIdr.add((BigDecimal) l.get("valueIdr"));
                qtyByUnit.merge(String.valueOf(l.get("unit")), num(l.get("quantity")), BigDecimal::add);
            }
        }
        List<Map<String, Object>> qtyTotals = new ArrayList<>();
        qtyByUnit.forEach((unit, q) -> qtyTotals.add(map("unit", unit, "quantity", qty(q))));
        return map("startDate", range.start().toString(), "endDate", range.end().toString(), "direction", direction,
                "data", rows, "totals", map("documents", headers.size(), "lines", rows.size(), "valueIdr", Money.round2(totalIdr),
                        "quantityByUnit", qtyTotals));
    }

    // ───────────────────────────── mutasi ─────────────────────────────

    /** GET /bonded/reports/mutation?group=material|finished|scrap|equipment. */
    @ErpTx(readOnly = true)
    public Map<String, Object> mutation(String group, String startDate, String endDate) {
        List<String> categories = KbSql.GROUPS.get(group == null ? "" : group);
        if (categories == null) {
            throw ErpException.business("Kelompok laporan mutasi tidak dikenal.");
        }
        Range range = range(startDate, endDate);
        Scope scope = master.scope();
        em.flush();
        Map<String, Object> p = range.params();
        p.put("cats", categories);
        String gte = utc("gte");
        String lt = utc("lt");
        List<Map<String, Object>> sums = jdbc.queryForList("SELECT m.item_id, "
                + "COALESCE(SUM(CASE WHEN m.date < " + gte + " THEN CASE WHEN m.movement_type IN " + KbSql.IN_TYPES
                + " THEN m.quantity ELSE -m.quantity END END), 0) AS opening, "
                + "COALESCE(SUM(CASE WHEN m.date >= " + gte + " AND m.movement_type IN ('In', 'TransferIn') THEN m.quantity END), 0) AS inbound, "
                + "COALESCE(SUM(CASE WHEN m.date >= " + gte + " AND m.movement_type IN ('Out', 'TransferOut') THEN m.quantity END), 0) AS outbound, "
                + "COALESCE(SUM(CASE WHEN m.date >= " + gte + " AND m.movement_type = 'AdjustmentIn' THEN m.quantity "
                + "WHEN m.date >= " + gte + " AND m.movement_type = 'AdjustmentOut' THEN -m.quantity END), 0) AS adjustment "
                + "FROM stock_movements m JOIN kb_item_profiles k ON k.item_id = m.item_id "
                + "WHERE m.is_cancelled = FALSE AND k.category IN (:cats) AND m.date < " + lt + " AND " + scope.warehouse("m.warehouse_id")
                + " AND " + scope.notInternalTransfer("m") + " GROUP BY m.item_id", p);
        // Hasil stock opname terakhir per item × gudang di dalam periode.
        List<Map<String, Object>> opname = jdbc.queryForList("SELECT x.item_id, SUM(x.actual_stock) AS actual, SUM(x.difference) AS diff, "
                + "MAX(x.date) AS last_date FROM (SELECT DISTINCT ON (oi.item_id, COALESCE(oi.warehouse_id, o.warehouse_id)) oi.item_id, "
                + "oi.actual_stock, oi.difference, o.date FROM stock_opname_items oi JOIN stock_opnames o ON o.id = oi.stock_opname_id "
                + "JOIN kb_item_profiles k ON k.item_id = oi.item_id WHERE o.status = 'Submitted' AND k.category IN (:cats) "
                + "AND o.date >= " + gte + " AND o.date < " + lt + " AND " + scope.warehouse("COALESCE(oi.warehouse_id, o.warehouse_id)")
                + " ORDER BY oi.item_id, COALESCE(oi.warehouse_id, o.warehouse_id), o.date DESC) x GROUP BY x.item_id", p);
        Map<String, Map<String, Object>> opnameByItem = new HashMap<>();
        opname.forEach(r -> opnameByItem.put((String) r.get("item_id"), r));
        Map<String, Map<String, Object>> sumByItem = new HashMap<>();
        sums.forEach(r -> sumByItem.put((String) r.get("item_id"), r));

        List<Map<String, Object>> items = jdbc.queryForList("SELECT i.id, i.code, i.name, i.unit, k.category, k.hs_code FROM inventory_items i "
                + "JOIN kb_item_profiles k ON k.item_id = i.id WHERE k.category IN (:cats) ORDER BY k.category, i.code", p);
        List<Map<String, Object>> rows = new ArrayList<>();
        int withDifference = 0;
        for (Map<String, Object> it : items) {
            String id = (String) it.get("id");
            Map<String, Object> s = sumByItem.get(id);
            Map<String, Object> o = opnameByItem.get(id);
            if (s == null && o == null) {
                continue;
            }
            BigDecimal opening = s == null ? BigDecimal.ZERO : num(s.get("opening"));
            BigDecimal inbound = s == null ? BigDecimal.ZERO : num(s.get("inbound"));
            BigDecimal outbound = s == null ? BigDecimal.ZERO : num(s.get("outbound"));
            BigDecimal adjustment = s == null ? BigDecimal.ZERO : num(s.get("adjustment"));
            BigDecimal closing = opening.add(inbound).subtract(outbound).add(adjustment);
            if (o == null && opening.signum() == 0 && inbound.signum() == 0 && outbound.signum() == 0 && adjustment.signum() == 0) {
                continue;
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("itemId", id);
            r.put("itemCode", it.get("code"));
            r.put("itemName", it.get("name"));
            r.put("unit", it.get("unit"));
            r.put("kbCategory", it.get("category"));
            r.put("hsCode", it.get("hs_code"));
            r.put("opening", qty(opening));
            r.put("inbound", qty(inbound));
            r.put("outbound", qty(outbound));
            r.put("adjustment", qty(adjustment));
            r.put("closing", qty(closing));
            BigDecimal diff = o == null ? null : num(o.get("diff"));
            r.put("opnameQty", o == null ? null : qty(num(o.get("actual"))));
            r.put("difference", diff == null ? null : qty(diff));
            r.put("note", o == null ? null : diff.signum() == 0 ? "Sesuai" : "Selisih");
            if (diff != null && diff.signum() != 0) {
                withDifference++;
            }
            rows.add(r);
        }
        return map("group", group, "categories", categories, "startDate", range.start().toString(), "endDate", range.end().toString(),
                "allWarehousesBonded", scope.allWarehouses(), "data", rows, "totals", map("items", rows.size(), "withDifference", withDifference));
    }

    // ───────────────────────────── konversi produksi ─────────────────────────────

    /** GET /bonded/reports/production — data produksi (tidak batal) di rentang beserta bahan & hasilnya. */
    @ErpTx(readOnly = true)
    public Map<String, Object> production(String startDate, String endDate) {
        Range range = range(startDate, endDate);
        em.flush();
        Map<String, Object> p = range.params();
        List<Map<String, Object>> runs = jdbc.queryForList("SELECT r.id, r.run_number AS \"runNumber\", " + iso("r.date") + " AS \"date\", "
                + "r.yield_pct AS \"yieldPct\", r.notes FROM production_runs r WHERE r.is_cancelled = FALSE AND r.date >= " + utc("gte")
                + " AND r.date < " + utc("lt") + " ORDER BY r.date, r.run_number LIMIT 2000", p);
        if (runs.isEmpty()) {
            return map("startDate", range.start().toString(), "endDate", range.end().toString(), "data", runs, "totals", List.of());
        }
        Map<String, List<Map<String, Object>>> lines = new LinkedHashMap<>();
        runs.forEach(r -> lines.put((String) r.get("id"), new ArrayList<>()));
        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        for (Map<String, Object> l : jdbc.queryForList("SELECT x.production_run_id, x.line_type AS \"lineType\", x.is_by_product AS \"isByProduct\", "
                + "i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, k.category AS \"kbCategory\", x.quantity FROM production_run_items x "
                + "JOIN inventory_items i ON i.id = x.item_id LEFT JOIN kb_item_profiles k ON k.item_id = x.item_id "
                + "WHERE x.production_run_id IN (:ids) ORDER BY x.production_run_id, x.line_type, x.is_by_product, i.code",
                map("ids", lines.keySet()))) {
            String runId = (String) l.remove("production_run_id");
            l.put("quantity", qty(num(l.get("quantity"))));
            lines.get(runId).add(l);
            String key = l.get("lineType") + "|" + l.get("itemCode") + "|" + l.get("itemName") + "|" + l.get("unit") + "|"
                    + Boolean.TRUE.equals(l.get("isByProduct"));
            totals.merge(key, num(l.get("quantity")), BigDecimal::add);
        }
        runs.forEach(r -> r.put("lines", lines.get((String) r.get("id"))));
        List<Map<String, Object>> totalRows = new ArrayList<>();
        totals.forEach((k, v) -> {
            String[] parts = k.split("\\|", -1);
            totalRows.add(map("lineType", parts[0], "itemCode", parts[1], "itemName", parts[2], "unit", parts[3],
                    "isByProduct", Boolean.parseBoolean(parts[4]), "quantity", qty(v)));
        });
        return map("startDate", range.start().toString(), "endDate", range.end().toString(), "data", runs, "totals", totalRows);
    }

    // ───────────────────────────── pemeriksaan kelengkapan ─────────────────────────────

    /**
     * GET /bonded/reports/check — sejak tanggal mulai pencatatan: STT / surat jalan / gerakan manual yang memindahkan
     * barang KB di gudang berikat tanpa dokumen pabean aktif, dan item yang bergerak di gudang berikat tanpa kelompok KB.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> check(String sinceRaw) {
        LocalDate since = documents.since(sinceRaw);
        Scope scope = master.scope();
        em.flush();
        Map<String, Object> p = map("since", ErpDates.businessStartOfDay(since.toString()).toString());
        String noLink = "NOT EXISTS (SELECT 1 FROM kb_document_links l JOIN kb_documents d ON d.id = l.kb_document_id "
                + "WHERE l.source_type = '%s' AND l.source_id = %s AND d.status = 'Active')";
        String kbMoves = "JOIN stock_movements m ON m.reference_type = '%s' AND m.reference_id = %s AND m.is_cancelled = FALSE "
                + "JOIN kb_item_profiles k ON k.item_id = m.item_id AND " + scope.warehouse("m.warehouse_id");
        List<Map<String, Object>> receipts = jdbc.queryForList("SELECT g.id AS \"sourceId\", g.stt_number AS \"number\", " + iso("g.date")
                + " AS \"date\", pp.name AS \"partyName\", CAST(count(m.id) AS int) AS \"lineCount\" FROM goods_receipts g "
                + "JOIN parties pp ON pp.id = g.party_id " + String.format(kbMoves, "GoodsReceipt", "g.id")
                + " WHERE g.status <> 'Cancelled' AND g.date >= " + utc("since") + " AND " + String.format(noLink, "GoodsReceipt", "g.id")
                + " GROUP BY g.id, g.stt_number, g.date, pp.name ORDER BY g.date LIMIT 500", p);
        List<Map<String, Object>> deliveries = jdbc.queryForList("SELECT o.id AS \"sourceId\", o.do_number AS \"number\", " + iso("o.date")
                + " AS \"date\", pp.name AS \"partyName\", CAST(count(m.id) AS int) AS \"lineCount\" FROM delivery_orders o "
                + "JOIN parties pp ON pp.id = o.party_id " + String.format(kbMoves, "DeliveryOrder", "o.id")
                + " WHERE o.status <> 'Cancelled' AND o.date >= " + utc("since") + " AND " + String.format(noLink, "DeliveryOrder", "o.id")
                + " GROUP BY o.id, o.do_number, o.date, pp.name ORDER BY o.date LIMIT 500", p);
        List<Map<String, Object>> movements = jdbc.queryForList("SELECT m.id AS \"sourceId\", m.movement_number AS \"number\", " + iso("m.date")
                + " AS \"date\", m.movement_type AS \"movementType\", i.name AS \"itemName\", m.quantity, i.unit FROM stock_movements m "
                + "JOIN inventory_items i ON i.id = m.item_id JOIN kb_item_profiles k ON k.item_id = m.item_id "
                + "WHERE m.is_cancelled = FALSE AND (m.reference_type IS NULL OR m.reference_type = 'Manual') AND m.movement_type IN ('In', 'Out') "
                + "AND m.date >= " + utc("since") + " AND " + scope.warehouse("m.warehouse_id") + " AND "
                + String.format(noLink, "StockMovement", "m.id") + " ORDER BY m.date LIMIT 500", p);
        List<Map<String, Object>> scraps = jdbc.queryForList("SELECT e.id AS \"sourceId\", e.entry_number AS \"number\", "
                + iso("CAST(e.date AS timestamp)") + " AS \"date\", e.source, CAST(count(m.id) AS int) AS \"lineCount\" FROM kb_scrap_entries e "
                + String.format(kbMoves, KbSql.SRC_SCRAP, "e.id") + " WHERE e.kind = 'Dispose' AND e.status = 'Posted' AND CAST(e.date AS timestamp) >= "
                + utc("since") + " AND " + String.format(noLink, KbSql.SRC_SCRAP, "e.id") + " GROUP BY e.id, e.entry_number, e.date, e.source "
                + "ORDER BY e.date LIMIT 500", p);
        List<Map<String, Object>> unclassified = jdbc.queryForList("SELECT i.id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", "
                + "i.unit, CAST(count(m.id) AS int) AS \"movementCount\" FROM stock_movements m JOIN inventory_items i ON i.id = m.item_id "
                + "WHERE m.is_cancelled = FALSE AND m.date >= " + utc("since") + " AND " + scope.warehouse("m.warehouse_id")
                + " AND NOT EXISTS (SELECT 1 FROM kb_item_profiles k WHERE k.item_id = m.item_id) "
                + "GROUP BY i.id, i.code, i.name, i.unit ORDER BY count(m.id) DESC, i.code LIMIT 200", p);
        List<Map<String, Object>> enabled = jdbc.queryForList("SELECT is_enabled FROM kb_settings WHERE id = 'default'", map());
        return map("since", since.toString(), "enabled", !enabled.isEmpty() && Boolean.TRUE.equals(enabled.get(0).get("is_enabled")),
                "receipts", receipts, "deliveries", deliveries, "movements", movements, "scraps", scraps, "unclassifiedItems", unclassified,
                "summary", map("receipts", receipts.size(), "deliveries", deliveries.size(), "movements", movements.size(),
                        "scraps", scraps.size(), "unclassifiedItems", unclassified.size(),
                        "total", receipts.size() + deliveries.size() + movements.size() + scraps.size() + unclassified.size()));
    }

}
