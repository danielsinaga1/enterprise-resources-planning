package id.neravoxa.erp.taxation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static id.neravoxa.erp.taxation.TaxSql.blankToNull;
import static id.neravoxa.erp.taxation.TaxSql.has;
import static id.neravoxa.erp.taxation.TaxSql.iso;
import static id.neravoxa.erp.taxation.TaxSql.map;
import static id.neravoxa.erp.taxation.TaxSql.num;

/**
 * PPh pembelian per pemasok × barang (padanan IFS "PPh Supplier for Purchase Part") dan penentuan PPh baris faktur
 * pembelian.
 *
 * <pre>
 *   Urutan     : baris barang persediaan = aturan pemasok × barang → jenis PPh barang (Master → Barang); baris tanpa barang
 *                (jasa/teks bebas) = jenis PPh default pemasok (Master → Mitra).
 *   Aturan     : jenis PPh + tarif khusus opsional (mis. tanpa NPWP), atau "tidak dipotong" (jenis kosong, mis. pemasok ber-SKB).
 *                Jenis PPh nonaktif diabaikan (lanjut ke urutan berikutnya).
 *   Pemakaian  : faktur pembelian mengisi PPh % baris otomatis (selama belum diubah pengguna); bukti potong memakai jenis PPh
 *                dari aturan yang sama.
 * </pre>
 */
@Service
public class ErpPphRuleService {

    private static final int MAX_ITEMS = 300;

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpPphRuleService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final String SELECT = "SELECT r.id, r.party_id AS \"partyId\", p.name AS \"partyName\", r.item_id AS \"itemId\", "
            + "i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, r.pph_code_id AS \"pphCodeId\", c.code AS \"pphCode\", "
            + "c.name AS \"pphName\", c.article, c.rate AS \"codeRate\", c.is_active AS \"codeActive\", r.rate_override AS \"rateOverride\", "
            + "r.notes, " + iso("r.updated_at") + " AS \"updatedAt\", u.full_name AS \"updatedByName\" FROM tax_party_item_pph r "
            + "JOIN parties p ON p.id = r.party_id JOIN inventory_items i ON i.id = r.item_id "
            + "LEFT JOIN tax_withholding_codes c ON c.id = r.pph_code_id LEFT JOIN users u ON u.id = r.updated_by_id";

    private static BigDecimal pct(Object v) {
        if (v == null) {
            return null;
        }
        BigDecimal r = num(v).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
        return r.scale() < 0 ? r.setScale(0) : r;
    }

    private static Map<String, Object> shape(Map<String, Object> r) {
        BigDecimal override = pct(r.get("rateOverride"));
        r.put("rateOverride", override);
        r.put("codeRate", pct(r.get("codeRate")));
        r.put("exempt", r.get("pphCodeId") == null);
        r.put("rate", r.get("pphCodeId") == null ? BigDecimal.ZERO : override != null ? override : r.get("codeRate"));
        return r;
    }

    /** GET /taxation/pph-rules (?partyId, itemId, search, page, limit). */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        em.flush();
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String partyId = ListQuery.str(query, "partyId");
        if (partyId != null) {
            where.append(" AND r.party_id = :party");
            p.put("party", partyId);
        }
        String itemId = ListQuery.str(query, "itemId");
        if (itemId != null) {
            where.append(" AND r.item_id = :item");
            p.put("item", itemId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (p.name ILIKE :like OR i.name ILIKE :like OR i.code ILIKE :like OR c.code ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM tax_party_item_pph r JOIN parties p ON p.id = r.party_id "
                + "JOIN inventory_items i ON i.id = r.item_id LEFT JOIN tax_withholding_codes c ON c.id = r.pph_code_id" + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList(SELECT + where + " ORDER BY p.name, i.code LIMIT :limit OFFSET :offset", p);
        rows.forEach(ErpPphRuleService::shape);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RuleInput(String partyId, String itemId, String pphCodeId, BigDecimal rateOverride, String notes) {
    }

    /** PUT /taxation/pph-rules — simpan aturan pemasok × barang (satu aturan per pasangan; menimpa yang lama). */
    @ErpTx
    public Map<String, Object> save(JsonNode raw, String userId) {
        if (raw == null || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        RuleInput in;
        try {
            in = ErpJson.convert(raw, RuleInput.class);
        } catch (IllegalArgumentException e) {
            throw ErpException.business("Format data tidak valid: periksa angka tarif.");
        }
        String partyId = blankToNull(in.partyId());
        String itemId = blankToNull(in.itemId());
        if (partyId == null) {
            throw ErpException.business("Pemasok wajib dipilih.");
        }
        if (itemId == null) {
            throw ErpException.business("Barang wajib dipilih.");
        }
        Integer party = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM parties WHERE id = :id", map("id", partyId), Integer.class);
        if (party == null || party == 0) {
            throw ErpException.business("Pemasok tidak ditemukan.");
        }
        Integer item = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_items WHERE id = :id", map("id", itemId), Integer.class);
        if (item == null || item == 0) {
            throw ErpException.business("Barang tidak ditemukan.");
        }
        String codeId = blankToNull(in.pphCodeId());
        if (codeId != null) {
            List<Boolean> active = jdbc.queryForList("SELECT is_active FROM tax_withholding_codes WHERE id = :id", map("id", codeId), Boolean.class);
            if (active.isEmpty()) {
                throw ErpException.business("Jenis PPh tidak ditemukan.");
            }
            if (!Boolean.TRUE.equals(active.get(0))) {
                throw ErpException.business("Jenis PPh nonaktif; pilih jenis PPh yang aktif.");
            }
        }
        BigDecimal override = in.rateOverride() == null ? null : in.rateOverride().setScale(2, RoundingMode.HALF_UP);
        if (override != null) {
            if (codeId == null) {
                throw ErpException.business("Tarif khusus hanya bisa diisi bersama jenis PPh.");
            }
            if (override.signum() < 0 || override.compareTo(BigDecimal.valueOf(100)) > 0) {
                throw ErpException.business("Tarif khusus harus antara 0 dan 100%.");
            }
        }
        String notes = blankToNull(in.notes());
        if (notes != null && notes.length() > 500) {
            throw ErpException.business("Catatan maksimal 500 karakter.");
        }
        jdbc.update("INSERT INTO tax_party_item_pph (id, party_id, item_id, pph_code_id, rate_override, notes, updated_by_id, updated_at) "
                + "VALUES (:id, :party, :item, :code, :rate, :notes, :user, " + TaxSql.NOW_UTC + ") ON CONFLICT (party_id, item_id) DO UPDATE SET "
                + "pph_code_id = EXCLUDED.pph_code_id, rate_override = EXCLUDED.rate_override, notes = EXCLUDED.notes, "
                + "updated_by_id = EXCLUDED.updated_by_id, updated_at = EXCLUDED.updated_at",
                map("id", UUID.randomUUID().toString(), "party", partyId, "item", itemId, "code", codeId, "rate", override, "notes", notes,
                        "user", userId));
        List<Map<String, Object>> rows = jdbc.queryForList(SELECT + " WHERE r.party_id = :party AND r.item_id = :item",
                map("party", partyId, "item", itemId));
        return shape(rows.get(0));
    }

    /** DELETE /taxation/pph-rules/:id. */
    @ErpTx
    public void delete(String id) {
        int n = jdbc.update("DELETE FROM tax_party_item_pph WHERE id = :id", map("id", id));
        if (n == 0) {
            throw ErpException.notFound("Aturan PPh tidak ditemukan.");
        }
    }

    // ───────────────────────────── penentuan PPh ─────────────────────────────

    /** PPh terpilih untuk satu baris: jenis (null = tidak dipotong), tarif, dan sumber aturannya. */
    public record Resolved(String codeId, String code, String name, String article, BigDecimal rate, String source) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("codeId", codeId);
            m.put("code", code);
            m.put("name", name);
            m.put("article", article);
            m.put("rate", rate);
            m.put("source", source);
            return m;
        }
    }

    private static Resolved resolved(Map<String, Object> c, BigDecimal override, String source) {
        BigDecimal rate = override != null ? override : pct(c.get("rate"));
        return new Resolved((String) c.get("id"), (String) c.get("code"), (String) c.get("name"), (String) c.get("article"), rate, source);
    }

    /**
     * GET /purchase/invoices/pph-defaults?partyId&itemIds=a,b — PPh per barang untuk pemasok itu; {@code items[itemId]} null bila tidak
     * ada aturan barang maupun pemasok × barang, {@code party} = default pemasok (hanya untuk baris tanpa barang persediaan).
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> defaults(String partyId, List<String> rawItemIds) {
        em.flush();
        Set<String> itemIds = new LinkedHashSet<>();
        if (rawItemIds != null) {
            for (String id : rawItemIds) {
                if (has(id)) {
                    itemIds.add(id.trim());
                }
            }
        }
        if (itemIds.size() > MAX_ITEMS) {
            throw ErpException.business("Maksimal " + MAX_ITEMS + " barang sekali minta.");
        }
        String codeCols = "c.id, c.code, c.name, c.article, c.rate";
        Resolved partyDefault = null;
        if (has(partyId)) {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + codeCols + " FROM party_tax_profiles t JOIN tax_withholding_codes c "
                    + "ON c.id = t.pph_code_id WHERE t.party_id = :p AND c.is_active = TRUE", map("p", partyId));
            partyDefault = rows.isEmpty() ? null : resolved(rows.get(0), null, "party");
        }
        Map<String, Resolved> byItem = new LinkedHashMap<>();
        Map<String, Resolved> rules = new LinkedHashMap<>();
        if (!itemIds.isEmpty()) {
            for (Map<String, Object> r : jdbc.queryForList("SELECT t.ref_id AS item_id, " + codeCols + " FROM tax_item_profiles t "
                    + "JOIN tax_withholding_codes c ON c.id = t.pph_code_id WHERE t.ref_type = 'inventory' AND t.ref_id IN (:ids) "
                    + "AND c.is_active = TRUE", map("ids", itemIds))) {
                byItem.put((String) r.get("item_id"), resolved(r, null, "item"));
            }
            if (has(partyId)) {
                for (Map<String, Object> r : jdbc.queryForList("SELECT r.item_id, r.pph_code_id, r.rate_override, " + codeCols
                        + ", c.is_active FROM tax_party_item_pph r LEFT JOIN tax_withholding_codes c ON c.id = r.pph_code_id "
                        + "WHERE r.party_id = :p AND r.item_id IN (:ids)", map("p", partyId, "ids", itemIds))) {
                    String item = (String) r.get("item_id");
                    if (r.get("pph_code_id") == null) {
                        rules.put(item, new Resolved(null, null, null, null, BigDecimal.ZERO, "party-item-exempt"));
                    } else if (Boolean.TRUE.equals(r.get("is_active"))) {
                        rules.put(item, resolved(r, pct(r.get("rate_override")), "party-item"));
                    }
                }
            }
        }
        Map<String, Object> items = new LinkedHashMap<>();
        for (String id : itemIds) {
            Resolved r = rules.containsKey(id) ? rules.get(id) : byItem.get(id);
            items.put(id, r == null ? null : r.toMap());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("partyId", partyId);
        out.put("party", partyDefault == null ? null : partyDefault.toMap());
        out.put("items", items);
        return out;
    }

    static List<String> splitIds(String raw) {
        List<String> out = new ArrayList<>();
        if (raw != null) {
            for (String s : raw.split(",")) {
                if (!s.isBlank()) {
                    out.add(s.trim());
                }
            }
        }
        return out;
    }
}
