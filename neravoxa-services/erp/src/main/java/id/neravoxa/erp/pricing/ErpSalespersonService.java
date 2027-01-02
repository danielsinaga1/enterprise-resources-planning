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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.pricing.PricingSql.blankToNull;
import static id.neravoxa.erp.pricing.PricingSql.iso;
import static id.neravoxa.erp.pricing.PricingSql.map;

/**
 * Sales / agen penjualan.
 *
 * <pre>
 *   Mitra    : party_id = mitra penerima komisi; baris utang komisi di jurnal memakai mitra ini (bisa dibayar lewat
 *              transaksi bank/kas ke akun utang komisi). Boleh kosong.
 *   Pengguna : user_id opsional (sales yang juga pengguna aplikasi).
 *   Dipakai  : sales bawaan pelanggan (party_sales_terms), Sales Order, invoice, aturan & perhitungan komisi.
 *   Hapus    : ditolak bila sudah dipakai di dokumen atau perhitungan komisi — nonaktifkan saja.
 * </pre>
 */
@Service
public class ErpSalespersonService {

    private final NamedParameterJdbcTemplate jdbc;

    public ErpSalespersonService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final String COLUMNS = "s.id, s.code, s.name, s.user_id AS \"userId\", u.full_name AS \"userName\", s.party_id AS \"partyId\", "
            + "p.name AS \"partyName\", s.phone, s.email, s.is_active AS \"isActive\", s.notes, "
            + "(SELECT CAST(count(*) AS int) FROM party_sales_terms t WHERE t.salesperson_id = s.id) AS \"customerCount\", "
            + "(SELECT CAST(count(*) AS int) FROM sales_commission_rules r WHERE r.salesperson_id = s.id) AS \"ruleCount\", "
            + iso("s.updated_at") + " AS \"updatedAt\"";
    private static final String FROM = " FROM sales_people s LEFT JOIN users u ON u.id = s.user_id LEFT JOIN parties p ON p.id = s.party_id";

    /** GET /sales-pricing/salespeople (?search, activeOnly). */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 100, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (s.code ILIKE :like OR s.name ILIKE :like OR p.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        if (ListQuery.bool(query, "activeOnly")) {
            where.append(" AND s.is_active = TRUE");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where + " ORDER BY s.is_active DESC, s.name LIMIT :limit OFFSET :offset", p);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** GET /sales-pricing/salespeople/:id. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE s.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Sales tidak ditemukan.");
        }
        return rows.get(0);
    }

    /** Pastikan sales ada (dan aktif bila {@code requireActive}); dipakai form dokumen & aturan. */
    public void assertUsable(String id, boolean requireActive) {
        List<Boolean> active = jdbc.queryForList("SELECT is_active FROM sales_people WHERE id = :id", map("id", id), Boolean.class);
        if (active.isEmpty()) {
            throw ErpException.business("Sales tidak ditemukan.");
        }
        if (requireActive && !Boolean.TRUE.equals(active.get(0))) {
            throw ErpException.business("Sales nonaktif; pilih sales yang aktif.");
        }
    }

    /**
     * Sales Sales Order (kolom di luar entity): {@code salespersonId} dari body bila dikirim (null = kosongkan); bila tidak
     * dikirim, SO baru memakai sales bawaan pelanggan dan SO yang diedit tidak berubah.
     */
    public void applyToOrder(String salesOrderId, JsonNode raw, String partyId, boolean creating) {
        JsonNode n = raw == null ? null : raw.get("salespersonId");
        String sp;
        if (n != null) {
            sp = n.isNull() ? null : blankToNull(n.asText());
            if (sp != null) {
                assertUsable(sp, true);
            }
        } else if (creating) {
            List<String> def = jdbc.queryForList("SELECT t.salesperson_id FROM party_sales_terms t JOIN sales_people s ON s.id = t.salesperson_id "
                    + "AND s.is_active = TRUE WHERE t.party_id = :p", map("p", partyId), String.class);
            sp = def.isEmpty() ? null : def.get(0);
        } else {
            return;
        }
        jdbc.update("UPDATE sales_orders SET salesperson_id = :sp WHERE id = :id", map("sp", sp, "id", salesOrderId));
    }

    /** Sales sebuah Sales Order (null bila kosong): {salespersonId, salespersonCode, salespersonName}. */
    public Map<String, Object> ofOrder(String salesOrderId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT s.id AS \"salespersonId\", s.code AS \"salespersonCode\", s.name AS \"salespersonName\" "
                + "FROM sales_orders o JOIN sales_people s ON s.id = o.salesperson_id WHERE o.id = :id", map("id", salesOrderId));
        return rows.isEmpty() ? null : rows.get(0);
    }

    record Input(String code, String name, String userId, String partyId, String phone, String email, boolean active, String notes) {
    }

    private Input parse(JsonNode raw) {
        if (raw == null || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        String code = blankToNull(raw.path("code").asText(null));
        String name = blankToNull(raw.path("name").asText(null));
        if (code == null) {
            throw ErpException.business("Kode sales wajib diisi.");
        }
        if (code.length() > 30) {
            throw ErpException.business("Kode sales maksimal 30 karakter.");
        }
        if (name == null) {
            throw ErpException.business("Nama sales wajib diisi.");
        }
        String user = blankToNull(raw.path("userId").asText(null));
        String party = blankToNull(raw.path("partyId").asText(null));
        if (user != null && count("SELECT CAST(count(*) AS int) FROM users WHERE id = :id", user) == 0) {
            throw ErpException.business("Pengguna tidak ditemukan.");
        }
        if (party != null && count("SELECT CAST(count(*) AS int) FROM parties WHERE id = :id", party) == 0) {
            throw ErpException.business("Mitra penerima komisi tidak ditemukan.");
        }
        JsonNode active = raw.get("isActive");
        return new Input(code, name, user, party, blankToNull(raw.path("phone").asText(null)), blankToNull(raw.path("email").asText(null)),
                active == null || active.isNull() || active.asBoolean(), blankToNull(raw.path("notes").asText(null)));
    }

    private int count(String sql, String id) {
        Integer n = jdbc.queryForObject(sql, map("id", id), Integer.class);
        return n == null ? 0 : n;
    }

    private void assertUniqueCode(String code, String selfId) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM sales_people WHERE lower(code) = lower(:code) AND id <> :self",
                map("code", code, "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Kode sales " + code + " sudah dipakai.");
        }
    }

    private Map<String, Object> params(String id, Input b) {
        return map("id", id, "code", b.code(), "name", b.name(), "user", b.userId(), "party", b.partyId(), "phone", b.phone(), "email", b.email(),
                "active", b.active(), "notes", b.notes());
    }

    /** POST /sales-pricing/salespeople. */
    @ErpTx
    public Map<String, Object> create(JsonNode raw, String userId) {
        Input b = parse(raw);
        assertUniqueCode(b.code(), null);
        String id = UUID.randomUUID().toString();
        Map<String, Object> p = params(id, b);
        p.put("uid", userId);
        jdbc.update("INSERT INTO sales_people (id, code, name, user_id, party_id, phone, email, is_active, notes, created_by_id, created_at, updated_at) "
                + "VALUES (:id, :code, :name, :user, :party, :phone, :email, :active, :notes, :uid, " + PricingSql.NOW_UTC + ", " + PricingSql.NOW_UTC + ")", p);
        return get(id);
    }

    /** PUT /sales-pricing/salespeople/:id. */
    @ErpTx
    public Map<String, Object> update(String id, JsonNode raw) {
        get(id);
        Input b = parse(raw);
        assertUniqueCode(b.code(), id);
        jdbc.update("UPDATE sales_people SET code = :code, name = :name, user_id = :user, party_id = :party, phone = :phone, email = :email, "
                + "is_active = :active, notes = :notes, updated_at = " + PricingSql.NOW_UTC + " WHERE id = :id", params(id, b));
        return get(id);
    }

    /** DELETE /sales-pricing/salespeople/:id — ditolak bila sudah dipakai dokumen atau perhitungan komisi. */
    @ErpTx
    public void delete(String id) {
        get(id);
        int orders = count("SELECT CAST(count(*) AS int) FROM sales_orders WHERE salesperson_id = :id", id);
        int invoices = count("SELECT CAST(count(*) AS int) FROM sales_invoices WHERE salesperson_id = :id", id);
        int commissions = count("SELECT CAST(count(*) AS int) FROM sales_commission_lines WHERE salesperson_id = :id", id)
                + count("SELECT CAST(count(*) AS int) FROM sales_commission_runs WHERE salesperson_id = :id", id);
        List<String> parts = new ArrayList<>();
        if (orders > 0) {
            parts.add(orders + " Sales Order");
        }
        if (invoices > 0) {
            parts.add(invoices + " invoice");
        }
        if (commissions > 0) {
            parts.add("perhitungan komisi");
        }
        if (!parts.isEmpty()) {
            throw ErpException.business("Sales sudah dipakai di " + String.join(", ", parts) + ". Nonaktifkan saja.");
        }
        jdbc.update("DELETE FROM sales_people WHERE id = :id", map("id", id));
    }
}
