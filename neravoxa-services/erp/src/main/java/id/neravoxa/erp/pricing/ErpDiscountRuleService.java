package id.neravoxa.erp.pricing;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.pricing.PricingSql.blankToNull;
import static id.neravoxa.erp.pricing.PricingSql.day;
import static id.neravoxa.erp.pricing.PricingSql.iso;
import static id.neravoxa.erp.pricing.PricingSql.map;
import static id.neravoxa.erp.pricing.PricingSql.money;
import static id.neravoxa.erp.pricing.PricingSql.qty;

/**
 * Aturan diskon penjualan (grup diskon): pelanggan / grup pelanggan / semua × barang / grup barang / semua, dengan
 * kuantitas minimum baris dan masa berlaku.
 *
 * <pre>
 *   Pemilihan : aturan aktif yang berlaku pada tanggal dokumen, cocok dengan pelanggan & barang, dan kuantitas minimumnya
 *               ≤ kuantitas baris. Bila beberapa cocok: paling spesifik (peringkat pelanggan + barang; seri → pelanggan),
 *               lalu kuantitas minimum terbesar, lalu diskon terbesar. Grup nonaktif diabaikan.
 *   Gabungan  : diskon aturan + diskon daftar harga — bertingkat (Cascade: 100 − (100 − a)(100 − b)/100) atau dijumlah
 *               (Additive, paling besar 100%), sesuai sales_incentive_settings.discount_mode.
 * </pre>
 */
@Service
public class ErpDiscountRuleService {

    static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final NamedParameterJdbcTemplate jdbc;

    public ErpDiscountRuleService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Match(String id, String code, String name, BigDecimal discountPct, BigDecimal minQty) {
    }

    private static final String COLUMNS = "r.id, r.code, r.name, " + SalesScope.LABEL_COLUMNS + ", r.min_qty AS \"minQty\", r.discount_pct AS \"discountPct\", "
            + day("r.valid_from") + " AS \"validFrom\", " + day("r.valid_to") + " AS \"validTo\", r.is_active AS \"isActive\", r.notes, "
            + SalesScope.STATUS + " AS status, " + iso("r.updated_at") + " AS \"updatedAt\"";

    private static Map<String, Object> shape(Map<String, Object> r) {
        r.put("minQty", qty(r.get("minQty")));
        r.put("discountPct", money(r.get("discountPct")));
        return r;
    }

    private static String today() {
        return ErpDates.businessToday().toString();
    }

    /** GET /sales-pricing/discount-rules (?search, status, partyId, customerGroupId, itemGroupId). */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("today", today());
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (r.code ILIKE :like OR r.name ILIKE :like OR cp.name ILIKE :like OR cg.name ILIKE :like OR ig.name ILIKE :like "
                    + "OR ii.name ILIKE :like OR sv.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        String status = ListQuery.str(query, "status");
        if (status != null) {
            if (!List.of("Active", "Scheduled", "Expired", "Inactive").contains(status)) {
                throw ErpException.business("Filter status tidak valid.");
            }
            where.append(" AND ").append(SalesScope.STATUS).append(" = :status");
            p.put("status", status);
        }
        for (String[] f : new String[][]{{"partyId", "r.party_id"}, {"customerGroupId", "r.customer_group_id"}, {"itemGroupId", "r.item_group_id"}}) {
            String v = ListQuery.str(query, f[0]);
            if (v != null) {
                where.append(" AND ").append(f[1]).append(" = :").append(f[0]);
                p.put(f[0], v);
            }
        }
        String from = " FROM sales_discount_rules r" + SalesScope.LABEL_JOINS;
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + from + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + from + where
                + " ORDER BY r.is_active DESC, r.code LIMIT :limit OFFSET :offset", p);
        return ListQuery.result(rows.stream().map(ErpDiscountRuleService::shape).toList(), total == null ? 0 : total, paging);
    }

    /** GET /sales-pricing/discount-rules/:id. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + " FROM sales_discount_rules r" + SalesScope.LABEL_JOINS
                + " WHERE r.id = :id", map("id", id, "today", today()));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Aturan diskon tidak ditemukan.");
        }
        return shape(rows.get(0));
    }

    record Input(String code, String name, SalesScope.Input scope, BigDecimal minQty, BigDecimal discountPct, LocalDate validFrom, LocalDate validTo,
                 boolean active, String notes) {
    }

    private Input parse(JsonNode raw) {
        if (raw == null || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        String code = blankToNull(raw.path("code").asText(null));
        String name = blankToNull(raw.path("name").asText(null));
        if (code == null) {
            throw ErpException.business("Kode aturan diskon wajib diisi.");
        }
        if (code.length() > 30) {
            throw ErpException.business("Kode aturan diskon maksimal 30 karakter.");
        }
        if (name == null) {
            throw ErpException.business("Nama aturan diskon wajib diisi.");
        }
        BigDecimal pct = decimal(raw.get("discountPct"), "Diskon");
        if (pct == null || pct.signum() <= 0 || pct.compareTo(HUNDRED) > 0) {
            throw ErpException.business("Diskon harus lebih dari 0 dan paling besar 100 persen.");
        }
        BigDecimal min = decimal(raw.get("minQty"), "Kuantitas minimum");
        if (min != null && min.signum() < 0) {
            throw ErpException.business("Kuantitas minimum tidak boleh negatif.");
        }
        LocalDate from = PricingSql.optionalDate(raw.path("validFrom").asText(null), "Berlaku mulai");
        LocalDate to = PricingSql.optionalDate(raw.path("validTo").asText(null), "Berlaku sampai");
        if (from != null && to != null && to.isBefore(from)) {
            throw ErpException.business("Tanggal berlaku sampai lebih awal dari tanggal berlaku mulai.");
        }
        SalesScope.Input scope = SalesScope.Input.of(raw);
        SalesScope.validate(jdbc, scope, false);
        JsonNode active = raw.get("isActive");
        return new Input(code, name, scope, min == null ? BigDecimal.ZERO : min, pct.setScale(2, RoundingMode.HALF_UP), from, to,
                active == null || active.isNull() || active.asBoolean(), blankToNull(raw.path("notes").asText(null)));
    }

    static BigDecimal decimal(JsonNode n, String label) {
        if (n == null || n.isNull() || (n.isTextual() && n.asText().isBlank())) {
            return null;
        }
        try {
            return new BigDecimal(n.asText().trim());
        } catch (NumberFormatException e) {
            throw ErpException.business(label + " harus berupa angka.");
        }
    }

    private void assertUniqueCode(String code, String selfId) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM sales_discount_rules WHERE lower(code) = lower(:code) AND id <> :self",
                map("code", code, "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Kode aturan diskon " + code + " sudah dipakai.");
        }
    }

    private Map<String, Object> params(String id, Input b) {
        Map<String, Object> p = b.scope().params();
        p.putAll(map("id", id, "code", b.code(), "name", b.name(), "min", b.minQty(), "pct", b.discountPct(),
                "from", b.validFrom() == null ? null : b.validFrom().toString(), "to", b.validTo() == null ? null : b.validTo().toString(),
                "active", b.active(), "notes", b.notes()));
        return p;
    }

    /** POST /sales-pricing/discount-rules. */
    @ErpTx
    public Map<String, Object> create(JsonNode raw, String userId) {
        Input b = parse(raw);
        assertUniqueCode(b.code(), null);
        String id = UUID.randomUUID().toString();
        Map<String, Object> p = params(id, b);
        p.put("uid", userId);
        jdbc.update("INSERT INTO sales_discount_rules (id, code, name, party_id, customer_group_id, item_group_id, inventory_item_id, service_item_id, "
                + "min_qty, discount_pct, valid_from, valid_to, is_active, notes, created_by_id, created_at, updated_at) VALUES (:id, :code, :name, "
                + ":party, :cgroup, :igroup, :item, :svc, :min, :pct, CAST(:from AS date), CAST(:to AS date), :active, :notes, :uid, "
                + PricingSql.NOW_UTC + ", " + PricingSql.NOW_UTC + ")", p);
        return get(id);
    }

    /** PUT /sales-pricing/discount-rules/:id. */
    @ErpTx
    public Map<String, Object> update(String id, JsonNode raw) {
        get(id);
        Input b = parse(raw);
        assertUniqueCode(b.code(), id);
        jdbc.update("UPDATE sales_discount_rules SET code = :code, name = :name, party_id = :party, customer_group_id = :cgroup, "
                + "item_group_id = :igroup, inventory_item_id = :item, service_item_id = :svc, min_qty = :min, discount_pct = :pct, "
                + "valid_from = CAST(:from AS date), valid_to = CAST(:to AS date), is_active = :active, notes = :notes, updated_at = "
                + PricingSql.NOW_UTC + " WHERE id = :id", params(id, b));
        return get(id);
    }

    /** DELETE /sales-pricing/discount-rules/:id — diskon di dokumen yang sudah dibuat tidak berubah. */
    @ErpTx
    public void delete(String id) {
        get(id);
        jdbc.update("DELETE FROM sales_discount_rules WHERE id = :id", map("id", id));
    }

    /** Aturan diskon terbaik untuk satu baris penjualan; null bila tidak ada yang cocok. */
    @ErpTx(readOnly = true)
    public Match best(String partyId, String inventoryItemId, String serviceItemId, BigDecimal quantity, LocalDate date) {
        String cgroup = SalesScope.customerGroupOf(jdbc, partyId);
        String igroup = SalesScope.itemGroupOf(jdbc, inventoryItemId, serviceItemId);
        Map<String, Object> p = map("party", PricingSql.has(partyId) ? partyId : null, "cgroup", cgroup, "igroup", igroup,
                "item", PricingSql.has(inventoryItemId) ? inventoryItemId : null, "svc", PricingSql.has(serviceItemId) ? serviceItemId : null,
                "qty", quantity == null || quantity.signum() < 0 ? BigDecimal.ZERO : quantity, "d", (date == null ? ErpDates.businessToday() : date).toString());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT r.id, r.code, r.name, r.discount_pct, r.min_qty FROM sales_discount_rules r "
                + "LEFT JOIN sales_customer_groups g1 ON g1.id = r.customer_group_id LEFT JOIN sales_item_groups g2 ON g2.id = r.item_group_id "
                + "WHERE r.is_active = TRUE AND (r.valid_from IS NULL OR r.valid_from <= CAST(:d AS date)) "
                + "AND (r.valid_to IS NULL OR r.valid_to >= CAST(:d AS date)) AND r.min_qty <= :qty "
                + "AND (r.customer_group_id IS NULL OR g1.is_active = TRUE) AND (r.item_group_id IS NULL OR g2.is_active = TRUE) "
                + "AND ((r.party_id IS NULL AND r.customer_group_id IS NULL) OR r.party_id = :party OR r.customer_group_id = :cgroup) "
                + "AND ((r.item_group_id IS NULL AND r.inventory_item_id IS NULL AND r.service_item_id IS NULL) OR r.inventory_item_id = :item "
                + "OR r.service_item_id = :svc OR r.item_group_id = :igroup) "
                + "ORDER BY (" + SalesScope.CUSTOMER_RANK + " + " + SalesScope.ITEM_RANK + ") DESC, " + SalesScope.CUSTOMER_RANK
                + " DESC, r.min_qty DESC, r.discount_pct DESC, r.code LIMIT 1", p);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> r = rows.get(0);
        return new Match((String) r.get("id"), (String) r.get("code"), (String) r.get("name"), money(r.get("discount_pct")), qty(r.get("min_qty")));
    }

    /** Gabungan diskon daftar harga ({@code list}) dan diskon aturan ({@code rule}) menurut cara gabung. */
    public static BigDecimal combine(BigDecimal list, BigDecimal rule, String mode) {
        BigDecimal a = list == null ? BigDecimal.ZERO : list;
        if (rule == null || rule.signum() == 0) {
            return a.setScale(2, RoundingMode.HALF_UP);
        }
        if ("Additive".equals(mode)) {
            return a.add(rule).min(HUNDRED).setScale(2, RoundingMode.HALF_UP);
        }
        BigDecimal keep = HUNDRED.subtract(a).multiply(HUNDRED.subtract(rule)).divide(HUNDRED, 8, RoundingMode.HALF_UP);
        return HUNDRED.subtract(keep).setScale(2, RoundingMode.HALF_UP);
    }
}
