package id.neravoxa.erp.lotbin;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static id.neravoxa.erp.lotbin.LbSql.day;
import static id.neravoxa.erp.lotbin.LbSql.iso;
import static id.neravoxa.erp.lotbin.LbSql.map;
import static id.neravoxa.erp.lotbin.LbSql.num;
import static id.neravoxa.erp.lotbin.LbSql.qty;

/**
 * Laporan Lot & Rak: saldo per item × gudang × rak × lot (plus kuantitas yang belum dialokasikan), lot yang mendekati /
 * lewat kedaluwarsa, dan pelacakan lot (asal penerimaan, pemakaian produksi, pengiriman ke pelanggan).
 */
@Service
public class ErpLotBinReportService {

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpLotBinMasterService master;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpLotBinReportService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpLotBinMasterService master) {
        this.jdbc = jdbc;
        this.master = master;
    }

    /**
     * GET /lot-bin/stock (?warehouseId, binId, itemId, search, expiringWithin). Baris saldo per rak/lot, lalu baris
     * "belum dialokasikan" per item × gudang (stok gudang − Σ saldo rak/lot) untuk item ber-lot / gudang ber-rak.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> stock(Map<String, String> query) {
        em.flush();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("today", ErpDates.businessToday().toString());
        StringBuilder where = new StringBuilder(" WHERE abs(x.qty) > 0.0005");
        StringBuilder itemWhere = new StringBuilder(" WHERE 1 = 1");
        String warehouseId = ListQuery.str(query, "warehouseId");
        if (warehouseId != null) {
            where.append(" AND x.warehouse_id = :wh");
            itemWhere.append(" AND st.warehouse_id = :wh");
            p.put("wh", warehouseId);
        }
        String binId = ListQuery.str(query, "binId");
        if (binId != null) {
            where.append(" AND x.bin_id = :bin");
            p.put("bin", binId);
        }
        String itemId = ListQuery.str(query, "itemId");
        if (itemId != null) {
            where.append(" AND x.item_id = :item");
            itemWhere.append(" AND st.item_id = :item");
            p.put("item", itemId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (i.name ILIKE :like OR i.code ILIKE :like OR l.lot_number ILIKE :like OR b.code ILIKE :like)");
            itemWhere.append(" AND (i.name ILIKE :like OR i.code ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        String within = ListQuery.str(query, "expiringWithin");
        if (within != null) {
            int days;
            try {
                days = Integer.parseInt(within);
            } catch (NumberFormatException e) {
                throw ErpException.business("expiringWithin harus angka hari.");
            }
            where.append(" AND l.expiry_date IS NOT NULL AND l.expiry_date <= CAST(:today AS date) + :days");
            p.put("days", days);
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT x.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, "
                + "x.warehouse_id AS \"warehouseId\", w.name AS \"warehouseName\", x.bin_id AS \"binId\", b.code AS \"binCode\", b.zone, "
                + "x.lot_id AS \"lotId\", l.lot_number AS \"lotNumber\", " + day("l.mfg_date") + " AS \"mfgDate\", " + day("l.expiry_date")
                + " AS \"expiryDate\", (l.expiry_date - CAST(:today AS date)) AS \"daysLeft\", x.qty AS \"quantity\" FROM (SELECT a.item_id, "
                + "a.warehouse_id, a.bin_id, a.lot_id, SUM(" + LbSql.SIGNED + ") AS qty" + LbSql.ALLOC_FROM + "WHERE" + LbSql.ALLOC_ACTIVE
                + "GROUP BY a.item_id, a.warehouse_id, a.bin_id, a.lot_id) x JOIN inventory_items i ON i.id = x.item_id JOIN warehouses w "
                + "ON w.id = x.warehouse_id LEFT JOIN warehouse_bins b ON b.id = x.bin_id LEFT JOIN inventory_lots l ON l.id = x.lot_id"
                + where
                + " ORDER BY i.name, w.name, l.expiry_date NULLS LAST, b.code LIMIT 2000", p);
        rows.forEach(r -> r.put("quantity", qty(num(r.get("quantity")))));

        List<Map<String, Object>> unallocated = new ArrayList<>();
        if (binId == null && within == null) {
            for (Map<String, Object> r : jdbc.queryForList("SELECT st.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, "
                    + "st.warehouse_id AS \"warehouseId\", w.name AS \"warehouseName\", st.current_stock AS stock, (SELECT COALESCE(SUM("
                    + LbSql.SIGNED + "), 0)" + LbSql.ALLOC_FROM + "WHERE a.item_id = st.item_id AND a.warehouse_id = st.warehouse_id AND"
                    + LbSql.ALLOC_ACTIVE + ") AS allocated FROM inventory_stocks st JOIN inventory_items i ON i.id = st.item_id "
                    + "JOIN warehouses w ON w.id = st.warehouse_id" + itemWhere + " AND (EXISTS (SELECT 1 FROM item_lot_settings ts WHERE "
                    + "ts.item_id = st.item_id AND ts.track_lots = TRUE) OR EXISTS (SELECT 1 FROM warehouse_bins tb WHERE tb.warehouse_id = st.warehouse_id "
                    + "AND tb.is_active = TRUE)) ORDER BY i.name, w.name", p)) {
                BigDecimal diff = num(r.get("stock")).subtract(num(r.get("allocated")));
                if (diff.abs().compareTo(LbSql.EPS) > 0) {
                    Map<String, Object> u = new LinkedHashMap<>(r);
                    u.put("stock", qty(num(r.get("stock"))));
                    u.put("allocated", qty(num(r.get("allocated"))));
                    u.put("unallocated", qty(diff));
                    unallocated.add(u);
                }
            }
        }
        ErpLotBinMasterService.Settings s = master.settingsRef();
        return map("data", rows, "unallocated", unallocated, "warningDays", s.warningDays(), "enabled", s.enabled());
    }

    /** GET /lot-bin/expiry?days= — lot bersaldo yang sudah atau akan kedaluwarsa dalam {@code days} hari. */
    @ErpTx(readOnly = true)
    public Map<String, Object> expiry(Integer daysParam) {
        em.flush();
        int days = daysParam == null ? master.settingsRef().warningDays() : daysParam;
        if (days < 0 || days > 3650) {
            throw ErpException.business("Rentang hari harus 0–3650.");
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT l.id AS \"lotId\", l.lot_number AS \"lotNumber\", i.id AS \"itemId\", "
                + "i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, " + day("l.expiry_date") + " AS \"expiryDate\", "
                + "(l.expiry_date - CAST(:today AS date)) AS \"daysLeft\", x.qty AS \"quantity\", x.locations FROM inventory_lots l "
                + "JOIN inventory_items i ON i.id = l.item_id JOIN (SELECT a.lot_id, SUM(" + LbSql.SIGNED + ") AS qty, "
                + "string_agg(DISTINCT w.name || COALESCE(' / ' || b.code, ''), ', ') AS locations" + LbSql.ALLOC_FROM
                + "JOIN warehouses w ON w.id = a.warehouse_id LEFT JOIN warehouse_bins b ON b.id = a.bin_id WHERE a.lot_id IS NOT NULL AND"
                + LbSql.ALLOC_ACTIVE + "GROUP BY a.lot_id) x ON x.lot_id = l.id WHERE x.qty > 0.0005 AND l.expiry_date IS NOT NULL "
                + "AND l.expiry_date <= CAST(:today AS date) + :days ORDER BY l.expiry_date, i.name",
                map("today", ErpDates.businessToday().toString(), "days", days));
        int expired = 0;
        for (Map<String, Object> r : rows) {
            r.put("quantity", qty(num(r.get("quantity"))));
            if (((Number) r.get("daysLeft")).intValue() < 0) {
                expired++;
            }
        }
        return map("days", days, "data", rows, "expired", expired, "expiring", rows.size() - expired);
    }

    /**
     * GET /lot-bin/lots/:id/trace — lot, saldo per lokasi, dan riwayat: setiap alokasi dengan dokumen sumbernya. Untuk
     * produksi, lot bahan yang dipakai dan lot hasil pada data produksi yang sama ikut ditampilkan.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> trace(String lotId) {
        em.flush();
        Map<String, Object> lot = master.lotRow(lotId);
        lot.put("locations", jdbc.queryForList("SELECT w.name AS \"warehouseName\", b.code AS \"binCode\", SUM(" + LbSql.SIGNED + ") AS \"quantity\""
                + LbSql.ALLOC_FROM + "JOIN warehouses w ON w.id = a.warehouse_id LEFT JOIN warehouse_bins b ON b.id = a.bin_id WHERE a.lot_id = :id AND"
                + LbSql.ALLOC_ACTIVE + "GROUP BY w.name, b.code HAVING abs(SUM(" + LbSql.SIGNED + ")) > 0.0005 ORDER BY w.name, b.code", map("id", lotId)));
        List<Map<String, Object>> history = jdbc.queryForList("SELECT a.id, a.source_type AS \"sourceType\", a.direction, a.quantity, "
                + iso("a.date") + " AS \"date\", w.name AS \"warehouseName\", b.code AS \"binCode\", m.id AS \"movementId\", "
                + "m.movement_number AS \"movementNumber\", "
                + "m.movement_type AS \"movementType\", m.reference_type AS \"referenceType\", m.reference_id AS \"referenceId\", "
                + "m.reference_number AS \"referenceNumber\", " + LbSql.partyOf("m") + " AS \"partyName\", t.transfer_number AS \"transferNumber\" "
                + "FROM stock_allocations a LEFT JOIN stock_movements m ON m.id = a.stock_movement_id JOIN warehouses w ON w.id = a.warehouse_id "
                + "LEFT JOIN warehouse_bins b ON b.id = a.bin_id LEFT JOIN bin_transfers t ON t.id = a.bin_transfer_id WHERE a.lot_id = :id "
                + "AND a.is_cancelled = FALSE AND (m.id IS NULL OR m.is_cancelled = FALSE) ORDER BY a.date, a.created_at", map("id", lotId));
        for (Map<String, Object> h : history) {
            h.put("quantity", qty(num(h.get("quantity"))));
            if ("ProductionRun".equals(h.get("referenceType"))) {
                // Bahan (keluar) ↔ hasil (masuk) pada data produksi yang sama.
                String otherDirection = "Out".equals(h.get("direction")) ? "In" : "Out";
                h.put("relatedLots", jdbc.queryForList("SELECT DISTINCT l.id AS \"lotId\", l.lot_number AS \"lotNumber\", i.name AS \"itemName\" "
                        + "FROM stock_allocations a JOIN stock_movements m ON m.id = a.stock_movement_id JOIN inventory_lots l ON l.id = a.lot_id "
                        + "JOIN inventory_items i ON i.id = l.item_id WHERE m.reference_type = 'ProductionRun' AND m.reference_id = :ref "
                        + "AND m.is_cancelled = FALSE AND a.is_cancelled = FALSE AND a.direction = :dir AND a.lot_id <> :lot",
                        map("ref", h.get("referenceId"), "dir", otherDirection, "lot", lotId)));
            }
        }
        lot.put("history", history);
        // Hasil pemeriksaan mutu (QC) lot ini.
        lot.put("inspections", jdbc.queryForList("SELECT q.id, q.inspection_number AS \"inspectionNumber\", q.stage, q.result, "
                + iso("q.inspected_at") + " AS \"inspectedAt\", q.accepted_qty AS \"acceptedQty\", q.rejected_qty AS \"rejectedQty\", "
                + "q.disposition FROM qc_inspections q WHERE q.lot_id = :id AND q.is_cancelled = FALSE ORDER BY q.inspected_at", map("id", lotId)));
        return lot;
    }
}
