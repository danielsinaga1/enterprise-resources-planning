package id.neravoxa.erp.reservation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.reservation.RsSql.EPS;
import static id.neravoxa.erp.reservation.RsSql.PO;
import static id.neravoxa.erp.reservation.RsSql.SO;
import static id.neravoxa.erp.reservation.RsSql.blankToNull;
import static id.neravoxa.erp.reservation.RsSql.has;
import static id.neravoxa.erp.reservation.RsSql.iso;
import static id.neravoxa.erp.reservation.RsSql.map;
import static id.neravoxa.erp.reservation.RsSql.num;
import static id.neravoxa.erp.reservation.RsSql.qty;

/**
 * Reservasi stok per baris Sales Order / baris bahan SPK × gudang.
 *
 * <pre>
 *   Terbuka   : min(kuantitas reservasi, sisa baris yang belum dikirim/dipakai) — view stock_reservation_open; otomatis
 *               0 bila SO/SPK selesai atau dibatalkan.
 *   Tersedia  : stok gudang − ditahan QC − reservasi terbuka dokumen lain.
 *   Penjagaan : saat fitur aktif, trigger database menolak barang keluar (Surat Jalan, pemakaian produksi, transfer,
 *               keluar manual) yang membuat stok gudang di bawah reservasi dokumen LAIN.
 * </pre>
 */
@Slf4j
@Service
public class ErpReservationService {

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpReservationService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ───────────────────────────── pengaturan ─────────────────────────────

    boolean enabled() {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT COALESCE((SELECT is_enabled FROM stock_reservation_settings WHERE id = 'default'), FALSE)",
                map(), Boolean.class));
    }

    @ErpTx(readOnly = true)
    public Map<String, Object> settings() {
        em.flush();
        Map<String, Object> agg = jdbc.queryForMap("SELECT CAST(count(*) AS int) AS n, COALESCE(SUM(open_qty), 0) AS q FROM stock_reservation_open "
                + "WHERE open_qty > 0", map());
        return map("isEnabled", enabled(), "activeReservations", agg.get("n"),
                "openPickLists", jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM pick_lists WHERE status IN ('Open', 'Picked')", map(), Integer.class));
    }

    @ErpTx
    public Map<String, Object> updateSettings(boolean enabled, String userId) {
        jdbc.update("UPDATE stock_reservation_settings SET is_enabled = :en, updated_by_id = :uid, updated_at = " + RsSql.NOW_UTC + " WHERE id = 'default'",
                map("en", enabled, "uid", userId));
        return settings();
    }

    // ───────────────────────────── ketersediaan ─────────────────────────────

    BigDecimal stock(String itemId, String warehouseId) {
        return num(jdbc.queryForObject("SELECT COALESCE((SELECT current_stock FROM inventory_stocks WHERE item_id = :i AND warehouse_id = :w), 0)",
                map("i", itemId, "w", warehouseId), BigDecimal.class));
    }

    BigDecimal qcHeld(String itemId, String warehouseId) {
        return num(jdbc.queryForObject("SELECT COALESCE(qc_held_qty(:i, :w), 0)", map("i", itemId, "w", warehouseId), BigDecimal.class));
    }

    /** Reservasi terbuka item × gudang selain milik baris sumber {@code exceptLineId} (null = semua). */
    BigDecimal reserved(String itemId, String warehouseId, String exceptLineId) {
        return num(jdbc.queryForObject("SELECT COALESCE(SUM(open_qty), 0) FROM stock_reservation_open WHERE item_id = :i AND warehouse_id = :w "
                + "AND (CAST(:x AS text) IS NULL OR source_line_id <> :x)", map("i", itemId, "w", warehouseId, "x", exceptLineId), BigDecimal.class));
    }

    private Map<String, Object> availabilityOf(String itemId, String warehouseId, String exceptLineId) {
        BigDecimal stock = stock(itemId, warehouseId);
        BigDecimal held = qcHeld(itemId, warehouseId);
        BigDecimal reserved = reserved(itemId, warehouseId, exceptLineId);
        return map("stock", qty(stock), "qcHeld", qty(held), "reserved", qty(reserved), "available", qty(stock.subtract(held).subtract(reserved)));
    }

    /** GET /stock-reservations/availability (?search, warehouseId, onlyReserved) — stok, ditahan QC, direservasi, tersedia per item × gudang. */
    @ErpTx(readOnly = true)
    public Map<String, Object> availability(Map<String, String> query) {
        em.flush();
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE (st.current_stock > 0.0005 OR rv.reserved > 0.0005)");
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (i.code ILIKE :like OR i.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        String wh = ListQuery.str(query, "warehouseId");
        if (wh != null) {
            where.append(" AND w.id = :wh");
            p.put("wh", wh);
        }
        if (ListQuery.bool(query, "onlyReserved")) {
            where.append(" AND rv.reserved > 0.0005");
        }
        String from = " FROM inventory_items i CROSS JOIN warehouses w LEFT JOIN inventory_stocks st ON st.item_id = i.id AND st.warehouse_id = w.id "
                + "LEFT JOIN LATERAL (SELECT COALESCE(SUM(o.open_qty), 0) AS reserved FROM stock_reservation_open o WHERE o.item_id = i.id "
                + "AND o.warehouse_id = w.id) rv ON TRUE";
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + from + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT i.id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, "
                + "w.id AS \"warehouseId\", w.name AS \"warehouseName\", COALESCE(st.current_stock, 0) AS stock, COALESCE(qc_held_qty(i.id, w.id), 0) AS held, "
                + "rv.reserved" + from + where + " ORDER BY rv.reserved DESC, i.name, w.name LIMIT :limit OFFSET :offset", p);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            BigDecimal stock = num(r.get("stock"));
            BigDecimal held = num(r.get("held"));
            BigDecimal reserved = num(r.get("reserved"));
            out.add(map("itemId", r.get("itemId"), "itemCode", r.get("itemCode"), "itemName", r.get("itemName"), "unit", r.get("unit"),
                    "warehouseId", r.get("warehouseId"), "warehouseName", r.get("warehouseName"), "stock", qty(stock), "qcHeld", qty(held),
                    "reserved", qty(reserved), "available", qty(stock.subtract(held).subtract(reserved))));
        }
        return ListQuery.result(out, total == null ? 0 : total, paging);
    }

    // ───────────────────────────── daftar reservasi ─────────────────────────────

    /** Nomor dokumen sumber & pihak terkait (alias reservasi {@code r}). */
    static final String SOURCE_NUMBER = "CASE r.source_type WHEN 'SalesOrder' THEN (SELECT so.so_number FROM sales_orders so WHERE so.id = r.source_id) "
            + "ELSE (SELECT po.order_number FROM production_orders po WHERE po.id = r.source_id) END";
    static final String SOURCE_PARTY = "CASE r.source_type WHEN 'SalesOrder' THEN (SELECT p.name FROM sales_orders so JOIN parties p ON p.id = so.party_id "
            + "WHERE so.id = r.source_id) ELSE (SELECT pi.name FROM production_orders po JOIN inventory_items pi ON pi.id = po.item_id WHERE po.id = r.source_id) END";

    private static final String COLUMNS = "r.id, r.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, r.warehouse_id AS \"warehouseId\", "
            + "w.name AS \"warehouseName\", r.source_type AS \"sourceType\", r.source_id AS \"sourceId\", r.source_line_id AS \"sourceLineId\", "
            + SOURCE_NUMBER + " AS \"sourceNumber\", " + SOURCE_PARTY + " AS \"sourceParty\", r.quantity, COALESCE(o.open_qty, 0) AS \"openQty\", r.notes, "
            + "r.is_released AS \"isReleased\", r.release_reason AS \"releaseReason\", " + iso("r.released_at") + " AS \"releasedAt\", "
            + iso("r.created_at") + " AS \"createdAt\", u.full_name AS \"createdByName\"";
    private static final String FROM = " FROM stock_reservations r JOIN inventory_items i ON i.id = r.item_id JOIN warehouses w ON w.id = r.warehouse_id "
            + "LEFT JOIN stock_reservation_open o ON o.id = r.id LEFT JOIN users u ON u.id = r.created_by_id";

    private static void shapeRow(Map<String, Object> r) {
        r.put("quantity", qty(r.get("quantity")));
        r.put("openQty", qty(r.get("openQty")));
        boolean released = Boolean.TRUE.equals(r.get("isReleased"));
        r.put("status", released ? "Released" : num(r.get("openQty")).compareTo(EPS) > 0 ? "Open" : "Fulfilled");
    }

    /** GET /stock-reservations (?status=open|all, itemId, warehouseId, sourceType, search). */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        em.flush();
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (!"all".equals(ListQuery.str(query, "status"))) {
            where.append(" AND r.is_released = FALSE AND o.open_qty > 0.0005");
        }
        for (String[] f : new String[][]{{"itemId", "r.item_id"}, {"warehouseId", "r.warehouse_id"}, {"sourceType", "r.source_type"}, {"sourceId", "r.source_id"}}) {
            String v = ListQuery.str(query, f[0]);
            if (v != null) {
                where.append(" AND ").append(f[1]).append(" = :").append(f[0]);
                p.put(f[0], v);
            }
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (i.code ILIKE :like OR i.name ILIKE :like OR (").append(SOURCE_NUMBER).append(") ILIKE :like OR (").append(SOURCE_PARTY)
                    .append(") ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where + " ORDER BY r.created_at DESC LIMIT :limit OFFSET :offset", p);
        rows.forEach(ErpReservationService::shapeRow);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    // ───────────────────────────── dokumen sumber ─────────────────────────────

    record SourceLine(String lineId, String itemId, String itemCode, String itemName, String unit, BigDecimal quantity, BigDecimal remaining) {
    }

    record Source(String type, String id, String number, String status, String party, String defaultWarehouseId, boolean reservable,
                  List<SourceLine> lines) {
    }

    Source loadSource(String type, String id) {
        if (SO.equals(type)) {
            List<Map<String, Object>> h = jdbc.queryForList("SELECT so.so_number, so.status, p.name FROM sales_orders so JOIN parties p ON p.id = so.party_id "
                    + "WHERE so.id = :id", map("id", id));
            if (h.isEmpty()) {
                throw ErpException.notFound("Sales Order tidak ditemukan.");
            }
            String status = (String) h.get(0).get("status");
            List<SourceLine> lines = new ArrayList<>();
            for (Map<String, Object> r : jdbc.queryForList("SELECT soi.id, soi.inventory_item_id, i.code, i.name, i.unit, soi.quantity, "
                    + "GREATEST(0, soi.quantity - soi.delivered_qty) AS remaining FROM sales_order_items soi JOIN inventory_items i ON i.id = soi.inventory_item_id "
                    + "WHERE soi.sales_order_id = :id AND COALESCE(soi.item_type, 'product') <> 'service' ORDER BY soi.created_at, soi.id", map("id", id))) {
                lines.add(new SourceLine((String) r.get("id"), (String) r.get("inventory_item_id"), (String) r.get("code"), (String) r.get("name"),
                        (String) r.get("unit"), num(r.get("quantity")), num(r.get("remaining"))));
            }
            return new Source(SO, id, (String) h.get(0).get("so_number"), status, (String) h.get(0).get("name"), null,
                    "Submitted".equals(status) || "PartiallyDelivered".equals(status), lines);
        }
        if (PO.equals(type)) {
            List<Map<String, Object>> h = jdbc.queryForList("SELECT po.order_number, po.status, i.name, po.warehouse_id FROM production_orders po "
                    + "JOIN inventory_items i ON i.id = po.item_id WHERE po.id = :id", map("id", id));
            if (h.isEmpty()) {
                throw ErpException.notFound("SPK tidak ditemukan.");
            }
            String status = (String) h.get(0).get("status");
            List<SourceLine> lines = new ArrayList<>();
            for (Map<String, Object> r : jdbc.queryForList("SELECT l.id, l.item_id, i.code, i.name, i.unit, l.required_qty, GREATEST(0, l.required_qty - "
                    + "COALESCE((SELECT SUM(ri.quantity) FROM production_run_items ri JOIN production_runs pr ON pr.id = ri.production_run_id "
                    + "WHERE pr.production_order_id = l.production_order_id AND pr.is_cancelled = FALSE AND ri.item_id = l.item_id AND ri.line_type = 'Input'), 0)) "
                    + "AS remaining FROM production_order_lines l JOIN inventory_items i ON i.id = l.item_id WHERE l.production_order_id = :id "
                    + "AND l.line_type = 'Input' ORDER BY l.line_no", map("id", id))) {
                lines.add(new SourceLine((String) r.get("id"), (String) r.get("item_id"), (String) r.get("code"), (String) r.get("name"),
                        (String) r.get("unit"), num(r.get("required_qty")), num(r.get("remaining"))));
            }
            return new Source(PO, id, (String) h.get(0).get("order_number"), status, (String) h.get(0).get("name"), (String) h.get(0).get("warehouse_id"),
                    "Released".equals(status) || "InProgress".equals(status), lines);
        }
        throw ErpException.business("Jenis dokumen sumber harus Sales Order atau SPK.");
    }

    /** GET /stock-reservations/sources/:type/:id (?warehouseId) — baris dokumen, reservasinya, dan ketersediaan di gudang terpilih. */
    @ErpTx(readOnly = true)
    public Map<String, Object> source(String type, String id, String warehouseId) {
        em.flush();
        Source s = loadSource(type, id);
        String wh = has(warehouseId) ? warehouseId : s.defaultWarehouseId();
        List<Map<String, Object>> lines = new ArrayList<>();
        BigDecimal reservedTotal = BigDecimal.ZERO;
        for (SourceLine l : s.lines()) {
            List<Map<String, Object>> res = jdbc.queryForList("SELECT r.id, r.warehouse_id AS \"warehouseId\", w.name AS \"warehouseName\", r.quantity, "
                    + "COALESCE(o.open_qty, 0) AS \"openQty\" FROM stock_reservations r JOIN warehouses w ON w.id = r.warehouse_id "
                    + "LEFT JOIN stock_reservation_open o ON o.id = r.id WHERE r.source_line_id = :l AND r.is_released = FALSE ORDER BY w.name", map("l", l.lineId()));
            BigDecimal open = BigDecimal.ZERO;
            for (Map<String, Object> r : res) {
                open = open.add(num(r.get("openQty")));
                r.put("quantity", qty(r.get("quantity")));
                r.put("openQty", qty(r.get("openQty")));
            }
            reservedTotal = reservedTotal.add(open);
            Map<String, Object> line = map("lineId", l.lineId(), "itemId", l.itemId(), "itemCode", l.itemCode(), "itemName", l.itemName(), "unit", l.unit(),
                    "quantity", qty(l.quantity()), "remaining", qty(l.remaining()), "reservedOpen", qty(open), "reservations", res);
            if (wh != null) {
                line.put("availability", availabilityOf(l.itemId(), wh, l.lineId()));
            }
            lines.add(line);
        }
        return map("sourceType", s.type(), "sourceId", s.id(), "number", s.number(), "status", s.status(), "party", s.party(),
                "reservable", s.reservable(), "isEnabled", enabled(), "warehouseId", wh, "reservedTotal", qty(reservedTotal), "lines", lines);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LineInput(String lineId, BigDecimal quantity) {
    }

    /** POST /stock-reservations/sources/:type/:id — {@code lines} kosong = reservasi semua sisa sebanyak yang tersedia. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ReserveInput(String warehouseId, List<LineInput> lines, String notes) {
        public static ReserveInput parse(JsonNode raw) {
            ReserveInput b = RsSql.bind(raw, ReserveInput.class);
            if (!has(b.warehouseId())) {
                throw ErpException.business("Gudang wajib dipilih.");
            }
            if (b.lines() != null) {
                for (LineInput l : b.lines()) {
                    if (l == null || !has(l.lineId()) || l.quantity() == null || l.quantity().signum() < 0) {
                        throw ErpException.business("Kuantitas reservasi tidak boleh kosong atau negatif.");
                    }
                }
            }
            return b;
        }
    }

    /**
     * Buat/ubah reservasi per baris. Baris yang diminta eksplisit harus muat di sisa baris dan stok tersedia; mode
     * otomatis (tanpa {@code lines}) mereservasi sebanyak yang tersedia dan melaporkan kekurangannya.
     */
    @ErpTx
    public Map<String, Object> reserve(String type, String id, ReserveInput b, String userId) {
        if (!enabled()) {
            throw ErpException.business("Reservasi stok belum aktif. Aktifkan dulu di menu Reservasi & Pick List → Pengaturan.");
        }
        Source s = loadSource(type, id);
        if (!s.reservable()) {
            throw ErpException.business(SO.equals(type) ? "Hanya Sales Order yang sudah diajukan dan belum terkirim penuh yang bisa direservasi."
                    : "Hanya SPK yang sudah dirilis atau sedang berjalan yang bisa direservasi.");
        }
        Integer wh = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM warehouses WHERE id = :w AND is_active = TRUE", map("w", b.warehouseId()), Integer.class);
        if (wh == null || wh == 0) {
            throw ErpException.business("Gudang tidak ditemukan atau tidak aktif.");
        }
        em.flush();
        Map<String, SourceLine> byId = new LinkedHashMap<>();
        s.lines().forEach(l -> byId.put(l.lineId(), l));
        boolean auto = b.lines() == null || b.lines().isEmpty();
        List<LineInput> wanted = new ArrayList<>();
        if (auto) {
            s.lines().forEach(l -> wanted.add(new LineInput(l.lineId(), null)));
        } else {
            for (LineInput l : b.lines()) {
                if (!byId.containsKey(l.lineId())) {
                    throw ErpException.business("Baris reservasi tidak ada di dokumen ini.");
                }
                wanted.add(l);
            }
        }
        List<Map<String, Object>> shortfalls = new ArrayList<>();
        int changed = 0;
        for (LineInput in : wanted) {
            SourceLine l = byId.get(in.lineId());
            // Kunci baris stok gudang agar dua reservasi bersamaan tidak memakai stok yang sama.
            jdbc.queryForList("SELECT id FROM inventory_stocks WHERE item_id = :i AND warehouse_id = :w FOR UPDATE", map("i", l.itemId(), "w", b.warehouseId()));
            BigDecimal otherWh = num(jdbc.queryForObject("SELECT COALESCE(SUM(open_qty), 0) FROM stock_reservation_open WHERE source_line_id = :l "
                    + "AND warehouse_id <> :w", map("l", l.lineId(), "w", b.warehouseId()), BigDecimal.class));
            BigDecimal need = l.remaining().subtract(otherWh).max(BigDecimal.ZERO);
            BigDecimal stock = stock(l.itemId(), b.warehouseId());
            BigDecimal available = stock.subtract(qcHeld(l.itemId(), b.warehouseId())).subtract(reserved(l.itemId(), b.warehouseId(), l.lineId()))
                    .max(BigDecimal.ZERO);
            BigDecimal target;
            if (auto) {
                target = need.min(available);
                if (need.subtract(target).compareTo(EPS) > 0) {
                    shortfalls.add(map("itemName", l.itemName(), "unit", l.unit(), "needed", qty(need), "reserved", qty(target)));
                }
            } else {
                target = in.quantity();
                if (target.subtract(need).compareTo(EPS) > 0) {
                    throw ErpException.business(l.itemName() + ": reservasi " + qty(target).toPlainString() + " " + l.unit() + " melebihi sisa yang belum dikirim/dipakai ("
                            + qty(need).toPlainString() + " " + l.unit() + ").");
                }
                if (target.subtract(available).compareTo(EPS) > 0) {
                    throw ErpException.business(l.itemName() + ": stok tersedia di gudang ini hanya " + qty(available).toPlainString() + " " + l.unit()
                            + " (stok dikurangi yang ditahan QC dan direservasi dokumen lain).");
                }
            }
            changed += upsert(type, s.id(), l, b.warehouseId(), target, blankToNull(b.notes()), userId);
        }
        log.info("Reservasi {} {} gudang={} baris={} kurang={}", type, s.number(), b.warehouseId(), changed, shortfalls.size());
        Map<String, Object> out = source(type, id, b.warehouseId());
        out.put("changed", changed);
        out.put("shortfalls", shortfalls);
        return out;
    }

    private int upsert(String type, String sourceId, SourceLine l, String warehouseId, BigDecimal target, String notes, String userId) {
        List<Map<String, Object>> cur = jdbc.queryForList("SELECT id, quantity FROM stock_reservations WHERE source_line_id = :l AND warehouse_id = :w "
                + "AND is_released = FALSE", map("l", l.lineId(), "w", warehouseId));
        if (target.compareTo(EPS) <= 0) {
            if (cur.isEmpty()) {
                return 0;
            }
            jdbc.update("UPDATE stock_reservations SET is_released = TRUE, release_reason = 'Kuantitas diubah menjadi 0', released_at = " + RsSql.NOW_UTC
                    + ", released_by_id = :uid, updated_at = " + RsSql.NOW_UTC + " WHERE id = :id", map("id", cur.get(0).get("id"), "uid", userId));
            return 1;
        }
        if (cur.isEmpty()) {
            jdbc.update("INSERT INTO stock_reservations (id, item_id, warehouse_id, source_type, source_id, source_line_id, quantity, notes, created_by_id, "
                    + "created_at, updated_at) VALUES (:id, :i, :w, :t, :s, :l, :q, :n, :uid, " + RsSql.NOW_UTC + ", " + RsSql.NOW_UTC + ")",
                    map("id", UUID.randomUUID().toString(), "i", l.itemId(), "w", warehouseId, "t", type, "s", sourceId, "l", l.lineId(), "q", target,
                            "n", notes, "uid", userId));
            return 1;
        }
        if (num(cur.get(0).get("quantity")).compareTo(target) == 0) {
            return 0;
        }
        jdbc.update("UPDATE stock_reservations SET quantity = :q, notes = COALESCE(:n, notes), updated_at = " + RsSql.NOW_UTC + " WHERE id = :id",
                map("q", target, "n", notes, "id", cur.get(0).get("id")));
        return 1;
    }

    /** POST /stock-reservations/:id/release. */
    @ErpTx
    public Map<String, Object> release(String id, String reason, String userId) {
        int n = jdbc.update("UPDATE stock_reservations SET is_released = TRUE, release_reason = :r, released_at = " + RsSql.NOW_UTC + ", released_by_id = :uid, "
                + "updated_at = " + RsSql.NOW_UTC + " WHERE id = :id AND is_released = FALSE", map("id", id, "r", blankToNull(reason), "uid", userId));
        if (n == 0) {
            throw ErpException.business("Reservasi tidak ditemukan atau sudah dilepas.");
        }
        return map("released", n);
    }

    /** POST /stock-reservations/sources/:type/:id/release — lepas semua reservasi dokumen. */
    @ErpTx
    public Map<String, Object> releaseSource(String type, String id, String reason, String userId) {
        loadSource(type, id);
        int n = jdbc.update("UPDATE stock_reservations SET is_released = TRUE, release_reason = :r, released_at = " + RsSql.NOW_UTC + ", released_by_id = :uid, "
                + "updated_at = " + RsSql.NOW_UTC + " WHERE source_type = :t AND source_id = :id AND is_released = FALSE",
                map("t", type, "id", id, "r", blankToNull(reason), "uid", userId));
        return map("released", n);
    }
}
