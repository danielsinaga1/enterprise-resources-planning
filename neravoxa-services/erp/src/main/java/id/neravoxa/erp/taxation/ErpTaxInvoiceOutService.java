package id.neravoxa.erp.taxation;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.taxation.ErpTaxProfileService.Company;
import id.neravoxa.erp.taxation.ErpTaxProfileService.PartyTax;
import id.neravoxa.erp.taxation.TaxRequests.FakturOutUpdate;
import id.neravoxa.erp.taxation.TaxRequests.IdsInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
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
 * Faktur Pajak Keluaran — satu faktur per invoice penjualan ber-PPN.
 *
 * <pre>
 *   Alur   : invoice ber-PPN → Buat faktur (Draft, data pembeli & baris di-snapshot)
 *            → Ekspor XML Coretax (Exported) → unggah & setujui di Coretax
 *            → catat nomor faktur pajak (Approved). Batal kapan saja (Cancelled).
 *   DPP    : nilai baris invoice setelah diskon. Baris bertarif di bawah tarif undang-undang (mis. 11% saat
 *            tarif 12%) diekspor sebagai DPP Nilai Lain = DPP × tarif baris / tarif undang-undang (kode 04).
 *   PPN    : tarif undang-undang × DPP Nilai Lain (aturan validasi Coretax), dibulatkan per baris.
 * </pre>
 */
@Slf4j
@Service
public class ErpTaxInvoiceOutService {

    public static final String DRAFT = "Draft";
    public static final String EXPORTED = "Exported";
    public static final String APPROVED = "Approved";
    public static final String CANCELLED = "Cancelled";
    static final List<String> STATUSES = List.of(DRAFT, EXPORTED, APPROVED, CANCELLED);

    /** Invoice yang sah secara akuntansi (bukan Draft/Cancelled). */
    static final String ACTIVE_INVOICE = "('Submitted', 'Paid', 'PartiallyPaid', 'Overdue')";

    private static final String COLUMNS = "t.id, t.sales_invoice_id AS \"salesInvoiceId\", v.invoice_number AS \"invoiceNumber\", "
            + day("CAST(v.date AS date)") + " AS \"invoiceDate\", v.status AS \"invoiceStatus\", t.party_id AS \"partyId\", "
            + "p.name AS \"partyName\", " + day("t.faktur_date") + " AS \"fakturDate\", t.trx_code AS \"trxCode\", "
            + "t.add_info AS \"addInfo\", t.facility_stamp AS \"facilityStamp\", t.custom_doc AS \"customDoc\", "
            + "t.custom_doc_month_year AS \"customDocMonthYear\", t.ref_desc AS \"refDesc\", t.seller_idtku AS \"sellerIdtku\", "
            + "t.buyer_tin AS \"buyerTin\", t.buyer_doc_type AS \"buyerDocType\", t.buyer_doc_number AS \"buyerDocNumber\", "
            + "t.buyer_country AS \"buyerCountry\", t.buyer_name AS \"buyerName\", t.buyer_address AS \"buyerAddress\", "
            + "t.buyer_email AS \"buyerEmail\", t.buyer_idtku AS \"buyerIdtku\", t.dpp, t.other_tax_base AS \"otherTaxBase\", "
            + "t.vat, t.status, t.faktur_number AS \"fakturNumber\", " + iso("t.approved_at") + " AS \"approvedAt\", "
            + iso("t.exported_at") + " AS \"exportedAt\", " + iso("t.cancelled_at") + " AS \"cancelledAt\", "
            + "t.cancel_reason AS \"cancelReason\", t.notes";

    private static final String FROM = " FROM tax_invoices_out t JOIN sales_invoices v ON v.id = t.sales_invoice_id "
            + "JOIN parties p ON p.id = t.party_id";

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpTaxProfileService profiles;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpTaxInvoiceOutService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc,
                                   ErpTaxProfileService profiles) {
        this.jdbc = jdbc;
        this.profiles = profiles;
    }

    // ───────────────────────────── kandidat & pembuatan ─────────────────────────────

    /** GET /taxation/invoices-out/candidates — invoice penjualan ber-PPN yang belum punya faktur pajak. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> candidates(Map<String, String> query) {
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder();
        String period = ListQuery.str(query, "period");
        if (period != null) {
            where.append(" AND to_char(v.date, 'YYYY-MM') = :period");
            p.put("period", TaxSql.period(period));
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (v.invoice_number ILIKE :like OR p.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT v.id, v.invoice_number AS \"invoiceNumber\", "
                + day("CAST(v.date AS date)") + " AS \"date\", v.party_id AS \"partyId\", p.name AS \"partyName\", "
                + "v.grand_total AS \"grandTotal\", v.status, x.dpp, round(x.vat, 2) AS vat "
                + "FROM sales_invoices v JOIN parties p ON p.id = v.party_id "
                + "JOIN LATERAL (SELECT COALESCE(SUM(i.amount), 0) AS dpp, COALESCE(SUM(i.amount * i.tax_pct / 100), 0) AS vat "
                + " FROM sales_invoice_items i WHERE i.sales_invoice_id = v.id AND i.tax_pct > 0) x ON TRUE "
                + "WHERE v.status IN " + ACTIVE_INVOICE + " AND v.is_dummy = FALSE AND x.vat > 0 "
                + "AND NOT EXISTS (SELECT 1 FROM tax_invoices_out t WHERE t.sales_invoice_id = v.id AND t.status <> 'Cancelled')"
                + where + " ORDER BY v.date, v.invoice_number LIMIT 500", p);
        Map<String, List<String>> issueCache = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            r.put("issues", issueCache.computeIfAbsent((String) r.get("partyId"), id -> profiles.party(id).buyerIssues()));
        }
        return rows;
    }

    /** POST /taxation/invoices-out/generate — buat faktur Draft untuk invoice terpilih. */
    @ErpTx
    public Map<String, Object> generate(IdsInput b, String userId) {
        Company company = profiles.companyRef();
        LocalDate override = has(b.date()) ? TaxSql.date(b.date(), "Tanggal faktur") : null;
        List<String> created = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();
        for (String invoiceId : b.ids()) {
            List<Map<String, Object>> inv = jdbc.queryForList("SELECT v.id, v.invoice_number, v.status, v.party_id, "
                    + day("CAST(v.date AS date)") + " AS d FROM sales_invoices v WHERE v.id = :id FOR UPDATE", map("id", invoiceId));
            if (inv.isEmpty()) {
                skipped.add(map("invoiceId", invoiceId, "reason", "Invoice tidak ditemukan."));
                continue;
            }
            Map<String, Object> v = inv.get(0);
            String number = (String) v.get("invoice_number");
            if (!List.of("Submitted", "Paid", "PartiallyPaid", "Overdue").contains((String) v.get("status"))) {
                skipped.add(map("invoiceId", invoiceId, "invoiceNumber", number, "reason", "Invoice belum disubmit atau sudah dibatalkan."));
                continue;
            }
            Integer exists = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM tax_invoices_out WHERE sales_invoice_id = :id "
                    + "AND status <> 'Cancelled'", map("id", invoiceId), Integer.class);
            if (exists != null && exists > 0) {
                skipped.add(map("invoiceId", invoiceId, "invoiceNumber", number, "reason", "Faktur pajak sudah dibuat."));
                continue;
            }
            PartyTax buyer = profiles.party((String) v.get("party_id"));
            List<Line> lines = lines(invoiceId, company);
            if (lines.isEmpty()) {
                skipped.add(map("invoiceId", invoiceId, "invoiceNumber", number, "reason", "Invoice tidak memiliki baris ber-PPN."));
                continue;
            }
            String id = UUID.randomUUID().toString();
            LocalDate date = override != null ? override : LocalDate.parse((String) v.get("d"));
            Map<String, Object> p = buyerParams(buyer);
            p.put("id", id);
            p.put("inv", invoiceId);
            p.put("party", buyer.partyId());
            p.put("date", date.toString());
            p.put("trx", defaultTrxCode(buyer, lines));
            p.put("ref", number);
            p.put("seller", company.nitku());
            p.put("uid", userId);
            jdbc.update("INSERT INTO tax_invoices_out (id, sales_invoice_id, party_id, faktur_date, trx_code, ref_desc, seller_idtku, "
                    + "buyer_tin, buyer_doc_type, buyer_doc_number, buyer_country, buyer_name, buyer_address, buyer_email, buyer_idtku, "
                    + "status, created_by_id, created_at, updated_at) VALUES (:id, :inv, :party, CAST(:date AS date), :trx, :ref, :seller, "
                    + ":btin, :btype, :bnum, :bcountry, :bname, :baddr, :bemail, :bidtku, 'Draft', :uid, " + TaxSql.NOW_UTC + ", "
                    + TaxSql.NOW_UTC + ")", p);
            writeLines(id, lines);
            created.add(id);
        }
        log.info("Tax invoices generated created={} skipped={}", created.size(), skipped.size());
        return map("created", created.size(), "ids", created, "skipped", skipped);
    }

    private static Map<String, Object> buyerParams(PartyTax buyer) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("btin", buyer.usesTin() ? buyer.tin() : null);
        p.put("btype", buyer.idType());
        p.put("bnum", buyer.usesTin() ? null : blankToNull(buyer.idNumber()));
        p.put("bcountry", buyer.country());
        p.put("bname", buyer.taxName());
        p.put("baddr", blankToNull(buyer.taxAddress()));
        p.put("bemail", blankToNull(buyer.email()));
        p.put("bidtku", buyer.usesTin() ? buyer.idtku() : null);
        return p;
    }

    /** Kode transaksi: pilihan mitra → pemungut PPN (03) → DPP nilai lain (04) → penyerahan biasa (01). */
    private static String defaultTrxCode(PartyTax buyer, List<Line> lines) {
        if (has(buyer.trxCode())) {
            return buyer.trxCode();
        }
        if (buyer.wapu()) {
            return "03";
        }
        boolean otherBase = lines.stream().anyMatch(l -> l.otherTaxBase().compareTo(l.taxBase()) != 0);
        return otherBase ? "04" : "01";
    }

    private record Line(String opt, String code, String name, String unitCode, BigDecimal price, BigDecimal qty,
                        BigDecimal totalDiscount, BigDecimal taxBase, BigDecimal otherTaxBase, BigDecimal vatRate,
                        BigDecimal vat) {
    }

    /** Baris faktur dari baris invoice ber-PPN (snapshot). */
    private List<Line> lines(String invoiceId, Company company) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT i.item_type, i.item_name, i.quantity, i.unit, i.rate, i.amount, "
                + "i.tax_pct, t.goods_code, t.unit_code FROM sales_invoice_items i LEFT JOIN tax_item_profiles t ON "
                + "(t.ref_type = 'service' AND t.ref_id = i.service_item_id) OR (t.ref_type = 'inventory' AND t.ref_id = i.inventory_item_id) "
                + "WHERE i.sales_invoice_id = :id AND i.tax_pct > 0 AND i.amount > 0 ORDER BY i.ctid", map("id", invoiceId));
        BigDecimal statutory = company.vatRate();
        List<Line> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            boolean service = "service".equals(r.get("item_type"));
            BigDecimal qty = num(r.get("quantity"));
            BigDecimal price = Money.round2(num(r.get("rate")));
            BigDecimal taxBase = Money.round2(num(r.get("amount")));
            BigDecimal discount = Money.round2(qty.multiply(price)).subtract(taxBase);
            if (discount.signum() < 0) {
                // Harga satuan dibulatkan/disesuaikan di invoice: pakai harga efektif agar Price × Qty = DPP.
                price = qty.signum() == 0 ? taxBase : Money.round2(taxBase.divide(qty, MathContext.DECIMAL64));
                discount = Money.round2(qty.multiply(price)).subtract(taxBase).max(BigDecimal.ZERO);
            }
            BigDecimal linePct = num(r.get("tax_pct"));
            BigDecimal vatRate = linePct.compareTo(statutory) > 0 ? linePct : statutory;
            BigDecimal other = linePct.compareTo(vatRate) == 0 ? taxBase
                    : Money.round2(taxBase.multiply(linePct).divide(vatRate, MathContext.DECIMAL64));
            BigDecimal vat = Money.round2(other.multiply(vatRate).divide(Money.HUNDRED, MathContext.DECIMAL64));
            String unitCode = has((String) r.get("unit_code")) ? (String) r.get("unit_code")
                    : profiles.unitCode((String) r.get("unit"), service);
            String code = has((String) r.get("goods_code")) ? (String) r.get("goods_code") : ErpTaxProfileService.GOODS_CODE_NONE;
            out.add(new Line(service ? "B" : "A", code, (String) r.get("item_name"), unitCode, price, qty, discount, taxBase,
                    other, vatRate, vat));
        }
        return out;
    }

    private void writeLines(String taxInvoiceId, List<Line> lines) {
        jdbc.update("DELETE FROM tax_invoice_out_items WHERE tax_invoice_id = :id", map("id", taxInvoiceId));
        BigDecimal dpp = BigDecimal.ZERO;
        BigDecimal other = BigDecimal.ZERO;
        BigDecimal vat = BigDecimal.ZERO;
        int no = 1;
        for (Line l : lines) {
            jdbc.update("INSERT INTO tax_invoice_out_items (id, tax_invoice_id, line_no, opt, code, name, unit_code, price, qty, "
                    + "total_discount, tax_base, other_tax_base, vat_rate, vat) VALUES (:id, :tid, :no, :opt, :code, :name, :unit, "
                    + ":price, :qty, :disc, :base, :other, :rate, :vat)",
                    map("id", UUID.randomUUID().toString(), "tid", taxInvoiceId, "no", no++, "opt", l.opt(), "code", l.code(),
                            "name", l.name(), "unit", l.unitCode(), "price", l.price(), "qty", l.qty(), "disc", l.totalDiscount(),
                            "base", l.taxBase(), "other", l.otherTaxBase(), "rate", l.vatRate(), "vat", l.vat()));
            dpp = dpp.add(l.taxBase());
            other = other.add(l.otherTaxBase());
            vat = vat.add(l.vat());
        }
        jdbc.update("UPDATE tax_invoices_out SET dpp = :dpp, other_tax_base = :other, vat = :vat, updated_at = " + TaxSql.NOW_UTC
                + " WHERE id = :id", map("id", taxInvoiceId, "dpp", dpp, "other", other, "vat", vat));
    }

    // ───────────────────────────── daftar & detail ─────────────────────────────

    /** GET /taxation/invoices-out → { data, total, page, limit, summary }. */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String status = ListQuery.str(query, "status");
        if (status != null) {
            if (!STATUSES.contains(status)) {
                throw ErpException.business("Status faktur pajak tidak dikenal.");
            }
            where.append(" AND t.status = :status");
            p.put("status", status);
        }
        String period = ListQuery.str(query, "period");
        if (period != null) {
            where.append(" AND to_char(t.faktur_date, 'YYYY-MM') = :period");
            p.put("period", TaxSql.period(period));
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (v.invoice_number ILIKE :like OR t.faktur_number ILIKE :like OR t.buyer_name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Map<String, Object> summary = jdbc.queryForMap("SELECT CAST(count(*) AS int) AS total, "
                + "CAST(count(*) FILTER (WHERE t.status = 'Draft') AS int) AS draft, "
                + "CAST(count(*) FILTER (WHERE t.status = 'Exported') AS int) AS exported, "
                + "CAST(count(*) FILTER (WHERE t.status = 'Approved') AS int) AS approved, "
                + "COALESCE(SUM(t.dpp) FILTER (WHERE t.status <> 'Cancelled'), 0) AS dpp, "
                + "COALESCE(SUM(t.vat) FILTER (WHERE t.status <> 'Cancelled'), 0) AS vat" + FROM + where, p);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where
                + " ORDER BY t.faktur_date DESC, v.invoice_number DESC LIMIT :limit OFFSET :offset", p);
        Company company = profiles.companyRef();
        for (Map<String, Object> r : rows) {
            r.put("issues", issues(r, company, true));
        }
        Map<String, Object> out = ListQuery.result(rows, ((Number) summary.get("total")).longValue(), paging);
        out.put("summary", summary);
        return out;
    }

    private Map<String, Object> row(String id, boolean lock) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE t.id = :id"
                + (lock ? " FOR UPDATE OF t" : ""), map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Faktur pajak tidak ditemukan.");
        }
        return rows.get(0);
    }

    private List<Map<String, Object>> itemRows(String id) {
        return jdbc.queryForList("SELECT line_no AS \"lineNo\", opt, code, name, unit_code AS \"unitCode\", price, qty, "
                + "total_discount AS \"totalDiscount\", tax_base AS \"taxBase\", other_tax_base AS \"otherTaxBase\", "
                + "vat_rate AS \"vatRate\", vat, stlg_rate AS \"stlgRate\", stlg FROM tax_invoice_out_items "
                + "WHERE tax_invoice_id = :id ORDER BY line_no", map("id", id));
    }

    /** GET /taxation/invoices-out/:id. */
    @ErpTx(readOnly = true)
    public Map<String, Object> detail(String id) {
        Map<String, Object> r = row(id, false);
        List<Map<String, Object>> items = itemRows(id);
        r.put("items", items);
        r.put("issues", issues(r, profiles.companyRef(), !items.isEmpty()));
        BigDecimal invoiceVat = jdbc.queryForObject("SELECT COALESCE(round(SUM(amount * tax_pct / 100), 2), 0) FROM sales_invoice_items "
                + "WHERE sales_invoice_id = :id", map("id", r.get("salesInvoiceId")), BigDecimal.class);
        r.put("invoiceVat", invoiceVat);
        return r;
    }

    /** Kekurangan data yang ditolak Coretax saat impor. */
    private static List<String> issues(Map<String, Object> r, Company company, boolean hasItems) {
        List<String> out = new ArrayList<>(company.issues());
        boolean tin = "TIN".equals(r.get("buyerDocType"));
        if (tin) {
            String t = (String) r.get("buyerTin");
            if (t == null || t.length() != 16) {
                out.add("NPWP pembeli belum diisi (16 digit).");
            }
            String k = (String) r.get("buyerIdtku");
            if (t != null && (k == null || k.length() != 22)) {
                out.add("NITKU pembeli harus 22 digit.");
            }
        } else if (!has((String) r.get("buyerDocNumber"))) {
            out.add("Nomor identitas pembeli belum diisi.");
        }
        if (!has((String) r.get("buyerName"))) {
            out.add("Nama pembeli belum diisi.");
        }
        if (!has((String) r.get("buyerAddress"))) {
            out.add("Alamat pembeli belum diisi.");
        }
        String trx = (String) r.get("trxCode");
        if (("07".equals(trx) || "08".equals(trx)) && (!has((String) r.get("addInfo")) || !has((String) r.get("facilityStamp")))) {
            out.add("Kode transaksi " + trx + " wajib mengisi keterangan tambahan dan cap fasilitas.");
        }
        if (!hasItems) {
            out.add("Faktur tidak memiliki baris barang/jasa.");
        }
        return out;
    }

    // ───────────────────────────── perubahan ─────────────────────────────

    private static void requireEditable(Map<String, Object> r) {
        String status = (String) r.get("status");
        if (!DRAFT.equals(status) && !EXPORTED.equals(status)) {
            throw ErpException.business("Faktur pajak berstatus " + label(status) + " tidak bisa diubah.");
        }
    }

    static String label(String status) {
        return switch (status) {
            case DRAFT -> "Draft";
            case EXPORTED -> "Sudah Diekspor";
            case APPROVED -> "Disetujui";
            case CANCELLED -> "Dibatalkan";
            default -> status;
        };
    }

    /** PUT /taxation/invoices-out/:id — koreksi data sebelum diunggah (kembali ke Draft bila sudah diekspor). */
    @ErpTx
    public Map<String, Object> update(String id, FakturOutUpdate b) {
        Map<String, Object> r = row(id, true);
        requireEditable(r);
        String docType = has(b.buyerDocType()) ? b.buyerDocType() : (String) r.get("buyerDocType");
        String tin = b.buyerTin() == null ? (String) r.get("buyerTin") : TaxSql.npwp16(b.buyerTin());
        if (b.buyerTin() != null && has(b.buyerTin()) && tin == null) {
            throw ErpException.business("NPWP pembeli harus 15 atau 16 digit.");
        }
        String idtku = b.buyerIdtku() == null ? (String) r.get("buyerIdtku") : TaxSql.digits(b.buyerIdtku());
        if (b.buyerIdtku() != null && idtku != null && idtku.length() != 22) {
            throw ErpException.business("NITKU pembeli harus 22 digit.");
        }
        if ("TIN".equals(docType) && idtku == null) {
            idtku = TaxSql.nitku(null, tin);
        }
        String date = has(b.fakturDate()) ? TaxSql.date(b.fakturDate(), "Tanggal faktur").toString() : (String) r.get("fakturDate");
        jdbc.update("UPDATE tax_invoices_out SET faktur_date = CAST(:date AS date), trx_code = :trx, add_info = :add, "
                + "facility_stamp = :fac, custom_doc = :cdoc, custom_doc_month_year = :cmy, buyer_doc_type = :btype, buyer_tin = :btin, "
                + "buyer_doc_number = :bnum, buyer_country = :bcountry, buyer_name = :bname, buyer_address = :baddr, "
                + "buyer_email = :bemail, buyer_idtku = :bidtku, notes = :notes, status = 'Draft', updated_at = " + TaxSql.NOW_UTC
                + " WHERE id = :id",
                map("id", id, "date", date, "trx", pick(b.trxCode(), r.get("trxCode")), "add", pick(b.addInfo(), r.get("addInfo")),
                        "fac", pick(b.facilityStamp(), r.get("facilityStamp")), "cdoc", pick(b.customDoc(), r.get("customDoc")),
                        "cmy", pick(b.customDocMonthYear(), r.get("customDocMonthYear")), "btype", docType,
                        "btin", "TIN".equals(docType) ? tin : null, "bnum", pick(b.buyerDocNumber(), r.get("buyerDocNumber")),
                        "bcountry", has(b.buyerCountry()) ? b.buyerCountry().trim().toUpperCase() : r.get("buyerCountry"),
                        "bname", has(b.buyerName()) ? b.buyerName().trim() : r.get("buyerName"),
                        "baddr", pick(b.buyerAddress(), r.get("buyerAddress")), "bemail", pick(b.buyerEmail(), r.get("buyerEmail")),
                        "bidtku", "TIN".equals(docType) ? idtku : null, "notes", pick(b.notes(), r.get("notes"))));
        return detail(id);
    }

    /** null = tidak diubah; string kosong = dikosongkan. */
    private static Object pick(String incoming, Object current) {
        return incoming == null ? current : blankToNull(incoming);
    }

    /** POST /taxation/invoices-out/:id/refresh — ambil ulang data pembeli & baris dari invoice dan master. */
    @ErpTx
    public Map<String, Object> refresh(String id) {
        Map<String, Object> r = row(id, true);
        requireEditable(r);
        Company company = profiles.companyRef();
        PartyTax buyer = profiles.party((String) r.get("partyId"));
        List<Line> lines = lines((String) r.get("salesInvoiceId"), company);
        Map<String, Object> p = buyerParams(buyer);
        p.put("id", id);
        p.put("seller", company.nitku());
        p.put("trx", defaultTrxCode(buyer, lines));
        jdbc.update("UPDATE tax_invoices_out SET seller_idtku = :seller, trx_code = :trx, buyer_tin = :btin, buyer_doc_type = :btype, "
                + "buyer_doc_number = :bnum, buyer_country = :bcountry, buyer_name = :bname, buyer_address = :baddr, "
                + "buyer_email = :bemail, buyer_idtku = :bidtku, status = 'Draft', updated_at = " + TaxSql.NOW_UTC + " WHERE id = :id", p);
        writeLines(id, lines);
        return detail(id);
    }

    /** POST /taxation/invoices-out/:id/approve — catat nomor faktur pajak yang diterbitkan Coretax. */
    @ErpTx
    public Map<String, Object> approve(String id, String rawNumber) {
        Map<String, Object> r = row(id, true);
        if (CANCELLED.equals(r.get("status"))) {
            throw ErpException.business("Faktur pajak sudah dibatalkan.");
        }
        String number = TaxSql.digits(rawNumber);
        if (number == null || (number.length() != 16 && number.length() != 17)) {
            throw ErpException.business("Nomor faktur pajak harus 16 atau 17 digit.");
        }
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM tax_invoices_out WHERE faktur_number = :n "
                + "AND status <> 'Cancelled' AND id <> :id", map("n", number, "id", id), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Nomor faktur pajak " + number + " sudah dipakai faktur lain.");
        }
        jdbc.update("UPDATE tax_invoices_out SET status = 'Approved', faktur_number = :n, approved_at = COALESCE(approved_at, "
                + TaxSql.NOW_UTC + "), updated_at = " + TaxSql.NOW_UTC + " WHERE id = :id", map("n", number, "id", id));
        return detail(id);
    }

    /** POST /taxation/invoices-out/:id/cancel. */
    @ErpTx
    public Map<String, Object> cancel(String id, String reason) {
        Map<String, Object> r = row(id, true);
        if (CANCELLED.equals(r.get("status"))) {
            throw ErpException.business("Faktur pajak sudah dibatalkan.");
        }
        markCancelled(id, reason);
        return detail(id);
    }

    private void markCancelled(String id, String reason) {
        jdbc.update("UPDATE tax_invoices_out SET status = 'Cancelled', cancelled_at = " + TaxSql.NOW_UTC + ", cancel_reason = :r, "
                + "updated_at = " + TaxSql.NOW_UTC + " WHERE id = :id", map("id", id, "r", blankToNull(reason)));
    }

    /**
     * Dipanggil saat invoice penjualan dibatalkan: faktur yang sudah disetujui DJP harus dibatalkan dulu di Coretax
     * (lalu ditandai batal di sini); faktur yang belum disetujui ikut dibatalkan.
     */
    @ErpTx
    public void onSalesInvoiceCancel(String invoiceId) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, status, faktur_number FROM tax_invoices_out "
                + "WHERE sales_invoice_id = :id AND status <> 'Cancelled' FOR UPDATE", map("id", invoiceId));
        for (Map<String, Object> r : rows) {
            if (APPROVED.equals(r.get("status"))) {
                throw ErpException.business("Invoice ini sudah punya Faktur Pajak " + r.get("faktur_number")
                        + " yang disetujui DJP. Batalkan faktur di Coretax, tandai batal di menu Pajak, lalu batalkan invoice.");
            }
            markCancelled((String) r.get("id"), "Invoice penjualan dibatalkan");
        }
    }

    // ───────────────────────────── ekspor Coretax ─────────────────────────────

    /** POST /taxation/invoices-out/export → { fileName, xml, count, batchId }. Draft menjadi Exported. */
    @ErpTx
    public Map<String, Object> export(IdsInput b, String userId) {
        Company company = profiles.companyRef();
        if (!company.issues().isEmpty()) {
            throw ErpException.business(company.issues().get(0) + " Lengkapi di Pajak → Master.");
        }
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE t.id IN (:ids) "
                + "ORDER BY t.faktur_date, v.invoice_number FOR UPDATE OF t", map("ids", b.ids()));
        if (rows.size() != b.ids().stream().distinct().count()) {
            throw ErpException.business("Sebagian faktur pajak tidak ditemukan. Muat ulang daftar.");
        }
        List<CoretaxXml.Invoice> invoices = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String label = "Faktur untuk " + r.get("invoiceNumber");
            String status = (String) r.get("status");
            if (!DRAFT.equals(status) && !EXPORTED.equals(status)) {
                throw ErpException.business(label + " berstatus " + label(status) + ", tidak bisa diekspor.");
            }
            List<Map<String, Object>> items = itemRows((String) r.get("id"));
            List<String> issues = issues(r, company, !items.isEmpty());
            if (!issues.isEmpty()) {
                throw ErpException.business(label + ": " + issues.get(0));
            }
            List<CoretaxXml.InvoiceLine> lines = new ArrayList<>();
            for (Map<String, Object> i : items) {
                lines.add(new CoretaxXml.InvoiceLine((String) i.get("opt"), (String) i.get("code"), (String) i.get("name"),
                        (String) i.get("unitCode"), num(i.get("price")), num(i.get("qty")), num(i.get("totalDiscount")),
                        num(i.get("taxBase")), num(i.get("otherTaxBase")), num(i.get("vatRate")), num(i.get("vat")),
                        num(i.get("stlgRate")), num(i.get("stlg"))));
            }
            invoices.add(new CoretaxXml.Invoice((String) r.get("fakturDate"), (String) r.get("trxCode"), (String) r.get("addInfo"),
                    (String) r.get("customDoc"), (String) r.get("customDocMonthYear"), (String) r.get("refDesc"),
                    (String) r.get("facilityStamp"), company.nitku(), (String) r.get("buyerTin"), (String) r.get("buyerDocType"),
                    (String) r.get("buyerCountry"), (String) r.get("buyerDocNumber"), (String) r.get("buyerName"),
                    (String) r.get("buyerAddress"), (String) r.get("buyerEmail"), (String) r.get("buyerIdtku"), lines));
        }
        String xml = CoretaxXml.taxInvoiceBulk(company.npwp(), invoices);
        String fileName = "FakturKeluaran_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) + ".xml";
        String batchId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO tax_export_batches (id, kind, file_name, doc_count, created_by_id, created_at) "
                + "VALUES (:id, 'FakturKeluaran', :f, :n, :uid, " + TaxSql.NOW_UTC + ")",
                map("id", batchId, "f", fileName, "n", rows.size(), "uid", userId));
        jdbc.update("UPDATE tax_invoices_out SET status = 'Exported', seller_idtku = :seller, export_batch_id = :b, exported_at = "
                + TaxSql.NOW_UTC + ", updated_at = " + TaxSql.NOW_UTC + " WHERE id IN (:ids)",
                map("b", batchId, "ids", b.ids(), "seller", company.nitku()));
        log.info("Tax invoices exported batch={} count={}", batchId, rows.size());
        return map("fileName", fileName, "xml", xml, "count", rows.size(), "batchId", batchId);
    }
}
