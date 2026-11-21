package id.neravoxa.erp.taxation;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.taxation.TaxRequests.CodeInput;
import id.neravoxa.erp.taxation.TaxRequests.CompanyInput;
import id.neravoxa.erp.taxation.TaxRequests.ItemInput;
import id.neravoxa.erp.taxation.TaxRequests.PartyInput;
import id.neravoxa.erp.taxation.TaxRequests.UnitInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.taxation.TaxSql.blankToNull;
import static id.neravoxa.erp.taxation.TaxSql.has;
import static id.neravoxa.erp.taxation.TaxSql.map;

/**
 * Master pajak: profil pajak perusahaan (PKP, NPWP, NITKU), identitas pajak mitra, jenis PPh (kode objek pajak),
 * pemetaan satuan → kode satuan Coretax, dan kode barang/jasa per item.
 *
 * <p>NPWP mitra tetap di {@code parties.tax_id}; tabel {@code party_tax_profiles} hanya menambah data yang
 * dibutuhkan faktur pajak dan bukti potong.
 */
@Service
public class ErpTaxProfileService {

    static final String UNIT_OTHER = "UM.0033";
    static final String UNIT_ACTIVITY = "UM.0030";
    static final String GOODS_CODE_NONE = "000000";

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpTaxProfileService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ───────────────────────────── perusahaan ─────────────────────────────

    /** Profil pajak perusahaan yang sudah dinormalkan (NPWP 16 digit, NITKU 22 digit). */
    public record Company(boolean pkp, String npwp, String nitku, String taxName, String taxAddress,
                          BigDecimal vatRate, boolean separatePurchaseTax) {

        /** Kekurangan data yang menghalangi ekspor Coretax. */
        public List<String> issues() {
            List<String> out = new ArrayList<>();
            if (!pkp) {
                out.add("Perusahaan belum ditandai sebagai PKP.");
            }
            if (npwp == null) {
                out.add("NPWP perusahaan belum diisi (16 digit).");
            }
            if (nitku == null) {
                out.add("NITKU perusahaan belum diisi (22 digit).");
            }
            return out;
        }
    }

    @ErpTx(readOnly = true)
    public Company companyRef() {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT is_pkp, npwp, nitku, tax_name, tax_address, vat_rate, "
                + "separate_purchase_tax FROM tax_company_profile WHERE id = 'default'", map());
        if (rows.isEmpty()) {
            return new Company(false, null, null, null, null, BigDecimal.valueOf(12), false);
        }
        Map<String, Object> r = rows.get(0);
        String npwp = TaxSql.npwp16((String) r.get("npwp"));
        return new Company(Boolean.TRUE.equals(r.get("is_pkp")), npwp, TaxSql.nitku((String) r.get("nitku"), npwp),
                (String) r.get("tax_name"), (String) r.get("tax_address"), TaxSql.num(r.get("vat_rate")),
                Boolean.TRUE.equals(r.get("separate_purchase_tax")));
    }

    /** Mode PKP pembelian: PPN Masukan & Hutang PPh dibukukan terpisah dari harga pokok. */
    @ErpTx(readOnly = true)
    public boolean separatePurchaseTax() {
        return companyRef().separatePurchaseTax();
    }

    /** GET /taxation/company. */
    @ErpTx(readOnly = true)
    public Map<String, Object> company() {
        Company c = companyRef();
        List<Map<String, Object>> raw = jdbc.queryForList("SELECT npwp, nitku FROM tax_company_profile WHERE id = 'default'", map());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("isPkp", c.pkp());
        out.put("npwp", raw.isEmpty() ? null : raw.get(0).get("npwp"));
        out.put("nitku", raw.isEmpty() ? null : raw.get(0).get("nitku"));
        out.put("npwp16", c.npwp());
        out.put("nitku22", c.nitku());
        out.put("taxName", c.taxName());
        out.put("taxAddress", c.taxAddress());
        out.put("vatRate", c.vatRate());
        out.put("separatePurchaseTax", c.separatePurchaseTax());
        out.put("issues", c.issues());
        return out;
    }

    /** PUT /taxation/company. */
    @ErpTx
    public Map<String, Object> updateCompany(CompanyInput b, String userId) {
        String npwp = TaxSql.digits(b.npwp());
        if (npwp != null && npwp.length() != 15 && npwp.length() != 16) {
            throw ErpException.business("NPWP harus 15 atau 16 digit.");
        }
        String nitku = TaxSql.digits(b.nitku());
        if (nitku != null && nitku.length() != 22) {
            throw ErpException.business("NITKU harus 22 digit.");
        }
        Company current = companyRef();
        boolean pkp = b.isPkp() == null ? current.pkp() : b.isPkp();
        boolean separate = b.separatePurchaseTax() == null ? current.separatePurchaseTax() : b.separatePurchaseTax();
        if (separate && !pkp) {
            throw ErpException.business("Pembukuan PPN Masukan terpisah hanya untuk perusahaan PKP.");
        }
        Map<String, Object> p = map("npwp", npwp, "nitku", nitku, "name", blankToNull(b.taxName()),
                "addr", blankToNull(b.taxAddress()), "rate", b.vatRate() == null ? current.vatRate() : b.vatRate(),
                "pkp", pkp, "sep", separate, "uid", userId);
        int n = jdbc.update("UPDATE tax_company_profile SET is_pkp = :pkp, npwp = :npwp, nitku = :nitku, tax_name = :name, "
                + "tax_address = :addr, vat_rate = :rate, separate_purchase_tax = :sep, updated_by_id = :uid, updated_at = "
                + TaxSql.NOW_UTC + " WHERE id = 'default'", p);
        if (n == 0) {
            jdbc.update("INSERT INTO tax_company_profile (id, is_pkp, npwp, nitku, tax_name, tax_address, vat_rate, "
                    + "separate_purchase_tax, updated_by_id) VALUES ('default', :pkp, :npwp, :nitku, :name, :addr, :rate, :sep, :uid)", p);
        }
        return company();
    }

    // ───────────────────────────── mitra ─────────────────────────────

    /** Identitas pajak mitra yang sudah dinormalkan untuk faktur pajak / bukti potong. */
    public record PartyTax(String partyId, String name, String idType, String tin, String idNumber, String idtku,
                           String taxName, String taxAddress, String country, String email, String trxCode,
                           String pphCodeId, boolean wapu) {

        public boolean usesTin() {
            return "TIN".equals(idType);
        }

        /** Kekurangan identitas sebagai pembeli di faktur pajak keluaran. */
        public List<String> buyerIssues() {
            List<String> out = new ArrayList<>();
            if (usesTin()) {
                if (tin == null) {
                    out.add("NPWP pembeli belum diisi (16 digit).");
                }
            } else if (!has(idNumber)) {
                out.add("Nomor identitas pembeli (" + idType + ") belum diisi.");
            }
            if (!has(taxAddress)) {
                out.add("Alamat pembeli belum diisi.");
            }
            return out;
        }

        /** Kekurangan identitas sebagai penerima penghasilan di bukti potong. */
        public List<String> recipientIssues() {
            List<String> out = new ArrayList<>();
            if (tin == null) {
                out.add("NPWP/NIK penerima penghasilan belum diisi (16 digit).");
            }
            return out;
        }
    }

    private static final String PARTY_SELECT = "SELECT p.id, p.name, p.party_type, p.tax_id, p.address, p.email, p.is_wapu, "
            + "t.id_type, t.id_number, t.nitku, t.tax_name, t.tax_address, t.country, t.email AS tax_email, t.trx_code, "
            + "t.pph_code_id, c.code AS pph_code, c.name AS pph_name, c.rate AS pph_rate "
            + "FROM parties p LEFT JOIN party_tax_profiles t ON t.party_id = p.id "
            + "LEFT JOIN tax_withholding_codes c ON c.id = t.pph_code_id";

    private static PartyTax partyTax(Map<String, Object> r) {
        String idType = r.get("id_type") == null ? "TIN" : (String) r.get("id_type");
        String tin = TaxSql.npwp16((String) r.get("tax_id"));
        String idNumber = (String) r.get("id_number");
        // NIK 16 digit juga sah sebagai identitas wajib pajak orang pribadi.
        if (tin == null && "National ID".equals(idType)) {
            String nik = TaxSql.digits(idNumber);
            tin = nik != null && nik.length() == 16 ? nik : null;
        }
        String name = has((String) r.get("tax_name")) ? (String) r.get("tax_name") : (String) r.get("name");
        String address = has((String) r.get("tax_address")) ? (String) r.get("tax_address") : (String) r.get("address");
        String email = has((String) r.get("tax_email")) ? (String) r.get("tax_email") : (String) r.get("email");
        return new PartyTax((String) r.get("id"), name, idType, tin, idNumber, TaxSql.nitku((String) r.get("nitku"), tin),
                name, address, r.get("country") == null ? "IDN" : (String) r.get("country"), email,
                (String) r.get("trx_code"), (String) r.get("pph_code_id"), Boolean.TRUE.equals(r.get("is_wapu")));
    }

    @ErpTx(readOnly = true)
    public PartyTax party(String partyId) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList(PARTY_SELECT + " WHERE p.id = :id", map("id", partyId));
        if (rows.isEmpty()) {
            throw ErpException.business("Mitra tidak ditemukan.");
        }
        return partyTax(rows.get(0));
    }

    /** GET /taxation/parties — mitra aktif beserta identitas pajaknya. */
    @ErpTx(readOnly = true)
    public Map<String, Object> parties(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE p.is_active = TRUE");
        String type = ListQuery.str(query, "type");
        if ("Customer".equals(type) || "Supplier".equals(type)) {
            where.append(" AND p.party_type IN (:type, 'Both')");
            p.put("type", type);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (p.name ILIKE :like OR p.tax_id ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        if (ListQuery.bool(query, "incomplete")) {
            where.append(" AND length(regexp_replace(COALESCE(p.tax_id, ''), '[^0-9]', '', 'g')) NOT IN (15, 16)"
                    + " AND COALESCE(t.id_number, '') = ''");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM parties p "
                + "LEFT JOIN party_tax_profiles t ON t.party_id = p.id" + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList(PARTY_SELECT + where + " ORDER BY p.name LIMIT :limit OFFSET :offset", p);
        List<Map<String, Object>> data = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            data.add(partyRow(r));
        }
        return ListQuery.result(data, total == null ? 0 : total, paging);
    }

    private static Map<String, Object> partyRow(Map<String, Object> r) {
        PartyTax t = partyTax(r);
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("partyId", r.get("id"));
        o.put("name", r.get("name"));
        o.put("partyType", r.get("party_type"));
        o.put("npwp", r.get("tax_id"));
        o.put("npwp16", t.tin());
        o.put("idType", t.idType());
        o.put("idNumber", r.get("id_number"));
        o.put("nitku", r.get("nitku"));
        o.put("nitku22", t.idtku());
        o.put("taxName", r.get("tax_name"));
        o.put("taxAddress", r.get("tax_address"));
        o.put("address", r.get("address"));
        o.put("country", t.country());
        o.put("email", r.get("tax_email"));
        o.put("trxCode", r.get("trx_code"));
        o.put("pphCodeId", r.get("pph_code_id"));
        o.put("pphCode", r.get("pph_code"));
        o.put("pphName", r.get("pph_name"));
        o.put("isWapu", t.wapu());
        o.put("issues", t.buyerIssues());
        return o;
    }

    /** PUT /taxation/parties/:id — simpan identitas pajak mitra (NPWP ditulis ke parties.tax_id). */
    @ErpTx
    public Map<String, Object> updateParty(String partyId, PartyInput b) {
        party(partyId);
        String npwp = TaxSql.digits(b.npwp());
        if (npwp != null && npwp.length() != 15 && npwp.length() != 16) {
            throw ErpException.business("NPWP harus 15 atau 16 digit.");
        }
        String nitku = TaxSql.digits(b.nitku());
        if (nitku != null && nitku.length() != 22) {
            throw ErpException.business("NITKU harus 22 digit.");
        }
        String idType = has(b.idType()) ? b.idType() : "TIN";
        String country = has(b.country()) ? b.country().trim().toUpperCase() : "IDN";
        if (country.length() != 3) {
            throw ErpException.business("Kode negara harus 3 huruf (mis. IDN).");
        }
        if (has(b.pphCodeId())) {
            codeRow(b.pphCodeId());
        }
        jdbc.update("UPDATE parties SET tax_id = :npwp, updated_at = " + TaxSql.NOW_UTC + " WHERE id = :id",
                map("npwp", blankToNull(b.npwp()), "id", partyId));
        jdbc.update("INSERT INTO party_tax_profiles (party_id, id_type, id_number, nitku, tax_name, tax_address, country, "
                + "email, trx_code, pph_code_id, updated_at) VALUES (:id, :type, :num, :nitku, :name, :addr, :country, :email, "
                + ":trx, :pph, " + TaxSql.NOW_UTC + ") ON CONFLICT (party_id) DO UPDATE SET id_type = EXCLUDED.id_type, "
                + "id_number = EXCLUDED.id_number, nitku = EXCLUDED.nitku, tax_name = EXCLUDED.tax_name, "
                + "tax_address = EXCLUDED.tax_address, country = EXCLUDED.country, email = EXCLUDED.email, "
                + "trx_code = EXCLUDED.trx_code, pph_code_id = EXCLUDED.pph_code_id, updated_at = EXCLUDED.updated_at",
                map("id", partyId, "type", idType, "num", blankToNull(b.idNumber()), "nitku", nitku,
                        "name", blankToNull(b.taxName()), "addr", blankToNull(b.taxAddress()), "country", country,
                        "email", blankToNull(b.email()), "trx", blankToNull(b.trxCode()), "pph", blankToNull(b.pphCodeId())));
        return partyRow(jdbc.queryForList(PARTY_SELECT + " WHERE p.id = :id", map("id", partyId)).get(0));
    }

    /** Akun hutang PPh dari jenis PPh default pemasok; null bila tidak diatur (pakai peran WHT_PAYABLE). */
    @ErpTx(readOnly = true)
    public String partyWithholdingAccountId(String partyId) {
        em.flush();
        List<String> rows = jdbc.queryForList("SELECT c.payable_account_id FROM party_tax_profiles t "
                + "JOIN tax_withholding_codes c ON c.id = t.pph_code_id WHERE t.party_id = :id AND c.payable_account_id IS NOT NULL",
                map("id", partyId), String.class);
        return rows.isEmpty() ? null : rows.get(0);
    }

    // ───────────────────────────── jenis PPh ─────────────────────────────

    /** Jenis PPh untuk pemotongan. */
    public record WhtCode(String id, String code, String name, String article, BigDecimal rate, String payableAccountId) {
    }

    private static final String CODE_SELECT = "SELECT c.id, c.code, c.name, c.article, c.rate, "
            + "c.payable_account_id AS \"payableAccountId\", a.account_number AS \"payableAccountNumber\", "
            + "a.name AS \"payableAccountName\", c.is_active AS \"isActive\" FROM tax_withholding_codes c "
            + "LEFT JOIN accounts a ON a.id = c.payable_account_id";

    private Map<String, Object> codeRow(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList(CODE_SELECT + " WHERE c.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.business("Jenis PPh tidak ditemukan.");
        }
        return rows.get(0);
    }

    @ErpTx(readOnly = true)
    public WhtCode code(String id) {
        Map<String, Object> r = codeRow(id);
        return new WhtCode((String) r.get("id"), (String) r.get("code"), (String) r.get("name"), (String) r.get("article"),
                TaxSql.num(r.get("rate")), (String) r.get("payableAccountId"));
    }

    /** GET /taxation/withholding-codes. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> codes(boolean activeOnly) {
        return jdbc.queryForList(CODE_SELECT + (activeOnly ? " WHERE c.is_active = TRUE" : "")
                + " ORDER BY c.is_active DESC, c.article, c.code", map());
    }

    @ErpTx
    public Map<String, Object> createCode(CodeInput b) {
        String code = b.code().trim();
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM tax_withholding_codes WHERE code = :c",
                map("c", code), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Kode objek pajak " + code + " sudah ada.");
        }
        assertAccount(b.payableAccountId());
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO tax_withholding_codes (id, code, name, article, rate, payable_account_id, is_active) "
                + "VALUES (:id, :code, :name, :article, :rate, :acct, :active)",
                map("id", id, "code", code, "name", b.name().trim(), "article", b.article(), "rate", Money.round2(b.rate()),
                        "acct", blankToNull(b.payableAccountId()), "active", b.isActive() == null || b.isActive()));
        return codeRow(id);
    }

    @ErpTx
    public Map<String, Object> updateCode(String id, CodeInput b) {
        codeRow(id);
        String code = b.code().trim();
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM tax_withholding_codes WHERE code = :c AND id <> :id",
                map("c", code, "id", id), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Kode objek pajak " + code + " sudah ada.");
        }
        assertAccount(b.payableAccountId());
        jdbc.update("UPDATE tax_withholding_codes SET code = :code, name = :name, article = :article, rate = :rate, "
                + "payable_account_id = :acct, is_active = :active, updated_at = " + TaxSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "code", code, "name", b.name().trim(), "article", b.article(), "rate", Money.round2(b.rate()),
                        "acct", blankToNull(b.payableAccountId()), "active", b.isActive() == null || b.isActive()));
        return codeRow(id);
    }

    /** DELETE /taxation/withholding-codes/:id — dihapus bila belum dipakai, selain itu dinonaktifkan. */
    @ErpTx
    public Map<String, Object> deleteCode(String id) {
        codeRow(id);
        Integer used = jdbc.queryForObject("SELECT CAST((SELECT count(*) FROM tax_withholdings WHERE code_id = :id) "
                + "+ (SELECT count(*) FROM tax_party_item_pph WHERE pph_code_id = :id) AS int)", map("id", id), Integer.class);
        if (used != null && used > 0) {
            jdbc.update("UPDATE tax_withholding_codes SET is_active = FALSE, updated_at = " + TaxSql.NOW_UTC + " WHERE id = :id",
                    map("id", id));
            return map("message", "Jenis PPh sudah dipakai, jadi dinonaktifkan.", "deleted", false);
        }
        jdbc.update("DELETE FROM tax_withholding_codes WHERE id = :id", map("id", id));
        return map("message", "Jenis PPh dihapus.", "deleted", true);
    }

    private void assertAccount(String accountId) {
        if (!has(accountId)) {
            return;
        }
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM accounts WHERE id = :id AND is_group = FALSE "
                + "AND is_active = TRUE", map("id", accountId), Integer.class);
        if (n == null || n == 0) {
            throw ErpException.business("Akun hutang PPh tidak ditemukan atau bukan akun detail aktif.");
        }
    }

    // ───────────────────────────── satuan & item ─────────────────────────────

    /** GET /taxation/unit-codes — pemetaan + satuan yang dipakai item tapi belum dipetakan. */
    @ErpTx(readOnly = true)
    public Map<String, Object> units() {
        List<Map<String, Object>> mapped = jdbc.queryForList("SELECT unit_key AS \"unit\", unit_code AS \"unitCode\" "
                + "FROM tax_unit_codes ORDER BY unit_key", map());
        List<String> unmapped = jdbc.queryForList("SELECT DISTINCT u FROM (SELECT lower(trim(unit)) AS u FROM inventory_items "
                + "WHERE is_active = TRUE UNION SELECT lower(trim(unit)) FROM service_items WHERE is_active = TRUE) x "
                + "WHERE u <> '' AND NOT EXISTS (SELECT 1 FROM tax_unit_codes t WHERE t.unit_key = x.u) ORDER BY u",
                map(), String.class);
        return map("data", mapped, "unmapped", unmapped);
    }

    @ErpTx
    public Map<String, Object> saveUnit(UnitInput b) {
        jdbc.update("INSERT INTO tax_unit_codes (unit_key, unit_code) VALUES (:k, :c) "
                + "ON CONFLICT (unit_key) DO UPDATE SET unit_code = EXCLUDED.unit_code",
                map("k", b.unit().trim().toLowerCase(), "c", b.unitCode().trim()));
        return units();
    }

    @ErpTx
    public Map<String, Object> deleteUnit(String unit) {
        jdbc.update("DELETE FROM tax_unit_codes WHERE unit_key = :k", map("k", unit == null ? "" : unit.trim().toLowerCase()));
        return units();
    }

    /** Kode satuan Coretax untuk satuan ERP; tidak dipetakan → Lainnya (barang) / Kegiatan (jasa). */
    @ErpTx(readOnly = true)
    public String unitCode(String unit, boolean service) {
        if (has(unit)) {
            List<String> rows = jdbc.queryForList("SELECT unit_code FROM tax_unit_codes WHERE unit_key = :k",
                    map("k", unit.trim().toLowerCase()), String.class);
            if (!rows.isEmpty()) {
                return rows.get(0);
            }
        }
        return service ? UNIT_ACTIVITY : UNIT_OTHER;
    }

    private static final String ITEM_UNION = "(SELECT 'inventory' AS ref_type, i.id, i.code, i.name, i.unit FROM inventory_items i "
            + "WHERE i.is_active = TRUE UNION ALL SELECT 'service', s.id, s.code, s.name, s.unit FROM service_items s "
            + "WHERE s.is_active = TRUE) x";

    /** GET /taxation/items — item barang & jasa beserta kode pajaknya. */
    @ErpTx(readOnly = true)
    public Map<String, Object> items(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String type = ListQuery.str(query, "type");
        if ("inventory".equals(type) || "service".equals(type)) {
            where.append(" AND x.ref_type = :type");
            p.put("type", type);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (x.name ILIKE :like OR x.code ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM " + ITEM_UNION + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT x.ref_type AS \"refType\", x.id AS \"refId\", x.code, x.name, x.unit, "
                + "t.goods_code AS \"goodsCode\", t.unit_code AS \"unitCode\", u.unit_code AS \"mappedUnitCode\", "
                + "t.pph_code_id AS \"pphCodeId\", c.code AS \"pphCode\", c.name AS \"pphName\" FROM " + ITEM_UNION
                + " LEFT JOIN tax_item_profiles t ON t.ref_type = x.ref_type AND t.ref_id = x.id "
                + "LEFT JOIN tax_unit_codes u ON u.unit_key = lower(trim(x.unit)) "
                + "LEFT JOIN tax_withholding_codes c ON c.id = t.pph_code_id" + where
                + " ORDER BY x.ref_type, x.name LIMIT :limit OFFSET :offset", p);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** PUT /taxation/items/:refType/:refId. */
    @ErpTx
    public Map<String, Object> updateItem(String refType, String refId, ItemInput b) {
        if (!"inventory".equals(refType) && !"service".equals(refType)) {
            throw ErpException.business("Jenis item tidak dikenal.");
        }
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM "
                + ("inventory".equals(refType) ? "inventory_items" : "service_items") + " WHERE id = :id", map("id", refId), Integer.class);
        if (n == null || n == 0) {
            throw ErpException.business("Item tidak ditemukan.");
        }
        if (has(b.pphCodeId())) {
            codeRow(b.pphCodeId());
        }
        jdbc.update("INSERT INTO tax_item_profiles (ref_type, ref_id, goods_code, unit_code, pph_code_id, updated_at) "
                + "VALUES (:t, :id, :goods, :unit, :pph, " + TaxSql.NOW_UTC + ") ON CONFLICT (ref_type, ref_id) DO UPDATE SET "
                + "goods_code = EXCLUDED.goods_code, unit_code = EXCLUDED.unit_code, pph_code_id = EXCLUDED.pph_code_id, "
                + "updated_at = EXCLUDED.updated_at",
                map("t", refType, "id", refId, "goods", blankToNull(b.goodsCode()), "unit", blankToNull(b.unitCode()),
                        "pph", blankToNull(b.pphCodeId())));
        return map("refType", refType, "refId", refId, "goodsCode", blankToNull(b.goodsCode()),
                "unitCode", blankToNull(b.unitCode()), "pphCodeId", blankToNull(b.pphCodeId()));
    }
}
