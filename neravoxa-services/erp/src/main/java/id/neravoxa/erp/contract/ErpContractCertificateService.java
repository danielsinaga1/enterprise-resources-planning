package id.neravoxa.erp.contract;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.purchase.ErpPurchaseInvoiceCancelService;
import id.neravoxa.erp.purchase.ErpPurchaseInvoiceSubmitService;
import id.neravoxa.erp.purchase.PurchaseRequests;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.contract.ContractSql.EPS;
import static id.neravoxa.erp.contract.ContractSql.HUNDRED;
import static id.neravoxa.erp.contract.ContractSql.NOW_UTC;
import static id.neravoxa.erp.contract.ContractSql.day;
import static id.neravoxa.erp.contract.ContractSql.dmy;
import static id.neravoxa.erp.contract.ContractSql.iso;
import static id.neravoxa.erp.contract.ContractSql.money;
import static id.neravoxa.erp.contract.ContractSql.num;
import static id.neravoxa.erp.contract.ContractSql.number;
import static id.neravoxa.erp.contract.ContractSql.p;
import static id.neravoxa.erp.contract.ContractSql.parseDay;
import static id.neravoxa.erp.contract.ContractSql.plain;
import static id.neravoxa.erp.contract.ContractSql.qty;
import static id.neravoxa.erp.contract.ContractSql.required;
import static id.neravoxa.erp.contract.ContractSql.rupiah;
import static id.neravoxa.erp.contract.ContractSql.text;

/**
 * Sertifikat progres subkontrak (BAP-YYYYMM-NNNN) dan pelepasan retensi.
 *
 * <pre>
 *   Sertifikat : kuantitas kumulatif s.d. tanggal per baris BOQ (tidak di bawah yang sudah disahkan, tidak di atas BOQ).
 *                Nilai s.d. tanggal = kuantitas × tarif; nilai periode = s.d. tanggal − sertifikat sah sebelumnya;
 *                retensi = nilai periode × retensi %. Draft (hak ubah PO) → Sah (kapabilitas purchase.contract_manage).
 *   Sah        : invoice pembelian bertanggal sertifikat — baris jasa per BOQ ke akun beban/aset (PPN & PPh kontrak) +
 *                baris retensi negatif ke Hutang Retensi. Hutang usaha = nilai + PPN − PPh − retensi.
 *   Batal      : hanya sertifikat sah terakhir; invoice-nya ikut dibatalkan (ditolak bila sudah dibayar/dialokasikan).
 *   Retensi    : dilepas (sebagian/seluruhnya) → invoice pembelian Hutang Retensi (D) / Hutang Usaha (K).
 * </pre>
 */
@Service
public class ErpContractCertificateService {

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final ErpPurchaseContractService contracts;
    private final ErpPurchaseInvoiceSubmitService invoices;
    private final ErpPurchaseInvoiceCancelService invoiceCancel;
    private final id.neravoxa.erp.project.ErpProjectLedgerService projectLedger;

    public ErpContractCertificateService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers,
                                         ErpPurchaseContractService contracts, ErpPurchaseInvoiceSubmitService invoices,
                                         ErpPurchaseInvoiceCancelService invoiceCancel,
                                         id.neravoxa.erp.project.ErpProjectLedgerService projectLedger) {
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.contracts = contracts;
        this.invoices = invoices;
        this.invoiceCancel = invoiceCancel;
        this.projectLedger = projectLedger;
    }

    // ───────────────────────────── helper ─────────────────────────────

    private Map<String, Object> workContract(String contractId, boolean requireActive) {
        Map<String, Object> c = contracts.lockForWork(contractId);
        if (!"Work".equals(c.get("kind"))) {
            throw ErpException.business("Sertifikat progres dan retensi hanya untuk subkontrak pekerjaan.");
        }
        if (requireActive && !"Active".equals(c.get("status"))) {
            throw ErpException.business("Kontrak belum aktif atau sudah ditutup.");
        }
        return c;
    }

    private record Line(String lineId, int lineNo, String description, String unit, BigDecimal boqQty, BigDecimal rate, String accountId,
                        BigDecimal qtyToDate, BigDecimal amountToDate, BigDecimal previousAmount, BigDecimal amount) {
    }

    private record Computed(List<Line> lines, BigDecimal grossToDate, BigDecimal previousGross, BigDecimal gross, BigDecimal retention) {
    }

    /** Hitung sertifikat dari kuantitas kumulatif per baris (baris yang tidak diisi = tetap seperti sertifikat sah terakhir). */
    private Computed compute(String contractId, Map<String, BigDecimal> qtyToDate, BigDecimal retentionPct) {
        Map<String, BigDecimal[]> previous = contracts.certifiedToDate(contractId);
        List<Line> lines = new ArrayList<>();
        BigDecimal toDate = BigDecimal.ZERO;
        BigDecimal prevTotal = BigDecimal.ZERO;
        BigDecimal gross = BigDecimal.ZERO;
        for (Map<String, Object> l : contracts.lineRows(contractId)) {
            String id = (String) l.get("id");
            BigDecimal boq = num(l.get("quantity"));
            BigDecimal rate = money(l.get("rate"));
            BigDecimal[] prev = previous.getOrDefault(id, new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            BigDecimal q = qtyToDate.containsKey(id) ? Money.round(qtyToDate.get(id), 3) : prev[0];
            String name = l.get("line_no") + ". " + l.get("description");
            if (q.signum() < 0) {
                throw ErpException.business("Baris " + name + ": kuantitas tidak boleh negatif.");
            }
            if (prev[0].subtract(q).compareTo(EPS) > 0) {
                throw ErpException.business("Baris " + name + ": kuantitas s.d. sekarang (" + plain(q) + ") di bawah yang sudah disahkan ("
                        + plain(prev[0]) + " " + l.get("unit") + ").");
            }
            if (q.subtract(boq).compareTo(EPS) > 0) {
                throw ErpException.business("Baris " + name + ": kuantitas s.d. sekarang (" + plain(q) + ") melebihi kuantitas BOQ ("
                        + plain(boq) + " " + l.get("unit") + "); buat adendum dulu.");
            }
            BigDecimal amountToDate = Money.round2(q.multiply(rate));
            BigDecimal amount = amountToDate.subtract(prev[1]);
            lines.add(new Line(id, ((Number) l.get("line_no")).intValue(), (String) l.get("description"), (String) l.get("unit"), boq, rate,
                    (String) l.get("account_id"), q, amountToDate, prev[1], amount));
            toDate = toDate.add(amountToDate);
            prevTotal = prevTotal.add(prev[1]);
            gross = gross.add(amount);
        }
        BigDecimal retention = Money.round2(gross.multiply(retentionPct).divide(HUNDRED, 10, RoundingMode.HALF_UP));
        return new Computed(lines, toDate, prevTotal, gross, retention);
    }

    private static Map<String, BigDecimal> qtyInput(JsonNode body) {
        Map<String, BigDecimal> out = new HashMap<>();
        JsonNode arr = body == null ? null : body.get("lines");
        if (arr == null || !arr.isArray()) {
            return out;
        }
        for (JsonNode l : arr) {
            String id = text(l, "contractLineId", 64, "Baris BOQ");
            BigDecimal q = number(l, "qtyToDate", "Kuantitas s.d. sekarang");
            if (id != null && q != null) {
                out.put(id, q);
            }
        }
        return out;
    }

    private LocalDate lastCertifiedDate(String contractId) {
        List<String> r = jdbc.queryForList("SELECT " + day("cert_date") + " FROM purchase_contract_certificates WHERE contract_id = :c "
                + "AND status = 'Certified' ORDER BY seq DESC LIMIT 1", p("c", contractId), String.class);
        return r.isEmpty() ? null : LocalDate.parse(r.get(0));
    }

    private LocalDate certDate(JsonNode body, Map<String, Object> contract) {
        LocalDate d = ContractSql.date(body, "certDate", "Tanggal sertifikat");
        if (d == null) {
            throw ErpException.business("Tanggal sertifikat wajib diisi.");
        }
        checkCertDate(d, contract);
        return d;
    }

    private void checkCertDate(LocalDate d, Map<String, Object> contract) {
        if (d.isBefore(parseDay(contract.get("start_date")))) {
            throw ErpException.business("Tanggal sertifikat sebelum kontrak mulai (" + dmy(parseDay(contract.get("start_date"))) + ").");
        }
        if (d.isAfter(ErpContractPoGuard.today())) {
            throw ErpException.business("Tanggal sertifikat tidak boleh di masa depan.");
        }
        LocalDate last = lastCertifiedDate((String) contract.get("id"));
        if (last != null && d.isBefore(last)) {
            throw ErpException.business("Tanggal sertifikat tidak boleh sebelum sertifikat sah terakhir (" + dmy(last) + ").");
        }
    }

    private void saveLines(String certId, Computed c) {
        jdbc.update("DELETE FROM purchase_contract_certificate_lines WHERE certificate_id = :id", p("id", certId));
        for (Line l : c.lines()) {
            jdbc.update("INSERT INTO purchase_contract_certificate_lines (id, certificate_id, contract_line_id, qty_to_date, amount_to_date, "
                    + "previous_amount, amount) VALUES (:id, :c, :l, :q, :atd, :pa, :a)",
                    p("id", UUID.randomUUID().toString(), "c", certId, "l", l.lineId(), "q", l.qtyToDate(), "atd", l.amountToDate(),
                            "pa", l.previousAmount(), "a", l.amount()));
        }
        jdbc.update("UPDATE purchase_contract_certificates SET gross_to_date = :t, previous_gross = :pg, gross_amount = :g, retention_amount = :r, "
                + "updated_at = " + NOW_UTC + " WHERE id = :id",
                p("t", c.grossToDate(), "pg", c.previousGross(), "g", c.gross(), "r", c.retention(), "id", certId));
    }

    // ───────────────────────────── baca ─────────────────────────────

    /** Daftar sertifikat kontrak (ringkas, terbaru dulu). */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> list(String contractId) {
        return jdbc.queryForList("SELECT x.id, x.cert_number, x.seq, " + day("x.cert_date") + " AS cert_date, x.status, x.gross_to_date, "
                        + "x.gross_amount, x.retention_amount, x.invoice_id, pi.invoice_number, pi.status AS invoice_status, pi.grand_total, "
                        + "pi.outstanding FROM purchase_contract_certificates x LEFT JOIN purchase_invoices pi ON pi.id = x.invoice_id "
                        + "WHERE x.contract_id = :c ORDER BY x.seq DESC, x.created_at DESC", p("c", contractId)).stream()
                .map(this::summary).toList();
    }

    private Map<String, Object> summary(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("certNumber", r.get("cert_number"));
        m.put("seq", r.get("seq"));
        m.put("certDate", r.get("cert_date"));
        m.put("status", r.get("status"));
        m.put("grossToDate", money(r.get("gross_to_date")));
        m.put("grossAmount", money(r.get("gross_amount")));
        m.put("retentionAmount", money(r.get("retention_amount")));
        m.put("invoiceId", r.get("invoice_id"));
        m.put("invoiceNumber", r.get("invoice_number"));
        m.put("invoiceStatus", r.get("invoice_status"));
        m.put("invoiceTotal", r.get("grand_total") == null ? null : money(r.get("grand_total")));
        m.put("invoiceOutstanding", r.get("outstanding") == null ? null : money(r.get("outstanding")));
        return m;
    }

    /** GET /purchase-contracts/{id}/certificates/{certId} — sertifikat lengkap dengan baris BOQ. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String contractId, String certId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT x.id, x.cert_number, x.seq, " + day("x.cert_date") + " AS cert_date, x.status, "
                + "x.gross_to_date, x.previous_gross, x.gross_amount, x.retention_amount, x.notes, x.invoice_id, pi.invoice_number, "
                + "pi.status AS invoice_status, pi.grand_total, pi.outstanding, " + iso("x.certified_at") + " AS certified_at, "
                + "coalesce(u1.full_name, u1.username) AS certified_by, " + iso("x.cancelled_at") + " AS cancelled_at, x.cancel_reason, "
                + "coalesce(u2.full_name, u2.username) AS cancelled_by, coalesce(u3.full_name, u3.username) AS created_by "
                + "FROM purchase_contract_certificates x LEFT JOIN purchase_invoices pi ON pi.id = x.invoice_id "
                + "LEFT JOIN users u1 ON u1.id = x.certified_by_id LEFT JOIN users u2 ON u2.id = x.cancelled_by_id "
                + "LEFT JOIN users u3 ON u3.id = x.created_by_id WHERE x.id = :id AND x.contract_id = :c", p("id", certId, "c", contractId));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Sertifikat progres tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        Map<String, Object> out = summary(r);
        out.put("previousGross", money(r.get("previous_gross")));
        out.put("notes", r.get("notes"));
        out.put("certifiedAt", r.get("certified_at"));
        out.put("certifiedByName", r.get("certified_by"));
        out.put("cancelledAt", r.get("cancelled_at"));
        out.put("cancelledByName", r.get("cancelled_by"));
        out.put("cancelReason", r.get("cancel_reason"));
        out.put("createdByName", r.get("created_by"));
        out.put("lines", jdbc.queryForList("SELECT cl.contract_line_id, l.line_no, l.description, l.unit, l.quantity, l.rate, cl.qty_to_date, "
                        + "cl.amount_to_date, cl.previous_amount, cl.amount FROM purchase_contract_certificate_lines cl "
                        + "JOIN purchase_contract_lines l ON l.id = cl.contract_line_id WHERE cl.certificate_id = :id ORDER BY l.line_no", p("id", certId))
                .stream().map(l -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    BigDecimal boq = num(l.get("quantity"));
                    BigDecimal q = num(l.get("qty_to_date"));
                    m.put("contractLineId", l.get("contract_line_id"));
                    m.put("lineNo", l.get("line_no"));
                    m.put("description", l.get("description"));
                    m.put("unit", l.get("unit"));
                    m.put("quantity", qty(boq));
                    m.put("rate", money(l.get("rate")));
                    m.put("qtyToDate", qty(q));
                    m.put("progressPct", boq.signum() == 0 ? null : q.multiply(HUNDRED).divide(boq, 1, RoundingMode.HALF_UP));
                    m.put("amountToDate", money(l.get("amount_to_date")));
                    m.put("previousAmount", money(l.get("previous_amount")));
                    m.put("amount", money(l.get("amount")));
                    return m;
                }).toList());
        return out;
    }

    // ───────────────────────────── tulis ─────────────────────────────

    /** POST /purchase-contracts/{id}/certificates — Draft baru; body {@code { certDate, notes?, lines: [{ contractLineId, qtyToDate }] }}. */
    @ErpTx
    public Map<String, Object> create(String contractId, JsonNode body, String userId) {
        Map<String, Object> c = workContract(contractId, true);
        Long drafts = jdbc.queryForObject("SELECT count(*) FROM purchase_contract_certificates WHERE contract_id = :c AND status = 'Draft'",
                p("c", contractId), Long.class);
        if (drafts != null && drafts > 0) {
            throw ErpException.business("Masih ada sertifikat progres Draft; selesaikan dulu.");
        }
        LocalDate d = certDate(body, c);
        Computed comp = compute(contractId, qtyInput(body), num(c.get("retention_pct")));
        String id = UUID.randomUUID().toString();
        Integer seq = jdbc.queryForObject("SELECT COALESCE(MAX(seq), 0) + 1 FROM purchase_contract_certificates WHERE contract_id = :c",
                p("c", contractId), Integer.class);
        String number = numbers.generateFor("BAP", Instant.now(), "purchase_contract_certificates", "cert_number");
        jdbc.update("INSERT INTO purchase_contract_certificates (id, contract_id, cert_number, seq, cert_date, status, notes, created_by_id, created_at, "
                + "updated_at) VALUES (:id, :c, :no, :s, CAST(:d AS date), 'Draft', :n, :u, " + NOW_UTC + ", " + NOW_UTC + ")",
                p("id", id, "c", contractId, "no", number, "s", seq, "d", d.toString(), "n", text(body, "notes", 1000, "Catatan"), "u", userId));
        saveLines(id, comp);
        return get(contractId, id);
    }

    private Map<String, Object> lockCert(String contractId, String certId) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT id, cert_number, seq, status, " + day("cert_date") + " AS cert_date, invoice_id, notes "
                + "FROM purchase_contract_certificates WHERE id = :id AND contract_id = :c FOR UPDATE", p("id", certId, "c", contractId));
        if (r.isEmpty()) {
            throw ErpException.notFound("Sertifikat progres tidak ditemukan.");
        }
        return r.get(0);
    }

    /** PUT /purchase-contracts/{id}/certificates/{certId} — ubah Draft. */
    @ErpTx
    public Map<String, Object> update(String contractId, String certId, JsonNode body) {
        Map<String, Object> c = workContract(contractId, true);
        Map<String, Object> cert = lockCert(contractId, certId);
        if (!"Draft".equals(cert.get("status"))) {
            throw ErpException.business("Hanya sertifikat Draft yang bisa diubah.");
        }
        LocalDate d = certDate(body, c);
        Computed comp = compute(contractId, qtyInput(body), num(c.get("retention_pct")));
        jdbc.update("UPDATE purchase_contract_certificates SET cert_date = CAST(:d AS date), notes = :n WHERE id = :id",
                p("d", d.toString(), "n", text(body, "notes", 1000, "Catatan"), "id", certId));
        saveLines(certId, comp);
        return get(contractId, certId);
    }

    @ErpTx
    public void delete(String contractId, String certId) {
        workContract(contractId, false);
        Map<String, Object> cert = lockCert(contractId, certId);
        if (!"Draft".equals(cert.get("status"))) {
            throw ErpException.business("Hanya sertifikat Draft yang bisa dihapus; sertifikat sah dibatalkan.");
        }
        jdbc.update("DELETE FROM purchase_contract_certificates WHERE id = :id", p("id", certId));
    }

    private static PurchaseRequests.PurchaseInvoiceItemInput serviceLine(String name, String accountId, String unit, BigDecimal rate,
                                                                         BigDecimal taxPct, BigDecimal pphPct, String description) {
        return new PurchaseRequests.PurchaseInvoiceItemInput(name.length() > 250 ? name.substring(0, 250) : name, "service", null, null, null,
                accountId, BigDecimal.ONE, unit, rate, BigDecimal.ZERO, taxPct, pphPct, description, null, null, null, null, null, null, null,
                BigDecimal.ZERO, null);
    }

    private String dueDate(LocalDate d, Object termDays) {
        return termDays == null ? null : d.plusDays(((Number) termDays).longValue()).toString();
    }

    /**
     * POST /purchase-contracts/{id}/certificates/{certId}/certify — sahkan (kapabilitas): hitung ulang terhadap sertifikat sah
     * terakhir, lalu buat invoice pembelian.
     */
    @ErpTx
    public Map<String, Object> certify(String contractId, String certId, String userId) {
        Map<String, Object> c = workContract(contractId, true);
        Map<String, Object> cert = lockCert(contractId, certId);
        if (!"Draft".equals(cert.get("status"))) {
            throw ErpException.business("Hanya sertifikat Draft yang bisa disahkan.");
        }
        LocalDate d = parseDay(cert.get("cert_date"));
        checkCertDate(d, c);
        Map<String, BigDecimal> stored = new HashMap<>();
        for (Map<String, Object> l : jdbc.queryForList("SELECT contract_line_id, qty_to_date FROM purchase_contract_certificate_lines "
                + "WHERE certificate_id = :id", p("id", certId))) {
            stored.put((String) l.get("contract_line_id"), num(l.get("qty_to_date")));
        }
        BigDecimal retentionPct = num(c.get("retention_pct"));
        Computed comp = compute(contractId, stored, retentionPct);
        if (comp.gross().compareTo(new BigDecimal("0.005")) < 0) {
            throw ErpException.business("Tidak ada progres baru sejak sertifikat sah sebelumnya.");
        }
        String expense = (String) c.get("expense_account_id");
        String retentionAccount = (String) c.get("retention_account_id");
        if (retentionAccount == null) {
            retentionAccount = contracts.defaultRetentionAccountId();
        }
        if (comp.retention().signum() > 0 && retentionAccount == null) {
            throw ErpException.business("Akun Hutang Retensi belum diatur.");
        }
        Map<String, Object> full = jdbcHeader(contractId);
        BigDecimal taxPct = num(full.get("tax_pct"));
        BigDecimal pphPct = num(full.get("pph_pct"));
        List<PurchaseRequests.PurchaseInvoiceItemInput> items = new ArrayList<>();
        java.util.Set<String> costAccounts = new java.util.HashSet<>();
        for (Line l : comp.lines()) {
            if (l.amount().signum() <= 0) {
                continue;
            }
            String account = l.accountId() != null ? l.accountId() : expense;
            if (account == null) {
                throw ErpException.business("Akun beban/aset subkontrak belum diatur.");
            }
            costAccounts.add(account);
            BigDecimal pct = l.boqQty().signum() == 0 ? BigDecimal.ZERO : l.qtyToDate().multiply(HUNDRED).divide(l.boqQty(), 1, RoundingMode.HALF_UP);
            items.add(serviceLine(l.lineNo() + ". " + l.description() + " — progres " + pct.stripTrailingZeros().toPlainString() + "%", account,
                    l.unit(), l.amount(), taxPct, pphPct, "s.d. " + plain(l.qtyToDate()) + " dari " + plain(l.boqQty()) + " " + l.unit()
                            + " · " + cert.get("cert_number")));
        }
        if (comp.retention().signum() > 0) {
            items.add(serviceLine("Retensi " + retentionPct.stripTrailingZeros().toPlainString() + "% — " + cert.get("cert_number"), retentionAccount,
                    "ls", comp.retention().negate(), BigDecimal.ZERO, BigDecimal.ZERO, "Ditahan sampai pelepasan retensi kontrak " + c.get("contract_number")));
        }
        PurchaseRequests.CreatePurchaseInvoiceRequest req = new PurchaseRequests.CreatePurchaseInvoiceRequest(d.toString(), (String) c.get("party_id"),
                items, dueDate(d, full.get("payment_term_days")), "Sertifikat progres " + cert.get("cert_number") + " · kontrak " + c.get("contract_number")
                + (full.get("reference_no") == null ? "" : " (" + full.get("reference_no") + ")"), null, null, null, null, null, null);
        ErpPurchaseInvoiceSubmitService.Result result = invoices.submitInTx(req, userId);
        // Subkontrak proyek: baris biaya sertifikat ditandai ke proyek (kategori Subcontract).
        if (c.get("project_id") != null) {
            projectLedger.tagJournal("JV-" + result.invoice().getInvoiceNumber(), (String) c.get("project_id"), (String) c.get("project_activity_id"),
                    "Subcontract", costAccounts, null, userId);
        }
        saveLines(certId, comp);
        jdbc.update("UPDATE purchase_contract_certificates SET status = 'Certified', invoice_id = :inv, certified_by_id = :u, certified_at = "
                + NOW_UTC + " WHERE id = :id", p("inv", result.invoice().getId(), "u", userId, "id", certId));
        return get(contractId, certId);
    }

    private Map<String, Object> jdbcHeader(String contractId) {
        return jdbc.queryForMap("SELECT tax_pct, pph_pct, payment_term_days, reference_no FROM purchase_contracts WHERE id = :id", p("id", contractId));
    }

    /**
     * POST /purchase-contracts/{id}/certificates/{certId}/cancel — body {@code { reason }} (kapabilitas): hanya sertifikat sah
     * terakhir; invoice-nya ikut dibatalkan.
     */
    @ErpTx
    public Map<String, Object> cancel(String contractId, String certId, JsonNode body, String userId) {
        workContract(contractId, false);
        Map<String, Object> cert = lockCert(contractId, certId);
        if (!"Certified".equals(cert.get("status"))) {
            throw ErpException.business("Hanya sertifikat yang sudah disahkan yang bisa dibatalkan.");
        }
        Integer lastSeq = jdbc.queryForObject("SELECT MAX(seq) FROM purchase_contract_certificates WHERE contract_id = :c AND status = 'Certified'",
                p("c", contractId), Integer.class);
        if (lastSeq != null && ((Number) cert.get("seq")).intValue() != lastSeq) {
            throw ErpException.business("Hanya sertifikat sah terakhir yang bisa dibatalkan.");
        }
        String reason = required(body, "reason", 500, "Alasan", "Alasan pembatalan wajib diisi.");
        BigDecimal held = money(jdbc.queryForObject("SELECT COALESCE(SUM(retention_amount), 0) FROM purchase_contract_certificates "
                + "WHERE contract_id = :c AND status = 'Certified'", p("c", contractId), BigDecimal.class));
        BigDecimal released = money(jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM purchase_contract_retention_releases "
                + "WHERE contract_id = :c AND status = 'Released'", p("c", contractId), BigDecimal.class));
        BigDecimal certRetention = money(jdbc.queryForObject("SELECT retention_amount FROM purchase_contract_certificates WHERE id = :id",
                p("id", certId), BigDecimal.class));
        if (released.subtract(held.subtract(certRetention)).compareTo(new BigDecimal("0.005")) > 0) {
            throw ErpException.business("Retensi sertifikat ini sudah dilepas; batalkan pelepasan retensinya dulu.");
        }
        // Status dulu agar pengaman invoice-kontrak di pembatalan invoice tidak menolak.
        jdbc.update("UPDATE purchase_contract_certificates SET status = 'Cancelled', cancelled_by_id = :u, cancelled_at = " + NOW_UTC
                + ", cancel_reason = :r, updated_at = " + NOW_UTC + " WHERE id = :id", p("u", userId, "r", reason, "id", certId));
        if (cert.get("invoice_id") != null) {
            invoiceCancel.cancel((String) cert.get("invoice_id"));
        }
        return get(contractId, certId);
    }

    // ───────────────────────────── retensi ─────────────────────────────

    /** Riwayat pelepasan retensi kontrak. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> releases(String contractId) {
        return jdbc.queryForList("SELECT r.id, " + day("r.release_date") + " AS release_date, r.amount, r.notes, r.status, r.invoice_id, "
                        + "pi.invoice_number, pi.status AS invoice_status, coalesce(u.full_name, u.username) AS by_name "
                        + "FROM purchase_contract_retention_releases r LEFT JOIN purchase_invoices pi ON pi.id = r.invoice_id "
                        + "LEFT JOIN users u ON u.id = r.created_by_id WHERE r.contract_id = :c ORDER BY r.release_date DESC, r.created_at DESC",
                p("c", contractId)).stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("releaseDate", r.get("release_date"));
            m.put("amount", money(r.get("amount")));
            m.put("notes", r.get("notes"));
            m.put("status", r.get("status"));
            m.put("invoiceId", r.get("invoice_id"));
            m.put("invoiceNumber", r.get("invoice_number"));
            m.put("invoiceStatus", r.get("invoice_status"));
            m.put("createdByName", r.get("by_name"));
            return m;
        }).toList();
    }

    /** POST /purchase-contracts/{id}/retention-releases — body {@code { releaseDate, amount, notes? }} (kapabilitas). */
    @ErpTx
    public Map<String, Object> release(String contractId, JsonNode body, String userId) {
        Map<String, Object> c = workContract(contractId, false);
        if ("Draft".equals(c.get("status"))) {
            throw ErpException.business("Kontrak belum aktif.");
        }
        LocalDate d = ContractSql.date(body, "releaseDate", "Tanggal pelepasan");
        if (d == null) {
            throw ErpException.business("Tanggal pelepasan wajib diisi.");
        }
        if (d.isAfter(ErpContractPoGuard.today())) {
            throw ErpException.business("Tanggal pelepasan tidak boleh di masa depan.");
        }
        BigDecimal amount = number(body, "amount", "Nilai pelepasan");
        if (amount == null || amount.compareTo(new BigDecimal("0.005")) < 0) {
            throw ErpException.business("Nilai pelepasan retensi harus lebih dari 0.");
        }
        amount = Money.round2(amount);
        BigDecimal held = money(jdbc.queryForObject("SELECT COALESCE(SUM(retention_amount), 0) FROM purchase_contract_certificates "
                + "WHERE contract_id = :c AND status = 'Certified'", p("c", contractId), BigDecimal.class));
        BigDecimal released = money(jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM purchase_contract_retention_releases "
                + "WHERE contract_id = :c AND status = 'Released'", p("c", contractId), BigDecimal.class));
        BigDecimal balance = held.subtract(released);
        if (amount.subtract(balance).compareTo(new BigDecimal("0.005")) > 0) {
            throw ErpException.business("Nilai pelepasan melebihi saldo retensi " + rupiah(balance) + ".");
        }
        String account = (String) c.get("retention_account_id");
        if (account == null) {
            account = contracts.defaultRetentionAccountId();
        }
        if (account == null) {
            throw ErpException.business("Akun Hutang Retensi belum diatur.");
        }
        String notes = text(body, "notes", 500, "Catatan");
        Map<String, Object> full = jdbcHeader(contractId);
        PurchaseRequests.CreatePurchaseInvoiceRequest req = new PurchaseRequests.CreatePurchaseInvoiceRequest(d.toString(), (String) c.get("party_id"),
                List.of(serviceLine("Pelepasan retensi — kontrak " + c.get("contract_number"), account, "ls", amount, BigDecimal.ZERO,
                        BigDecimal.ZERO, notes)), dueDate(d, full.get("payment_term_days")),
                "Pelepasan retensi kontrak " + c.get("contract_number") + (notes == null ? "" : " · " + notes), null, null, null, null, null, null);
        ErpPurchaseInvoiceSubmitService.Result result = invoices.submitInTx(req, userId);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO purchase_contract_retention_releases (id, contract_id, release_date, amount, notes, invoice_id, status, "
                + "created_by_id, created_at) VALUES (:id, :c, CAST(:d AS date), :a, :n, :inv, 'Released', :u, " + NOW_UTC + ")",
                p("id", id, "c", contractId, "d", d.toString(), "a", amount, "n", notes, "inv", result.invoice().getId(), "u", userId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("invoiceId", result.invoice().getId());
        out.put("invoiceNumber", result.invoice().getInvoiceNumber());
        out.put("amount", amount);
        return out;
    }

    /** POST /purchase-contracts/{id}/retention-releases/{releaseId}/cancel (kapabilitas) — invoice-nya ikut dibatalkan. */
    @ErpTx
    public Map<String, Object> cancelRelease(String contractId, String releaseId, String userId) {
        workContract(contractId, false);
        List<Map<String, Object>> r = jdbc.queryForList("SELECT id, status, invoice_id FROM purchase_contract_retention_releases "
                + "WHERE id = :id AND contract_id = :c FOR UPDATE", p("id", releaseId, "c", contractId));
        if (r.isEmpty()) {
            throw ErpException.notFound("Pelepasan retensi tidak ditemukan.");
        }
        if (!"Released".equals(r.get(0).get("status"))) {
            throw ErpException.business("Pelepasan retensi sudah dibatalkan.");
        }
        jdbc.update("UPDATE purchase_contract_retention_releases SET status = 'Cancelled', cancelled_by_id = :u, cancelled_at = " + NOW_UTC
                + " WHERE id = :id", p("u", userId, "id", releaseId));
        if (r.get(0).get("invoice_id") != null) {
            invoiceCancel.cancel((String) r.get(0).get("invoice_id"));
        }
        return Map.of("id", releaseId, "status", "Cancelled");
    }
}
