package id.neravoxa.erp.fx;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.cashbank.CashBankRequests;
import id.neravoxa.erp.cashbank.ErpPaymentSubmitService;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.core.accounting.ErpAccountBalanceService;
import id.neravoxa.erp.core.accounting.ErpFiscalYearService;
import id.neravoxa.erp.core.accounting.ErpGlPostingService;
import id.neravoxa.erp.core.accounting.ErpSystemAccountService;
import id.neravoxa.erp.core.accounting.SystemAccountRole;
import id.neravoxa.erp.entity.JournalEntry;
import id.neravoxa.erp.entity.PaymentType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Multi-mata uang.
 *
 * <pre>
 *   Kurs       : Rupiah per 1 unit valas per tanggal; kurs untuk tanggal X = kurs terakhir ≤ X.
 *   Dokumen    : invoice (Rupiah, sudah dihitung dengan kurs invoice) ditandai valas: mata uang, kurs, nilai valas.
 *                Sisa valas = sisa Rupiah invoice ÷ kurs invoice.
 *   Pelunasan  : pembayaran biasa senilai valas × kurs invoice (dialokasikan ke invoice itu lebih dulu) + jurnal selisih
 *                kurs terealisasi = valas × (kurs bayar − kurs invoice) antara akun kas/bank dan Laba/Rugi Selisih Kurs.
 *   Revaluasi  : per bulan, sisa valas × kurs penutup vs sisa Rupiah buku → jurnal belum terealisasi (Penyesuaian Kurs
 *                Piutang/Hutang ↔ Laba/Rugi Kurs Belum Terealisasi) di tanggal kurs, dibalik otomatis tanggal 1 bulan berikutnya.
 * </pre>
 */
@Slf4j
@Service
public class ErpFxService {

    static final String BASE = "IDR";
    static final String AR_ADJ = "1.2.9";
    static final String AP_ADJ = "2.1.9";
    private static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpPaymentSubmitService payments;
    private final ErpGlPostingService gl;
    private final ErpFiscalYearService fiscalYears;
    private final ErpSystemAccountService systemAccounts;
    private final ErpAccountBalanceService balances;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpFxService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpPaymentSubmitService payments, ErpGlPostingService gl,
                        ErpFiscalYearService fiscalYears, ErpSystemAccountService systemAccounts, ErpAccountBalanceService balances) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.gl = gl;
        this.fiscalYears = fiscalYears;
        this.systemAccounts = systemAccounts;
        this.balances = balances;
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static boolean has(String s) {
        return s != null && !s.isBlank();
    }

    static BigDecimal num(Object v) {
        return v == null ? BigDecimal.ZERO : Money.of(v);
    }

    static BigDecimal money(Object v) {
        return Money.round2(num(v));
    }

    static BigDecimal rate(Object v) {
        BigDecimal r = num(v).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros();
        return r.scale() < 0 ? r.setScale(0) : r;
    }

    static LocalDate date(String raw, String label) {
        if (!has(raw)) {
            throw ErpException.business(label + " wajib diisi.");
        }
        try {
            return LocalDate.parse(raw.trim().substring(0, Math.min(10, raw.trim().length())));
        } catch (DateTimeParseException e) {
            throw ErpException.business(label + ": format tanggal harus YYYY-MM-DD.");
        }
    }

    static <T> T bind(JsonNode raw, Class<T> type) {
        if (raw == null || raw.isNull() || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        try {
            return ErpJson.convert(raw, type);
        } catch (IllegalArgumentException e) {
            throw ErpException.business("Format data tidak valid: periksa angka dan tanggal.");
        }
    }

    // ───────────────────────────── mata uang & kurs ─────────────────────────────

    @ErpTx(readOnly = true)
    public List<Map<String, Object>> currencies() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT c.code, c.name, c.symbol, c.decimals, c.is_active AS \"isActive\", "
                + "(SELECT r.rate FROM exchange_rates r WHERE r.currency_code = c.code ORDER BY r.rate_date DESC LIMIT 1) AS \"latestRate\", "
                + "(SELECT to_char(r.rate_date, 'YYYY-MM-DD') FROM exchange_rates r WHERE r.currency_code = c.code ORDER BY r.rate_date DESC LIMIT 1) AS \"latestDate\" "
                + "FROM currencies c ORDER BY c.code = 'IDR' DESC, c.code", map());
        rows.forEach(r -> {
            r.put("code", String.valueOf(r.get("code")).trim());
            r.put("latestRate", r.get("latestRate") == null ? null : rate(r.get("latestRate")));
        });
        return rows;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CurrencyInput(String code, String name, String symbol, Integer decimals, Boolean isActive) {
    }

    /** PUT /fx/currencies — tambah/ubah mata uang (IDR tidak bisa dinonaktifkan). */
    @ErpTx
    public List<Map<String, Object>> saveCurrency(JsonNode raw) {
        CurrencyInput b = bind(raw, CurrencyInput.class);
        String code = b.code() == null ? "" : b.code().trim().toUpperCase();
        if (!code.matches("[A-Z]{3}")) {
            throw ErpException.business("Kode mata uang harus 3 huruf (ISO 4217), mis. USD.");
        }
        if (!has(b.name())) {
            throw ErpException.business("Nama mata uang wajib diisi.");
        }
        int decimals = b.decimals() == null ? 2 : b.decimals();
        if (decimals < 0 || decimals > 4) {
            throw ErpException.business("Jumlah desimal harus 0–4.");
        }
        boolean active = BASE.equals(code) || b.isActive() == null || b.isActive();
        jdbc.update("INSERT INTO currencies (code, name, symbol, decimals, is_active) VALUES (:c, :n, :s, :d, :a) ON CONFLICT (code) DO UPDATE SET "
                + "name = EXCLUDED.name, symbol = EXCLUDED.symbol, decimals = EXCLUDED.decimals, is_active = EXCLUDED.is_active",
                map("c", code, "n", b.name().trim(), "s", has(b.symbol()) ? b.symbol().trim() : null, "d", decimals, "a", active));
        return currencies();
    }

    /** GET /fx/rates (?currency, search). */
    @ErpTx(readOnly = true)
    public Map<String, Object> rates(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String cur = ListQuery.str(query, "currency");
        if (cur != null) {
            where.append(" AND r.currency_code = :cur");
            p.put("cur", cur.toUpperCase());
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (r.currency_code ILIKE :like OR r.notes ILIKE :like OR r.source ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM exchange_rates r" + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT r.id, r.currency_code AS \"currencyCode\", to_char(r.rate_date, 'YYYY-MM-DD') AS \"rateDate\", "
                + "r.rate, r.source, r.notes, u.full_name AS \"createdByName\" FROM exchange_rates r LEFT JOIN users u ON u.id = r.created_by_id" + where
                + " ORDER BY r.rate_date DESC, r.currency_code LIMIT :limit OFFSET :offset", p);
        rows.forEach(r -> {
            r.put("currencyCode", String.valueOf(r.get("currencyCode")).trim());
            r.put("rate", rate(r.get("rate")));
        });
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RateInput(String currencyCode, String rateDate, BigDecimal rate, String source, String notes) {
    }

    /** POST /fx/rates — simpan kurs (menimpa kurs mata uang & tanggal yang sama). */
    @ErpTx
    public Map<String, Object> saveRate(JsonNode raw, String userId) {
        RateInput b = bind(raw, RateInput.class);
        String cur = b.currencyCode() == null ? "" : b.currencyCode().trim().toUpperCase();
        if (BASE.equals(cur)) {
            throw ErpException.business("Kurs Rupiah selalu 1.");
        }
        assertCurrency(cur);
        LocalDate d = date(b.rateDate(), "Tanggal kurs");
        if (b.rate() == null || b.rate().signum() <= 0) {
            throw ErpException.business("Kurs harus lebih dari 0.");
        }
        String source = has(b.source()) ? b.source() : "Manual";
        if (!List.of("Manual", "BI", "KMK").contains(source)) {
            throw ErpException.business("Sumber kurs harus Manual, BI, atau KMK.");
        }
        jdbc.update("INSERT INTO exchange_rates (id, currency_code, rate_date, rate, source, notes, created_by_id, created_at) VALUES (:id, :c, CAST(:d AS date), "
                + ":r, :s, :n, :uid, " + NOW_UTC + ") ON CONFLICT (currency_code, rate_date) DO UPDATE SET rate = EXCLUDED.rate, source = EXCLUDED.source, "
                + "notes = EXCLUDED.notes, created_by_id = EXCLUDED.created_by_id, created_at = EXCLUDED.created_at",
                map("id", UUID.randomUUID().toString(), "c", cur, "d", d.toString(), "r", b.rate(), "s", source, "n", has(b.notes()) ? b.notes().trim() : null,
                        "uid", userId));
        return rateOn(cur, d.toString());
    }

    @ErpTx
    public void deleteRate(String id) {
        Integer used = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM exchange_rates WHERE id = :id", map("id", id), Integer.class);
        if (used == null || used == 0) {
            throw ErpException.notFound("Kurs tidak ditemukan.");
        }
        jdbc.update("DELETE FROM exchange_rates WHERE id = :id", map("id", id));
    }

    private void assertCurrency(String code) {
        List<Boolean> active = jdbc.queryForList("SELECT is_active FROM currencies WHERE code = :c", map("c", code), Boolean.class);
        if (active.isEmpty()) {
            throw ErpException.business("Mata uang " + code + " tidak dikenal.");
        }
        if (!Boolean.TRUE.equals(active.get(0))) {
            throw ErpException.business("Mata uang " + code + " nonaktif.");
        }
    }

    /** GET /fx/rate?currency&date — kurs terakhir ≤ tanggal; {@code found=false} bila belum ada. */
    @ErpTx(readOnly = true)
    public Map<String, Object> rateOn(String currency, String date) {
        String cur = currency == null ? "" : currency.trim().toUpperCase();
        LocalDate d = has(date) ? date(date, "Tanggal") : ErpDates.businessToday();
        if (BASE.equals(cur)) {
            return map("found", true, "currencyCode", BASE, "rate", BigDecimal.ONE, "rateDate", d.toString());
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT rate, to_char(rate_date, 'YYYY-MM-DD') AS d, source FROM exchange_rates WHERE currency_code = :c "
                + "AND rate_date <= CAST(:d AS date) ORDER BY rate_date DESC LIMIT 1", map("c", cur, "d", d.toString()));
        if (rows.isEmpty()) {
            return map("found", false, "currencyCode", cur);
        }
        return map("found", true, "currencyCode", cur, "rate", rate(rows.get(0).get("rate")), "rateDate", rows.get(0).get("d"), "source", rows.get(0).get("source"));
    }

    BigDecimal requireRate(String currency, LocalDate d) {
        Map<String, Object> r = rateOn(currency, d.toString());
        if (!Boolean.TRUE.equals(r.get("found"))) {
            throw ErpException.business("Belum ada kurs " + currency + " sampai tanggal " + d + ". Isi kurs dulu di menu Valas & Kurs.");
        }
        return (BigDecimal) r.get("rate");
    }

    // ───────────────────────────── dokumen valas ─────────────────────────────

    private static final String DOC_FROM = " FROM fx_documents f JOIN parties p ON p.id = f.party_id "
            + "LEFT JOIN sales_invoices si ON f.doc_type = 'SalesInvoice' AND si.id = f.doc_id "
            + "LEFT JOIN purchase_invoices pi ON f.doc_type = 'PurchaseInvoice' AND pi.id = f.doc_id";
    private static final String DOC_COLUMNS = "f.id, f.doc_type AS \"docType\", f.doc_id AS \"docId\", COALESCE(si.invoice_number, pi.invoice_number) AS \"docNumber\", "
            + "to_char(COALESCE(si.date, pi.date), 'YYYY-MM-DD') AS \"docDate\", COALESCE(si.status, pi.status) AS \"docStatus\", f.party_id AS \"partyId\", "
            + "p.name AS \"partyName\", f.currency_code AS \"currencyCode\", f.rate, f.foreign_total AS \"foreignTotal\", "
            + "COALESCE(si.grand_total, pi.grand_total) AS \"idrTotal\", COALESCE(si.outstanding, pi.outstanding) AS \"idrOutstanding\", f.notes, "
            + "(SELECT COALESCE(SUM(s.fx_gain), 0) FROM fx_settlements s WHERE s.fx_document_id = f.id) AS \"realizedGain\"";

    private Map<String, Object> shapeDoc(Map<String, Object> r) {
        r.put("currencyCode", String.valueOf(r.get("currencyCode")).trim());
        BigDecimal docRate = num(r.get("rate"));
        BigDecimal idrOut = money(r.get("idrOutstanding"));
        r.put("rate", rate(docRate));
        r.put("foreignTotal", money(r.get("foreignTotal")));
        r.put("idrTotal", money(r.get("idrTotal")));
        r.put("idrOutstanding", idrOut);
        r.put("foreignOutstanding", Money.round2(idrOut.divide(docRate, 6, RoundingMode.HALF_UP)));
        r.put("realizedGain", money(r.get("realizedGain")));
        return r;
    }

    /** GET /fx/documents (?docType, currency, openOnly, search). */
    @ErpTx(readOnly = true)
    public Map<String, Object> documents(Map<String, String> query) {
        em.flush();
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String type = ListQuery.str(query, "docType");
        if (type != null) {
            where.append(" AND f.doc_type = :t");
            p.put("t", type);
        }
        String cur = ListQuery.str(query, "currency");
        if (cur != null) {
            where.append(" AND f.currency_code = :cur");
            p.put("cur", cur.toUpperCase());
        }
        if (ListQuery.bool(query, "openOnly")) {
            where.append(" AND COALESCE(si.outstanding, pi.outstanding) > 0.005");
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (COALESCE(si.invoice_number, pi.invoice_number) ILIKE :like OR p.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + DOC_FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + DOC_COLUMNS + DOC_FROM + where + " ORDER BY f.created_at DESC LIMIT :limit OFFSET :offset", p);
        rows.forEach(this::shapeDoc);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** GET /fx/documents/:id — beserta riwayat pelunasan. */
    @ErpTx(readOnly = true)
    public Map<String, Object> document(String id) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + DOC_COLUMNS + DOC_FROM + " WHERE f.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Dokumen valas tidak ditemukan.");
        }
        Map<String, Object> r = shapeDoc(rows.get(0));
        List<Map<String, Object>> st = jdbc.queryForList("SELECT s.id, to_char(s.date, 'YYYY-MM-DD') AS date, s.foreign_amount AS \"foreignAmount\", s.rate, "
                + "s.idr_at_document_rate AS \"idrAtDocumentRate\", s.idr_at_payment_rate AS \"idrAtPaymentRate\", s.fx_gain AS \"fxGain\", "
                + "pay.payment_number AS \"paymentNumber\", je.entry_number AS \"journalNumber\" FROM fx_settlements s LEFT JOIN payments pay ON pay.id = s.payment_id "
                + "LEFT JOIN journal_entries je ON je.id = s.journal_entry_id WHERE s.fx_document_id = :id ORDER BY s.date, s.created_at", map("id", id));
        st.forEach(s -> {
            s.put("foreignAmount", money(s.get("foreignAmount")));
            s.put("rate", rate(s.get("rate")));
            s.put("idrAtDocumentRate", money(s.get("idrAtDocumentRate")));
            s.put("idrAtPaymentRate", money(s.get("idrAtPaymentRate")));
            s.put("fxGain", money(s.get("fxGain")));
        });
        r.put("settlements", st);
        return r;
    }

    /** GET /fx/documents/candidates?docType&search — invoice terbuka yang belum ditandai valas. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> candidates(String docType, String search) {
        String table = "SalesInvoice".equals(docType) ? "sales_invoices" : "PurchaseInvoice".equals(docType) ? "purchase_invoices" : null;
        if (table == null) {
            throw ErpException.business("Jenis dokumen harus SalesInvoice atau PurchaseInvoice.");
        }
        Map<String, Object> p = map("t", docType);
        String like = "";
        if (has(search)) {
            like = " AND (i.invoice_number ILIKE :like OR p.name ILIKE :like)";
            p.put("like", "%" + search.trim() + "%");
        }
        return jdbc.queryForList("SELECT i.id, i.invoice_number AS \"invoiceNumber\", to_char(i.date, 'YYYY-MM-DD') AS date, p.name AS \"partyName\", "
                + "i.grand_total AS \"grandTotal\", i.outstanding FROM " + table + " i JOIN parties p ON p.id = i.party_id WHERE i.status IN ('Submitted', "
                + "'PartiallyPaid', 'Overdue') AND i.outstanding > 0.005 AND NOT EXISTS (SELECT 1 FROM fx_documents f WHERE f.doc_type = :t AND f.doc_id = i.id)"
                + like + " ORDER BY i.date DESC LIMIT 100", p);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RegisterInput(String docType, String docId, String currencyCode, BigDecimal rate, BigDecimal foreignTotal, String notes) {
    }

    /**
     * POST /fx/documents — tandai invoice sebagai valas. Kurs bawaan = kurs tanggal invoice; nilai valas bawaan = total Rupiah ÷
     * kurs. Bila nilai valas diisi, kurs = total Rupiah ÷ valas (agar tetap konsisten dengan jurnal invoice).
     */
    @ErpTx
    public Map<String, Object> register(JsonNode raw, String userId) {
        RegisterInput b = bind(raw, RegisterInput.class);
        String table = "SalesInvoice".equals(b.docType()) ? "sales_invoices" : "PurchaseInvoice".equals(b.docType()) ? "purchase_invoices" : null;
        if (table == null) {
            throw ErpException.business("Jenis dokumen harus invoice penjualan atau pembelian.");
        }
        String cur = b.currencyCode() == null ? "" : b.currencyCode().trim().toUpperCase();
        if (BASE.equals(cur)) {
            throw ErpException.business("Pilih mata uang asing; invoice Rupiah tidak perlu ditandai.");
        }
        assertCurrency(cur);
        List<Map<String, Object>> inv = jdbc.queryForList("SELECT party_id, grand_total, outstanding, to_char(date, 'YYYY-MM-DD') AS d, status FROM " + table
                + " WHERE id = :id", map("id", b.docId()));
        if (inv.isEmpty()) {
            throw ErpException.notFound("Invoice tidak ditemukan.");
        }
        Map<String, Object> i = inv.get(0);
        if ("Cancelled".equals(i.get("status")) || "Draft".equals(i.get("status"))) {
            throw ErpException.business("Hanya invoice yang sudah diposting yang bisa ditandai valas.");
        }
        BigDecimal idrTotal = money(i.get("grand_total"));
        if (num(i.get("outstanding")).compareTo(idrTotal) != 0) {
            throw ErpException.business("Invoice ini sudah dibayar sebagian dalam Rupiah; tandai valas sebelum ada pembayaran.");
        }
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM fx_documents WHERE doc_type = :t AND doc_id = :id",
                map("t", b.docType(), "id", b.docId()), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Invoice ini sudah ditandai valas.");
        }
        BigDecimal docRate;
        BigDecimal foreign;
        if (b.foreignTotal() != null && b.foreignTotal().signum() > 0) {
            foreign = Money.round2(b.foreignTotal());
            docRate = idrTotal.divide(foreign, 6, RoundingMode.HALF_UP);
        } else {
            docRate = b.rate() != null && b.rate().signum() > 0 ? b.rate() : requireRate(cur, LocalDate.parse((String) i.get("d")));
            foreign = Money.round2(idrTotal.divide(docRate, 6, RoundingMode.HALF_UP));
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO fx_documents (id, doc_type, doc_id, party_id, currency_code, rate, foreign_total, notes, created_by_id, created_at) VALUES "
                + "(:id, :t, :d, :p, :c, :r, :f, :n, :uid, " + NOW_UTC + ")", map("id", id, "t", b.docType(), "d", b.docId(), "p", i.get("party_id"), "c", cur,
                "r", docRate, "f", foreign, "n", has(b.notes()) ? b.notes().trim() : null, "uid", userId));
        return document(id);
    }

    @ErpTx
    public void unregister(String id) {
        Integer st = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM fx_settlements WHERE fx_document_id = :id", map("id", id), Integer.class);
        if (st != null && st > 0) {
            throw ErpException.business("Dokumen valas yang sudah punya pelunasan tidak bisa dihapus tandanya.");
        }
        Integer rv = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM fx_revaluation_lines WHERE fx_document_id = :id", map("id", id), Integer.class);
        if (rv != null && rv > 0) {
            throw ErpException.business("Dokumen valas yang sudah ikut revaluasi tidak bisa dihapus tandanya.");
        }
        if (jdbc.update("DELETE FROM fx_documents WHERE id = :id", map("id", id)) == 0) {
            throw ErpException.notFound("Dokumen valas tidak ditemukan.");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SettleInput(String date, BigDecimal foreignAmount, BigDecimal rate, String accountId, String referenceNo) {
    }

    /** POST /fx/documents/:id/settle — pelunasan valas dengan selisih kurs terealisasi. */
    @ErpTx(timeout = 30)
    public Map<String, Object> settle(String id, JsonNode raw, String userId) {
        SettleInput b = bind(raw, SettleInput.class);
        Map<String, Object> doc = document(id);
        LocalDate d = date(b.date(), "Tanggal pelunasan");
        if (b.foreignAmount() == null || b.foreignAmount().signum() <= 0) {
            throw ErpException.business("Nilai valas harus lebih dari 0.");
        }
        if (!has(b.accountId())) {
            throw ErpException.business("Akun kas/bank wajib dipilih.");
        }
        BigDecimal foreignOut = (BigDecimal) doc.get("foreignOutstanding");
        BigDecimal foreign = Money.round2(b.foreignAmount());
        if (foreign.subtract(foreignOut).compareTo(Money.CENT) > 0) {
            throw ErpException.business("Nilai valas melebihi sisa " + doc.get("currencyCode") + " " + foreignOut.toPlainString() + ".");
        }
        String cur = (String) doc.get("currencyCode");
        BigDecimal payRate = b.rate() != null && b.rate().signum() > 0 ? b.rate() : requireRate(cur, d);
        BigDecimal docRate = num(doc.get("rate"));
        BigDecimal idrOut = (BigDecimal) doc.get("idrOutstanding");
        boolean full = foreignOut.subtract(foreign).abs().compareTo(Money.CENT) < 0;
        BigDecimal idrAtDoc = full ? idrOut : Money.round2(foreign.multiply(docRate)).min(idrOut);
        BigDecimal idrAtPay = Money.round2(foreign.multiply(payRate));
        boolean receive = "SalesInvoice".equals(doc.get("docType"));
        // Selisih bertanda: + = laba (penerimaan lebih besar / pembayaran lebih kecil dari nilai buku).
        BigDecimal gain = receive ? idrAtPay.subtract(idrAtDoc) : idrAtDoc.subtract(idrAtPay);
        String reference = has(b.referenceNo()) ? b.referenceNo().trim() : (String) doc.get("docNumber");
        ErpPaymentSubmitService.Submitted s = payments.submitFor(new CashBankRequests.CreatePayment(d.toString(), (String) doc.get("partyId"), idrAtDoc,
                receive ? PaymentType.Receive : PaymentType.Pay, b.accountId(), null, reference,
                "Pelunasan " + cur + " " + foreign.toPlainString() + " @ " + rate(payRate).toPlainString() + " untuk " + doc.get("docNumber"), false, null, null),
                userId, (String) doc.get("docId"));
        String paymentId = s.payment().path("id").asText();
        String journalId = null;
        if (gain.signum() != 0) {
            Instant at = ErpDates.toInstant(d.toString());
            String fx = systemAccounts.getAccountId(SystemAccountRole.FX_GAIN_LOSS);
            BigDecimal abs = gain.abs();
            // Laba: kas/bank bertambah (penerimaan) atau berkurang lebih sedikit (pembayaran) → DR kas, CR selisih kurs.
            boolean cashDebit = gain.signum() > 0;
            JournalEntry je = gl.journal().date(at).fiscalYear(fiscalYears.getOpenFiscalYear(at).getId()).createdBy(userId)
                    .narration("Selisih kurs " + cur + " " + doc.get("docNumber") + " (" + rate(docRate).toPlainString() + " → " + rate(payRate).toPlainString() + ")")
                    .line(b.accountId(), cashDebit ? abs : BigDecimal.ZERO, cashDebit ? BigDecimal.ZERO : abs, "Selisih kurs terealisasi")
                    .line(fx, cashDebit ? BigDecimal.ZERO : abs, cashDebit ? abs : BigDecimal.ZERO, "Selisih kurs terealisasi")
                    .post();
            journalId = je.getId();
            em.flush();
            balances.recalculateAccountBalances(Set.of(b.accountId(), fx));
        }
        jdbc.update("INSERT INTO fx_settlements (id, fx_document_id, payment_id, date, foreign_amount, rate, idr_at_document_rate, idr_at_payment_rate, fx_gain, "
                + "journal_entry_id, created_by_id, created_at) VALUES (:id, :f, :p, CAST(:d AS date), :fa, :r, :doc, :pay, :g, :j, :uid, " + NOW_UTC + ")",
                map("id", UUID.randomUUID().toString(), "f", id, "p", paymentId, "d", d.toString(), "fa", foreign, "r", payRate, "doc", idrAtDoc, "pay", idrAtPay,
                        "g", gain, "j", journalId, "uid", userId));
        log.info("Pelunasan valas {} {} {} @ {} selisih {}", doc.get("docNumber"), cur, foreign, payRate, gain);
        return document(id);
    }

    // ───────────────────────────── revaluasi ─────────────────────────────

    /** GET /fx/revaluations/preview?period=YYYY-MM — sisa dokumen valas × kurs penutup (kurs terakhir ≤ akhir bulan). */
    @ErpTx(readOnly = true)
    public Map<String, Object> preview(String period) {
        YearMonth ym = parsePeriod(period);
        LocalDate end = ym.atEndOfMonth();
        em.flush();
        List<Map<String, Object>> lines = new ArrayList<>();
        BigDecimal gain = BigDecimal.ZERO;
        BigDecimal loss = BigDecimal.ZERO;
        List<String> missing = new ArrayList<>();
        Map<String, BigDecimal> closing = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT " + DOC_COLUMNS + DOC_FROM + " WHERE COALESCE(si.outstanding, pi.outstanding) > 0.005 "
                + "AND COALESCE(si.date, pi.date) < CAST(:end AS date) + 1 ORDER BY f.currency_code, p.name", map("end", end.toString()))) {
            shapeDoc(r);
            String cur = (String) r.get("currencyCode");
            if (!closing.containsKey(cur)) {
                Map<String, Object> rr = rateOn(cur, end.toString());
                closing.put(cur, Boolean.TRUE.equals(rr.get("found")) ? (BigDecimal) rr.get("rate") : null);
            }
            BigDecimal close = closing.get(cur);
            if (close == null) {
                if (!missing.contains(cur)) {
                    missing.add(cur);
                }
                continue;
            }
            BigDecimal foreignOut = (BigDecimal) r.get("foreignOutstanding");
            BigDecimal book = (BigDecimal) r.get("idrOutstanding");
            BigDecimal revalued = Money.round2(foreignOut.multiply(close));
            boolean receivable = "SalesInvoice".equals(r.get("docType"));
            BigDecimal g = receivable ? revalued.subtract(book) : book.subtract(revalued);
            if (g.signum() > 0) {
                gain = gain.add(g);
            } else {
                loss = loss.add(g.negate());
            }
            lines.add(map("fxDocumentId", r.get("id"), "docType", r.get("docType"), "docNumber", r.get("docNumber"), "partyName", r.get("partyName"),
                    "currencyCode", cur, "foreignOutstanding", foreignOut, "bookIdr", book, "closingRate", rate(close), "revaluedIdr", revalued, "gain", g));
        }
        List<Map<String, Object>> done = jdbc.queryForList("SELECT id FROM fx_revaluations WHERE period = :p", map("p", ym.toString()));
        return map("period", ym.toString(), "rateDate", end.toString(), "lines", lines, "totalGain", gain, "totalLoss", loss, "net", gain.subtract(loss),
                "missingRates", missing, "closingRates", closing, "alreadyPosted", !done.isEmpty());
    }

    static YearMonth parsePeriod(String period) {
        try {
            return YearMonth.parse(period == null ? "" : period.trim());
        } catch (DateTimeParseException e) {
            throw ErpException.business("Periode harus berformat YYYY-MM.");
        }
    }

    /** POST /fx/revaluations {period} — posting revaluasi + jurnal balik tanggal 1 bulan berikutnya. */
    @ErpTx(timeout = 30)
    public Map<String, Object> revalue(String period, String userId) {
        Map<String, Object> pv = preview(period);
        if (Boolean.TRUE.equals(pv.get("alreadyPosted"))) {
            throw ErpException.business("Revaluasi periode " + pv.get("period") + " sudah diposting.");
        }
        @SuppressWarnings("unchecked")
        List<String> missing = (List<String>) pv.get("missingRates");
        if (!missing.isEmpty()) {
            throw ErpException.business("Kurs penutup belum ada untuk: " + String.join(", ", missing) + ".");
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = (List<Map<String, Object>>) pv.get("lines");
        if (lines.isEmpty()) {
            throw ErpException.business("Tidak ada dokumen valas terbuka untuk direvaluasi.");
        }
        String arAdj = accountByNumber(AR_ADJ);
        String apAdj = accountByNumber(AP_ADJ);
        String unrealized = systemAccounts.getAccountId(SystemAccountRole.FX_UNREALIZED);
        BigDecimal arNet = BigDecimal.ZERO;
        BigDecimal apNet = BigDecimal.ZERO;
        for (Map<String, Object> l : lines) {
            BigDecimal g = (BigDecimal) l.get("gain");
            if ("SalesInvoice".equals(l.get("docType"))) {
                arNet = arNet.add(g);
            } else {
                apNet = apNet.add(g);
            }
        }
        LocalDate rateDate = LocalDate.parse((String) pv.get("rateDate"));
        LocalDate reverseDate = rateDate.plusDays(1);
        List<ErpGlPostingService.Line> forward = new ArrayList<>();
        BigDecimal net = arNet.add(apNet);
        // Piutang: laba → DR penyesuaian piutang. Hutang: laba (hutang turun) → DR penyesuaian hutang.
        addLine(forward, arAdj, arNet, "Revaluasi piutang valas " + pv.get("period"));
        addLine(forward, apAdj, apNet, "Revaluasi hutang valas " + pv.get("period"));
        addLine(forward, unrealized, net.negate(), "Selisih kurs belum terealisasi " + pv.get("period"));
        String revId = UUID.randomUUID().toString();
        String journalId = null;
        String reversalId = null;
        if (forward.stream().anyMatch(l -> l.debit().signum() != 0 || l.credit().signum() != 0)) {
            Instant at = ErpDates.toInstant(rateDate.toString());
            Instant back = ErpDates.toInstant(reverseDate.toString());
            journalId = gl.journal().date(at).fiscalYear(fiscalYears.getOpenFiscalYear(at).getId()).createdBy(userId)
                    .narration("Revaluasi valas " + pv.get("period")).lines(forward).post().getId();
            List<ErpGlPostingService.Line> reverse = forward.stream()
                    .map(l -> new ErpGlPostingService.Line(l.accountId(), l.credit(), l.debit(), "Balik " + l.description(), null, null)).toList();
            reversalId = gl.journal().date(back).fiscalYear(fiscalYears.getOpenFiscalYear(back).getId()).createdBy(userId)
                    .narration("Balik revaluasi valas " + pv.get("period")).lines(reverse).post().getId();
            em.flush();
            Set<String> affected = new LinkedHashSet<>(List.of(arAdj, apAdj, unrealized));
            balances.recalculateAccountBalances(affected);
        }
        jdbc.update("INSERT INTO fx_revaluations (id, period, rate_date, total_gain, total_loss, journal_entry_id, reversal_journal_id, created_by_id, created_at) "
                + "VALUES (:id, :p, CAST(:d AS date), :g, :l, :j, :r, :uid, " + NOW_UTC + ")", map("id", revId, "p", pv.get("period"), "d", rateDate.toString(),
                "g", pv.get("totalGain"), "l", pv.get("totalLoss"), "j", journalId, "r", reversalId, "uid", userId));
        for (Map<String, Object> l : lines) {
            jdbc.update("INSERT INTO fx_revaluation_lines (id, revaluation_id, fx_document_id, foreign_outstanding, book_idr, closing_rate, revalued_idr, gain) "
                    + "VALUES (:id, :r, :f, :fo, :b, :c, :rv, :g)", map("id", UUID.randomUUID().toString(), "r", revId, "f", l.get("fxDocumentId"),
                    "fo", l.get("foreignOutstanding"), "b", l.get("bookIdr"), "c", l.get("closingRate"), "rv", l.get("revaluedIdr"), "g", l.get("gain")));
        }
        return revaluations().stream().filter(r -> revId.equals(r.get("id"))).findFirst().orElseThrow();
    }

    private static void addLine(List<ErpGlPostingService.Line> out, String accountId, BigDecimal signedDebit, String description) {
        if (signedDebit.signum() == 0) {
            return;
        }
        out.add(signedDebit.signum() > 0 ? new ErpGlPostingService.Line(accountId, signedDebit, BigDecimal.ZERO, description, null, null)
                : new ErpGlPostingService.Line(accountId, BigDecimal.ZERO, signedDebit.negate(), description, null, null));
    }

    private String accountByNumber(String number) {
        List<String> id = jdbc.queryForList("SELECT id FROM accounts WHERE account_number = :n", map("n", number), String.class);
        if (id.isEmpty()) {
            throw ErpException.business("Akun " + number + " untuk penyesuaian kurs belum ada di bagan akun.");
        }
        return id.get(0);
    }

    @ErpTx(readOnly = true)
    public List<Map<String, Object>> revaluations() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT r.id, r.period, to_char(r.rate_date, 'YYYY-MM-DD') AS \"rateDate\", r.total_gain AS \"totalGain\", "
                + "r.total_loss AS \"totalLoss\", je.entry_number AS \"journalNumber\", rj.entry_number AS \"reversalNumber\", u.full_name AS \"createdByName\", "
                + "(SELECT CAST(count(*) AS int) FROM fx_revaluation_lines l WHERE l.revaluation_id = r.id) AS \"lineCount\" FROM fx_revaluations r "
                + "LEFT JOIN journal_entries je ON je.id = r.journal_entry_id LEFT JOIN journal_entries rj ON rj.id = r.reversal_journal_id "
                + "LEFT JOIN users u ON u.id = r.created_by_id ORDER BY r.period DESC", map());
        rows.forEach(r -> {
            r.put("totalGain", money(r.get("totalGain")));
            r.put("totalLoss", money(r.get("totalLoss")));
        });
        return rows;
    }
}
