package id.neravoxa.erp.barcode;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.lotbin.ErpLotBinReportService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Barcode gudang. Hanya mengenali kode dan menyediakan data label; perubahan stok tetap lewat modul asalnya (Lot & Rak,
 * pick list, hitung siklus, STT, nomor seri) dengan validasi dan izin masing-masing.
 *
 * <pre>
 *   Label ERP    : "NVX1:&lt;jenis&gt;:&lt;id&gt;" — I barang, B rak, L lot, S nomor seri, P pick list, C lembar hitung. Selalu satu hasil.
 *   Kode lain    : dicocokkan persis (tanpa beda huruf besar/kecil) ke barcode barang, kode barang, rak, nomor lot, nomor
 *                  seri, nomor pick list, dan nomor lembar hitung. Bisa lebih dari satu hasil (kode rak "A-01" ada di dua
 *                  gudang, nomor lot sama di dua barang): pemanggil memilih menurut konteksnya.
 * </pre>
 */
@Service
public class ErpBarcodeService {

    static final String PREFIX = "NVX1:";
    private static final Pattern LABEL = Pattern.compile("^NVX1:([IBLSPC]):(\\S{1,100})$", Pattern.CASE_INSENSITIVE);
    private static final int MAX_CODE = 200;
    private static final int MAX_MATCHES = 20;

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpLotBinReportService lotBinReports;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpBarcodeService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpLotBinReportService lotBinReports) {
        this.jdbc = jdbc;
        this.lotBinReports = lotBinReports;
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static boolean has(String s) {
        return s != null && !s.isBlank();
    }

    private static BigDecimal qty(Object v) {
        BigDecimal q = Money.round(v == null ? BigDecimal.ZERO : Money.of(v), 3).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
    }

    // ───────────────────────────── kenali kode ─────────────────────────────

    private static final String ITEM_FIELDS = "i.id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit";
    private static final String ITEM_SELECT = "SELECT 'item' AS type, i.id, i.code, i.name, " + ITEM_FIELDS + ", i.is_active AS \"isActive\"";
    private static final String BIN_SELECT = "SELECT 'bin' AS type, b.id, b.code, b.name, b.zone, b.is_active AS \"isActive\", b.warehouse_id AS \"warehouseId\", "
            + "w.name AS \"warehouseName\" FROM warehouse_bins b JOIN warehouses w ON w.id = b.warehouse_id";
    private static final String LOT_SELECT = "SELECT 'lot' AS type, l.id, l.lot_number AS code, i.name, " + ITEM_FIELDS + ", l.id AS \"lotId\", "
            + "l.lot_number AS \"lotNumber\", to_char(l.expiry_date, 'YYYY-MM-DD') AS \"expiryDate\" FROM inventory_lots l JOIN inventory_items i ON i.id = l.item_id";
    private static final String SERIAL_SELECT = "SELECT 'serial' AS type, s.id, s.serial_no AS code, i.name, " + ITEM_FIELDS + ", s.id AS \"serialId\", "
            + "s.serial_no AS \"serialNo\" FROM serial_numbers s JOIN inventory_items i ON i.id = s.item_id";
    private static final String PICK_SELECT = "SELECT 'pick' AS type, pl.id, pl.pick_number AS code, p.name, pl.status, pl.warehouse_id AS \"warehouseId\", "
            + "w.name AS \"warehouseName\" FROM pick_lists pl JOIN warehouses w ON w.id = pl.warehouse_id JOIN sales_orders so ON so.id = pl.sales_order_id "
            + "JOIN parties p ON p.id = so.party_id";
    private static final String COUNT_SELECT = "SELECT 'count' AS type, c.id, c.count_number AS code, w.name, c.status, c.warehouse_id AS \"warehouseId\", "
            + "w.name AS \"warehouseName\" FROM cycle_counts c JOIN warehouses w ON w.id = c.warehouse_id";

    /** GET /barcodes/resolve — {@code matches} kosong bila kode tidak dikenal. {@code warehouseId} mendahulukan rak gudang itu. */
    @ErpTx(readOnly = true)
    public Map<String, Object> resolve(String rawCode, String warehouseId) {
        String code = rawCode == null ? "" : rawCode.trim();
        if (code.isEmpty()) {
            throw ErpException.business("Kode kosong.");
        }
        if (code.length() > MAX_CODE) {
            throw ErpException.business("Kode terlalu panjang (maksimal " + MAX_CODE + " karakter).");
        }
        em.flush();
        Matcher label = LABEL.matcher(code);
        List<Map<String, Object>> rows = label.matches() ? byLabel(label.group(1).toUpperCase(), label.group(2)) : byText(code, warehouseId);
        List<Map<String, Object>> matches = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map<String, Object> r : rows) {
            // Barang yang cocok lewat barcode dan kodenya sekaligus cukup sekali (barcode lebih dulu: membawa isi kemasan).
            if (seen.add(r.get("type") + "|" + r.get("id")) && matches.size() < MAX_MATCHES) {
                if ("item".equals(r.get("type"))) {
                    r.put("packQty", r.get("packQty") == null ? BigDecimal.ONE : qty(r.get("packQty")));
                }
                matches.add(r);
            }
        }
        return map("code", code, "isLabel", label.matches(), "matches", matches);
    }

    private List<Map<String, Object>> byLabel(String kind, String id) {
        String sql = switch (kind) {
            case "I" -> ITEM_SELECT + " FROM inventory_items i WHERE i.id = :id";
            case "B" -> BIN_SELECT + " WHERE b.id = :id";
            case "L" -> LOT_SELECT + " WHERE l.id = :id";
            case "S" -> SERIAL_SELECT + " WHERE s.id = :id";
            case "P" -> PICK_SELECT + " WHERE pl.id = :id";
            default -> COUNT_SELECT + " WHERE c.id = :id";
        };
        return jdbc.queryForList(sql, map("id", id));
    }

    private List<Map<String, Object>> byText(String code, String warehouseId) {
        Map<String, Object> p = map("c", code, "wh", has(warehouseId) ? warehouseId : "");
        List<Map<String, Object>> out = new ArrayList<>();
        out.addAll(jdbc.queryForList(ITEM_SELECT + ", ib.barcode, ib.label AS \"packLabel\", ib.pack_qty AS \"packQty\" FROM item_barcodes ib "
                + "JOIN inventory_items i ON i.id = ib.item_id WHERE erp_barcode_key(ib.barcode) = erp_barcode_key(:c) AND i.is_active = TRUE", p));
        out.addAll(jdbc.queryForList(ITEM_SELECT + " FROM inventory_items i WHERE upper(i.code) = upper(:c) AND i.is_active = TRUE", p));
        out.addAll(jdbc.queryForList(BIN_SELECT + " WHERE upper(b.code) = upper(:c) ORDER BY (b.warehouse_id = :wh) DESC, b.is_active DESC, w.name", p));
        out.addAll(jdbc.queryForList(LOT_SELECT + " WHERE upper(l.lot_number) = upper(:c) ORDER BY i.name", p));
        out.addAll(jdbc.queryForList(SERIAL_SELECT + " WHERE upper(s.serial_no) = upper(:c) ORDER BY i.name", p));
        out.addAll(jdbc.queryForList(PICK_SELECT + " WHERE pl.pick_number = upper(:c)", p));
        out.addAll(jdbc.queryForList(COUNT_SELECT + " WHERE c.count_number = upper(:c)", p));
        return out;
    }

    // ───────────────────────────── stok hasil pindai ─────────────────────────────

    /**
     * GET /barcodes/stock — {@code warehouses}: stok barang per gudang (tidak untuk rak); {@code locations}: saldo per rak &
     * lot dari Lot & Rak. Nomor seri memakai stok barangnya; posisi unitnya ada di menu Nomor Seri.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> stock(String type, String id) {
        em.flush();
        Map<String, String> filter = new LinkedHashMap<>();
        String itemId = switch (type) {
            case "item" -> id;
            case "lot" -> owner("SELECT item_id FROM inventory_lots WHERE id = :id", id, "Lot tidak ditemukan.");
            case "serial" -> owner("SELECT item_id FROM serial_numbers WHERE id = :id", id, "Nomor seri tidak ditemukan.");
            case "bin" -> null;
            default -> throw ErpException.business("Jenis kode tidak dikenal.");
        };
        if (itemId == null) {
            filter.put("binId", id);
        } else {
            filter.put("itemId", itemId);
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> locations = (List<Map<String, Object>>) lotBinReports.stock(filter).get("data");
        if ("lot".equals(type)) {
            locations = locations.stream().filter(r -> id.equals(r.get("lotId"))).toList();
        }
        List<Map<String, Object>> warehouses = itemId == null ? List.of() : jdbc.queryForList("SELECT w.id AS \"warehouseId\", w.name AS \"warehouseName\", "
                + "st.current_stock AS quantity, i.unit FROM inventory_stocks st JOIN warehouses w ON w.id = st.warehouse_id "
                + "JOIN inventory_items i ON i.id = st.item_id WHERE st.item_id = :i AND abs(st.current_stock) > 0.0005 ORDER BY w.name", map("i", itemId));
        warehouses.forEach(r -> r.put("quantity", qty(r.get("quantity"))));
        return map("warehouses", warehouses, "locations", locations);
    }

    private String owner(String sql, String id, String notFound) {
        List<String> rows = jdbc.queryForList(sql, map("id", id), String.class);
        if (rows.isEmpty()) {
            throw ErpException.notFound(notFound);
        }
        return rows.get(0);
    }

    // ───────────────────────────── label ─────────────────────────────

    /** GET /barcodes/labels?type= (&search, itemId, warehouseId) — {@code payload} = isi QR, sisanya teks di label. */
    @ErpTx(readOnly = true)
    public Map<String, Object> labels(Map<String, String> query) {
        em.flush();
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        String type = ListQuery.str(query, "type");
        Map<String, Object> p = new LinkedHashMap<>();
        String search = ListQuery.str(query, "search");
        if (search != null) {
            p.put("like", "%" + search + "%");
        }
        String itemId = ListQuery.str(query, "itemId");
        String warehouseId = ListQuery.str(query, "warehouseId");
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String select;
        String from;
        String order;
        String kind;
        switch (type == null ? "item" : type) {
            case "item" -> {
                kind = "I";
                select = "i.id, i.code AS title, i.name AS subtitle, i.unit AS detail, NULL AS \"expiryDate\"";
                from = " FROM inventory_items i";
                order = " ORDER BY i.name, i.code";
                where.append(" AND i.is_active = TRUE");
                if (search != null) {
                    where.append(" AND (i.code ILIKE :like OR i.name ILIKE :like)");
                }
            }
            case "bin" -> {
                kind = "B";
                select = "b.id, b.code AS title, w.name AS subtitle, NULLIF(concat_ws(' · ', b.zone, b.name), '') AS detail, NULL AS \"expiryDate\"";
                from = " FROM warehouse_bins b JOIN warehouses w ON w.id = b.warehouse_id";
                order = " ORDER BY w.name, b.sort_order, b.code";
                where.append(" AND b.is_active = TRUE");
                if (warehouseId != null) {
                    where.append(" AND b.warehouse_id = :wh");
                    p.put("wh", warehouseId);
                }
                if (search != null) {
                    where.append(" AND (b.code ILIKE :like OR b.name ILIKE :like OR b.zone ILIKE :like)");
                }
            }
            case "lot" -> {
                kind = "L";
                select = "l.id, l.lot_number AS title, i.name AS subtitle, i.code AS detail, to_char(l.expiry_date, 'YYYY-MM-DD') AS \"expiryDate\"";
                from = " FROM inventory_lots l JOIN inventory_items i ON i.id = l.item_id";
                order = " ORDER BY l.created_at DESC, l.lot_number";
                if (search != null) {
                    where.append(" AND (l.lot_number ILIKE :like OR i.name ILIKE :like OR i.code ILIKE :like)");
                }
            }
            case "serial" -> {
                kind = "S";
                select = "s.id, s.serial_no AS title, i.name AS subtitle, i.code AS detail, NULL AS \"expiryDate\"";
                from = " FROM serial_numbers s JOIN inventory_items i ON i.id = s.item_id";
                order = " ORDER BY s.created_at DESC, s.serial_no";
                if (search != null) {
                    where.append(" AND (s.serial_no ILIKE :like OR i.name ILIKE :like OR i.code ILIKE :like)");
                }
            }
            default -> throw ErpException.business("Jenis label harus item, bin, lot, atau serial.");
        }
        if (itemId != null && !"B".equals(kind)) {
            where.append(" AND i.id = :item");
            p.put("item", itemId);
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + from + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + select + from + where + order + " LIMIT :limit OFFSET :offset", p);
        rows.forEach(r -> r.put("payload", PREFIX + kind + ":" + r.get("id")));
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    // ───────────────────────────── barcode barang ─────────────────────────────

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BarcodeInput(String itemId, String barcode, String label, BigDecimal packQty) {
        public static BarcodeInput parse(JsonNode raw) {
            if (raw == null || !raw.isObject()) {
                throw ErpException.business("Data barcode wajib diisi.");
            }
            BarcodeInput b;
            try {
                b = ErpJson.convert(raw, BarcodeInput.class);
            } catch (IllegalArgumentException e) {
                throw ErpException.business("Format data tidak valid: periksa isi per pindai.");
            }
            if (!has(b.itemId())) {
                throw ErpException.business("Barang wajib dipilih.");
            }
            if (!has(b.barcode())) {
                throw ErpException.business("Barcode wajib diisi.");
            }
            String code = b.barcode().trim();
            if (code.length() > 100) {
                throw ErpException.business("Barcode maksimal 100 karakter.");
            }
            if (code.toUpperCase().startsWith(PREFIX)) {
                throw ErpException.business("Itu label cetakan ERP dan sudah dikenali otomatis. Daftarkan hanya barcode pabrik atau kemasan.");
            }
            BigDecimal pack = b.packQty() == null ? BigDecimal.ONE : Money.round(b.packQty(), 3);
            if (pack.signum() <= 0) {
                throw ErpException.business("Isi per pindai harus lebih dari 0.");
            }
            if (pack.compareTo(new BigDecimal("999999999")) > 0) {
                throw ErpException.business("Isi per pindai terlalu besar.");
            }
            return new BarcodeInput(b.itemId(), code, has(b.label()) ? b.label().trim() : null, pack);
        }
    }

    private static final String COLUMNS = "ib.id, ib.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, ib.barcode, ib.label, "
            + "ib.pack_qty AS \"packQty\"";
    private static final String FROM = " FROM item_barcodes ib JOIN inventory_items i ON i.id = ib.item_id";

    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String itemId = ListQuery.str(query, "itemId");
        if (itemId != null) {
            where.append(" AND ib.item_id = :item");
            p.put("item", itemId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (ib.barcode ILIKE :like OR ib.label ILIKE :like OR i.code ILIKE :like OR i.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where + " ORDER BY i.name, ib.pack_qty, ib.barcode LIMIT :limit OFFSET :offset", p);
        rows.forEach(r -> r.put("packQty", qty(r.get("packQty"))));
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    private Map<String, Object> row(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE ib.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Barcode tidak ditemukan.");
        }
        rows.get(0).put("packQty", qty(rows.get(0).get("packQty")));
        return rows.get(0);
    }

    /** Satu barcode hanya untuk satu barang, dan tidak boleh sama dengan kode barang lain (hasil pindai jadi ambigu). */
    private void assertFree(BarcodeInput b, String selfId) {
        Integer item = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_items WHERE id = :i", map("i", b.itemId()), Integer.class);
        if (item == null || item == 0) {
            throw ErpException.business("Barang tidak ditemukan.");
        }
        List<Map<String, Object>> used = jdbc.queryForList("SELECT i.code, i.name" + FROM + " WHERE erp_barcode_key(ib.barcode) = erp_barcode_key(:c) "
                + "AND ib.id <> :self", map("c", b.barcode(), "self", selfId == null ? "" : selfId));
        if (!used.isEmpty()) {
            throw ErpException.business("Barcode " + b.barcode() + " sudah dipakai " + used.get(0).get("code") + " · " + used.get(0).get("name") + ".");
        }
        List<Map<String, Object>> code = jdbc.queryForList("SELECT code, name FROM inventory_items WHERE upper(code) = upper(:c) AND id <> :i",
                map("c", b.barcode(), "i", b.itemId()));
        if (!code.isEmpty()) {
            throw ErpException.business("Barcode " + b.barcode() + " sama dengan kode barang " + code.get(0).get("name") + ".");
        }
    }

    @ErpTx
    public Map<String, Object> create(BarcodeInput b, String userId) {
        em.flush();
        assertFree(b, null);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO item_barcodes (id, item_id, barcode, label, pack_qty, created_by_id) VALUES (:id, :i, :c, :label, :q, :uid)",
                map("id", id, "i", b.itemId(), "c", b.barcode(), "label", b.label(), "q", b.packQty(), "uid", userId));
        return row(id);
    }

    @ErpTx
    public Map<String, Object> update(String id, BarcodeInput b) {
        Map<String, Object> current = row(id);
        if (!b.itemId().equals(current.get("itemId"))) {
            throw ErpException.business("Barang pada barcode tidak bisa diganti. Hapus lalu daftarkan ulang.");
        }
        assertFree(b, id);
        jdbc.update("UPDATE item_barcodes SET barcode = :c, label = :label, pack_qty = :q, updated_at = (now() AT TIME ZONE 'UTC') WHERE id = :id",
                map("id", id, "c", b.barcode(), "label", b.label(), "q", b.packQty()));
        return row(id);
    }

    @ErpTx
    public void delete(String id) {
        if (jdbc.update("DELETE FROM item_barcodes WHERE id = :id", map("id", id)) == 0) {
            throw ErpException.notFound("Barcode tidak ditemukan.");
        }
    }
}
