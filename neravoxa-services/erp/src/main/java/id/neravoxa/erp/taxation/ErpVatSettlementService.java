package id.neravoxa.erp.taxation;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.accounting.ErpFiscalYearService;
import id.neravoxa.erp.core.accounting.ErpGlPostingService;
import id.neravoxa.erp.core.accounting.ErpSystemAccountService;
import id.neravoxa.erp.core.accounting.SystemAccountRole;
import id.neravoxa.erp.entity.FiscalYear;
import id.neravoxa.erp.taxation.ErpTaxProfileService.Company;
import id.neravoxa.erp.taxation.TaxRequests.SettlementInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.taxation.TaxSql.blankToNull;
import static id.neravoxa.erp.taxation.TaxSql.day;
import static id.neravoxa.erp.taxation.TaxSql.has;
import static id.neravoxa.erp.taxation.TaxSql.iso;
import static id.neravoxa.erp.taxation.TaxSql.map;
import static id.neravoxa.erp.taxation.TaxSql.num;

/**
 * Penyelesaian PPN per masa pajak (padanan "Transfer PPN"): memindahkan PPN Keluaran dan PPN Masukan yang
 * dikreditkan ke akun PPN Kurang/(Lebih) Bayar.
 *
 * <pre>
 *   PPN Keluaran : Σ PPN faktur pajak keluaran (bukan batal) bertanggal faktur di masa itu.
 *   PPN Masukan  : Σ PPN faktur pajak masukan yang dikreditkan pada masa itu.
 *   Jurnal       : DR PPN Keluaran, CR PPN Masukan, selisih → CR (kurang bayar) / DR (lebih bayar)
 *                  akun PPN Kurang/(Lebih) Bayar. Lebih bayar terbawa sebagai saldo debit akun itu dan
 *                  mengurangi setoran masa berikutnya. Setoran ke kas negara dicatat lewat kas/bank ke akun yang sama.
 * </pre>
 */
@Slf4j
@Service
public class ErpVatSettlementService {

    private static final String COLUMNS = "s.id, s.period, s.output_vat AS \"outputVat\", s.input_vat AS \"inputVat\", s.net, "
            + "s.carried_overpayment AS \"carriedOverpayment\", s.payable, s.journal_number AS \"journalNumber\", "
            + day("s.journal_date") + " AS \"journalDate\", s.status, s.notes, " + iso("s.created_at") + " AS \"createdAt\", "
            + iso("s.cancelled_at") + " AS \"cancelledAt\"";

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpTaxProfileService profiles;
    private final ErpSystemAccountService systemAccounts;
    private final ErpFiscalYearService fiscalYears;
    private final ErpGlPostingService gl;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpVatSettlementService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc,
                                   ErpTaxProfileService profiles, ErpSystemAccountService systemAccounts,
                                   ErpFiscalYearService fiscalYears, ErpGlPostingService gl) {
        this.jdbc = jdbc;
        this.profiles = profiles;
        this.systemAccounts = systemAccounts;
        this.fiscalYears = fiscalYears;
        this.gl = gl;
    }

    private record Figures(BigDecimal output, int outputCount, BigDecimal outputDpp, BigDecimal input, int inputCount,
                           BigDecimal inputDpp, BigDecimal net, BigDecimal carried, BigDecimal payable) {
    }

    private BigDecimal balance(String accountId) {
        List<BigDecimal> rows = jdbc.queryForList("SELECT balance FROM accounts WHERE id = :id", map("id", accountId), BigDecimal.class);
        return rows.isEmpty() || rows.get(0) == null ? BigDecimal.ZERO : rows.get(0);
    }

    private Figures figures(String period) {
        em.flush();
        Map<String, Object> out = jdbc.queryForMap("SELECT CAST(count(*) AS int) AS n, COALESCE(SUM(dpp), 0) AS dpp, "
                + "COALESCE(SUM(vat), 0) AS vat FROM tax_invoices_out WHERE status <> 'Cancelled' "
                + "AND to_char(faktur_date, 'YYYY-MM') = :p", map("p", period));
        Map<String, Object> in = jdbc.queryForMap("SELECT CAST(count(*) AS int) AS n, COALESCE(SUM(dpp), 0) AS dpp, "
                + "COALESCE(SUM(vat), 0) AS vat FROM tax_invoices_in WHERE is_cancelled = FALSE AND credit_status = 'Credited' "
                + "AND credit_period = :p", map("p", period));
        BigDecimal output = num(out.get("vat"));
        BigDecimal input = num(in.get("vat"));
        BigDecimal net = output.subtract(input);
        // Akun liabilitas: saldo negatif = debit = lebih bayar yang belum dikompensasi.
        BigDecimal settlementBalance = balance(systemAccounts.getAccountId(SystemAccountRole.VAT_SETTLEMENT));
        BigDecimal carried = settlementBalance.signum() < 0 ? settlementBalance.negate() : BigDecimal.ZERO;
        BigDecimal payable = net.subtract(carried).max(BigDecimal.ZERO);
        return new Figures(output, ((Number) out.get("n")).intValue(), num(out.get("dpp")), input,
                ((Number) in.get("n")).intValue(), num(in.get("dpp")), net, carried, payable);
    }

    private Map<String, Object> posted(String period) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + " FROM vat_settlements s WHERE s.period = :p "
                + "AND s.status = 'Posted'", map("p", period));
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** GET /taxation/vat-settlements/preview?period= — angka masa beserta peringatan sebelum diposting. */
    @ErpTx(readOnly = true)
    public Map<String, Object> preview(String rawPeriod) {
        String period = TaxSql.period(rawPeriod);
        Company company = profiles.companyRef();
        Map<String, Object> settlement = posted(period);
        Figures f = figures(period);
        Map<String, Object> missing = jdbc.queryForMap("SELECT CAST(count(*) AS int) AS n, COALESCE(round(SUM(x.vat), 2), 0) AS vat "
                + "FROM sales_invoices v JOIN LATERAL (SELECT COALESCE(SUM(i.amount * i.tax_pct / 100), 0) AS vat FROM sales_invoice_items i "
                + "WHERE i.sales_invoice_id = v.id AND i.tax_pct > 0) x ON TRUE WHERE v.status IN " + ErpTaxInvoiceOutService.ACTIVE_INVOICE
                + " AND v.is_dummy = FALSE AND x.vat > 0 AND to_char(v.date, 'YYYY-MM') = :p AND NOT EXISTS (SELECT 1 FROM tax_invoices_out t "
                + "WHERE t.sales_invoice_id = v.id AND t.status <> 'Cancelled')", map("p", period));
        Map<String, Object> unapproved = jdbc.queryForMap("SELECT CAST(count(*) AS int) AS n FROM tax_invoices_out "
                + "WHERE status IN ('Draft', 'Exported') AND to_char(faktur_date, 'YYYY-MM') = :p", map("p", period));
        LocalDate end = YearMonth.parse(period).atEndOfMonth();
        Map<String, Object> pending = jdbc.queryForMap("SELECT CAST(count(*) AS int) AS n, COALESCE(SUM(vat), 0) AS vat "
                + "FROM tax_invoices_in WHERE is_cancelled = FALSE AND credit_status = 'Pending' AND faktur_date <= CAST(:end AS date) "
                + "AND faktur_date >= CAST(:start AS date)", map("end", end.toString(), "start", end.minusMonths(3).withDayOfMonth(1).toString()));

        List<String> warnings = new ArrayList<>();
        if (!company.pkp()) {
            warnings.add("Perusahaan belum ditandai PKP di Pajak → Master.");
        }
        if (((Number) missing.get("n")).intValue() > 0) {
            warnings.add(missing.get("n") + " invoice penjualan ber-PPN di masa ini belum dibuatkan faktur pajak.");
        }
        if (((Number) unapproved.get("n")).intValue() > 0) {
            warnings.add(unapproved.get("n") + " faktur pajak keluaran belum disetujui di Coretax.");
        }
        if (((Number) pending.get("n")).intValue() > 0) {
            warnings.add(pending.get("n") + " faktur pajak masukan belum diputuskan dikreditkan atau tidak.");
        }
        if (f.input().signum() > 0 && !company.separatePurchaseTax()) {
            warnings.add("PPN Masukan belum dibukukan terpisah. Aktifkan \"Bukukan PPN Masukan & PPh pembelian terpisah\" di Pajak → Master.");
        }

        Map<String, Object> o = new LinkedHashMap<>();
        o.put("period", period);
        o.put("periodLabel", TaxSql.periodLabel(period));
        o.put("outputVat", settlement != null ? settlement.get("outputVat") : f.output());
        o.put("outputCount", f.outputCount());
        o.put("outputDpp", f.outputDpp());
        o.put("inputVat", settlement != null ? settlement.get("inputVat") : f.input());
        o.put("inputCount", f.inputCount());
        o.put("inputDpp", f.inputDpp());
        o.put("net", settlement != null ? settlement.get("net") : f.net());
        o.put("carriedOverpayment", settlement != null ? settlement.get("carriedOverpayment") : f.carried());
        o.put("payable", settlement != null ? settlement.get("payable") : f.payable());
        o.put("missingFakturCount", missing.get("n"));
        o.put("missingFakturVat", missing.get("vat"));
        o.put("unapprovedCount", unapproved.get("n"));
        o.put("pendingInputCount", pending.get("n"));
        o.put("pendingInputVat", pending.get("vat"));
        o.put("glOutput", balance(systemAccounts.getAccountId(SystemAccountRole.TAX_OUTPUT)));
        o.put("glInput", balance(systemAccounts.getAccountId(SystemAccountRole.TAX_INPUT)));
        o.put("glSettlement", balance(systemAccounts.getAccountId(SystemAccountRole.VAT_SETTLEMENT)));
        o.put("settlement", settlement);
        o.put("warnings", warnings);
        return o;
    }

    /** GET /taxation/vat-settlements — riwayat penyelesaian. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> list() {
        return jdbc.queryForList("SELECT " + COLUMNS + " FROM vat_settlements s ORDER BY s.period DESC, s.created_at DESC LIMIT 120", map());
    }

    /** POST /taxation/vat-settlements — posting jurnal penyelesaian PPN masa. */
    @ErpTx
    public Map<String, Object> post(SettlementInput b, String userId) {
        String period = TaxSql.period(b.period());
        YearMonth ym = YearMonth.parse(period);
        if (ym.isAfter(YearMonth.from(ErpDates.businessToday()))) {
            throw ErpException.business("Masa PPN " + TaxSql.periodLabel(period) + " belum berjalan.");
        }
        // Kunci urutan posting per masa (indeks unik parsial juga menjaga dari balapan).
        jdbc.queryForList("SELECT id FROM tax_company_profile WHERE id = 'default' FOR UPDATE", map());
        if (posted(period) != null) {
            throw ErpException.business("Masa PPN " + TaxSql.periodLabel(period) + " sudah diselesaikan.");
        }
        Company company = profiles.companyRef();
        Figures f = figures(period);
        if (f.output().signum() == 0 && f.input().signum() == 0) {
            throw ErpException.business("Tidak ada PPN Keluaran maupun PPN Masukan yang dikreditkan pada masa " + TaxSql.periodLabel(period) + ".");
        }
        if (f.input().signum() > 0 && !company.separatePurchaseTax()) {
            throw ErpException.business("PPN Masukan belum dibukukan terpisah dari harga pokok. Aktifkan pembukuan PPN Masukan terpisah "
                    + "di Pajak → Master sebelum menyelesaikan masa PPN.");
        }
        LocalDate journalDate = has(b.journalDate()) ? TaxSql.date(b.journalDate(), "Tanggal jurnal") : ym.atEndOfMonth();
        FiscalYear fy = fiscalYears.getOpenFiscalYear(ErpDates.utcStartOfDay(journalDate));

        String base = "JV-PPN-" + period.replace("-", "");
        Integer used = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM journal_entries WHERE entry_number = :n "
                + "OR entry_number LIKE :like", map("n", base, "like", base + "-R%"), Integer.class);
        String journalNumber = used == null || used == 0 ? base : base + "-R" + (used + 1);

        String label = "PPN Masa " + TaxSql.periodLabel(period);
        ErpGlPostingService.Builder journal = gl.journal().number(journalNumber).date(ErpDates.utcStartOfDay(journalDate))
                .narration("Penyelesaian " + label).fiscalYear(fy.getId()).createdBy(userId);
        if (f.output().signum() > 0) {
            journal.line(systemAccounts.getAccountId(SystemAccountRole.TAX_OUTPUT), f.output(), BigDecimal.ZERO, "PPN Keluaran " + label);
        }
        if (f.input().signum() > 0) {
            journal.line(systemAccounts.getAccountId(SystemAccountRole.TAX_INPUT), BigDecimal.ZERO, f.input(), "PPN Masukan dikreditkan " + label);
        }
        String settlementAccount = systemAccounts.getAccountId(SystemAccountRole.VAT_SETTLEMENT);
        if (f.net().signum() > 0) {
            journal.line(settlementAccount, BigDecimal.ZERO, f.net(), "PPN kurang bayar " + label);
        } else if (f.net().signum() < 0) {
            journal.line(settlementAccount, f.net().negate(), BigDecimal.ZERO, "PPN lebih bayar " + label);
        }
        journal.post();

        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO vat_settlements (id, period, output_vat, input_vat, net, carried_overpayment, payable, journal_number, "
                + "journal_date, status, notes, posted_by_id, created_at, updated_at) VALUES (:id, :p, :out, :in, :net, :carried, :payable, "
                + ":jn, CAST(:jd AS date), 'Posted', :notes, :uid, " + TaxSql.NOW_UTC + ", " + TaxSql.NOW_UTC + ")",
                map("id", id, "p", period, "out", f.output(), "in", f.input(), "net", f.net(), "carried", f.carried(),
                        "payable", f.payable(), "jn", journalNumber, "jd", journalDate.toString(), "notes", blankToNull(b.notes()),
                        "uid", userId));
        log.info("VAT settlement posted period={} output={} input={} net={} journal={}", period, f.output(), f.input(), f.net(), journalNumber);
        return preview(period);
    }

    /** POST /taxation/vat-settlements/:id/cancel — batalkan jurnal; hanya masa terakhir yang diselesaikan. */
    @ErpTx
    public Map<String, Object> cancel(String id) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + " FROM vat_settlements s WHERE s.id = :id FOR UPDATE",
                map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Penyelesaian PPN tidak ditemukan.");
        }
        Map<String, Object> s = rows.get(0);
        if (!"Posted".equals(s.get("status"))) {
            throw ErpException.business("Penyelesaian PPN sudah dibatalkan.");
        }
        String period = (String) s.get("period");
        Integer later = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM vat_settlements WHERE status = 'Posted' AND period > :p",
                map("p", period), Integer.class);
        if (later != null && later > 0) {
            throw ErpException.business("Batalkan dulu penyelesaian masa yang lebih baru.");
        }
        List<String> journalIds = jdbc.queryForList("SELECT id FROM journal_entries WHERE entry_number = :n",
                map("n", s.get("journalNumber")), String.class);
        for (String journalId : journalIds) {
            gl.cancelJournal(journalId);
        }
        jdbc.update("UPDATE vat_settlements SET status = 'Cancelled', cancelled_at = " + TaxSql.NOW_UTC + ", updated_at = "
                + TaxSql.NOW_UTC + " WHERE id = :id", map("id", id));
        log.info("VAT settlement cancelled id={} period={}", id, period);
        return preview(period);
    }

    /** GET /taxation/recap?period= — rekap masa untuk pengisian SPT Masa PPN & PPh (daftar dokumen per jenis). */
    @ErpTx(readOnly = true)
    public Map<String, Object> recap(String rawPeriod) {
        String period = TaxSql.period(rawPeriod);
        em.flush();
        List<Map<String, Object>> outputs = jdbc.queryForList("SELECT t.faktur_number AS \"fakturNumber\", " + day("t.faktur_date")
                + " AS \"fakturDate\", t.trx_code AS \"trxCode\", t.buyer_name AS \"partyName\", "
                + "COALESCE(t.buyer_tin, t.buyer_doc_number) AS \"partyTaxId\", v.invoice_number AS \"documentNumber\", t.dpp, "
                + "t.other_tax_base AS \"otherTaxBase\", t.vat, t.status FROM tax_invoices_out t JOIN sales_invoices v ON v.id = t.sales_invoice_id "
                + "WHERE t.status <> 'Cancelled' AND to_char(t.faktur_date, 'YYYY-MM') = :p ORDER BY t.faktur_date, v.invoice_number",
                map("p", period));
        List<Map<String, Object>> inputs = jdbc.queryForList("SELECT t.faktur_number AS \"fakturNumber\", " + day("t.faktur_date")
                + " AS \"fakturDate\", t.seller_name AS \"partyName\", t.seller_tin AS \"partyTaxId\", v.invoice_number AS \"documentNumber\", "
                + "t.dpp, t.vat, t.credit_status AS \"status\" FROM tax_invoices_in t LEFT JOIN purchase_invoices v ON v.id = t.purchase_invoice_id "
                + "WHERE t.is_cancelled = FALSE AND t.credit_status = 'Credited' AND t.credit_period = :p ORDER BY t.faktur_date, t.faktur_number",
                map("p", period));
        List<Map<String, Object>> withholdings = jdbc.queryForList("SELECT w.direction, w.article, w.tax_object_code AS \"taxObjectCode\", "
                + "p.name AS \"partyName\", p.tax_id AS \"partyTaxId\", w.document_number AS \"documentNumber\", " + day("w.withholding_date")
                + " AS \"withholdingDate\", w.slip_number AS \"slipNumber\", w.tax_base AS \"taxBase\", w.rate, w.amount, w.status "
                + "FROM tax_withholdings w JOIN parties p ON p.id = w.party_id WHERE w.status <> 'Cancelled' AND w.period = :p "
                + "ORDER BY w.direction DESC, w.article, w.withholding_date, w.document_number", map("p", period));
        List<Map<String, Object>> byArticle = jdbc.queryForList("SELECT w.direction, w.article, CAST(count(*) AS int) AS count, "
                + "COALESCE(SUM(w.tax_base), 0) AS \"taxBase\", COALESCE(SUM(w.amount), 0) AS amount FROM tax_withholdings w "
                + "WHERE w.status <> 'Cancelled' AND w.period = :p GROUP BY w.direction, w.article ORDER BY w.direction DESC, w.article",
                map("p", period));
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("period", period);
        o.put("periodLabel", TaxSql.periodLabel(period));
        o.put("vat", preview(period));
        o.put("outputs", outputs);
        o.put("inputs", inputs);
        o.put("withholdings", withholdings);
        o.put("withholdingByArticle", byArticle);
        return o;
    }
}
