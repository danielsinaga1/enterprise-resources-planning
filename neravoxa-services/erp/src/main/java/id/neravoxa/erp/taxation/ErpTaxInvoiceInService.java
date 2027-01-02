package id.neravoxa.erp.taxation;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.taxation.TaxRequests.CreditInput;
import id.neravoxa.erp.taxation.TaxRequests.FakturInInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.taxation.TaxSql.blankToNull;
import static id.neravoxa.erp.taxation.TaxSql.day;
import static id.neravoxa.erp.taxation.TaxSql.has;
import static id.neravoxa.erp.taxation.TaxSql.iso;
import static id.neravoxa.erp.taxation.TaxSql.map;

/**
 * Faktur Pajak Masukan — faktur pajak dari pemasok, dicatat per invoice pembelian (atau lepas untuk biaya lain).
 *
 * <pre>
 *   Status kredit : Pending (belum diputuskan) → Credited (dikreditkan pada masa tertentu) | NotCredited.
 *   Masa kredit   : masa faktur s.d. 3 masa pajak berikutnya (Pasal 9 ayat (9) UU PPN).
 *   Terkunci      : faktur yang dikreditkan pada masa yang sudah diselesaikan (Masa PPN diposting) tidak bisa
 *                   diubah sampai penyelesaian masa itu dibatalkan.
 * </pre>
 */
@Slf4j
@Service
public class ErpTaxInvoiceInService {

    public static final String PENDING = "Pending";
    public static final String CREDITED = "Credited";
    public static final String NOT_CREDITED = "NotCredited";

    /** PPN per baris invoice pembelian (rumus sama dengan PurchaseCalc: subtotal dibulatkan, lalu × tarif). */
    static final String PI_TAX_LATERAL = "JOIN LATERAL (SELECT COALESCE(SUM(s.sub), 0) AS dpp, "
            + "COALESCE(SUM(round(s.sub * s.tax_pct / 100, 2)), 0) AS vat, COALESCE(SUM(round(s.sub * s.pph_pct / 100, 2)), 0) AS pph "
            + "FROM (SELECT round(i.quantity * i.rate * (1 - i.discount / 100), 2) AS sub, i.tax_pct, i.pph_pct "
            + "FROM purchase_invoice_items i WHERE i.purchase_invoice_id = v.id) s WHERE s.tax_pct > 0) x ON TRUE ";

    private static final String COLUMNS = "t.id, t.purchase_invoice_id AS \"purchaseInvoiceId\", v.invoice_number AS \"invoiceNumber\", "
            + "t.party_id AS \"partyId\", p.name AS \"partyName\", t.seller_tin AS \"sellerTin\", t.seller_name AS \"sellerName\", "
            + "t.faktur_number AS \"fakturNumber\", " + day("t.faktur_date") + " AS \"fakturDate\", t.dpp, t.vat, "
            + "t.credit_status AS \"creditStatus\", t.credit_period AS \"creditPeriod\", t.is_cancelled AS \"isCancelled\", "
            + iso("t.cancelled_at") + " AS \"cancelledAt\", t.notes, "
            + "(t.credit_status = 'Credited' AND EXISTS (SELECT 1 FROM vat_settlements s WHERE s.period = t.credit_period "
            + " AND s.status = 'Posted')) AS \"locked\", "
            + "(SELECT CAST(count(*) AS int) FROM transaction_attachments a WHERE a.reference_type = 'tax_invoice_in' "
            + " AND a.reference_id = t.id) AS \"attachmentCount\"";

    private static final String FROM = " FROM tax_invoices_in t JOIN parties p ON p.id = t.party_id "
            + "LEFT JOIN purchase_invoices v ON v.id = t.purchase_invoice_id";

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpTaxProfileService profiles;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpTaxInvoiceInService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc,
                                  ErpTaxProfileService profiles) {
        this.jdbc = jdbc;
        this.profiles = profiles;
    }

    /** GET /taxation/invoices-in/candidates — invoice pembelian ber-PPN yang faktur pajaknya belum dicatat. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> candidates(Map<String, String> query) {
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder();
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (v.invoice_number ILIKE :like OR p.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        return jdbc.queryForList("SELECT v.id, v.invoice_number AS \"invoiceNumber\", " + day("CAST(v.date AS date)")
                + " AS \"date\", v.party_id AS \"partyId\", p.name AS \"partyName\", p.tax_id AS \"partyNpwp\", "
                + "v.grand_total AS \"grandTotal\", x.dpp, x.vat FROM purchase_invoices v JOIN parties p ON p.id = v.party_id "
                + PI_TAX_LATERAL + "WHERE v.status IN " + ErpTaxInvoiceOutService.ACTIVE_INVOICE + " AND v.is_dummy = FALSE AND x.vat > 0 "
                + "AND NOT EXISTS (SELECT 1 FROM tax_invoices_in t WHERE t.purchase_invoice_id = v.id AND t.is_cancelled = FALSE)"
                + where + " ORDER BY v.date, v.invoice_number LIMIT 500", p);
    }

    /** GET /taxation/invoices-in → { data, total, page, limit, summary }. */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (!ListQuery.bool(query, "includeCancelled")) {
            where.append(" AND t.is_cancelled = FALSE");
        }
        String status = ListQuery.str(query, "creditStatus");
        if (status != null) {
            if (!TaxRequests.CREDIT_STATUSES.contains(status)) {
                throw ErpException.business("Status pengkreditan tidak dikenal.");
            }
            where.append(" AND t.credit_status = :status");
            p.put("status", status);
        }
        String period = ListQuery.str(query, "period");
        if (period != null) {
            // masa kredit bila sudah dikreditkan, selain itu masa faktur
            where.append(" AND COALESCE(t.credit_period, to_char(t.faktur_date, 'YYYY-MM')) = :period");
            p.put("period", TaxSql.period(period));
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (t.faktur_number ILIKE :like OR t.seller_name ILIKE :like OR v.invoice_number ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Map<String, Object> summary = jdbc.queryForMap("SELECT CAST(count(*) AS int) AS total, "
                + "CAST(count(*) FILTER (WHERE t.credit_status = 'Pending' AND t.is_cancelled = FALSE) AS int) AS pending, "
                + "COALESCE(SUM(t.vat) FILTER (WHERE t.credit_status = 'Credited' AND t.is_cancelled = FALSE), 0) AS credited, "
                + "COALESCE(SUM(t.vat) FILTER (WHERE t.credit_status = 'Pending' AND t.is_cancelled = FALSE), 0) AS \"pendingVat\", "
                + "COALESCE(SUM(t.vat) FILTER (WHERE t.is_cancelled = FALSE), 0) AS vat" + FROM + where, p);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where
                + " ORDER BY t.faktur_date DESC, t.faktur_number DESC LIMIT :limit OFFSET :offset", p);
        Map<String, Object> out = ListQuery.result(rows, ((Number) summary.get("total")).longValue(), paging);
        out.put("summary", summary);
        return out;
    }

    private Map<String, Object> row(String id, boolean lock) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE t.id = :id"
                + (lock ? " FOR UPDATE OF t" : ""), map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Faktur pajak masukan tidak ditemukan.");
        }
        return rows.get(0);
    }

    /** GET /taxation/invoices-in/:id. */
    @ErpTx(readOnly = true)
    public Map<String, Object> detail(String id) {
        return row(id, false);
    }

    /** POST /taxation/invoices-in. */
    @ErpTx
    public Map<String, Object> create(FakturInInput b, String userId) {
        Map<String, Object> p = params(b, null);
        String id = UUID.randomUUID().toString();
        p.put("id", id);
        p.put("uid", userId);
        jdbc.update("INSERT INTO tax_invoices_in (id, purchase_invoice_id, party_id, seller_tin, seller_name, faktur_number, "
                + "faktur_date, dpp, vat, credit_status, credit_period, notes, created_by_id, created_at, updated_at) VALUES (:id, :pi, "
                + ":party, :tin, :name, :number, CAST(:date AS date), :dpp, :vat, :status, :period, :notes, :uid, " + TaxSql.NOW_UTC
                + ", " + TaxSql.NOW_UTC + ")", p);
        log.info("Input tax invoice recorded id={} number={} vat={}", id, p.get("number"), p.get("vat"));
        return row(id, false);
    }

    /** PUT /taxation/invoices-in/:id. */
    @ErpTx
    public Map<String, Object> update(String id, FakturInInput b) {
        Map<String, Object> current = row(id, true);
        requireOpen(current);
        Map<String, Object> p = params(b, id);
        p.put("id", id);
        jdbc.update("UPDATE tax_invoices_in SET purchase_invoice_id = :pi, party_id = :party, seller_tin = :tin, seller_name = :name, "
                + "faktur_number = :number, faktur_date = CAST(:date AS date), dpp = :dpp, vat = :vat, credit_status = :status, "
                + "credit_period = :period, notes = :notes, updated_at = " + TaxSql.NOW_UTC + " WHERE id = :id", p);
        return row(id, false);
    }

    private Map<String, Object> params(FakturInInput b, String selfId) {
        em.flush();
        String partyId = b.partyId();
        String piId = blankToNull(b.purchaseInvoiceId());
        if (piId != null) {
            List<Map<String, Object>> pi = jdbc.queryForList("SELECT party_id, status, invoice_number FROM purchase_invoices WHERE id = :id",
                    map("id", piId));
            if (pi.isEmpty()) {
                throw ErpException.business("Invoice pembelian tidak ditemukan.");
            }
            if ("Cancelled".equals(pi.get(0).get("status")) || "Draft".equals(pi.get(0).get("status"))) {
                throw ErpException.business("Invoice pembelian " + pi.get(0).get("invoice_number") + " tidak aktif.");
            }
            partyId = (String) pi.get(0).get("party_id");
            Integer other = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM tax_invoices_in WHERE purchase_invoice_id = :pi "
                    + "AND is_cancelled = FALSE AND id <> :self", map("pi", piId, "self", selfId == null ? "" : selfId), Integer.class);
            if (other != null && other > 0) {
                throw ErpException.business("Invoice pembelian ini sudah punya faktur pajak masukan.");
            }
        }
        ErpTaxProfileService.PartyTax party = profiles.party(partyId);
        String number = TaxSql.digits(b.fakturNumber());
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM tax_invoices_in WHERE faktur_number = :n "
                + "AND is_cancelled = FALSE AND id <> :self", map("n", number, "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Nomor faktur pajak " + number + " sudah dicatat.");
        }
        LocalDate date = TaxSql.date(b.fakturDate(), "Tanggal faktur");
        String status = has(b.creditStatus()) ? b.creditStatus() : PENDING;
        String period = CREDITED.equals(status) ? creditPeriod(b.creditPeriod(), date) : null;
        String tin = has(b.sellerTin()) ? TaxSql.npwp16(b.sellerTin()) : party.tin();
        if (has(b.sellerTin()) && tin == null) {
            throw ErpException.business("NPWP penjual harus 15 atau 16 digit.");
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("pi", piId);
        p.put("party", partyId);
        p.put("tin", tin);
        p.put("name", has(b.sellerName()) ? b.sellerName().trim() : party.taxName());
        p.put("number", number);
        p.put("date", date.toString());
        p.put("dpp", Money.round2(b.dpp()));
        p.put("vat", Money.round2(b.vat()));
        p.put("status", status);
        p.put("period", period);
        p.put("notes", blankToNull(b.notes()));
        return p;
    }

    /** Masa pengkreditan: masa faktur s.d. tiga masa berikutnya, dan belum diselesaikan. */
    private String creditPeriod(String raw, LocalDate fakturDate) {
        String period = has(raw) ? TaxSql.period(raw) : TaxSql.periodOf(fakturDate);
        YearMonth ym = YearMonth.parse(period);
        YearMonth first = YearMonth.from(fakturDate);
        if (ym.isBefore(first) || ym.isAfter(first.plusMonths(3))) {
            throw ErpException.business("Faktur tanggal " + fakturDate + " hanya bisa dikreditkan pada masa "
                    + TaxSql.periodLabel(first.toString()) + " s.d. " + TaxSql.periodLabel(first.plusMonths(3).toString()) + ".");
        }
        requireUnsettled(period);
        return period;
    }

    private void requireUnsettled(String period) {
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM vat_settlements WHERE period = :p AND status = 'Posted'",
                map("p", period), Integer.class);
        if (n != null && n > 0) {
            throw ErpException.business("Masa PPN " + TaxSql.periodLabel(period) + " sudah diselesaikan. Batalkan penyelesaiannya dulu.");
        }
    }

    private static void requireOpen(Map<String, Object> r) {
        if (Boolean.TRUE.equals(r.get("isCancelled"))) {
            throw ErpException.business("Faktur pajak masukan sudah dibatalkan.");
        }
        if (Boolean.TRUE.equals(r.get("locked"))) {
            throw ErpException.business("Faktur sudah dikreditkan pada Masa PPN " + TaxSql.periodLabel((String) r.get("creditPeriod"))
                    + " yang sudah diselesaikan. Batalkan penyelesaiannya dulu.");
        }
    }

    /** POST /taxation/invoices-in/:id/credit — Credited (dengan masa) | NotCredited | Pending. */
    @ErpTx
    public Map<String, Object> setCredit(String id, CreditInput b) {
        Map<String, Object> r = row(id, true);
        requireOpen(r);
        String period = CREDITED.equals(b.status())
                ? creditPeriod(b.period(), LocalDate.parse((String) r.get("fakturDate"))) : null;
        jdbc.update("UPDATE tax_invoices_in SET credit_status = :s, credit_period = :p, updated_at = " + TaxSql.NOW_UTC
                + " WHERE id = :id", map("s", b.status(), "p", period, "id", id));
        return row(id, false);
    }

    /** POST /taxation/invoices-in/:id/cancel. */
    @ErpTx
    public Map<String, Object> cancel(String id) {
        Map<String, Object> r = row(id, true);
        requireOpen(r);
        jdbc.update("UPDATE tax_invoices_in SET is_cancelled = TRUE, cancelled_at = " + TaxSql.NOW_UTC + ", updated_at = "
                + TaxSql.NOW_UTC + " WHERE id = :id", map("id", id));
        return row(id, false);
    }

    /** Dipanggil saat invoice pembelian dibatalkan: faktur masukannya ikut batal (ditolak bila masanya sudah diselesaikan). */
    @ErpTx
    public void onPurchaseInvoiceCancel(String purchaseInvoiceId) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE t.purchase_invoice_id = :id "
                + "AND t.is_cancelled = FALSE FOR UPDATE OF t", map("id", purchaseInvoiceId));
        for (Map<String, Object> r : rows) {
            if (Boolean.TRUE.equals(r.get("locked"))) {
                throw ErpException.business("Faktur pajak masukan " + r.get("fakturNumber") + " invoice ini sudah dikreditkan pada Masa PPN "
                        + TaxSql.periodLabel((String) r.get("creditPeriod")) + " yang sudah diselesaikan. Batalkan penyelesaiannya dulu.");
            }
            jdbc.update("UPDATE tax_invoices_in SET is_cancelled = TRUE, cancelled_at = " + TaxSql.NOW_UTC + ", updated_at = "
                    + TaxSql.NOW_UTC + " WHERE id = :id", map("id", r.get("id")));
        }
    }
}
