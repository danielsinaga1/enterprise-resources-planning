package id.neravoxa.erp.taxation;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.taxation.ErpTaxProfileService.Company;
import id.neravoxa.erp.taxation.ErpTaxProfileService.WhtCode;
import id.neravoxa.erp.taxation.TaxRequests.IdsInput;
import id.neravoxa.erp.taxation.TaxRequests.WithholdingInput;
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
 * Bukti potong PPh.
 *
 * <pre>
 *   Out (kita memotong pemasok) : dari baris invoice pembelian ber-PPh → Draft → Ekspor XML BPPU Coretax (Exported)
 *                                 → catat nomor bukti potong dari Coretax (Issued).
 *   In  (kita dipotong pelanggan): dari baris invoice penjualan ber-PPh → Pending → bukti potong diterima dari
 *                                 pelanggan (Received) sebagai kredit pajak.
 * </pre>
 * Satu bukti potong per dokumen sumber × tarif × jenis PPh.
 */
@Slf4j
@Service
public class ErpTaxWithholdingService {

    public static final String OUT = "Out";
    public static final String IN = "In";
    static final String DRAFT = "Draft";
    static final String EXPORTED = "Exported";
    static final String ISSUED = "Issued";
    static final String PENDING = "Pending";
    static final String RECEIVED = "Received";
    static final String CANCELLED = "Cancelled";
    static final List<String> STATUSES = List.of(DRAFT, EXPORTED, ISSUED, PENDING, RECEIVED, CANCELLED);

    private static final String COLUMNS = "w.id, w.direction, w.source_type AS \"sourceType\", w.source_id AS \"sourceId\", "
            + "w.party_id AS \"partyId\", p.name AS \"partyName\", p.tax_id AS \"partyNpwp\", pt.id_type AS \"partyIdType\", "
            + "pt.id_number AS \"partyIdNumber\", pt.nitku AS \"partyNitku\", w.code_id AS \"codeId\", "
            + "w.tax_object_code AS \"taxObjectCode\", c.name AS \"codeName\", w.article, " + day("w.doc_date") + " AS \"docDate\", "
            + day("w.withholding_date") + " AS \"withholdingDate\", w.period, w.tax_base AS \"taxBase\", w.rate, w.amount, "
            + "w.document_type AS \"documentType\", w.document_number AS \"documentNumber\", w.slip_number AS \"slipNumber\", "
            + "w.status, " + iso("w.exported_at") + " AS \"exportedAt\", w.notes, "
            + "(SELECT CAST(count(*) AS int) FROM transaction_attachments a WHERE a.reference_type = 'tax_withholding' "
            + " AND a.reference_id = w.id) AS \"attachmentCount\"";

    private static final String FROM = " FROM tax_withholdings w JOIN parties p ON p.id = w.party_id "
            + "LEFT JOIN party_tax_profiles pt ON pt.party_id = w.party_id LEFT JOIN tax_withholding_codes c ON c.id = w.code_id";

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpTaxProfileService profiles;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpTaxWithholdingService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc,
                                    ErpTaxProfileService profiles) {
        this.jdbc = jdbc;
        this.profiles = profiles;
    }

    private static String direction(String raw) {
        if (!OUT.equals(raw) && !IN.equals(raw)) {
            throw ErpException.business("Arah pemotongan harus Out (memotong) atau In (dipotong).");
        }
        return raw;
    }

    // ───────────────────────────── kandidat & pembuatan ─────────────────────────────

    /** GET /taxation/withholdings/candidates?direction= — invoice ber-PPh yang belum punya bukti potong. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> candidates(Map<String, String> query) {
        String dir = direction(ListQuery.str(query, "direction") == null ? OUT : ListQuery.str(query, "direction"));
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder();
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (v.invoice_number ILIKE :like OR p.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        boolean out = OUT.equals(dir);
        String lateral = out
                ? "JOIN LATERAL (SELECT COALESCE(SUM(s.sub), 0) AS base, COALESCE(SUM(round(s.sub * s.pph_pct / 100, 2)), 0) AS pph "
                + "FROM (SELECT round(i.quantity * i.rate * (1 - i.discount / 100), 2) AS sub, i.pph_pct FROM purchase_invoice_items i "
                + "WHERE i.purchase_invoice_id = v.id AND i.pph_pct > 0) s) x ON TRUE "
                : "JOIN LATERAL (SELECT COALESCE(SUM(i.amount), 0) AS base, COALESCE(round(SUM(i.amount * i.pph_pct / 100), 2), 0) AS pph "
                + "FROM sales_invoice_items i WHERE i.sales_invoice_id = v.id AND i.pph_pct > 0) x ON TRUE ";
        return jdbc.queryForList("SELECT v.id, v.invoice_number AS \"invoiceNumber\", " + day("CAST(v.date AS date)")
                + " AS \"date\", v.party_id AS \"partyId\", p.name AS \"partyName\", v.grand_total AS \"grandTotal\", "
                + "x.base AS \"taxBase\", x.pph AS amount FROM " + (out ? "purchase_invoices" : "sales_invoices")
                + " v JOIN parties p ON p.id = v.party_id " + lateral + "WHERE v.status IN " + ErpTaxInvoiceOutService.ACTIVE_INVOICE
                + " AND v.is_dummy = FALSE AND x.pph > 0 AND NOT EXISTS (SELECT 1 FROM tax_withholdings w WHERE w.source_type = :src "
                + "AND w.source_id = v.id AND w.status <> 'Cancelled')" + where + " ORDER BY v.date, v.invoice_number LIMIT 500",
                withSource(p, out));
    }

    private static Map<String, Object> withSource(Map<String, Object> p, boolean out) {
        p.put("src", out ? "PurchaseInvoice" : "SalesInvoice");
        return p;
    }

    /** POST /taxation/withholdings/generate — buat bukti potong dari invoice terpilih. */
    @ErpTx
    public Map<String, Object> generate(IdsInput b, String userId) {
        String dir = direction(b.direction());
        boolean out = OUT.equals(dir);
        String src = out ? "PurchaseInvoice" : "SalesInvoice";
        em.flush();
        List<String> created = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();
        for (String sourceId : b.ids()) {
            List<Map<String, Object>> inv = jdbc.queryForList("SELECT v.id, v.invoice_number, v.status, v.party_id, "
                    + day("CAST(v.date AS date)") + " AS d FROM " + (out ? "purchase_invoices" : "sales_invoices")
                    + " v WHERE v.id = :id FOR UPDATE", map("id", sourceId));
            if (inv.isEmpty()) {
                skipped.add(map("sourceId", sourceId, "reason", "Invoice tidak ditemukan."));
                continue;
            }
            Map<String, Object> v = inv.get(0);
            String number = (String) v.get("invoice_number");
            if (!List.of("Submitted", "Paid", "PartiallyPaid", "Overdue").contains((String) v.get("status"))) {
                skipped.add(map("sourceId", sourceId, "invoiceNumber", number, "reason", "Invoice belum disubmit atau sudah dibatalkan."));
                continue;
            }
            Integer exists = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM tax_withholdings WHERE source_type = :src "
                    + "AND source_id = :id AND status <> 'Cancelled'", map("src", src, "id", sourceId), Integer.class);
            if (exists != null && exists > 0) {
                skipped.add(map("sourceId", sourceId, "invoiceNumber", number, "reason", "Bukti potong sudah dibuat."));
                continue;
            }
            String partyId = (String) v.get("party_id");
            String partyCode = out ? profiles.party(partyId).pphCodeId() : null;
            List<Map<String, Object>> groups = out
                    ? jdbc.queryForList("SELECT s.pph_pct AS rate, s.code_id, SUM(s.sub) AS base, SUM(round(s.sub * s.pph_pct / 100, 2)) AS amount "
                    + "FROM (SELECT round(i.quantity * i.rate * (1 - i.discount / 100), 2) AS sub, i.pph_pct, "
                    + "COALESCE(r.pph_code_id, t.pph_code_id) AS code_id FROM purchase_invoice_items i "
                    + "LEFT JOIN tax_party_item_pph r ON r.party_id = :party AND r.item_id = i.inventory_item_id "
                    + "LEFT JOIN tax_item_profiles t ON t.ref_type = 'inventory' AND t.ref_id = i.inventory_item_id "
                    + "WHERE i.purchase_invoice_id = :id AND i.pph_pct > 0) s GROUP BY s.pph_pct, s.code_id ORDER BY s.pph_pct",
                    map("id", sourceId, "party", partyId))
                    : jdbc.queryForList("SELECT i.pph_pct AS rate, t.pph_code_id AS code_id, SUM(i.amount) AS base, "
                    + "round(SUM(i.amount * i.pph_pct / 100), 2) AS amount FROM sales_invoice_items i LEFT JOIN tax_item_profiles t ON "
                    + "(t.ref_type = 'service' AND t.ref_id = i.service_item_id) OR (t.ref_type = 'inventory' AND t.ref_id = i.inventory_item_id) "
                    + "WHERE i.sales_invoice_id = :id AND i.pph_pct > 0 GROUP BY i.pph_pct, t.pph_code_id ORDER BY i.pph_pct", map("id", sourceId));
            if (groups.isEmpty()) {
                skipped.add(map("sourceId", sourceId, "invoiceNumber", number, "reason", "Invoice tidak memiliki baris ber-PPh."));
                continue;
            }
            LocalDate date = LocalDate.parse((String) v.get("d"));
            for (Map<String, Object> g : groups) {
                BigDecimal rate = num(g.get("rate"));
                WhtCode code = resolveCode((String) g.get("code_id"), partyCode, rate);
                String id = UUID.randomUUID().toString();
                insert(id, dir, src, sourceId, partyId, code, date, date, Money.round2(num(g.get("base"))), rate,
                        Money.round2(num(g.get("amount"))), "Invoice", number, null, out ? DRAFT : PENDING, null, userId);
                created.add(id);
            }
        }
        log.info("Withholdings generated direction={} created={} skipped={}", dir, created.size(), skipped.size());
        return map("created", created.size(), "ids", created, "skipped", skipped);
    }

    /** Jenis PPh: dari item → default pemasok → satu-satunya jenis aktif bertarif sama. */
    private WhtCode resolveCode(String itemCodeId, String partyCodeId, BigDecimal rate) {
        if (has(itemCodeId)) {
            return profiles.code(itemCodeId);
        }
        if (has(partyCodeId)) {
            return profiles.code(partyCodeId);
        }
        List<String> ids = jdbc.queryForList("SELECT id FROM tax_withholding_codes WHERE is_active = TRUE AND rate = :r",
                map("r", rate), String.class);
        return ids.size() == 1 ? profiles.code(ids.get(0)) : null;
    }

    private void insert(String id, String dir, String src, String sourceId, String partyId, WhtCode code, LocalDate docDate,
                        LocalDate whDate, BigDecimal base, BigDecimal rate, BigDecimal amount, String docType, String docNumber,
                        String slip, String status, String notes, String userId) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", id);
        p.put("dir", dir);
        p.put("src", src);
        p.put("sid", sourceId);
        p.put("party", partyId);
        p.put("code", code == null ? null : code.id());
        p.put("obj", code == null ? null : code.code());
        p.put("article", code == null ? "PPh23" : code.article());
        p.put("doc", docDate.toString());
        p.put("wh", whDate.toString());
        p.put("period", TaxSql.periodOf(whDate));
        p.put("base", base);
        p.put("rate", rate);
        p.put("amount", amount);
        p.put("dtype", docType);
        p.put("dnum", docNumber);
        p.put("slip", slip);
        p.put("status", status);
        p.put("notes", notes);
        p.put("uid", userId);
        jdbc.update("INSERT INTO tax_withholdings (id, direction, source_type, source_id, party_id, code_id, tax_object_code, article, "
                + "doc_date, withholding_date, period, tax_base, rate, amount, document_type, document_number, slip_number, status, "
                + "notes, created_by_id, created_at, updated_at) VALUES (:id, :dir, :src, :sid, :party, :code, :obj, :article, "
                + "CAST(:doc AS date), CAST(:wh AS date), :period, :base, :rate, :amount, :dtype, :dnum, :slip, :status, :notes, :uid, "
                + TaxSql.NOW_UTC + ", " + TaxSql.NOW_UTC + ")", p);
    }

    /** POST /taxation/withholdings — bukti potong manual (di luar invoice, mis. biaya lewat kas). */
    @ErpTx
    public Map<String, Object> create(WithholdingInput b, String userId) {
        String dir = direction(b.direction());
        if (!has(b.partyId())) {
            throw ErpException.business("Mitra wajib dipilih.");
        }
        profiles.party(b.partyId());
        LocalDate docDate = TaxSql.date(b.docDate(), "Tanggal dokumen");
        LocalDate whDate = has(b.withholdingDate()) ? TaxSql.date(b.withholdingDate(), "Tanggal pemotongan") : docDate;
        WhtCode code = has(b.codeId()) ? profiles.code(b.codeId()) : null;
        BigDecimal base = Money.round2(Money.nz(b.taxBase()));
        if (base.signum() <= 0) {
            throw ErpException.business("DPP harus lebih dari 0.");
        }
        BigDecimal rate = b.rate() != null ? b.rate() : code != null ? code.rate() : BigDecimal.ZERO;
        BigDecimal amount = b.amount() != null ? Money.round2(b.amount())
                : Money.round2(base.multiply(rate).divide(Money.HUNDRED, MathContext.DECIMAL64));
        if (amount.signum() <= 0) {
            throw ErpException.business("PPh harus lebih dari 0.");
        }
        String id = UUID.randomUUID().toString();
        boolean out = OUT.equals(dir);
        String status = has(b.slipNumber()) ? (out ? ISSUED : RECEIVED) : (out ? DRAFT : PENDING);
        insert(id, dir, "Manual", null, b.partyId(), code, docDate, whDate, base, rate, amount,
                has(b.documentType()) ? b.documentType() : "Invoice", blankToNull(b.documentNumber()), blankToNull(b.slipNumber()),
                status, blankToNull(b.notes()), userId);
        if (code == null && has(b.article())) {
            jdbc.update("UPDATE tax_withholdings SET article = :a, tax_object_code = :o WHERE id = :id",
                    map("a", b.article(), "o", blankToNull(b.taxObjectCode()), "id", id));
        }
        return row(id, false);
    }

    // ───────────────────────────── daftar ─────────────────────────────

    /** GET /taxation/withholdings → { data, total, page, limit, summary }. */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        String dir = direction(ListQuery.str(query, "direction") == null ? OUT : ListQuery.str(query, "direction"));
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("dir", dir);
        StringBuilder where = new StringBuilder(" WHERE w.direction = :dir");
        String status = ListQuery.str(query, "status");
        if (status != null) {
            if (!STATUSES.contains(status)) {
                throw ErpException.business("Status bukti potong tidak dikenal.");
            }
            where.append(" AND w.status = :status");
            p.put("status", status);
        } else if (!ListQuery.bool(query, "includeCancelled")) {
            where.append(" AND w.status <> 'Cancelled'");
        }
        String period = ListQuery.str(query, "period");
        if (period != null) {
            where.append(" AND w.period = :period");
            p.put("period", TaxSql.period(period));
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (w.document_number ILIKE :like OR w.slip_number ILIKE :like OR p.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Map<String, Object> summary = jdbc.queryForMap("SELECT CAST(count(*) AS int) AS total, "
                + "COALESCE(SUM(w.tax_base) FILTER (WHERE w.status <> 'Cancelled'), 0) AS \"taxBase\", "
                + "COALESCE(SUM(w.amount) FILTER (WHERE w.status <> 'Cancelled'), 0) AS amount, "
                + "CAST(count(*) FILTER (WHERE w.status IN ('Draft', 'Exported', 'Pending')) AS int) AS open" + FROM + where, p);
        List<Map<String, Object>> byArticle = jdbc.queryForList("SELECT w.article, CAST(count(*) AS int) AS count, "
                + "COALESCE(SUM(w.tax_base), 0) AS \"taxBase\", COALESCE(SUM(w.amount), 0) AS amount" + FROM + where
                + " AND w.status <> 'Cancelled' GROUP BY w.article ORDER BY w.article", p);
        summary.put("byArticle", byArticle);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where
                + " ORDER BY w.withholding_date DESC, w.document_number DESC, w.rate LIMIT :limit OFFSET :offset", p);
        Company company = profiles.companyRef();
        for (Map<String, Object> r : rows) {
            r.put("issues", OUT.equals(dir) ? issues(r, company) : List.of());
        }
        Map<String, Object> out = ListQuery.result(rows, ((Number) summary.get("total")).longValue(), paging);
        out.put("summary", summary);
        return out;
    }

    private Map<String, Object> row(String id, boolean lock) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE w.id = :id"
                + (lock ? " FOR UPDATE OF w" : ""), map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Bukti potong tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        r.put("issues", OUT.equals(r.get("direction")) ? issues(r, profiles.companyRef()) : List.of());
        return r;
    }

    /** NPWP 16 digit penerima penghasilan (atau NIK 16 digit untuk orang pribadi). */
    private static String recipientTin(Map<String, Object> r) {
        String tin = TaxSql.npwp16((String) r.get("partyNpwp"));
        if (tin == null && "National ID".equals(r.get("partyIdType"))) {
            String nik = TaxSql.digits((String) r.get("partyIdNumber"));
            tin = nik != null && nik.length() == 16 ? nik : null;
        }
        return tin;
    }

    /** Kekurangan data yang ditolak Coretax saat impor BPPU. */
    private static List<String> issues(Map<String, Object> r, Company company) {
        List<String> out = new ArrayList<>(company.issues());
        if (recipientTin(r) == null) {
            out.add("NPWP/NIK penerima penghasilan belum diisi (16 digit).");
        }
        if (!has((String) r.get("taxObjectCode"))) {
            out.add("Jenis PPh (kode objek pajak) belum dipilih.");
        }
        if (!has((String) r.get("documentNumber"))) {
            out.add("Nomor dokumen dasar pemotongan belum diisi.");
        }
        String wh = (String) r.get("withholdingDate");
        if (wh != null && !wh.startsWith((String) r.get("period"))) {
            out.add("Tanggal pemotongan di luar masa pajak.");
        }
        return out;
    }

    // ───────────────────────────── perubahan ─────────────────────────────

    /** PUT /taxation/withholdings/:id — koreksi sebelum diterbitkan (Exported kembali ke Draft). */
    @ErpTx
    public Map<String, Object> update(String id, WithholdingInput b) {
        Map<String, Object> r = row(id, true);
        String status = (String) r.get("status");
        if (!List.of(DRAFT, EXPORTED, PENDING).contains(status)) {
            throw ErpException.business("Bukti potong berstatus " + label(status) + " tidak bisa diubah.");
        }
        WhtCode code = has(b.codeId()) ? profiles.code(b.codeId()) : null;
        LocalDate docDate = has(b.docDate()) ? TaxSql.date(b.docDate(), "Tanggal dokumen") : LocalDate.parse((String) r.get("docDate"));
        LocalDate whDate = has(b.withholdingDate()) ? TaxSql.date(b.withholdingDate(), "Tanggal pemotongan")
                : LocalDate.parse((String) r.get("withholdingDate"));
        boolean manual = "Manual".equals(r.get("sourceType"));
        // Nilai bukti potong dari invoice mengikuti invoice; hanya bukti potong manual yang nilainya bisa diubah.
        BigDecimal base = manual && b.taxBase() != null ? Money.round2(b.taxBase()) : num(r.get("taxBase"));
        BigDecimal rate = manual && b.rate() != null ? b.rate() : num(r.get("rate"));
        BigDecimal amount = manual && b.amount() != null ? Money.round2(b.amount()) : num(r.get("amount"));
        if (base.signum() <= 0 || amount.signum() <= 0) {
            throw ErpException.business("DPP dan PPh harus lebih dari 0.");
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", id);
        p.put("code", code != null ? code.id() : b.codeId() == null ? r.get("codeId") : null);
        p.put("obj", code != null ? code.code() : b.taxObjectCode() != null ? blankToNull(b.taxObjectCode())
                : b.codeId() == null ? r.get("taxObjectCode") : null);
        p.put("article", code != null ? code.article() : has(b.article()) ? b.article() : r.get("article"));
        p.put("doc", docDate.toString());
        p.put("wh", whDate.toString());
        p.put("period", TaxSql.periodOf(whDate));
        p.put("base", base);
        p.put("rate", rate);
        p.put("amount", amount);
        p.put("dtype", has(b.documentType()) ? b.documentType() : r.get("documentType"));
        p.put("dnum", b.documentNumber() == null ? r.get("documentNumber") : blankToNull(b.documentNumber()));
        p.put("notes", b.notes() == null ? r.get("notes") : blankToNull(b.notes()));
        p.put("status", EXPORTED.equals(status) ? DRAFT : status);
        jdbc.update("UPDATE tax_withholdings SET code_id = :code, tax_object_code = :obj, article = :article, doc_date = CAST(:doc AS date), "
                + "withholding_date = CAST(:wh AS date), period = :period, tax_base = :base, rate = :rate, amount = :amount, "
                + "document_type = :dtype, document_number = :dnum, notes = :notes, status = :status, updated_at = " + TaxSql.NOW_UTC
                + " WHERE id = :id", p);
        return row(id, false);
    }

    static String label(String status) {
        return switch (status) {
            case DRAFT -> "Draft";
            case EXPORTED -> "Sudah Diekspor";
            case ISSUED -> "Terbit";
            case PENDING -> "Menunggu Bukti";
            case RECEIVED -> "Diterima";
            case CANCELLED -> "Dibatalkan";
            default -> status;
        };
    }

    /** POST /taxation/withholdings/:id/issue — catat nomor bukti potong (Out → Issued, In → Received). */
    @ErpTx
    public Map<String, Object> issue(String id, String number) {
        Map<String, Object> r = row(id, true);
        if (CANCELLED.equals(r.get("status"))) {
            throw ErpException.business("Bukti potong sudah dibatalkan.");
        }
        String next = OUT.equals(r.get("direction")) ? ISSUED : RECEIVED;
        jdbc.update("UPDATE tax_withholdings SET slip_number = :n, status = :s, updated_at = " + TaxSql.NOW_UTC + " WHERE id = :id",
                map("n", number.trim(), "s", next, "id", id));
        return row(id, false);
    }

    /** POST /taxation/withholdings/:id/cancel. */
    @ErpTx
    public Map<String, Object> cancel(String id) {
        Map<String, Object> r = row(id, true);
        if (CANCELLED.equals(r.get("status"))) {
            throw ErpException.business("Bukti potong sudah dibatalkan.");
        }
        jdbc.update("UPDATE tax_withholdings SET status = 'Cancelled', updated_at = " + TaxSql.NOW_UTC + " WHERE id = :id", map("id", id));
        return row(id, false);
    }

    /** Dipanggil saat invoice pembelian dibatalkan: bukti potong terbit menahan pembatalan; sisanya ikut batal. */
    @ErpTx
    public void onPurchaseInvoiceCancel(String invoiceId) {
        cancelForSource("PurchaseInvoice", invoiceId, true);
    }

    /** Dipanggil saat invoice penjualan dibatalkan: catatan bukti potong pelanggan ikut batal. */
    @ErpTx
    public void onSalesInvoiceCancel(String invoiceId) {
        cancelForSource("SalesInvoice", invoiceId, false);
    }

    private void cancelForSource(String src, String sourceId, boolean blockIssued) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, status, slip_number FROM tax_withholdings WHERE source_type = :src "
                + "AND source_id = :id AND status <> 'Cancelled' FOR UPDATE", map("src", src, "id", sourceId));
        for (Map<String, Object> r : rows) {
            if (blockIssued && ISSUED.equals(r.get("status"))) {
                throw ErpException.business("Invoice ini sudah punya bukti potong PPh " + r.get("slip_number")
                        + " yang terbit di Coretax. Batalkan bukti potong di Coretax, tandai batal di menu Pajak, lalu batalkan invoice.");
            }
            jdbc.update("UPDATE tax_withholdings SET status = 'Cancelled', updated_at = " + TaxSql.NOW_UTC + " WHERE id = :id",
                    map("id", r.get("id")));
        }
    }

    // ───────────────────────────── ekspor Coretax ─────────────────────────────

    /** POST /taxation/withholdings/export → { fileName, xml, count, batchId }. Hanya arah Out; Draft menjadi Exported. */
    @ErpTx
    public Map<String, Object> export(IdsInput b, String userId) {
        Company company = profiles.companyRef();
        if (!company.issues().isEmpty()) {
            throw ErpException.business(company.issues().get(0) + " Lengkapi di Pajak → Master.");
        }
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE w.id IN (:ids) "
                + "ORDER BY w.withholding_date, w.document_number FOR UPDATE OF w", map("ids", b.ids()));
        if (rows.size() != b.ids().stream().distinct().count()) {
            throw ErpException.business("Sebagian bukti potong tidak ditemukan. Muat ulang daftar.");
        }
        List<CoretaxXml.Slip> slips = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String label = "Bukti potong " + r.get("documentNumber") + " (" + r.get("partyName") + ")";
            if (!OUT.equals(r.get("direction"))) {
                throw ErpException.business(label + " adalah PPh yang dipotong pelanggan, tidak diekspor ke Coretax.");
            }
            String status = (String) r.get("status");
            if (!DRAFT.equals(status) && !EXPORTED.equals(status)) {
                throw ErpException.business(label + " berstatus " + label(status) + ", tidak bisa diekspor.");
            }
            List<String> issues = issues(r, company);
            if (!issues.isEmpty()) {
                throw ErpException.business(label + ": " + issues.get(0));
            }
            String tin = recipientTin(r);
            LocalDate wh = LocalDate.parse((String) r.get("withholdingDate"));
            slips.add(new CoretaxXml.Slip(wh.getMonthValue(), wh.getYear(), tin, TaxSql.nitku((String) r.get("partyNitku"), tin),
                    (String) r.get("taxObjectCode"), num(r.get("taxBase")), num(r.get("rate")), (String) r.get("documentType"),
                    (String) r.get("documentNumber"), (String) r.get("docDate"), company.nitku(), wh.toString()));
        }
        String xml = CoretaxXml.bpuBulk(company.npwp(), slips);
        String fileName = "BuktiPotongUnifikasi_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) + ".xml";
        String batchId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO tax_export_batches (id, kind, file_name, doc_count, created_by_id, created_at) "
                + "VALUES (:id, 'BuktiPotong', :f, :n, :uid, " + TaxSql.NOW_UTC + ")",
                map("id", batchId, "f", fileName, "n", rows.size(), "uid", userId));
        jdbc.update("UPDATE tax_withholdings SET status = 'Exported', export_batch_id = :b, exported_at = " + TaxSql.NOW_UTC
                + ", updated_at = " + TaxSql.NOW_UTC + " WHERE id IN (:ids)", map("b", batchId, "ids", b.ids()));
        log.info("Withholdings exported batch={} count={}", batchId, rows.size());
        return map("fileName", fileName, "xml", xml, "count", rows.size(), "batchId", batchId);
    }
}
