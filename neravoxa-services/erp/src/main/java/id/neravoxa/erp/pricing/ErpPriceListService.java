package id.neravoxa.erp.pricing;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.pricing.PricingRequests.PriceItemInput;
import id.neravoxa.erp.pricing.PricingRequests.PriceListInput;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.pricing.PricingSql.blankToNull;
import static id.neravoxa.erp.pricing.PricingSql.day;
import static id.neravoxa.erp.pricing.PricingSql.has;
import static id.neravoxa.erp.pricing.PricingSql.iso;
import static id.neravoxa.erp.pricing.PricingSql.map;
import static id.neravoxa.erp.pricing.PricingSql.money;
import static id.neravoxa.erp.pricing.PricingSql.qty;

/**
 * Daftar harga jual.
 *
 * <pre>
 *   Daftar  : kode unik, masa berlaku (opsional), aktif/tidak; satu daftar boleh menjadi bawaan.
 *   Baris   : harga per barang atau jasa, bertingkat menurut kuantitas minimum, dengan diskon %.
 *   Resolusi: daftar harga pelanggan (party_sales_terms.price_list_id) lebih dulu, lalu daftar bawaan; hanya daftar
 *             aktif yang berlaku pada tanggal dokumen; tingkat = kuantitas minimum terbesar yang ≤ kuantitas baris.
 *   Diskon  : diskon daftar harga digabung dengan aturan diskon terbaik ({@link ErpDiscountRuleService}) — bertingkat atau
 *             dijumlah menurut pengaturan; aturan diskon tetap berlaku walau barang tidak ada di daftar harga.
 * </pre>
 * Harga hasil resolusi hanya usulan untuk form penjualan — pengguna tetap boleh mengubahnya.
 */
@Service
public class ErpPriceListService {

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDiscountRuleService discountRules;
    private final ErpSalesIncentiveSettingsService incentiveSettings;

    public ErpPriceListService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDiscountRuleService discountRules,
                               ErpSalesIncentiveSettingsService incentiveSettings) {
        this.jdbc = jdbc;
        this.discountRules = discountRules;
        this.incentiveSettings = incentiveSettings;
    }

    /** Status daftar pada tanggal {@code :today}: Inactive | Scheduled | Expired | Active. */
    private static final String STATUS = "CASE WHEN NOT pl.is_active THEN 'Inactive' WHEN pl.valid_from IS NOT NULL AND pl.valid_from > CAST(:today AS date) "
            + "THEN 'Scheduled' WHEN pl.valid_to IS NOT NULL AND pl.valid_to < CAST(:today AS date) THEN 'Expired' ELSE 'Active' END";

    private static final String COLUMNS = "pl.id, pl.code, pl.name, " + day("pl.valid_from") + " AS \"validFrom\", " + day("pl.valid_to")
            + " AS \"validTo\", pl.is_active AS \"isActive\", pl.is_default AS \"isDefault\", pl.notes, " + STATUS + " AS status, "
            + "(SELECT CAST(count(*) AS int) FROM price_list_items i WHERE i.price_list_id = pl.id) AS \"itemCount\", "
            + "(SELECT CAST(count(*) AS int) FROM party_sales_terms t WHERE t.price_list_id = pl.id) AS \"customerCount\", "
            + iso("pl.updated_at") + " AS \"updatedAt\"";

    private static String today() {
        return ErpDates.businessToday().toString();
    }

    /** GET /sales-pricing/price-lists (?search, activeOnly). */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("today", today());
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (pl.code ILIKE :like OR pl.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        if (ListQuery.bool(query, "activeOnly")) {
            where.append(" AND pl.is_active = TRUE");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM price_lists pl" + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + " FROM price_lists pl" + where
                + " ORDER BY pl.is_default DESC, pl.code LIMIT :limit OFFSET :offset", p);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** GET /sales-pricing/price-lists/:id — beserta baris harga. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + " FROM price_lists pl WHERE pl.id = :id", map("id", id, "today", today()));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Daftar harga tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        List<Map<String, Object>> items = jdbc.queryForList("SELECT li.id, li.inventory_item_id AS \"inventoryItemId\", li.service_item_id AS \"serviceItemId\", "
                + "COALESCE(ii.code, si.code) AS code, COALESCE(ii.name, si.name) AS name, COALESCE(ii.unit, si.unit) AS unit, "
                + "li.min_qty AS \"minQty\", li.price, li.discount_pct AS \"discountPct\" FROM price_list_items li "
                + "LEFT JOIN inventory_items ii ON ii.id = li.inventory_item_id LEFT JOIN service_items si ON si.id = li.service_item_id "
                + "WHERE li.price_list_id = :id ORDER BY COALESCE(ii.name, si.name), li.min_qty", map("id", id));
        items.forEach(i -> {
            i.put("minQty", qty(i.get("minQty")));
            i.put("price", money(i.get("price")));
            i.put("discountPct", money(i.get("discountPct")));
        });
        r.put("items", items);
        return r;
    }

    private void assertUniqueCode(String code, String selfId) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM price_lists WHERE lower(code) = lower(:code) AND id <> :self",
                map("code", code, "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Kode daftar harga " + code + " sudah dipakai.");
        }
    }

    private void writeItems(String listId, PriceListInput b) {
        jdbc.update("DELETE FROM price_list_items WHERE price_list_id = :id", map("id", listId));
        if (b.items() == null) {
            return;
        }
        int n = 1;
        for (PriceItemInput it : b.items()) {
            boolean product = has(it.inventoryItemId());
            Integer exists = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM " + (product ? "inventory_items" : "service_items") + " WHERE id = :id",
                    map("id", product ? it.inventoryItemId() : it.serviceItemId()), Integer.class);
            if (exists == null || exists == 0) {
                throw ErpException.business("Baris " + n + ": " + (product ? "barang" : "jasa") + " tidak ditemukan.");
            }
            jdbc.update("INSERT INTO price_list_items (id, price_list_id, inventory_item_id, service_item_id, min_qty, price, discount_pct) "
                    + "VALUES (:id, :list, :item, :svc, :min, :price, :disc)",
                    map("id", UUID.randomUUID().toString(), "list", listId, "item", product ? it.inventoryItemId() : null,
                            "svc", product ? null : it.serviceItemId(), "min", it.tier(), "price", it.price(),
                            "disc", it.discountPct() == null ? BigDecimal.ZERO : it.discountPct()));
            n++;
        }
    }

    private Map<String, Object> headerParams(PriceListInput b) {
        LocalDate from = PricingSql.optionalDate(b.validFrom(), "Berlaku mulai");
        LocalDate to = PricingSql.optionalDate(b.validTo(), "Berlaku sampai");
        return map("code", b.code().trim(), "name", b.name().trim(), "from", from == null ? null : from.toString(), "to", to == null ? null : to.toString(),
                "active", b.isActive() == null || b.isActive(), "def", Boolean.TRUE.equals(b.isDefault()), "notes", blankToNull(b.notes()));
    }

    /** Hanya satu daftar bawaan: menandai daftar ini sebagai bawaan melepas tanda dari daftar lain. */
    private void clearOtherDefault(String selfId, PriceListInput b) {
        if (Boolean.TRUE.equals(b.isDefault())) {
            jdbc.update("UPDATE price_lists SET is_default = FALSE WHERE is_default = TRUE AND id <> :self", map("self", selfId));
        }
    }

    /** POST /sales-pricing/price-lists. */
    @ErpTx
    public Map<String, Object> create(PriceListInput b, String userId) {
        assertUniqueCode(b.code().trim(), null);
        String id = UUID.randomUUID().toString();
        clearOtherDefault(id, b);
        Map<String, Object> p = headerParams(b);
        p.put("id", id);
        p.put("uid", userId);
        jdbc.update("INSERT INTO price_lists (id, code, name, valid_from, valid_to, is_active, is_default, notes, created_by_id, created_at, updated_at) "
                + "VALUES (:id, :code, :name, CAST(:from AS date), CAST(:to AS date), :active, :def, :notes, :uid, " + PricingSql.NOW_UTC + ", "
                + PricingSql.NOW_UTC + ")", p);
        writeItems(id, b);
        return get(id);
    }

    /** PUT /sales-pricing/price-lists/:id — header dan seluruh baris diganti. */
    @ErpTx
    public Map<String, Object> update(String id, PriceListInput b) {
        get(id);
        assertUniqueCode(b.code().trim(), id);
        clearOtherDefault(id, b);
        Map<String, Object> p = headerParams(b);
        p.put("id", id);
        jdbc.update("UPDATE price_lists SET code = :code, name = :name, valid_from = CAST(:from AS date), valid_to = CAST(:to AS date), "
                + "is_active = :active, is_default = :def, notes = :notes, updated_at = " + PricingSql.NOW_UTC + " WHERE id = :id", p);
        writeItems(id, b);
        return get(id);
    }

    /** DELETE /sales-pricing/price-lists/:id — ditolak selama masih dipakai pelanggan. */
    @ErpTx
    public void delete(String id) {
        Map<String, Object> r = get(id);
        int customers = ((Number) r.get("customerCount")).intValue();
        if (customers > 0) {
            throw ErpException.business("Daftar harga masih dipakai " + customers + " pelanggan. Ganti daftar harga pelanggan itu dulu, atau nonaktifkan "
                    + "daftar ini.");
        }
        jdbc.update("DELETE FROM price_lists WHERE id = :id", map("id", id));
    }

    /**
     * GET /sales-pricing/price — harga & diskon usulan satu barang/jasa untuk pelanggan pada tanggal dokumen.
     * {@code found = false} bila tidak ada daftar harga maupun aturan diskon yang cocok; {@code rate = null} bila hanya
     * aturan diskon yang cocok (harga tetap dari form). {@code discount} = gabungan diskon daftar harga + aturan diskon.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> resolve(String partyId, String inventoryItemId, String serviceItemId, BigDecimal quantity, String date) {
        if (has(inventoryItemId) == has(serviceItemId)) {
            throw ErpException.business("Pilih satu barang atau satu jasa.");
        }
        LocalDate d = PricingSql.optionalDate(date, "Tanggal");
        BigDecimal q = quantity == null || quantity.signum() < 0 ? BigDecimal.ZERO : quantity;
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT pl.id, pl.code, pl.name, c.rank, li.price, li.discount_pct, li.min_qty FROM ("
                + "SELECT t.price_list_id AS id, 1 AS rank FROM party_sales_terms t WHERE t.party_id = :party AND t.price_list_id IS NOT NULL "
                + "UNION ALL SELECT d.id, 2 FROM price_lists d WHERE d.is_default = TRUE) c "
                + "JOIN price_lists pl ON pl.id = c.id AND pl.is_active = TRUE AND (pl.valid_from IS NULL OR pl.valid_from <= CAST(:d AS date)) "
                + "AND (pl.valid_to IS NULL OR pl.valid_to >= CAST(:d AS date)) "
                + "JOIN price_list_items li ON li.price_list_id = pl.id AND li.min_qty <= :qty AND "
                + (has(inventoryItemId) ? "li.inventory_item_id = :target" : "li.service_item_id = :target")
                + " ORDER BY c.rank, li.min_qty DESC LIMIT 1",
                map("party", partyId == null ? "" : partyId, "d", (d == null ? ErpDates.businessToday() : d).toString(), "qty", q,
                        "target", has(inventoryItemId) ? inventoryItemId : serviceItemId));
        ErpDiscountRuleService.Match rule = discountRules.best(partyId, inventoryItemId, serviceItemId, q, d);
        if (rows.isEmpty() && rule == null) {
            return map("found", false);
        }
        String mode = incentiveSettings.current().discountMode();
        Map<String, Object> out;
        BigDecimal listDiscount;
        if (rows.isEmpty()) {
            listDiscount = BigDecimal.ZERO.setScale(2);
            out = map("found", true, "rate", null, "minQty", null, "priceListId", null, "priceListCode", null, "priceListName", null, "source", null);
        } else {
            Map<String, Object> r = rows.get(0);
            listDiscount = money(r.get("discount_pct"));
            out = map("found", true, "rate", money(r.get("price")), "minQty", qty(r.get("min_qty")), "priceListId", r.get("id"),
                    "priceListCode", r.get("code"), "priceListName", r.get("name"), "source", ((Number) r.get("rank")).intValue() == 1 ? "Customer" : "Default");
        }
        out.put("discount", ErpDiscountRuleService.combine(listDiscount, rule == null ? null : rule.discountPct(), mode));
        out.put("listDiscount", listDiscount);
        out.put("ruleDiscount", rule == null ? null : rule.discountPct());
        out.put("ruleId", rule == null ? null : rule.id());
        out.put("ruleCode", rule == null ? null : rule.code());
        out.put("ruleName", rule == null ? null : rule.name());
        out.put("discountMode", mode);
        return out;
    }
}
