package id.neravoxa.erp.manufacturing;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.routing.ErpRoutingService;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.manufacturing.ErpBomService.Requirement;
import id.neravoxa.erp.manufacturing.MfgRequests.OrderInput;
import id.neravoxa.erp.manufacturing.MfgRequests.RunInput;
import id.neravoxa.erp.production.ErpProductionBodyParser;
import id.neravoxa.erp.production.ErpProductionRunDraftService;
import id.neravoxa.erp.production.ProductionRequests.ProductionRunRequest;
import id.neravoxa.erp.requisition.ErpRequisitionService;
import id.neravoxa.erp.requisition.PrRequests;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.manufacturing.MfgSql.BY_PRODUCT;
import static id.neravoxa.erp.manufacturing.MfgSql.MAIN_OUTPUT;
import static id.neravoxa.erp.manufacturing.MfgSql.blankToNull;
import static id.neravoxa.erp.manufacturing.MfgSql.day;
import static id.neravoxa.erp.manufacturing.MfgSql.iso;
import static id.neravoxa.erp.manufacturing.MfgSql.map;
import static id.neravoxa.erp.manufacturing.MfgSql.num;
import static id.neravoxa.erp.manufacturing.MfgSql.qty;

/**
 * Perintah Produksi (SPK): rencana produksi sebuah produk dari BOM, dikerjakan lewat data produksi.
 *
 * <pre>
 *   Status      : Draft (bisa diubah/dihapus) → Released (kebutuhan beku; bisa dikerjakan) → InProgress (ada data produksi
 *                 aktif) → Completed (ditutup; boleh kurang dari rencana dengan catatan) | Cancelled (sebelum ada data
 *                 produksi). Completed bisa dibuka kembali.
 *   Kebutuhan   : production_order_lines = BOM × rencana ÷ kuantitas dasar (+ susut). Realisasi = Σ baris data produksi
 *                 aktif yang menautkan SPK (bahan dipakai, hasil utama, produk samping).
 *   Ketersediaan: stok gudang produksi vs sisa kebutuhan; "kekurangan semua SPK" ikut menghitung sisa kebutuhan SPK
 *                 terbuka lain di gudang yang sama. Kekurangan bisa langsung dijadikan SPP (Draft).
 *   Pengerjaan  : "Buat data produksi" menyusun draft data produksi (bahan & produk samping proporsional, proses dari BOM)
 *                 yang lalu diperiksa & diposting lewat alur draft produksi biasa (termasuk persetujuan).
 * </pre>
 */
@Slf4j
@Service
public class ErpProductionOrderService {

    private static final MathContext MC = new MathContext(20, RoundingMode.HALF_UP);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final List<String> OPEN = List.of(MfgSql.DRAFT, MfgSql.RELEASED, MfgSql.IN_PROGRESS);

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final ErpBomService boms;
    private final ErpProductionOrderLink link;
    private final ErpProductionBodyParser parser;
    private final ErpProductionRunDraftService drafts;
    private final ErpRequisitionService requisitions;
    private final ErpRoutingService routing;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpProductionOrderService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers,
                                     ErpBomService boms, ErpProductionOrderLink link, ErpProductionBodyParser parser,
                                     ErpProductionRunDraftService drafts, ErpRequisitionService requisitions, ErpRoutingService routing) {
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.boms = boms;
        this.link = link;
        this.parser = parser;
        this.drafts = drafts;
        this.requisitions = requisitions;
        this.routing = routing;
    }

    /** Hasil utama terposting (alias SPK {@code o}). */
    static final String PRODUCED = "(SELECT COALESCE(SUM(ri.quantity), 0) FROM production_run_items ri JOIN production_runs r "
            + "ON r.id = ri.production_run_id WHERE r.production_order_id = o.id AND r.is_cancelled = FALSE AND ri.item_id = o.item_id AND "
            + MAIN_OUTPUT + ")";

    private static final String COLUMNS = "o.id, o.order_number AS \"orderNumber\", " + day("o.date") + " AS \"date\", o.item_id AS \"itemId\", "
            + "i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, o.bom_id AS \"bomId\", b.bom_number AS \"bomNumber\", "
            + "b.version AS \"bomVersion\", o.planned_qty AS \"plannedQty\", " + PRODUCED + " AS \"producedQty\", o.warehouse_id AS \"warehouseId\", "
            + "w.name AS \"warehouseName\", " + day("o.planned_start") + " AS \"plannedStart\", " + day("o.planned_end") + " AS \"plannedEnd\", "
            + "o.sales_order_id AS \"salesOrderId\", so.so_number AS \"salesOrderNumber\", pt.name AS \"customerName\", o.status, o.notes, "
            + "o.completion_note AS \"completionNote\", o.cancel_reason AS \"cancelReason\", " + iso("o.released_at") + " AS \"releasedAt\", "
            + iso("o.completed_at") + " AS \"completedAt\", " + iso("o.cancelled_at") + " AS \"cancelledAt\", " + iso("o.created_at")
            + " AS \"createdAt\", u.full_name AS \"createdByName\", "
            + "(o.status IN ('Released', 'InProgress') AND o.planned_end IS NOT NULL AND o.planned_end < CAST(:today AS date)) AS \"isLate\"";
    private static final String FROM = " FROM production_orders o JOIN inventory_items i ON i.id = o.item_id JOIN boms b ON b.id = o.bom_id "
            + "LEFT JOIN warehouses w ON w.id = o.warehouse_id LEFT JOIN sales_orders so ON so.id = o.sales_order_id "
            + "LEFT JOIN parties pt ON pt.id = so.party_id LEFT JOIN users u ON u.id = o.created_by_id";

    private static void shape(Map<String, Object> r) {
        BigDecimal planned = num(r.get("plannedQty"));
        BigDecimal produced = num(r.get("producedQty"));
        r.put("plannedQty", qty(planned));
        r.put("producedQty", qty(produced));
        r.put("progressPct", planned.signum() > 0 ? produced.multiply(HUNDRED).divide(planned, 1, RoundingMode.HALF_UP) : BigDecimal.ZERO);
    }

    private static String today() {
        return ErpDates.businessToday().toString();
    }

    // ───────────────────────────── baca ─────────────────────────────

    /** GET /production-orders (?status, itemId, search, startDate, endDate, late=true). */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        em.flush();
        ListQuery.Paging paging = ListQuery.paging(query, 25, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("today", today());
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<String> statuses = ListQuery.csv(query, "status");
        if (!statuses.isEmpty()) {
            where.append(" AND o.status IN (:statuses)");
            p.put("statuses", statuses);
        }
        String itemId = ListQuery.str(query, "itemId");
        if (itemId != null) {
            where.append(" AND o.item_id = :item");
            p.put("item", itemId);
        }
        String start = ListQuery.dateParam(query, "startDate", "Tanggal awal tidak valid.");
        if (start != null) {
            where.append(" AND o.date >= CAST(:start AS date)");
            p.put("start", start);
        }
        String end = ListQuery.dateParam(query, "endDate", "Tanggal akhir tidak valid.");
        if (end != null) {
            where.append(" AND o.date <= CAST(:end AS date)");
            p.put("end", end);
        }
        if (ListQuery.bool(query, "late")) {
            where.append(" AND o.status IN ('Released', 'InProgress') AND o.planned_end < CAST(:today AS date)");
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (o.order_number ILIKE :like OR i.code ILIKE :like OR i.name ILIKE :like OR so.so_number ILIKE :like "
                    + "OR b.bom_number ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        Map<String, Object> counts = jdbc.queryForMap("SELECT "
                + "CAST(count(*) FILTER (WHERE status = 'Draft') AS int) AS \"Draft\", "
                + "CAST(count(*) FILTER (WHERE status = 'Released') AS int) AS \"Released\", "
                + "CAST(count(*) FILTER (WHERE status = 'InProgress') AS int) AS \"InProgress\", "
                + "CAST(count(*) FILTER (WHERE status IN ('Released', 'InProgress') AND planned_end < CAST(:today AS date)) AS int) AS \"late\" "
                + "FROM production_orders", map("today", today()));
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where
                + " ORDER BY CASE o.status WHEN 'InProgress' THEN 0 WHEN 'Released' THEN 1 WHEN 'Draft' THEN 2 ELSE 3 END, "
                + "o.planned_start NULLS LAST, o.date DESC, o.order_number DESC LIMIT :limit OFFSET :offset", p);
        rows.forEach(ErpProductionOrderService::shape);
        Map<String, Object> out = ListQuery.result(rows, total == null ? 0 : total, paging);
        out.put("counts", counts);
        return out;
    }

    /** GET /production-orders/options — SPK yang bisa dikerjakan (Released/InProgress) untuk form data produksi. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> options() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE o.status IN ('Released', 'InProgress') "
                + "ORDER BY o.planned_start NULLS LAST, o.order_number", map("today", today()));
        rows.forEach(ErpProductionOrderService::shape);
        return rows;
    }

    Map<String, Object> header(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE o.id = :id", map("id", id, "today", today()));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Perintah produksi tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        shape(r);
        return r;
    }

    /** Pemakaian bahan / hasil produk samping terposting per item (alias baris SPK {@code l}). */
    private static final String ACTUAL = "CASE WHEN l.line_type = 'Input' THEN (SELECT COALESCE(SUM(ri.quantity), 0) FROM production_run_items ri "
            + "JOIN production_runs r ON r.id = ri.production_run_id WHERE r.production_order_id = l.production_order_id AND r.is_cancelled = FALSE "
            + "AND ri.item_id = l.item_id AND ri.line_type = 'Input') ELSE (SELECT COALESCE(SUM(ri.quantity), 0) FROM production_run_items ri "
            + "JOIN production_runs r ON r.id = ri.production_run_id WHERE r.production_order_id = l.production_order_id AND r.is_cancelled = FALSE "
            + "AND ri.item_id = l.item_id AND " + BY_PRODUCT + ") END";

    /** Sisa kebutuhan bahan SPK terbuka lain di gudang yang sama. */
    private static final String OTHER_DEMAND = "(SELECT COALESCE(SUM(GREATEST(ol.required_qty - (SELECT COALESCE(SUM(ri.quantity), 0) "
            + "FROM production_run_items ri JOIN production_runs r ON r.id = ri.production_run_id WHERE r.production_order_id = oo.id "
            + "AND r.is_cancelled = FALSE AND ri.item_id = ol.item_id AND ri.line_type = 'Input'), 0)), 0) FROM production_order_lines ol "
            + "JOIN production_orders oo ON oo.id = ol.production_order_id WHERE oo.id <> l.production_order_id "
            + "AND oo.status IN ('Released', 'InProgress') AND oo.warehouse_id = :wh AND ol.item_id = l.item_id AND ol.line_type = 'Input')";

    /** Baris kebutuhan beserta realisasi, ketersediaan, dan selisih terhadap standar. */
    private List<Map<String, Object>> lines(Map<String, Object> order) {
        String id = (String) order.get("id");
        boolean open = OPEN.contains((String) order.get("status"));
        BigDecimal planned = num(order.get("plannedQty"));
        BigDecimal produced = num(order.get("producedQty"));
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT l.id, l.line_no AS \"lineNo\", l.line_type AS \"lineType\", "
                + "l.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, l.required_qty AS \"requiredQty\", "
                + "l.scrap_pct AS \"scrapPct\", l.unit_value AS \"unitValue\", l.notes, i.average_cost AS \"averageCost\", " + ACTUAL + " AS \"actualQty\", "
                + "EXISTS (SELECT 1 FROM boms bb WHERE bb.item_id = l.item_id AND bb.is_active = TRUE AND bb.is_default = TRUE) AS \"manufactured\", "
                + "COALESCE((SELECT st.current_stock FROM inventory_stocks st WHERE st.item_id = l.item_id AND st.warehouse_id = :wh), 0) AS \"available\", "
                + OTHER_DEMAND + " AS \"otherDemand\" FROM production_order_lines l JOIN inventory_items i ON i.id = l.item_id "
                + "WHERE l.production_order_id = :id ORDER BY CASE l.line_type WHEN 'Input' THEN 0 ELSE 1 END, l.line_no",
                map("id", id, "wh", order.get("warehouseId")));
        for (Map<String, Object> l : rows) {
            BigDecimal required = num(l.get("requiredQty"));
            BigDecimal actual = num(l.get("actualQty"));
            BigDecimal standard = planned.signum() > 0 ? required.multiply(produced, MC).divide(planned, MC) : BigDecimal.ZERO;
            l.put("requiredQty", qty(required));
            l.put("actualQty", qty(actual));
            l.put("standardQty", qty(standard));
            if (produced.signum() > 0 || actual.signum() > 0) {
                BigDecimal variance = actual.subtract(standard);
                l.put("varianceQty", qty(variance));
                l.put("variancePct", standard.signum() > 0 ? variance.multiply(HUNDRED).divide(standard, 1, RoundingMode.HALF_UP) : null);
            } else {
                l.put("varianceQty", null);
                l.put("variancePct", null);
            }
            if ("Input".equals(l.get("lineType"))) {
                BigDecimal remaining = open ? required.subtract(actual).max(BigDecimal.ZERO) : BigDecimal.ZERO;
                BigDecimal available = num(l.get("available"));
                BigDecimal other = num(l.get("otherDemand"));
                l.put("remainingQty", qty(remaining));
                l.put("available", qty(available));
                l.put("otherDemand", qty(other));
                l.put("shortage", qty(remaining.subtract(available).max(BigDecimal.ZERO)));
                l.put("shortageAll", qty(remaining.add(other).subtract(available).max(BigDecimal.ZERO)));
                l.put("standardCost", standard.multiply(num(l.get("averageCost")), MC).setScale(2, RoundingMode.HALF_UP));
            } else {
                l.put("available", null);
                l.put("otherDemand", null);
            }
        }
        return rows;
    }

    /** Draft data produksi terbuka yang menautkan SPK, dengan kuantitas hasil utamanya. */
    private List<Map<String, Object>> openDrafts(String orderId, String itemId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT d.id, d.draft_number AS \"draftNumber\", d.status, " + iso("d.date") + " AS \"date\", "
                + "(SELECT COALESCE(SUM(CAST(NULLIF(e->>'quantity', '') AS numeric)), 0) FROM jsonb_array_elements(COALESCE(d.payload->'outputs', "
                + "'[]'::jsonb)) e WHERE e->>'itemId' = :item AND COALESCE(e->>'isByProduct', 'false') <> 'true') AS quantity "
                + "FROM production_run_drafts d WHERE d.payload->>'productionOrderId' = :id AND d.status IN ('Draft', 'PendingApproval') "
                + "ORDER BY d.created_at", map("id", orderId, "item", itemId));
        rows.forEach(r -> r.put("quantity", qty(num(r.get("quantity")))));
        return rows;
    }

    /** GET /production-orders/:id — header, kebutuhan & ketersediaan, data produksi, draft terbuka, SPP, ringkasan. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        em.flush();
        Map<String, Object> o = header(id);
        List<Map<String, Object>> lines = lines(o);
        List<Map<String, Object>> runs = jdbc.queryForList("SELECT r.id, r.run_number AS \"runNumber\", " + iso("r.date") + " AS \"date\", "
                + "r.is_cancelled AS \"isCancelled\", r.total_material_cost AS \"materialCost\", r.computed_hpp AS \"unitHpp\", r.yield_pct AS \"yieldPct\", "
                + "(SELECT COALESCE(SUM(ri.quantity), 0) FROM production_run_items ri WHERE ri.production_run_id = r.id AND ri.item_id = :item AND "
                + MAIN_OUTPUT + ") AS quantity FROM production_runs r WHERE r.production_order_id = :id ORDER BY r.date, r.run_number",
                map("id", id, "item", o.get("itemId")));
        BigDecimal materialCost = BigDecimal.ZERO;
        BigDecimal hppTotal = BigDecimal.ZERO;
        BigDecimal hppQty = BigDecimal.ZERO;
        for (Map<String, Object> r : runs) {
            BigDecimal q = num(r.get("quantity"));
            r.put("quantity", qty(q));
            if (!Boolean.TRUE.equals(r.get("isCancelled"))) {
                materialCost = materialCost.add(num(r.get("materialCost")));
                if (r.get("unitHpp") != null && q.signum() > 0) {
                    hppTotal = hppTotal.add(num(r.get("unitHpp")).multiply(q, MC));
                    hppQty = hppQty.add(q);
                }
            }
        }
        List<Map<String, Object>> openDrafts = openDrafts(id, (String) o.get("itemId"));
        BigDecimal planned = num(o.get("plannedQty"));
        BigDecimal produced = num(o.get("producedQty"));
        BigDecimal inDrafts = openDrafts.stream().map(d -> num(d.get("quantity"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal standardCost = lines.stream().filter(l -> "Input".equals(l.get("lineType")))
                .map(l -> num(l.get("standardCost"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        o.put("lines", lines);
        o.put("runs", runs);
        List<Map<String, Object>> operations = routing.operationsOf(id);
        o.put("operations", operations);
        o.put("routing", routing.summaryOf(id, operations));
        o.put("drafts", openDrafts);
        o.put("requisitions", jdbc.queryForList("SELECT pr.id, pr.pr_number AS \"prNumber\", pr.status, " + day("pr.date") + " AS \"date\" "
                + "FROM production_order_requisitions x JOIN purchase_requisitions pr ON pr.id = x.requisition_id WHERE x.production_order_id = :id "
                + "ORDER BY x.created_at", map("id", id)));
        o.put("summary", map(
                "plannedQty", qty(planned),
                "producedQty", qty(produced),
                "inDraftQty", qty(inDrafts),
                "remainingQty", qty(planned.subtract(produced).max(BigDecimal.ZERO)),
                "suggestedRunQty", qty(planned.subtract(produced).subtract(inDrafts).max(BigDecimal.ZERO)),
                "actualMaterialCost", materialCost.setScale(2, RoundingMode.HALF_UP),
                "standardMaterialCost", standardCost.setScale(2, RoundingMode.HALF_UP),
                "averageUnitHpp", hppQty.signum() > 0 ? hppTotal.divide(hppQty, 2, RoundingMode.HALF_UP) : null,
                "shortageLines", lines.stream().filter(l -> "Input".equals(l.get("lineType")) && num(l.get("shortage")).signum() > 0).count(),
                "bomUnitCost", boms.header((String) o.get("bomId")).get("unitCost")));
        return o;
    }

    // ───────────────────────────── tulis ─────────────────────────────

    private Map<String, Object> lockOrder(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, status, order_number, item_id FROM production_orders WHERE id = :id FOR UPDATE",
                map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Perintah produksi tidak ditemukan.");
        }
        return rows.get(0);
    }

    private void requireStatus(Map<String, Object> o, String action, String... allowed) {
        String status = (String) o.get("status");
        for (String s : allowed) {
            if (s.equals(status)) {
                return;
            }
        }
        throw ErpException.business(o.get("order_number") + " berstatus " + ErpProductionOrderLink.statusLabel(status) + "; tidak bisa " + action + ".");
    }

    /** Validasi referensi form & BOM yang dipakai. */
    private Map<String, Object> validate(OrderInput b) {
        List<Map<String, Object>> item = jdbc.queryForList("SELECT is_active FROM inventory_items WHERE id = :id", map("id", b.itemId()));
        if (item.isEmpty() || !Boolean.TRUE.equals(item.get(0).get("is_active"))) {
            throw ErpException.business("Produk tidak ditemukan atau tidak aktif.");
        }
        Integer wh = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM warehouses WHERE id = :id AND is_active = TRUE", map("id", b.warehouseId()),
                Integer.class);
        if (wh == null || wh == 0) {
            throw ErpException.business("Gudang produksi tidak ditemukan atau tidak aktif.");
        }
        if (MfgSql.has(b.salesOrderId())) {
            Integer so = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM sales_orders WHERE id = :id AND status <> 'Cancelled'",
                    map("id", b.salesOrderId()), Integer.class);
            if (so == null || so == 0) {
                throw ErpException.business("Sales order acuan tidak ditemukan atau sudah batal.");
            }
        }
        return boms.resolve(b.itemId(), b.bomId());
    }

    private void writeLines(String orderId, String bomId, BigDecimal plannedQty) {
        jdbc.update("DELETE FROM production_order_lines WHERE production_order_id = :id", map("id", orderId));
        int n = 1;
        for (Requirement r : boms.explode(bomId, plannedQty)) {
            jdbc.update("INSERT INTO production_order_lines (id, production_order_id, line_no, line_type, item_id, required_qty, scrap_pct, unit_value, notes) "
                    + "VALUES (:id, :o, :no, :type, :item, :q, :scrap, :value, :notes)",
                    map("id", UUID.randomUUID().toString(), "o", orderId, "no", n++, "type", r.lineType(), "item", r.itemId(), "q", r.requiredQty(),
                            "scrap", r.scrapPct(), "value", r.unitValue(), "notes", r.notes()));
        }
    }

    /** POST /production-orders — Draft dengan kebutuhan dari BOM (default produk bila BOM tidak dipilih). */
    @ErpTx
    public Map<String, Object> create(OrderInput b, String userId) {
        Map<String, Object> bom = validate(b);
        LocalDate date = MfgSql.date(b.date(), "Tanggal");
        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("SPK", ErpDates.utcStartOfDay(date), "production_orders", "order_number");
        BigDecimal planned = b.plannedQty().setScale(3, RoundingMode.HALF_UP);
        jdbc.update("INSERT INTO production_orders (id, order_number, date, item_id, bom_id, planned_qty, warehouse_id, planned_start, planned_end, "
                + "sales_order_id, status, notes, created_by_id, updated_by_id, created_at, updated_at) VALUES (:id, :no, CAST(:date AS date), :item, :bom, "
                + ":qty, :wh, CAST(:ps AS date), CAST(:pe AS date), :so, 'Draft', :notes, :uid, :uid, " + MfgSql.NOW_UTC + ", " + MfgSql.NOW_UTC + ")",
                map("id", id, "no", number, "date", date.toString(), "item", b.itemId(), "bom", bom.get("id"), "qty", planned, "wh", b.warehouseId(),
                        "ps", MfgSql.text(MfgSql.optionalDate(b.plannedStart(), "Rencana mulai")),
                        "pe", MfgSql.text(MfgSql.optionalDate(b.plannedEnd(), "Rencana selesai")), "so", blankToNull(b.salesOrderId()),
                        "notes", blankToNull(b.notes()), "uid", userId));
        writeLines(id, (String) bom.get("id"), planned);
        routing.regenerate(id);
        log.info("Production order {} created item={} qty={} bom={}", number, b.itemId(), planned, bom.get("bomNumber"));
        return get(id);
    }

    /** PUT /production-orders/:id — Draft: semua field (kebutuhan dihitung ulang); Released/InProgress: tanggal & catatan saja. */
    @ErpTx
    public Map<String, Object> update(String id, OrderInput b, String userId) {
        Map<String, Object> o = lockOrder(id);
        String status = (String) o.get("status");
        if (MfgSql.DRAFT.equals(status)) {
            Map<String, Object> bom = validate(b);
            BigDecimal planned = b.plannedQty().setScale(3, RoundingMode.HALF_UP);
            jdbc.update("UPDATE production_orders SET date = CAST(:date AS date), item_id = :item, bom_id = :bom, planned_qty = :qty, warehouse_id = :wh, "
                    + "planned_start = CAST(:ps AS date), planned_end = CAST(:pe AS date), sales_order_id = :so, notes = :notes, updated_by_id = :uid, "
                    + "updated_at = " + MfgSql.NOW_UTC + " WHERE id = :id",
                    map("id", id, "date", MfgSql.date(b.date(), "Tanggal").toString(), "item", b.itemId(), "bom", bom.get("id"), "qty", planned,
                            "wh", b.warehouseId(), "ps", MfgSql.text(MfgSql.optionalDate(b.plannedStart(), "Rencana mulai")),
                            "pe", MfgSql.text(MfgSql.optionalDate(b.plannedEnd(), "Rencana selesai")), "so", blankToNull(b.salesOrderId()),
                            "notes", blankToNull(b.notes()), "uid", userId));
            writeLines(id, (String) bom.get("id"), planned);
            routing.regenerate(id);
        } else if (MfgSql.RELEASED.equals(status) || MfgSql.IN_PROGRESS.equals(status)) {
            jdbc.update("UPDATE production_orders SET planned_start = CAST(:ps AS date), planned_end = CAST(:pe AS date), notes = :notes, "
                    + "updated_by_id = :uid, updated_at = " + MfgSql.NOW_UTC + " WHERE id = :id",
                    map("id", id, "ps", MfgSql.text(MfgSql.optionalDate(b.plannedStart(), "Rencana mulai")),
                            "pe", MfgSql.text(MfgSql.optionalDate(b.plannedEnd(), "Rencana selesai")), "notes", blankToNull(b.notes()), "uid", userId));
            routing.schedule(id);
        } else {
            requireStatus(o, "diubah", MfgSql.DRAFT, MfgSql.RELEASED, MfgSql.IN_PROGRESS);
        }
        return get(id);
    }

    /** DELETE /production-orders/:id — hanya Draft. */
    @ErpTx
    public void delete(String id) {
        Map<String, Object> o = lockOrder(id);
        requireStatus(o, "dihapus (batalkan saja)", MfgSql.DRAFT);
        jdbc.update("DELETE FROM production_orders WHERE id = :id", map("id", id));
    }

    /** POST /production-orders/:id/release — kebutuhan bahan dibekukan; SPK siap dikerjakan. */
    @ErpTx
    public Map<String, Object> release(String id, String userId) {
        Map<String, Object> o = lockOrder(id);
        requireStatus(o, "dirilis", MfgSql.DRAFT);
        Integer lines = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM production_order_lines WHERE production_order_id = :id AND line_type = 'Input'",
                map("id", id), Integer.class);
        if (lines == null || lines == 0) {
            throw ErpException.business("SPK belum punya kebutuhan bahan. Periksa BOM-nya.");
        }
        jdbc.update("UPDATE production_orders SET status = 'Released', released_at = " + MfgSql.NOW_UTC + ", released_by_id = :uid, updated_by_id = :uid, "
                + "updated_at = " + MfgSql.NOW_UTC + " WHERE id = :id", map("id", id, "uid", userId));
        log.info("Production order {} released", o.get("order_number"));
        return get(id);
    }

    private void assertNoOpenDrafts(String id, String action) {
        List<String> open = jdbc.queryForList("SELECT draft_number FROM production_run_drafts WHERE payload->>'productionOrderId' = :id "
                + "AND status IN ('Draft', 'PendingApproval') ORDER BY created_at", map("id", id), String.class);
        if (!open.isEmpty()) {
            throw ErpException.business("Masih ada draft data produksi " + String.join(", ", open) + " untuk SPK ini. Posting atau buang draftnya "
                    + "sebelum " + action + ".");
        }
    }

    /** POST /production-orders/:id/cancel — Draft/Released tanpa data produksi aktif. */
    @ErpTx
    public Map<String, Object> cancel(String id, String reason, String userId) {
        Map<String, Object> o = lockOrder(id);
        requireStatus(o, "dibatalkan (data produksinya sudah berjalan; selesaikan SPK atau batalkan data produksinya dulu)",
                MfgSql.DRAFT, MfgSql.RELEASED);
        if (!MfgSql.has(reason) || reason.trim().length() < 3) {
            throw ErpException.business("Alasan pembatalan wajib diisi.");
        }
        assertNoOpenDrafts(id, "membatalkan");
        jdbc.update("UPDATE production_orders SET status = 'Cancelled', cancel_reason = :reason, cancelled_at = " + MfgSql.NOW_UTC + ", "
                + "cancelled_by_id = :uid, updated_by_id = :uid, updated_at = " + MfgSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "reason", reason.trim(), "uid", userId));
        return get(id);
    }

    /** POST /production-orders/:id/complete — tutup SPK berjalan; hasil kurang dari rencana wajib catatan. */
    @ErpTx
    public Map<String, Object> complete(String id, String note, String userId) {
        Map<String, Object> o = lockOrder(id);
        requireStatus(o, "diselesaikan (belum ada data produksi terposting)", MfgSql.IN_PROGRESS);
        assertNoOpenDrafts(id, "menyelesaikan SPK");
        Map<String, Object> h = header(id);
        if (num(h.get("producedQty")).compareTo(num(h.get("plannedQty"))) < 0 && (!MfgSql.has(note) || note.trim().length() < 3)) {
            throw ErpException.business("Hasil " + h.get("producedQty") + " " + h.get("unit") + " masih kurang dari rencana " + h.get("plannedQty")
                    + ". Isi catatan penyelesaian (alasan ditutup).");
        }
        jdbc.update("UPDATE production_orders SET status = 'Completed', completion_note = :note, completed_at = " + MfgSql.NOW_UTC + ", "
                + "completed_by_id = :uid, updated_by_id = :uid, updated_at = " + MfgSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "note", blankToNull(note), "uid", userId));
        log.info("Production order {} completed produced={} planned={}", o.get("order_number"), h.get("producedQty"), h.get("plannedQty"));
        return get(id);
    }

    /** POST /production-orders/:id/reopen — Completed → Released/InProgress (mengikuti data produksi aktif). */
    @ErpTx
    public Map<String, Object> reopen(String id, String userId) {
        Map<String, Object> o = lockOrder(id);
        requireStatus(o, "dibuka kembali", MfgSql.COMPLETED);
        jdbc.update("UPDATE production_orders SET status = 'Released', completed_at = NULL, completed_by_id = NULL, updated_by_id = :uid, "
                + "updated_at = " + MfgSql.NOW_UTC + " WHERE id = :id", map("id", id, "uid", userId));
        link.refreshStatus(id);
        return get(id);
    }

    /**
     * POST /production-orders/:id/runs — draft data produksi untuk {@code quantity}: bahan & produk samping proporsional
     * terhadap rencana, proses dari BOM, gudang produksi SPK. Draft diperiksa & diposting lewat alur draft produksi.
     */
    @ErpTx
    public Map<String, Object> createRunDraft(String id, RunInput in, String userId) {
        Map<String, Object> o = lockOrder(id);
        requireStatus(o, "dikerjakan (rilis dulu atau buka kembali)", MfgSql.RELEASED, MfgSql.IN_PROGRESS);
        Map<String, Object> h = header(id);
        BigDecimal planned = num(h.get("plannedQty"));
        BigDecimal ratio = in.quantity().divide(planned, MC);
        List<Map<String, Object>> inputs = new ArrayList<>();
        List<Map<String, Object>> outputs = new ArrayList<>();
        outputs.add(map("itemId", h.get("itemId"), "quantity", in.quantity().setScale(3, RoundingMode.HALF_UP), "unitPrice", null, "isByProduct", false));
        for (Map<String, Object> l : jdbc.queryForList("SELECT line_type, item_id, required_qty, unit_value FROM production_order_lines "
                + "WHERE production_order_id = :id ORDER BY CASE line_type WHEN 'Input' THEN 0 ELSE 1 END, line_no", map("id", id))) {
            BigDecimal q = num(l.get("required_qty")).multiply(ratio, MC).setScale(3, RoundingMode.HALF_UP);
            if (q.signum() <= 0) {
                continue;
            }
            if ("Input".equals(l.get("line_type"))) {
                inputs.add(map("itemId", l.get("item_id"), "quantity", q));
            } else {
                outputs.add(map("itemId", l.get("item_id"), "quantity", q, "unitPrice", l.get("unit_value") == null ? BigDecimal.ZERO
                        : num(l.get("unit_value")), "isByProduct", true));
            }
        }
        if (inputs.isEmpty()) {
            throw ErpException.business("Kuantitas terlalu kecil: kebutuhan bahan terbulatkan menjadi 0.");
        }
        String date = in.date() == null || in.date().isBlank() ? today() : MfgSql.date(in.date(), "Tanggal").toString();
        Map<String, Object> payload = map(
                "date", date,
                "warehouseId", h.get("warehouseId"),
                "notes", "Perintah produksi " + h.get("orderNumber"),
                "referenceNumber", h.get("orderNumber"),
                "productionOrderId", id,
                "inputs", inputs,
                "outputs", outputs,
                "costs", List.of(),
                "processIds", boms.processIdsOf((String) h.get("bomId")),
                "allowNegativeStock", false);
        JsonNode raw = ErpJson.tree(payload);
        ProductionRunRequest body = parser.parseProductionRun(raw);
        Map<String, Object> created = drafts.createDraft(body, raw, userId);
        log.info("Production order {} run draft qty={}", h.get("orderNumber"), in.quantity());
        return created;
    }

    /**
     * POST /production-orders/:id/sub-orders — SPK Draft untuk kekurangan bahan setengah jadi (punya BOM default aktif),
     * di gudang yang sama dan ditargetkan selesai sebelum SPK induk mulai.
     */
    @ErpTx
    public Map<String, Object> createSubOrders(String id, boolean includeOtherOrders, String userId) {
        Map<String, Object> o = get(id);
        requireStatus(lockOrder(id), "dibuatkan SPK komponen", MfgSql.DRAFT, MfgSql.RELEASED, MfgSql.IN_PROGRESS);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = (List<Map<String, Object>>) o.get("lines");
        String today = today();
        String start = (String) o.get("plannedStart");
        String due = start != null && start.compareTo(today) >= 0 ? start : null;
        List<Map<String, Object>> created = new ArrayList<>();
        for (Map<String, Object> l : lines) {
            if (!"Input".equals(l.get("lineType")) || !Boolean.TRUE.equals(l.get("manufactured"))) {
                continue;
            }
            BigDecimal shortage = num(l.get(includeOtherOrders ? "shortageAll" : "shortage"));
            if (shortage.signum() <= 0) {
                continue;
            }
            Map<String, Object> sub = create(new OrderInput(today, (String) l.get("itemId"), null, shortage, (String) o.get("warehouseId"), null, due,
                    (String) o.get("salesOrderId"), "Komponen untuk " + o.get("orderNumber")), userId);
            created.add(map("id", sub.get("id"), "orderNumber", sub.get("orderNumber"), "itemName", sub.get("itemName"),
                    "plannedQty", sub.get("plannedQty"), "unit", sub.get("unit")));
        }
        if (created.isEmpty()) {
            throw ErpException.business("Tidak ada kekurangan bahan setengah jadi (ber-BOM) untuk " + o.get("orderNumber") + ".");
        }
        log.info("Production order {} -> {} component orders", o.get("orderNumber"), created.size());
        return map("orders", created);
    }

    /**
     * POST /production-orders/:id/requisition — SPP (Draft) dari kekurangan bahan beli (tanpa BOM) di gudang produksi;
     * opsional ikut menghitung sisa kebutuhan SPK terbuka lain.
     */
    @ErpTx
    public Map<String, Object> createRequisition(String id, boolean includeOtherOrders, String userId, boolean superAdmin) {
        Map<String, Object> o = get(id);
        requireStatus(lockOrder(id), "dibuatkan SPP", MfgSql.DRAFT, MfgSql.RELEASED, MfgSql.IN_PROGRESS);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = (List<Map<String, Object>>) o.get("lines");
        List<PrRequests.ItemInput> items = new ArrayList<>();
        for (Map<String, Object> l : lines) {
            // Bahan yang diproduksi sendiri (punya BOM default aktif) dibuat SPK komponen, bukan dibeli.
            if (!"Input".equals(l.get("lineType")) || Boolean.TRUE.equals(l.get("manufactured"))) {
                continue;
            }
            BigDecimal shortage = num(l.get(includeOtherOrders ? "shortageAll" : "shortage"));
            if (shortage.signum() > 0) {
                items.add(new PrRequests.ItemInput((String) l.get("itemId"), (String) l.get("itemName"), shortage, (String) l.get("unit"),
                        num(l.get("averageCost")).setScale(2, RoundingMode.HALF_UP), null, "Untuk " + o.get("orderNumber")));
            }
        }
        if (items.isEmpty()) {
            throw ErpException.business("Tidak ada kekurangan bahan beli untuk " + o.get("orderNumber") + " di gudang produksinya.");
        }
        String today = today();
        String start = (String) o.get("plannedStart");
        String neededBy = start != null && start.compareTo(today) >= 0 ? start : null;
        Map<String, Object> pr = requisitions.create(new PrRequests.RequisitionInput(today, "Produksi", neededBy, (String) o.get("warehouseId"),
                "Bahan " + o.get("orderNumber") + " — " + o.get("itemName") + " " + o.get("plannedQty") + " " + o.get("unit"), null, items),
                userId, false, superAdmin);
        jdbc.update("INSERT INTO production_order_requisitions (production_order_id, requisition_id) VALUES (:o, :r)", map("o", id, "r", pr.get("id")));
        log.info("Production order {} -> requisition {} ({} lines)", o.get("orderNumber"), pr.get("prNumber"), items.size());
        return pr;
    }
}
