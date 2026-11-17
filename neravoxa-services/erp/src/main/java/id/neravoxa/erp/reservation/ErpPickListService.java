package id.neravoxa.erp.reservation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.fulfillment.ErpSalesOrderService;
import id.neravoxa.erp.lotbin.ErpLotBinAllocationService;
import id.neravoxa.erp.lotbin.ErpLotBinMasterService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.reservation.RsSql.EPS;
import static id.neravoxa.erp.reservation.RsSql.blankToNull;
import static id.neravoxa.erp.reservation.RsSql.day;
import static id.neravoxa.erp.reservation.RsSql.has;
import static id.neravoxa.erp.reservation.RsSql.iso;
import static id.neravoxa.erp.reservation.RsSql.map;
import static id.neravoxa.erp.reservation.RsSql.num;
import static id.neravoxa.erp.reservation.RsSql.qty;

/**
 * Pick list (daftar ambil gudang) dari Sales Order.
 *
 * <pre>
 *   Open      : dibuat dari sisa baris barang SO di satu gudang; tiap baris membawa saran lokasi (rak/lot FEFO) bila
 *               Lot &amp; Rak aktif. Satu pick list aktif per SO × gudang.
 *   Picked    : kuantitas terambil dikonfirmasi (0 … kuantitas daftar).
 *   Delivered : Surat Jalan dibuat dari kuantitas terambil (generate-do SO biasa: stok keluar, qty terkirim SO).
 *   Cancelled : dibatalkan sebelum menjadi Surat Jalan.
 * </pre>
 */
@Service
public class ErpPickListService {

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final ErpSalesOrderService salesOrders;
    private final ErpLotBinMasterService lotBinMaster;
    private final ErpLotBinAllocationService lotBin;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpPickListService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers,
                              @Lazy ErpSalesOrderService salesOrders, ErpLotBinMasterService lotBinMaster, ErpLotBinAllocationService lotBin) {
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.salesOrders = salesOrders;
        this.lotBinMaster = lotBinMaster;
        this.lotBin = lotBin;
    }

    private static final String COLUMNS = "pl.id, pl.pick_number AS \"pickNumber\", " + day("pl.date") + " AS date, pl.status, pl.warehouse_id AS \"warehouseId\", "
            + "w.name AS \"warehouseName\", pl.sales_order_id AS \"salesOrderId\", so.so_number AS \"soNumber\", p.name AS \"customerName\", pl.notes, "
            + "pl.delivery_order_id AS \"deliveryOrderId\", d.do_number AS \"doNumber\", d.status AS \"doStatus\", " + iso("pl.picked_at") + " AS \"pickedAt\", "
            + "pu.full_name AS \"pickedByName\", pl.cancel_reason AS \"cancelReason\", " + iso("pl.created_at") + " AS \"createdAt\", cu.full_name AS \"createdByName\", "
            + "(SELECT CAST(count(*) AS int) FROM pick_list_lines x WHERE x.pick_list_id = pl.id) AS \"lineCount\"";
    private static final String FROM = " FROM pick_lists pl JOIN warehouses w ON w.id = pl.warehouse_id JOIN sales_orders so ON so.id = pl.sales_order_id "
            + "JOIN parties p ON p.id = so.party_id LEFT JOIN delivery_orders d ON d.id = pl.delivery_order_id LEFT JOIN users pu ON pu.id = pl.picked_by_id "
            + "LEFT JOIN users cu ON cu.id = pl.created_by_id";

    /** GET /pick-lists (?status, warehouseId, salesOrderId, search). */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 25, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String status = ListQuery.str(query, "status");
        if ("active".equals(status)) {
            where.append(" AND pl.status IN ('Open', 'Picked')");
        } else if (status != null) {
            where.append(" AND pl.status = :status");
            p.put("status", status);
        }
        for (String[] f : new String[][]{{"warehouseId", "pl.warehouse_id"}, {"salesOrderId", "pl.sales_order_id"}}) {
            String v = ListQuery.str(query, f[0]);
            if (v != null) {
                where.append(" AND ").append(f[1]).append(" = :").append(f[0]);
                p.put(f[0], v);
            }
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (pl.pick_number ILIKE :like OR so.so_number ILIKE :like OR p.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where + " ORDER BY pl.date DESC, pl.pick_number DESC LIMIT :limit OFFSET :offset", p);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** GET /pick-lists/:id — beserta baris, sisa SO, reservasi terbuka, dan saran lokasi. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE pl.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Pick list tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        List<Map<String, Object>> lines = jdbc.queryForList("SELECT l.id, l.line_no AS \"lineNo\", l.sales_order_item_id AS \"salesOrderItemId\", l.item_id AS \"itemId\", "
                + "i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, l.quantity, l.picked_qty AS \"pickedQty\", l.location_hint AS \"locationHint\", "
                + "GREATEST(0, soi.quantity - soi.delivered_qty) AS \"soRemaining\", COALESCE((SELECT SUM(o.open_qty) FROM stock_reservation_open o "
                + "WHERE o.source_line_id = l.sales_order_item_id AND o.warehouse_id = :w), 0) AS \"reservedQty\" FROM pick_list_lines l "
                + "JOIN inventory_items i ON i.id = l.item_id JOIN sales_order_items soi ON soi.id = l.sales_order_item_id WHERE l.pick_list_id = :id "
                + "ORDER BY l.line_no", map("id", id, "w", r.get("warehouseId")));
        lines.forEach(l -> {
            l.put("quantity", qty(l.get("quantity")));
            l.put("pickedQty", l.get("pickedQty") == null ? null : qty(l.get("pickedQty")));
            l.put("soRemaining", qty(l.get("soRemaining")));
            l.put("reservedQty", qty(l.get("reservedQty")));
        });
        r.put("lines", lines);
        return r;
    }

    private Map<String, Object> header(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, status, sales_order_id, warehouse_id, pick_number FROM pick_lists WHERE id = :id FOR UPDATE",
                map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Pick list tidak ditemukan.");
        }
        return rows.get(0);
    }

    /** Saran lokasi FEFO: "A-01 · L-001 (60), A-02 (40)" sebanyak kuantitas; null bila Lot &amp; Rak nonaktif / tanpa saldo rak. */
    String locationHint(String itemId, String warehouseId, BigDecimal quantity) {
        if (!lotBinMaster.settingsRef().enabled()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        BigDecimal left = quantity;
        for (Map<String, Object> a : lotBin.available(itemId, warehouseId)) {
            if (left.compareTo(EPS) <= 0) {
                break;
            }
            BigDecimal take = num(a.get("quantity")).min(left);
            String where = a.get("binCode") == null ? "Tanpa rak" : (String) a.get("binCode");
            if (a.get("lotNumber") != null) {
                where += " · " + a.get("lotNumber");
            }
            parts.add(where + " (" + qty(take).toPlainString() + ")");
            left = left.subtract(take);
        }
        return parts.isEmpty() ? null : String.join(", ", parts);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CreateInput(String salesOrderId, String warehouseId, String date, String notes) {
        public static CreateInput parse(JsonNode raw) {
            CreateInput b = RsSql.bind(raw, CreateInput.class);
            if (!has(b.salesOrderId())) {
                throw ErpException.business("Sales Order wajib dipilih.");
            }
            if (!has(b.warehouseId())) {
                throw ErpException.business("Gudang wajib dipilih.");
            }
            return b;
        }
    }

    /** POST /pick-lists — dari sisa baris barang Sales Order yang belum dikirim. */
    @ErpTx
    public Map<String, Object> create(CreateInput b, String userId) {
        List<Map<String, Object>> so = jdbc.queryForList("SELECT so_number, status FROM sales_orders WHERE id = :id", map("id", b.salesOrderId()));
        if (so.isEmpty()) {
            throw ErpException.notFound("Sales Order tidak ditemukan.");
        }
        String status = (String) so.get(0).get("status");
        if (!"Submitted".equals(status) && !"PartiallyDelivered".equals(status)) {
            throw ErpException.business("Pick list hanya untuk Sales Order yang sudah diajukan dan belum terkirim penuh.");
        }
        Integer wh = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM warehouses WHERE id = :w AND is_active = TRUE", map("w", b.warehouseId()), Integer.class);
        if (wh == null || wh == 0) {
            throw ErpException.business("Gudang tidak ditemukan atau tidak aktif.");
        }
        List<Map<String, Object>> active = jdbc.queryForList("SELECT pick_number FROM pick_lists WHERE sales_order_id = :so AND warehouse_id = :w "
                + "AND status IN ('Open', 'Picked')", map("so", b.salesOrderId(), "w", b.warehouseId()));
        if (!active.isEmpty()) {
            throw ErpException.business("Masih ada pick list aktif " + active.get(0).get("pick_number") + " untuk Sales Order ini di gudang tersebut. "
                    + "Selesaikan atau batalkan dulu.");
        }
        em.flush();
        List<Map<String, Object>> lines = jdbc.queryForList("SELECT soi.id, soi.inventory_item_id, GREATEST(0, soi.quantity - soi.delivered_qty) AS remaining "
                + "FROM sales_order_items soi WHERE soi.sales_order_id = :id AND soi.inventory_item_id IS NOT NULL AND COALESCE(soi.item_type, 'product') <> 'service' "
                + "AND soi.quantity - soi.delivered_qty > 0.0005 ORDER BY soi.created_at, soi.id", map("id", b.salesOrderId()));
        if (lines.isEmpty()) {
            throw ErpException.business("Semua barang di Sales Order ini sudah terkirim.");
        }
        LocalDate date = has(b.date()) ? RsSql.date(b.date(), "Tanggal") : ErpDates.businessToday();
        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("PL", ErpDates.utcStartOfDay(date), "pick_lists", "pick_number");
        jdbc.update("INSERT INTO pick_lists (id, pick_number, date, warehouse_id, sales_order_id, status, notes, created_by_id, created_at, updated_at) "
                + "VALUES (:id, :n, CAST(:d AS date), :w, :so, 'Open', :notes, :uid, " + RsSql.NOW_UTC + ", " + RsSql.NOW_UTC + ")",
                map("id", id, "n", number, "d", date.toString(), "w", b.warehouseId(), "so", b.salesOrderId(), "notes", blankToNull(b.notes()), "uid", userId));
        int no = 1;
        for (Map<String, Object> l : lines) {
            BigDecimal q = num(l.get("remaining"));
            String item = (String) l.get("inventory_item_id");
            jdbc.update("INSERT INTO pick_list_lines (id, pick_list_id, line_no, sales_order_item_id, item_id, quantity, location_hint) "
                    + "VALUES (:id, :pl, :no, :soi, :i, :q, :hint)", map("id", UUID.randomUUID().toString(), "pl", id, "no", no++, "soi", l.get("id"),
                    "i", item, "q", q, "hint", locationHint(item, b.warehouseId(), q)));
        }
        return get(id);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PickedLine(String id, BigDecimal pickedQty) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PickedInput(List<PickedLine> lines) {
        public static PickedInput parse(JsonNode raw) {
            PickedInput b = RsSql.bind(raw, PickedInput.class);
            if (b.lines() == null || b.lines().isEmpty()) {
                throw ErpException.business("Isi kuantitas terambil.");
            }
            for (PickedLine l : b.lines()) {
                if (l == null || !has(l.id()) || l.pickedQty() == null || l.pickedQty().signum() < 0) {
                    throw ErpException.business("Kuantitas terambil tidak boleh kosong atau negatif.");
                }
            }
            return b;
        }
    }

    /** PUT /pick-lists/:id/picked — konfirmasi kuantitas terambil (Open/Picked → Picked). */
    @ErpTx
    public Map<String, Object> picked(String id, PickedInput b, String userId) {
        Map<String, Object> h = header(id);
        String status = (String) h.get("status");
        if (!"Open".equals(status) && !"Picked".equals(status)) {
            throw ErpException.business("Pick list yang sudah menjadi Surat Jalan atau dibatalkan tidak bisa diubah.");
        }
        Map<String, BigDecimal> limits = new HashMap<>();
        jdbc.queryForList("SELECT id, quantity FROM pick_list_lines WHERE pick_list_id = :id", map("id", id))
                .forEach(r -> limits.put((String) r.get("id"), num(r.get("quantity"))));
        BigDecimal total = BigDecimal.ZERO;
        for (PickedLine l : b.lines()) {
            BigDecimal max = limits.get(l.id());
            if (max == null) {
                throw ErpException.business("Baris tidak ada di pick list ini.");
            }
            if (l.pickedQty().subtract(max).compareTo(EPS) > 0) {
                throw ErpException.business("Kuantitas terambil melebihi kuantitas pick list (" + qty(max).toPlainString() + ").");
            }
            total = total.add(l.pickedQty());
            jdbc.update("UPDATE pick_list_lines SET picked_qty = :q WHERE id = :id", map("q", l.pickedQty(), "id", l.id()));
        }
        if (total.compareTo(EPS) <= 0) {
            throw ErpException.business("Belum ada barang yang terambil.");
        }
        jdbc.update("UPDATE pick_lists SET status = 'Picked', picked_at = " + RsSql.NOW_UTC + ", picked_by_id = :uid, updated_at = " + RsSql.NOW_UTC
                + " WHERE id = :id", map("id", id, "uid", userId));
        return get(id);
    }

    /** POST /pick-lists/:id/reopen — Picked → Open (perbaiki kuantitas terambil). */
    @ErpTx
    public Map<String, Object> reopen(String id) {
        Map<String, Object> h = header(id);
        if (!"Picked".equals(h.get("status"))) {
            throw ErpException.business("Hanya pick list berstatus Terambil yang bisa dibuka kembali.");
        }
        jdbc.update("UPDATE pick_lists SET status = 'Open', picked_at = NULL, picked_by_id = NULL, updated_at = " + RsSql.NOW_UTC + " WHERE id = :id",
                map("id", id));
        return get(id);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DeliverInput(String date, String nomorMobil, String driverName, String recipientName, String notes) {
    }

    /** POST /pick-lists/:id/deliver — buat Surat Jalan dari kuantitas terambil (generate-do Sales Order). */
    @ErpTx(timeout = 30)
    public Map<String, Object> deliver(String id, DeliverInput b, String userId, boolean canBypassNegativeStock) {
        Map<String, Object> h = header(id);
        if (!"Picked".equals(h.get("status"))) {
            throw ErpException.business("Konfirmasi kuantitas terambil dulu sebelum membuat Surat Jalan.");
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> l : jdbc.queryForList("SELECT sales_order_item_id, picked_qty FROM pick_list_lines WHERE pick_list_id = :id AND picked_qty > 0 "
                + "ORDER BY line_no", map("id", id))) {
            items.add(map("salesOrderItemId", l.get("sales_order_item_id"), "quantity", num(l.get("picked_qty")), "warehouseId", h.get("warehouse_id")));
        }
        String pickNumber = (String) h.get("pick_number");
        LocalDate date = b != null && has(b.date()) ? RsSql.date(b.date(), "Tanggal") : ErpDates.businessToday();
        Map<String, Object> payload = map("date", date.toString(), "nomorMobil", b == null ? null : blankToNull(b.nomorMobil()),
                "driverName", b == null ? null : blankToNull(b.driverName()), "recipientName", b == null ? null : blankToNull(b.recipientName()),
                "notes", b != null && has(b.notes()) ? b.notes().trim() : "Dari pick list " + pickNumber, "allowNegativeStock", false, "items", items);
        ObjectNode d = salesOrders.generateDeliveryOrder((String) h.get("sales_order_id"), ErpJson.tree(payload), userId, canBypassNegativeStock);
        jdbc.update("UPDATE pick_lists SET status = 'Delivered', delivery_order_id = :d, updated_at = " + RsSql.NOW_UTC + " WHERE id = :id",
                map("d", d.path("id").asText(), "id", id));
        Map<String, Object> out = get(id);
        out.put("deliveryOrder", map("id", d.path("id").asText(), "doNumber", d.path("doNumber").asText()));
        return out;
    }

    /** POST /pick-lists/:id/cancel. */
    @ErpTx
    public Map<String, Object> cancel(String id, String reason) {
        Map<String, Object> h = header(id);
        String status = (String) h.get("status");
        if (!"Open".equals(status) && !"Picked".equals(status)) {
            throw ErpException.business("Pick list yang sudah menjadi Surat Jalan atau dibatalkan tidak bisa dibatalkan.");
        }
        if (!has(reason) || reason.trim().length() < 3) {
            throw ErpException.business("Alasan pembatalan wajib diisi.");
        }
        jdbc.update("UPDATE pick_lists SET status = 'Cancelled', cancel_reason = :r, cancelled_at = " + RsSql.NOW_UTC + ", updated_at = " + RsSql.NOW_UTC
                + " WHERE id = :id", map("r", reason.trim(), "id", id));
        return get(id);
    }
}
