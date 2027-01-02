package id.neravoxa.erp.bonded;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.bonded.KbRequests.BulkItemInput;
import id.neravoxa.erp.bonded.KbRequests.DocTypeInput;
import id.neravoxa.erp.bonded.KbRequests.ItemInput;
import id.neravoxa.erp.bonded.KbRequests.SettingsInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.bonded.KbSql.blankToNull;
import static id.neravoxa.erp.bonded.KbSql.day;
import static id.neravoxa.erp.bonded.KbSql.has;
import static id.neravoxa.erp.bonded.KbSql.map;

/**
 * Master Kawasan Berikat: profil penyelenggara & gudang berikat, jenis dokumen pabean, dan kelompok barang KB per item.
 */
@Service
public class ErpKbMasterService {

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpKbMasterService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ───────────────────────────── cakupan gudang ─────────────────────────────

    /** Gudang berikat: semua gudang, atau hanya yang terdaftar di kb_warehouses. */
    public record Scope(boolean allWarehouses) {

        /** Kondisi SQL bahwa gudang {@code column} termasuk gudang berikat. */
        public String warehouse(String column) {
            return allWarehouses ? "TRUE" : column + " IN (SELECT warehouse_id FROM kb_warehouses)";
        }

        /** Kondisi SQL bahwa gerakan {@code alias} bukan pindah gudang antar-gudang berikat (internal). */
        public String notInternalTransfer(String alias) {
            if (allWarehouses) {
                return alias + ".reference_type IS DISTINCT FROM 'StockTransfer'";
            }
            return "NOT (" + alias + ".reference_type = 'StockTransfer' AND EXISTS (SELECT 1 FROM stock_transfers st "
                    + "WHERE st.id = " + alias + ".reference_id AND st.from_warehouse_id IN (SELECT warehouse_id FROM kb_warehouses) "
                    + "AND st.to_warehouse_id IN (SELECT warehouse_id FROM kb_warehouses)))";
        }
    }

    @ErpTx(readOnly = true)
    public Scope scope() {
        em.flush();
        List<Boolean> rows = jdbc.queryForList("SELECT all_warehouses_bonded FROM kb_settings WHERE id = 'default'", map(), Boolean.class);
        return new Scope(rows.isEmpty() || !Boolean.FALSE.equals(rows.get(0)));
    }

    // ───────────────────────────── profil ─────────────────────────────

    /** GET /bonded/settings — profil + daftar gudang dengan tanda gudang berikat. */
    @ErpTx(readOnly = true)
    public Map<String, Object> settings() {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT is_enabled AS \"isEnabled\", operator_name AS \"operatorName\", "
                + "license_number AS \"licenseNumber\", " + day("license_date") + " AS \"licenseDate\", customs_office AS \"customsOffice\", "
                + day("start_date") + " AS \"startDate\", all_warehouses_bonded AS \"allWarehousesBonded\" FROM kb_settings WHERE id = 'default'", map());
        Map<String, Object> out = rows.isEmpty()
                ? map("isEnabled", false, "operatorName", null, "licenseNumber", null, "licenseDate", null, "customsOffice", null,
                "startDate", null, "allWarehousesBonded", true)
                : new LinkedHashMap<>(rows.get(0));
        out.put("warehouses", jdbc.queryForList("SELECT w.id, w.code, w.name, w.is_active AS \"isActive\", "
                + "(k.warehouse_id IS NOT NULL) AS \"isBonded\" FROM warehouses w LEFT JOIN kb_warehouses k ON k.warehouse_id = w.id "
                + "ORDER BY w.sort_order, w.name", map()));
        out.put("unclassifiedItems", jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_items i WHERE i.is_active = TRUE "
                + "AND NOT EXISTS (SELECT 1 FROM kb_item_profiles p WHERE p.item_id = i.id)", map(), Integer.class));
        return out;
    }

    /** PUT /bonded/settings. */
    @ErpTx
    public Map<String, Object> updateSettings(SettingsInput b, String userId) {
        boolean all = b.allWarehousesBonded() == null || b.allWarehousesBonded();
        List<String> warehouseIds = b.warehouseIds() == null ? List.of() : new LinkedHashSet<>(b.warehouseIds()).stream().filter(KbSql::has).toList();
        if (!all) {
            if (warehouseIds.isEmpty()) {
                throw ErpException.business("Pilih minimal satu gudang berikat, atau tandai semua gudang sebagai gudang berikat.");
            }
            Integer found = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM warehouses WHERE id IN (:ids)", map("ids", warehouseIds), Integer.class);
            if (found == null || found != warehouseIds.size()) {
                throw ErpException.business("Sebagian gudang tidak ditemukan.");
            }
        }
        Map<String, Object> p = map("enabled", Boolean.TRUE.equals(b.isEnabled()), "operator", blankToNull(b.operatorName()),
                "license", blankToNull(b.licenseNumber()), "licenseDate", has(b.licenseDate()) ? KbSql.date(b.licenseDate(), "Tanggal izin").toString() : null,
                "office", blankToNull(b.customsOffice()), "start", has(b.startDate()) ? KbSql.date(b.startDate(), "Tanggal mulai").toString() : null,
                "all", all, "uid", userId);
        int n = jdbc.update("UPDATE kb_settings SET is_enabled = :enabled, operator_name = :operator, license_number = :license, "
                + "license_date = CAST(:licenseDate AS date), customs_office = :office, start_date = CAST(:start AS date), "
                + "all_warehouses_bonded = :all, updated_by_id = :uid, updated_at = " + KbSql.NOW_UTC + " WHERE id = 'default'", p);
        if (n == 0) {
            jdbc.update("INSERT INTO kb_settings (id, is_enabled, operator_name, license_number, license_date, customs_office, start_date, "
                    + "all_warehouses_bonded, updated_by_id) VALUES ('default', :enabled, :operator, :license, CAST(:licenseDate AS date), "
                    + ":office, CAST(:start AS date), :all, :uid)", p);
        }
        jdbc.update("DELETE FROM kb_warehouses", map());
        if (!all) {
            for (String id : warehouseIds) {
                jdbc.update("INSERT INTO kb_warehouses (warehouse_id) VALUES (:id)", map("id", id));
            }
        }
        return settings();
    }

    // ───────────────────────────── jenis dokumen ─────────────────────────────

    private static final String TYPE_COLUMNS = "t.id, t.code, t.direction, t.name, t.is_active AS \"isActive\", t.sort_order AS \"sortOrder\", "
            + "(SELECT CAST(count(*) AS int) FROM kb_documents d WHERE d.doc_type_id = t.id) AS \"usedCount\"";

    /** GET /bonded/document-types. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> docTypes(boolean activeOnly) {
        return jdbc.queryForList("SELECT " + TYPE_COLUMNS + " FROM kb_document_types t"
                + (activeOnly ? " WHERE t.is_active = TRUE" : "") + " ORDER BY t.direction, t.sort_order, t.code", map());
    }

    /** Jenis dokumen (id, kode, arah) untuk validasi dokumen pabean. */
    record DocType(String id, String code, String direction, boolean active) {
    }

    @ErpTx(readOnly = true)
    public DocType docType(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, code, direction, is_active FROM kb_document_types WHERE id = :id",
                map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.business("Jenis dokumen pabean tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        return new DocType((String) r.get("id"), (String) r.get("code"), (String) r.get("direction"), Boolean.TRUE.equals(r.get("is_active")));
    }

    @ErpTx
    public Map<String, Object> createDocType(DocTypeInput b) {
        assertUniqueType(b.code().trim(), b.direction(), null);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO kb_document_types (id, code, direction, name, is_active, sort_order) VALUES (:id, :code, :dir, :name, :active, :sort)",
                map("id", id, "code", b.code().trim(), "dir", b.direction(), "name", b.name().trim(),
                        "active", b.isActive() == null || b.isActive(), "sort", b.sortOrder() == null ? 500 : b.sortOrder()));
        return typeRow(id);
    }

    @ErpTx
    public Map<String, Object> updateDocType(String id, DocTypeInput b) {
        Map<String, Object> current = typeRow(id);
        if (!b.direction().equals(current.get("direction")) && ((Number) current.get("usedCount")).intValue() > 0) {
            throw ErpException.business("Arah jenis dokumen yang sudah dipakai tidak bisa diubah.");
        }
        assertUniqueType(b.code().trim(), b.direction(), id);
        jdbc.update("UPDATE kb_document_types SET code = :code, direction = :dir, name = :name, is_active = :active, sort_order = :sort, "
                + "updated_at = " + KbSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "code", b.code().trim(), "dir", b.direction(), "name", b.name().trim(),
                        "active", b.isActive() == null || b.isActive(),
                        "sort", b.sortOrder() == null ? current.get("sortOrder") : b.sortOrder()));
        return typeRow(id);
    }

    private void assertUniqueType(String code, String direction, String selfId) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM kb_document_types WHERE code = :c AND direction = :d AND id <> :self",
                map("c", code, "d", direction, "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Jenis dokumen " + code + " (" + (KbSql.IN.equals(direction) ? "pemasukan" : "pengeluaran") + ") sudah ada.");
        }
    }

    private Map<String, Object> typeRow(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + TYPE_COLUMNS + " FROM kb_document_types t WHERE t.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Jenis dokumen pabean tidak ditemukan.");
        }
        return rows.get(0);
    }

    // ───────────────────────────── kelompok barang ─────────────────────────────

    /** GET /bonded/items — item persediaan aktif beserta kelompok KB & HS. */
    @ErpTx(readOnly = true)
    public Map<String, Object> items(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE i.is_active = TRUE");
        String category = ListQuery.str(query, "category");
        if ("none".equals(category)) {
            where.append(" AND k.item_id IS NULL");
        } else if (category != null) {
            if (!KbSql.CATEGORIES.contains(category)) {
                throw ErpException.business("Kelompok barang KB tidak dikenal.");
            }
            where.append(" AND k.category = :cat");
            p.put("cat", category);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (i.code ILIKE :like OR i.name ILIKE :like OR i.category ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        String from = " FROM inventory_items i LEFT JOIN kb_item_profiles k ON k.item_id = i.id";
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + from + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT i.id, i.code, i.name, i.unit, i.category AS \"itemCategory\", "
                + "k.category AS \"kbCategory\", k.hs_code AS \"hsCode\", i.current_stock AS \"currentStock\"" + from + where
                + " ORDER BY (k.item_id IS NULL) DESC, i.name LIMIT :limit OFFSET :offset", p);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** PUT /bonded/items/:itemId — kategori kosong menghapus profil (item keluar dari laporan KB). */
    @ErpTx
    public Map<String, Object> updateItem(String itemId, ItemInput b) {
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_items WHERE id = :id", map("id", itemId), Integer.class);
        if (n == null || n == 0) {
            throw ErpException.business("Item tidak ditemukan.");
        }
        String hs = has(b.hsCode()) ? b.hsCode().replaceAll("[.\\s]", "") : null;
        if (!has(b.category())) {
            jdbc.update("DELETE FROM kb_item_profiles WHERE item_id = :id", map("id", itemId));
            return map("itemId", itemId, "kbCategory", null, "hsCode", null);
        }
        upsertItem(itemId, b.category(), hs);
        return map("itemId", itemId, "kbCategory", b.category(), "hsCode", hs);
    }

    /** POST /bonded/items/bulk — set (atau hapus) kelompok banyak item; HS yang sudah ada dipertahankan. */
    @ErpTx
    public Map<String, Object> bulkItems(BulkItemInput b) {
        List<String> ids = b.itemIds().stream().distinct().toList();
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_items WHERE id IN (:ids)", map("ids", ids), Integer.class);
        if (n == null || n != ids.size()) {
            throw ErpException.business("Sebagian item tidak ditemukan.");
        }
        if (!has(b.category())) {
            jdbc.update("DELETE FROM kb_item_profiles WHERE item_id IN (:ids)", map("ids", ids));
        } else {
            for (String id : ids) {
                jdbc.update("INSERT INTO kb_item_profiles (item_id, category, updated_at) VALUES (:id, :cat, " + KbSql.NOW_UTC + ") "
                        + "ON CONFLICT (item_id) DO UPDATE SET category = EXCLUDED.category, updated_at = EXCLUDED.updated_at",
                        map("id", id, "cat", b.category()));
            }
        }
        return map("updated", ids.size());
    }

    private void upsertItem(String itemId, String category, String hs) {
        jdbc.update("INSERT INTO kb_item_profiles (item_id, category, hs_code, updated_at) VALUES (:id, :cat, :hs, " + KbSql.NOW_UTC + ") "
                + "ON CONFLICT (item_id) DO UPDATE SET category = EXCLUDED.category, hs_code = EXCLUDED.hs_code, updated_at = EXCLUDED.updated_at",
                map("id", itemId, "cat", category, "hs", hs));
    }
}
