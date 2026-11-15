package id.neravoxa.erp.lotbin;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.lotbin.LbRequests.BinInput;
import id.neravoxa.erp.lotbin.LbRequests.ItemSettingInput;
import id.neravoxa.erp.lotbin.LbRequests.LotInput;
import id.neravoxa.erp.lotbin.LbRequests.SettingsInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.lotbin.LbSql.blankToNull;
import static id.neravoxa.erp.lotbin.LbSql.day;
import static id.neravoxa.erp.lotbin.LbSql.has;
import static id.neravoxa.erp.lotbin.LbSql.map;
import static id.neravoxa.erp.lotbin.LbSql.num;
import static id.neravoxa.erp.lotbin.LbSql.qty;

/** Master Lot & Rak: pengaturan, rak per gudang, item yang dilacak per lot, dan daftar lot. */
@Service
public class ErpLotBinMasterService {

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpLotBinMasterService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ───────────────────────────── pengaturan ─────────────────────────────

    public record Settings(boolean enabled, LocalDate startDate, int warningDays) {
        /** Awal tanggal mulai (zona bisnis) sebagai ISO instant, atau null bila belum aktif. */
        String startInstant() {
            return enabled && startDate != null ? ErpDates.businessStartOfDay(startDate.toString()).toString() : null;
        }
    }

    @ErpTx(readOnly = true)
    public Settings settingsRef() {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT is_enabled, " + day("start_date") + " AS start_date, expiry_warning_days "
                + "FROM lot_bin_settings WHERE id = 'default'", map());
        if (rows.isEmpty()) {
            return new Settings(false, null, 30);
        }
        Map<String, Object> r = rows.get(0);
        return new Settings(Boolean.TRUE.equals(r.get("is_enabled")), r.get("start_date") == null ? null : LocalDate.parse((String) r.get("start_date")),
                ((Number) r.get("expiry_warning_days")).intValue());
    }

    @ErpTx(readOnly = true)
    public Map<String, Object> settings() {
        Settings s = settingsRef();
        return map("isEnabled", s.enabled(), "startDate", s.startDate() == null ? null : s.startDate().toString(),
                "expiryWarningDays", s.warningDays(),
                "trackedItems", jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM item_lot_settings WHERE track_lots = TRUE", map(), Integer.class),
                "binWarehouses", jdbc.queryForObject("SELECT CAST(count(DISTINCT warehouse_id) AS int) FROM warehouse_bins WHERE is_active = TRUE",
                        map(), Integer.class));
    }

    /**
     * PUT /lot-bin/settings. Tanggal mulai tidak bisa dimundurkan/dimajukan setelah ada alokasi gerakan, karena batas
     * stok saldo awal ikut berubah.
     */
    @ErpTx
    public Map<String, Object> updateSettings(SettingsInput b, String userId) {
        Settings current = settingsRef();
        LocalDate start = LbSql.optionalDate(b.startDate(), "Tanggal mulai pencatatan");
        // Termasuk mengosongkan tanggal: menonaktifkan lalu mengaktifkan lagi tidak boleh menggeser batas saldo awal.
        if (!java.util.Objects.equals(current.startDate(), start)) {
            Integer used = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM stock_allocations WHERE is_cancelled = FALSE", map(), Integer.class);
            if (used != null && used > 0) {
                throw ErpException.business("Tanggal mulai tidak bisa diubah karena sudah ada alokasi lot/rak.");
            }
        }
        jdbc.update("UPDATE lot_bin_settings SET is_enabled = :en, start_date = CAST(:start AS date), expiry_warning_days = :warn, "
                + "updated_by_id = :uid, updated_at = " + LbSql.NOW_UTC + " WHERE id = 'default'",
                map("en", Boolean.TRUE.equals(b.isEnabled()), "start", start == null ? null : start.toString(),
                        "warn", b.expiryWarningDays() == null ? current.warningDays() : b.expiryWarningDays(), "uid", userId));
        return settings();
    }

    // ───────────────────────────── rak ─────────────────────────────

    private static final String BIN_COLUMNS = "b.id, b.warehouse_id AS \"warehouseId\", w.name AS \"warehouseName\", b.code, b.name, b.zone, "
            + "b.is_active AS \"isActive\", b.sort_order AS \"sortOrder\", "
            + "(SELECT COALESCE(SUM(" + LbSql.SIGNED + "), 0)" + LbSql.ALLOC_FROM + "WHERE a.bin_id = b.id AND" + LbSql.ALLOC_ACTIVE + ") AS \"quantity\"";

    /** GET /lot-bin/bins (?warehouseId). */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> bins(String warehouseId, boolean activeOnly) {
        em.flush();
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (has(warehouseId)) {
            where.append(" AND b.warehouse_id = :wh");
            p.put("wh", warehouseId);
        }
        if (activeOnly) {
            where.append(" AND b.is_active = TRUE");
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + BIN_COLUMNS + " FROM warehouse_bins b JOIN warehouses w ON w.id = b.warehouse_id"
                + where + " ORDER BY w.name, b.sort_order, b.code", p);
        rows.forEach(r -> r.put("quantity", qty(num(r.get("quantity")))));
        return rows;
    }

    private Map<String, Object> binRow(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + BIN_COLUMNS + " FROM warehouse_bins b JOIN warehouses w ON w.id = b.warehouse_id "
                + "WHERE b.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Rak tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        r.put("quantity", qty(num(r.get("quantity"))));
        return r;
    }

    @ErpTx
    public Map<String, Object> createBin(BinInput b) {
        assertWarehouse(b.warehouseId());
        assertUniqueBin(b.warehouseId(), b.code().trim(), null);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO warehouse_bins (id, warehouse_id, code, name, zone, is_active, sort_order) VALUES (:id, :wh, :code, :name, :zone, :active, :sort)",
                map("id", id, "wh", b.warehouseId(), "code", b.code().trim().toUpperCase(), "name", blankToNull(b.name()),
                        "zone", blankToNull(b.zone()), "active", b.isActive() == null || b.isActive(), "sort", b.sortOrder() == null ? 0 : b.sortOrder()));
        return binRow(id);
    }

    @ErpTx
    public Map<String, Object> updateBin(String id, BinInput b) {
        Map<String, Object> current = binRow(id);
        if (!b.warehouseId().equals(current.get("warehouseId"))) {
            throw ErpException.business("Gudang rak tidak bisa diubah.");
        }
        assertUniqueBin(b.warehouseId(), b.code().trim(), id);
        boolean active = b.isActive() == null || b.isActive();
        if (!active && num(current.get("quantity")).abs().compareTo(LbSql.EPS) > 0) {
            throw ErpException.business("Rak " + current.get("code") + " masih berisi stok. Pindahkan dulu isinya.");
        }
        jdbc.update("UPDATE warehouse_bins SET code = :code, name = :name, zone = :zone, is_active = :active, sort_order = :sort, updated_at = "
                + LbSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "code", b.code().trim().toUpperCase(), "name", blankToNull(b.name()), "zone", blankToNull(b.zone()),
                        "active", active, "sort", b.sortOrder() == null ? current.get("sortOrder") : b.sortOrder()));
        return binRow(id);
    }

    private void assertWarehouse(String warehouseId) {
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM warehouses WHERE id = :id", map("id", warehouseId), Integer.class);
        if (n == null || n == 0) {
            throw ErpException.business("Gudang tidak ditemukan.");
        }
    }

    private void assertUniqueBin(String warehouseId, String code, String selfId) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM warehouse_bins WHERE warehouse_id = :wh AND upper(code) = upper(:code) "
                + "AND id <> :self", map("wh", warehouseId, "code", code, "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Kode rak " + code.toUpperCase() + " sudah ada di gudang ini.");
        }
    }

    // ───────────────────────────── item ─────────────────────────────

    /** GET /lot-bin/items — item persediaan aktif beserta pengaturan lot. {@code tracked=true}: hanya yang dilacak. */
    @ErpTx(readOnly = true)
    public Map<String, Object> items(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE i.is_active = TRUE");
        if (ListQuery.bool(query, "tracked")) {
            where.append(" AND s.track_lots = TRUE");
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (i.code ILIKE :like OR i.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        String from = " FROM inventory_items i LEFT JOIN item_lot_settings s ON s.item_id = i.id";
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + from + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT i.id, i.code, i.name, i.unit, i.current_stock AS \"currentStock\", "
                + "COALESCE(s.track_lots, FALSE) AS \"trackLots\", COALESCE(s.track_expiry, FALSE) AS \"trackExpiry\", "
                + "s.shelf_life_days AS \"shelfLifeDays\", (SELECT CAST(count(*) AS int) FROM inventory_lots l WHERE l.item_id = i.id) AS \"lotCount\""
                + from + where + " ORDER BY COALESCE(s.track_lots, FALSE) DESC, i.name LIMIT :limit OFFSET :offset", p);
        rows.forEach(r -> r.put("currentStock", qty(num(r.get("currentStock")))));
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    public record ItemTracking(String itemId, String name, String unit, boolean trackLots, boolean trackExpiry, Integer shelfLifeDays) {
    }

    @ErpTx(readOnly = true)
    public ItemTracking itemTracking(String itemId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT i.id, i.name, i.unit, COALESCE(s.track_lots, FALSE) AS tl, "
                + "COALESCE(s.track_expiry, FALSE) AS te, s.shelf_life_days FROM inventory_items i LEFT JOIN item_lot_settings s ON s.item_id = i.id "
                + "WHERE i.id = :id", map("id", itemId));
        if (rows.isEmpty()) {
            throw ErpException.business("Item tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        return new ItemTracking(itemId, (String) r.get("name"), (String) r.get("unit"), Boolean.TRUE.equals(r.get("tl")),
                Boolean.TRUE.equals(r.get("te")), r.get("shelf_life_days") == null ? null : ((Number) r.get("shelf_life_days")).intValue());
    }

    /** PUT /lot-bin/items/:itemId. */
    @ErpTx
    public Map<String, Object> updateItem(String itemId, ItemSettingInput b) {
        itemTracking(itemId);
        boolean track = Boolean.TRUE.equals(b.trackLots());
        jdbc.update("INSERT INTO item_lot_settings (item_id, track_lots, track_expiry, shelf_life_days, updated_at) VALUES (:id, :tl, :te, :sl, "
                + LbSql.NOW_UTC + ") ON CONFLICT (item_id) DO UPDATE SET track_lots = EXCLUDED.track_lots, track_expiry = EXCLUDED.track_expiry, "
                + "shelf_life_days = EXCLUDED.shelf_life_days, updated_at = EXCLUDED.updated_at",
                map("id", itemId, "tl", track, "te", track && Boolean.TRUE.equals(b.trackExpiry()), "sl", b.shelfLifeDays()));
        ItemTracking t = itemTracking(itemId);
        return map("itemId", itemId, "trackLots", t.trackLots(), "trackExpiry", t.trackExpiry(), "shelfLifeDays", t.shelfLifeDays());
    }

    // ───────────────────────────── lot ─────────────────────────────

    static final String LOT_COLUMNS = "l.id, l.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, l.lot_number AS \"lotNumber\", "
            + day("l.mfg_date") + " AS \"mfgDate\", " + day("l.expiry_date") + " AS \"expiryDate\", l.notes, "
            + "(l.expiry_date - CAST(:today AS date)) AS \"daysLeft\", "
            + "(SELECT COALESCE(SUM(" + LbSql.SIGNED + "), 0)" + LbSql.ALLOC_FROM + "WHERE a.lot_id = l.id AND" + LbSql.ALLOC_ACTIVE + ") AS \"quantity\"";

    /** GET /lot-bin/lots (?itemId, search, withStock). */
    @ErpTx(readOnly = true)
    public Map<String, Object> lots(Map<String, String> query) {
        em.flush();
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("today", ErpDates.businessToday().toString());
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String itemId = ListQuery.str(query, "itemId");
        if (itemId != null) {
            where.append(" AND l.item_id = :item");
            p.put("item", itemId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (l.lot_number ILIKE :like OR i.name ILIKE :like OR i.code ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        String from = " FROM inventory_lots l JOIN inventory_items i ON i.id = l.item_id";
        String withStock = ListQuery.bool(query, "withStock") ? " AND (SELECT COALESCE(SUM(" + LbSql.SIGNED + "), 0)" + LbSql.ALLOC_FROM
                + "WHERE a.lot_id = l.id AND" + LbSql.ALLOC_ACTIVE + ") > 0.0005" : "";
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + from + where + withStock, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + LOT_COLUMNS + from + where + withStock
                + " ORDER BY l.expiry_date NULLS LAST, l.created_at DESC LIMIT :limit OFFSET :offset", p);
        rows.forEach(r -> r.put("quantity", qty(num(r.get("quantity")))));
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    Map<String, Object> lotRow(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + LOT_COLUMNS + " FROM inventory_lots l JOIN inventory_items i ON i.id = l.item_id "
                + "WHERE l.id = :id", map("id", id, "today", ErpDates.businessToday().toString()));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Lot tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        r.put("quantity", qty(num(r.get("quantity"))));
        return r;
    }

    /** Buat lot baru (atau kembalikan id lot yang sudah ada dengan nomor sama). Dipakai juga saat alokasi barang masuk. */
    String ensureLot(ItemTracking item, String lotNumber, LocalDate mfg, LocalDate expiry, String notes, String userId) {
        String number = lotNumber.trim();
        List<String> existing = jdbc.queryForList("SELECT id FROM inventory_lots WHERE item_id = :i AND upper(lot_number) = upper(:n)",
                map("i", item.itemId(), "n", number), String.class);
        if (!existing.isEmpty()) {
            return existing.get(0);
        }
        LocalDate exp = expiry;
        if (exp == null && mfg != null && item.shelfLifeDays() != null) {
            exp = mfg.plusDays(item.shelfLifeDays());
        }
        if (item.trackExpiry() && exp == null) {
            throw ErpException.business(item.name() + ": tanggal kedaluwarsa lot " + number + " wajib diisi.");
        }
        if (mfg != null && exp != null && exp.isBefore(mfg)) {
            throw ErpException.business("Tanggal kedaluwarsa lot " + number + " sebelum tanggal produksi.");
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO inventory_lots (id, item_id, lot_number, mfg_date, expiry_date, notes, created_by_id) VALUES (:id, :i, :n, "
                + "CAST(:mfg AS date), CAST(:exp AS date), :notes, :uid)",
                map("id", id, "i", item.itemId(), "n", number, "mfg", mfg == null ? null : mfg.toString(), "exp", exp == null ? null : exp.toString(),
                        "notes", blankToNull(notes), "uid", userId));
        return id;
    }

    /** POST /lot-bin/lots. */
    @ErpTx
    public Map<String, Object> createLot(LotInput b, String userId) {
        ItemTracking item = itemTracking(b.itemId());
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_lots WHERE item_id = :i AND upper(lot_number) = upper(:n)",
                map("i", b.itemId(), "n", b.lotNumber().trim()), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Lot " + b.lotNumber().trim() + " sudah ada untuk item ini.");
        }
        String id = ensureLot(item, b.lotNumber(), LbSql.optionalDate(b.mfgDate(), "Tanggal produksi"),
                LbSql.optionalDate(b.expiryDate(), "Tanggal kedaluwarsa"), b.notes(), userId);
        return lotRow(id);
    }

    /** PUT /lot-bin/lots/:id — tanggal & catatan (nomor & item tetap). */
    @ErpTx
    public Map<String, Object> updateLot(String id, LotInput b) {
        Map<String, Object> current = lotRow(id);
        LocalDate mfg = LbSql.optionalDate(b.mfgDate(), "Tanggal produksi");
        LocalDate exp = LbSql.optionalDate(b.expiryDate(), "Tanggal kedaluwarsa");
        ItemTracking item = itemTracking((String) current.get("itemId"));
        if (item.trackExpiry() && exp == null) {
            throw ErpException.business("Tanggal kedaluwarsa wajib diisi untuk item ini.");
        }
        if (mfg != null && exp != null && exp.isBefore(mfg)) {
            throw ErpException.business("Tanggal kedaluwarsa sebelum tanggal produksi.");
        }
        jdbc.update("UPDATE inventory_lots SET mfg_date = CAST(:mfg AS date), expiry_date = CAST(:exp AS date), notes = :notes WHERE id = :id",
                map("id", id, "mfg", mfg == null ? null : mfg.toString(), "exp", exp == null ? null : exp.toString(), "notes", blankToNull(b.notes())));
        return lotRow(id);
    }

    static BigDecimal zeroIfTiny(BigDecimal v) {
        return v.abs().compareTo(LbSql.EPS) <= 0 ? BigDecimal.ZERO : v;
    }
}
