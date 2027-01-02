package id.neravoxa.erp.pricing;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.util.List;
import java.util.Map;

/**
 * Cakupan pelanggan × barang yang dipakai bersama aturan diskon, perjanjian rebate, dan aturan komisi.
 *
 * <pre>
 *   Pelanggan : party_id (pelanggan tertentu) | customer_group_id (grup pelanggan) | keduanya kosong (semua pelanggan).
 *   Barang    : inventory_item_id | service_item_id | item_group_id (grup barang) | semuanya kosong (semua barang & jasa).
 *   Peringkat : tertentu = 2, grup = 1, semua = 0 — dipakai memilih aturan paling spesifik.
 * </pre>
 * Kolom label memakai alias tabel aturan {@code r} dan join {@link #LABEL_JOINS}.
 */
public final class SalesScope {

    private SalesScope() {
    }

    public record Input(String partyId, String customerGroupId, String itemGroupId, String inventoryItemId, String serviceItemId) {

        public static Input of(JsonNode raw) {
            return new Input(text(raw, "partyId"), text(raw, "customerGroupId"), text(raw, "itemGroupId"), text(raw, "inventoryItemId"),
                    text(raw, "serviceItemId"));
        }

        private static String text(JsonNode raw, String key) {
            JsonNode n = raw == null ? null : raw.get(key);
            return n == null || n.isNull() ? null : PricingSql.blankToNull(n.asText());
        }

        public boolean hasCustomer() {
            return partyId != null || customerGroupId != null;
        }

        public Map<String, Object> params() {
            return PricingSql.map("party", partyId, "cgroup", customerGroupId, "igroup", itemGroupId, "item", inventoryItemId, "svc", serviceItemId);
        }
    }

    /** Kolom tampilan cakupan (alias tabel aturan {@code r}). */
    public static final String LABEL_COLUMNS = "r.party_id AS \"partyId\", cp.name AS \"partyName\", r.customer_group_id AS \"customerGroupId\", "
            + "cg.code AS \"customerGroupCode\", cg.name AS \"customerGroupName\", r.item_group_id AS \"itemGroupId\", ig.code AS \"itemGroupCode\", "
            + "ig.name AS \"itemGroupName\", r.inventory_item_id AS \"inventoryItemId\", r.service_item_id AS \"serviceItemId\", "
            + "COALESCE(ii.code, sv.code) AS \"itemCode\", COALESCE(ii.name, sv.name) AS \"itemName\", COALESCE(ii.unit, sv.unit) AS \"itemUnit\"";

    public static final String LABEL_JOINS = " LEFT JOIN parties cp ON cp.id = r.party_id LEFT JOIN sales_customer_groups cg ON cg.id = r.customer_group_id "
            + "LEFT JOIN sales_item_groups ig ON ig.id = r.item_group_id LEFT JOIN inventory_items ii ON ii.id = r.inventory_item_id "
            + "LEFT JOIN service_items sv ON sv.id = r.service_item_id";

    /** Peringkat kespesifikan cakupan pelanggan (SQL, alias {@code r}). */
    public static final String CUSTOMER_RANK = "(CASE WHEN r.party_id IS NOT NULL THEN 2 WHEN r.customer_group_id IS NOT NULL THEN 1 ELSE 0 END)";
    /** Peringkat kespesifikan cakupan barang (SQL, alias {@code r}). */
    public static final String ITEM_RANK = "(CASE WHEN r.inventory_item_id IS NOT NULL OR r.service_item_id IS NOT NULL THEN 2 "
            + "WHEN r.item_group_id IS NOT NULL THEN 1 ELSE 0 END)";

    /** Grup pelanggan aktif seorang pelanggan (null bila tidak ada). */
    public static String customerGroupOf(NamedParameterJdbcTemplate jdbc, String partyId) {
        if (!PricingSql.has(partyId)) {
            return null;
        }
        List<String> g = jdbc.queryForList("SELECT t.customer_group_id FROM party_sales_terms t JOIN sales_customer_groups g ON g.id = t.customer_group_id "
                + "AND g.is_active = TRUE WHERE t.party_id = :p", PricingSql.map("p", partyId), String.class);
        return g.isEmpty() ? null : g.get(0);
    }

    /** Grup barang aktif sebuah barang/jasa (null bila tidak ada). */
    public static String itemGroupOf(NamedParameterJdbcTemplate jdbc, String inventoryItemId, String serviceItemId) {
        if (!PricingSql.has(inventoryItemId) && !PricingSql.has(serviceItemId)) {
            return null;
        }
        List<String> g = jdbc.queryForList("SELECT m.group_id FROM sales_item_group_members m JOIN sales_item_groups g ON g.id = m.group_id "
                        + "AND g.is_active = TRUE WHERE " + (PricingSql.has(inventoryItemId) ? "m.inventory_item_id = :id" : "m.service_item_id = :id"),
                PricingSql.map("id", PricingSql.has(inventoryItemId) ? inventoryItemId : serviceItemId), String.class);
        return g.isEmpty() ? null : g.get(0);
    }

    /**
     * Validasi & cek keberadaan cakupan. {@code customerRequired}: pelanggan atau grup pelanggan wajib (perjanjian rebate).
     */
    public static void validate(NamedParameterJdbcTemplate jdbc, Input s, boolean customerRequired) {
        if (s.partyId() != null && s.customerGroupId() != null) {
            throw ErpException.business("Pilih pelanggan atau grup pelanggan, tidak keduanya.");
        }
        if (customerRequired && !s.hasCustomer()) {
            throw ErpException.business("Pilih pelanggan atau grup pelanggan.");
        }
        int items = (s.itemGroupId() == null ? 0 : 1) + (s.inventoryItemId() == null ? 0 : 1) + (s.serviceItemId() == null ? 0 : 1);
        if (items > 1) {
            throw ErpException.business("Pilih satu cakupan barang: barang, jasa, atau grup barang.");
        }
        if (s.partyId() != null) {
            List<String> type = jdbc.queryForList("SELECT party_type FROM parties WHERE id = :id", PricingSql.map("id", s.partyId()), String.class);
            if (type.isEmpty()) {
                throw ErpException.business("Pelanggan tidak ditemukan.");
            }
            if ("Supplier".equals(type.get(0))) {
                throw ErpException.business("Mitra yang dipilih bukan pelanggan.");
            }
        }
        exists(jdbc, "sales_customer_groups", s.customerGroupId(), "Grup pelanggan tidak ditemukan.");
        exists(jdbc, "sales_item_groups", s.itemGroupId(), "Grup barang tidak ditemukan.");
        exists(jdbc, "inventory_items", s.inventoryItemId(), "Barang tidak ditemukan.");
        exists(jdbc, "service_items", s.serviceItemId(), "Jasa tidak ditemukan.");
    }

    private static void exists(NamedParameterJdbcTemplate jdbc, String table, String id, String message) {
        if (id == null) {
            return;
        }
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM " + table + " WHERE id = :id", PricingSql.map("id", id), Integer.class);
        if (n == null || n == 0) {
            throw ErpException.business(message);
        }
    }

    /** Status masa berlaku pada {@code :today} (alias {@code r}): Inactive | Scheduled | Expired | Active. */
    public static final String STATUS = "CASE WHEN NOT r.is_active THEN 'Inactive' WHEN r.valid_from IS NOT NULL AND r.valid_from > CAST(:today AS date) "
            + "THEN 'Scheduled' WHEN r.valid_to IS NOT NULL AND r.valid_to < CAST(:today AS date) THEN 'Expired' ELSE 'Active' END";
}
