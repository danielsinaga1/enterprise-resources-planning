package id.neravoxa.erp.pricing;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static id.neravoxa.erp.pricing.PricingSql.blankToNull;
import static id.neravoxa.erp.pricing.PricingSql.has;
import static id.neravoxa.erp.pricing.PricingSql.iso;
import static id.neravoxa.erp.pricing.PricingSql.map;

/**
 * Grup pelanggan & grup barang penjualan (grup diskon).
 *
 * <pre>
 *   Grup pelanggan : anggota = pelanggan yang party_sales_terms.customer_group_id-nya grup ini (satu grup per pelanggan).
 *   Grup barang    : anggota = barang/jasa di sales_item_group_members (satu grup per barang/jasa).
 *   Simpan anggota : daftar anggota menggantikan seluruh anggota lama; anggota yang sedang di grup lain dipindahkan.
 *   Hapus          : ditolak selama grup dipakai aturan diskon, aturan komisi, atau perjanjian rebate (nonaktifkan saja).
 * </pre>
 * Grup nonaktif tidak dipakai saat mencari aturan diskon & komisi.
 */
@Service
public class ErpSalesGroupService {

    private final NamedParameterJdbcTemplate jdbc;

    public ErpSalesGroupService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    record Header(String code, String name, String notes, boolean active) {
        static Header parse(JsonNode raw, String label) {
            if (raw == null || !raw.isObject()) {
                throw ErpException.business("Body request tidak valid.");
            }
            String code = blankToNull(raw.path("code").asText(null));
            String name = blankToNull(raw.path("name").asText(null));
            if (code == null) {
                throw ErpException.business("Kode " + label + " wajib diisi.");
            }
            if (code.length() > 30) {
                throw ErpException.business("Kode " + label + " maksimal 30 karakter.");
            }
            if (name == null) {
                throw ErpException.business("Nama " + label + " wajib diisi.");
            }
            JsonNode active = raw.get("isActive");
            return new Header(code, name, blankToNull(raw.path("notes").asText(null)), active == null || active.isNull() || active.asBoolean());
        }
    }

    private void assertUniqueCode(String table, String code, String selfId, String label) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM " + table + " WHERE lower(code) = lower(:code) AND id <> :self",
                map("code", code, "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Kode " + label + " " + code + " sudah dipakai.");
        }
    }

    /** Jumlah pemakaian grup oleh aturan & perjanjian; pesan penolakan hapus bila dipakai. */
    private void assertUnused(String column, String id, String label) {
        int discounts = count("SELECT CAST(count(*) AS int) FROM sales_discount_rules WHERE " + column + " = :id", id);
        int commissions = count("SELECT CAST(count(*) AS int) FROM sales_commission_rules WHERE " + column + " = :id", id);
        int rebates = count("SELECT CAST(count(*) AS int) FROM sales_rebate_agreements WHERE " + column + " = :id", id);
        List<String> parts = new ArrayList<>();
        if (discounts > 0) {
            parts.add(discounts + " aturan diskon");
        }
        if (commissions > 0) {
            parts.add(commissions + " aturan komisi");
        }
        if (rebates > 0) {
            parts.add(rebates + " perjanjian rebate");
        }
        if (!parts.isEmpty()) {
            throw ErpException.business(label + " masih dipakai " + String.join(", ", parts) + ". Ubah atau hapus aturannya dulu, atau nonaktifkan grup ini.");
        }
    }

    private int count(String sql, String id) {
        Integer n = jdbc.queryForObject(sql, map("id", id), Integer.class);
        return n == null ? 0 : n;
    }

    // ───────────────────────────── grup pelanggan ─────────────────────────────

    private static final String CG_COLUMNS = "g.id, g.code, g.name, g.notes, g.is_active AS \"isActive\", "
            + "(SELECT CAST(count(*) AS int) FROM party_sales_terms t WHERE t.customer_group_id = g.id) AS \"memberCount\", "
            + "(SELECT CAST(count(*) AS int) FROM sales_discount_rules r WHERE r.customer_group_id = g.id) AS \"discountRuleCount\", "
            + "(SELECT CAST(count(*) AS int) FROM sales_rebate_agreements r WHERE r.customer_group_id = g.id) AS \"rebateCount\", "
            + iso("g.updated_at") + " AS \"updatedAt\"";

    /** GET /sales-pricing/customer-groups (?search, activeOnly). */
    @ErpTx(readOnly = true)
    public Map<String, Object> customerGroups(Map<String, String> query) {
        return groups("sales_customer_groups", CG_COLUMNS, query);
    }

    private Map<String, Object> groups(String table, String columns, Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 100, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (g.code ILIKE :like OR g.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        if (ListQuery.bool(query, "activeOnly")) {
            where.append(" AND g.is_active = TRUE");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM " + table + " g" + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + columns + " FROM " + table + " g" + where
                + " ORDER BY g.is_active DESC, g.code LIMIT :limit OFFSET :offset", p);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** GET /sales-pricing/customer-groups/:id — beserta anggota. */
    @ErpTx(readOnly = true)
    public Map<String, Object> customerGroup(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + CG_COLUMNS + " FROM sales_customer_groups g WHERE g.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Grup pelanggan tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        r.put("members", jdbc.queryForList("SELECT p.id AS \"partyId\", p.name AS \"partyName\", p.is_active AS \"isActive\" FROM party_sales_terms t "
                + "JOIN parties p ON p.id = t.party_id WHERE t.customer_group_id = :id ORDER BY p.name", map("id", id)));
        return r;
    }

    /** GET /sales-pricing/customer-groups/members — keanggotaan semua pelanggan (petunjuk "pindah dari grup" di form). */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> customerMemberships() {
        return jdbc.queryForList("SELECT t.party_id AS \"partyId\", g.id AS \"groupId\", g.code AS \"groupCode\", g.name AS \"groupName\" "
                + "FROM party_sales_terms t JOIN sales_customer_groups g ON g.id = t.customer_group_id ORDER BY g.code", map());
    }

    private List<String> memberPartyIds(JsonNode raw) {
        JsonNode m = raw.get("memberIds");
        if (m == null || m.isNull()) {
            return null;
        }
        if (!m.isArray()) {
            throw ErpException.business("Daftar anggota tidak valid.");
        }
        Set<String> ids = new LinkedHashSet<>();
        for (JsonNode n : m) {
            String id = blankToNull(n.asText(null));
            if (id != null) {
                ids.add(id);
            }
        }
        if (ids.size() > 5000) {
            throw ErpException.business("Maksimal 5.000 anggota per grup.");
        }
        return new ArrayList<>(ids);
    }

    private void writeCustomerMembers(String groupId, List<String> partyIds, String userId) {
        if (partyIds == null) {
            return;
        }
        for (String partyId : partyIds) {
            List<String> type = jdbc.queryForList("SELECT party_type FROM parties WHERE id = :id", map("id", partyId), String.class);
            if (type.isEmpty()) {
                throw ErpException.business("Pelanggan anggota grup tidak ditemukan.");
            }
            if ("Supplier".equals(type.get(0))) {
                throw ErpException.business("Anggota grup pelanggan harus pelanggan, bukan pemasok.");
            }
        }
        Map<String, Object> p = map("g", groupId, "ids", partyIds.isEmpty() ? List.of("") : partyIds, "uid", userId);
        jdbc.update("UPDATE party_sales_terms SET customer_group_id = NULL, updated_at = " + PricingSql.NOW_UTC
                + " WHERE customer_group_id = :g AND party_id NOT IN (:ids)", p);
        for (String partyId : partyIds) {
            jdbc.update("INSERT INTO party_sales_terms (party_id, customer_group_id, updated_by_id, updated_at) VALUES (:id, :g, :uid, "
                    + PricingSql.NOW_UTC + ") ON CONFLICT (party_id) DO UPDATE SET customer_group_id = EXCLUDED.customer_group_id, "
                    + "updated_by_id = EXCLUDED.updated_by_id, updated_at = EXCLUDED.updated_at", map("id", partyId, "g", groupId, "uid", userId));
        }
    }

    /** POST /sales-pricing/customer-groups — body {code, name, notes, isActive, memberIds?}. */
    @ErpTx
    public Map<String, Object> createCustomerGroup(JsonNode raw, String userId) {
        Header h = Header.parse(raw, "grup pelanggan");
        assertUniqueCode("sales_customer_groups", h.code(), null, "grup pelanggan");
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO sales_customer_groups (id, code, name, notes, is_active, created_by_id, created_at, updated_at) VALUES (:id, :code, "
                + ":name, :notes, :active, :uid, " + PricingSql.NOW_UTC + ", " + PricingSql.NOW_UTC + ")",
                map("id", id, "code", h.code(), "name", h.name(), "notes", h.notes(), "active", h.active(), "uid", userId));
        writeCustomerMembers(id, memberPartyIds(raw), userId);
        return customerGroup(id);
    }

    /** PUT /sales-pricing/customer-groups/:id — anggota diganti bila memberIds dikirim. */
    @ErpTx
    public Map<String, Object> updateCustomerGroup(String id, JsonNode raw, String userId) {
        customerGroup(id);
        Header h = Header.parse(raw, "grup pelanggan");
        assertUniqueCode("sales_customer_groups", h.code(), id, "grup pelanggan");
        jdbc.update("UPDATE sales_customer_groups SET code = :code, name = :name, notes = :notes, is_active = :active, updated_at = " + PricingSql.NOW_UTC
                + " WHERE id = :id", map("id", id, "code", h.code(), "name", h.name(), "notes", h.notes(), "active", h.active()));
        writeCustomerMembers(id, memberPartyIds(raw), userId);
        return customerGroup(id);
    }

    /** DELETE /sales-pricing/customer-groups/:id — anggota dilepas; ditolak bila dipakai aturan/perjanjian. */
    @ErpTx
    public void deleteCustomerGroup(String id) {
        customerGroup(id);
        assertUnused("customer_group_id", id, "Grup pelanggan");
        jdbc.update("DELETE FROM sales_customer_groups WHERE id = :id", map("id", id));
    }

    // ───────────────────────────── grup barang ─────────────────────────────

    private static final String IG_COLUMNS = "g.id, g.code, g.name, g.notes, g.is_active AS \"isActive\", "
            + "(SELECT CAST(count(*) AS int) FROM sales_item_group_members m WHERE m.group_id = g.id) AS \"memberCount\", "
            + "(SELECT CAST(count(*) AS int) FROM sales_discount_rules r WHERE r.item_group_id = g.id) AS \"discountRuleCount\", "
            + "(SELECT CAST(count(*) AS int) FROM sales_rebate_agreements r WHERE r.item_group_id = g.id) AS \"rebateCount\", "
            + iso("g.updated_at") + " AS \"updatedAt\"";

    /** GET /sales-pricing/item-groups (?search, activeOnly). */
    @ErpTx(readOnly = true)
    public Map<String, Object> itemGroups(Map<String, String> query) {
        return groups("sales_item_groups", IG_COLUMNS, query);
    }

    /** GET /sales-pricing/item-groups/:id — beserta anggota. */
    @ErpTx(readOnly = true)
    public Map<String, Object> itemGroup(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + IG_COLUMNS + " FROM sales_item_groups g WHERE g.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Grup barang tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        r.put("members", jdbc.queryForList("SELECT m.inventory_item_id AS \"inventoryItemId\", m.service_item_id AS \"serviceItemId\", "
                + "COALESCE(ii.code, sv.code) AS code, COALESCE(ii.name, sv.name) AS name, COALESCE(ii.unit, sv.unit) AS unit "
                + "FROM sales_item_group_members m LEFT JOIN inventory_items ii ON ii.id = m.inventory_item_id "
                + "LEFT JOIN service_items sv ON sv.id = m.service_item_id WHERE m.group_id = :id ORDER BY COALESCE(ii.name, sv.name)", map("id", id)));
        return r;
    }

    /** GET /sales-pricing/item-groups/members — keanggotaan semua barang/jasa. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> itemMemberships() {
        return jdbc.queryForList("SELECT m.inventory_item_id AS \"inventoryItemId\", m.service_item_id AS \"serviceItemId\", g.id AS \"groupId\", "
                + "g.code AS \"groupCode\", g.name AS \"groupName\" FROM sales_item_group_members m JOIN sales_item_groups g ON g.id = m.group_id "
                + "ORDER BY g.code", map());
    }

    private record Member(String inventoryItemId, String serviceItemId) {
    }

    private List<Member> members(JsonNode raw) {
        JsonNode m = raw.get("members");
        if (m == null || m.isNull()) {
            return null;
        }
        if (!m.isArray()) {
            throw ErpException.business("Daftar anggota tidak valid.");
        }
        if (m.size() > 5000) {
            throw ErpException.business("Maksimal 5.000 anggota per grup.");
        }
        List<Member> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int n = 1;
        for (JsonNode it : m) {
            String item = blankToNull(it.path("inventoryItemId").asText(null));
            String svc = blankToNull(it.path("serviceItemId").asText(null));
            if (has(item) == has(svc)) {
                throw ErpException.business("Anggota " + n + ": pilih satu barang atau satu jasa.");
            }
            if (!seen.add(item != null ? "i:" + item : "s:" + svc)) {
                throw ErpException.business("Anggota " + n + ": barang/jasa yang sama sudah ada di daftar.");
            }
            out.add(new Member(item, svc));
            n++;
        }
        return out;
    }

    private void writeItemMembers(String groupId, List<Member> list) {
        if (list == null) {
            return;
        }
        jdbc.update("DELETE FROM sales_item_group_members WHERE group_id = :g", map("g", groupId));
        int n = 1;
        for (Member m : list) {
            boolean product = m.inventoryItemId() != null;
            Integer exists = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM " + (product ? "inventory_items" : "service_items") + " WHERE id = :id",
                    map("id", product ? m.inventoryItemId() : m.serviceItemId()), Integer.class);
            if (exists == null || exists == 0) {
                throw ErpException.business("Anggota " + n + ": " + (product ? "barang" : "jasa") + " tidak ditemukan.");
            }
            // Satu grup per barang/jasa: pindahkan dari grup lain.
            jdbc.update("DELETE FROM sales_item_group_members WHERE " + (product ? "inventory_item_id" : "service_item_id") + " = :id",
                    map("id", product ? m.inventoryItemId() : m.serviceItemId()));
            jdbc.update("INSERT INTO sales_item_group_members (id, group_id, inventory_item_id, service_item_id) VALUES (:id, :g, :item, :svc)",
                    map("id", UUID.randomUUID().toString(), "g", groupId, "item", m.inventoryItemId(), "svc", m.serviceItemId()));
            n++;
        }
    }

    /** POST /sales-pricing/item-groups — body {code, name, notes, isActive, members?: [{inventoryItemId|serviceItemId}]}. */
    @ErpTx
    public Map<String, Object> createItemGroup(JsonNode raw, String userId) {
        Header h = Header.parse(raw, "grup barang");
        assertUniqueCode("sales_item_groups", h.code(), null, "grup barang");
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO sales_item_groups (id, code, name, notes, is_active, created_by_id, created_at, updated_at) VALUES (:id, :code, "
                + ":name, :notes, :active, :uid, " + PricingSql.NOW_UTC + ", " + PricingSql.NOW_UTC + ")",
                map("id", id, "code", h.code(), "name", h.name(), "notes", h.notes(), "active", h.active(), "uid", userId));
        writeItemMembers(id, members(raw));
        return itemGroup(id);
    }

    /** PUT /sales-pricing/item-groups/:id — anggota diganti bila members dikirim. */
    @ErpTx
    public Map<String, Object> updateItemGroup(String id, JsonNode raw) {
        itemGroup(id);
        Header h = Header.parse(raw, "grup barang");
        assertUniqueCode("sales_item_groups", h.code(), id, "grup barang");
        jdbc.update("UPDATE sales_item_groups SET code = :code, name = :name, notes = :notes, is_active = :active, updated_at = " + PricingSql.NOW_UTC
                + " WHERE id = :id", map("id", id, "code", h.code(), "name", h.name(), "notes", h.notes(), "active", h.active()));
        writeItemMembers(id, members(raw));
        return itemGroup(id);
    }

    /** DELETE /sales-pricing/item-groups/:id — ditolak bila dipakai aturan/perjanjian. */
    @ErpTx
    public void deleteItemGroup(String id) {
        itemGroup(id);
        assertUnused("item_group_id", id, "Grup barang");
        jdbc.update("DELETE FROM sales_item_groups WHERE id = :id", map("id", id));
    }
}
