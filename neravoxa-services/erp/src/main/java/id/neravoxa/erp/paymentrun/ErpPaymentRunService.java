package id.neravoxa.erp.paymentrun;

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
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.core.accounting.ErpSystemAccountService;
import id.neravoxa.erp.entity.PaymentType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Usulan pembayaran massal ke pemasok.
 *
 * <pre>
 *   Kandidat : pemasok dengan invoice pembelian terbuka (Submitted/PartiallyPaid/Overdue) yang jatuh tempo ≤ batas
 *              (invoice tanpa jatuh tempo memakai tanggal invoice).
 *   Draft    : baris per pemasok (nilai dibayar, rekening tujuan dari rekening utama pemasok) — bisa diubah.
 *   Approved : disetujui pemegang approval.decide (bukan pembuatnya, kecuali super-admin); semua baris wajib berekening.
 *   Paid     : satu pembayaran (Pay) per baris lewat alur pembayaran biasa — alokasi FIFO ke invoice terlama; nilai baris
 *              tidak boleh melebihi sisa tagihan terbuka pemasok saat diproses.
 *   File bank: CSV transfer massal (Approved/Paid).
 * </pre>
 */
@Slf4j
@Service
public class ErpPaymentRunService {

    private static final String OPEN = "('Submitted', 'PartiallyPaid', 'Overdue')";
    private static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final ErpPaymentSubmitService payments;
    private final ErpSystemAccountService systemAccounts;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpPaymentRunService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers,
                                ErpPaymentSubmitService payments, ErpSystemAccountService systemAccounts) {
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.payments = payments;
        this.systemAccounts = systemAccounts;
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

    static String trimOrNull(String s) {
        return has(s) ? s.trim() : null;
    }

    static BigDecimal money(Object v) {
        return v == null ? BigDecimal.ZERO.setScale(2) : Money.round2(Money.of(v));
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

    // ───────────────────────────── rekening bank pihak ─────────────────────────────

    @ErpTx(readOnly = true)
    public List<Map<String, Object>> banks(String partyId) {
        return jdbc.queryForList("SELECT id, party_id AS \"partyId\", bank_name AS \"bankName\", bank_code AS \"bankCode\", account_number AS \"accountNumber\", "
                + "account_name AS \"accountName\", is_default AS \"isDefault\" FROM party_bank_accounts WHERE party_id = :p ORDER BY is_default DESC, bank_name",
                map("p", partyId));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BankInput(String id, String bankName, String bankCode, String accountNumber, String accountName, Boolean isDefault) {
        public static BankInput parse(JsonNode raw) {
            BankInput b = bind(raw, BankInput.class);
            if (!has(b.bankName())) {
                throw ErpException.business("Nama bank wajib diisi.");
            }
            if (!has(b.accountNumber()) || !b.accountNumber().replaceAll("[\\s.-]", "").matches("\\d{5,30}")) {
                throw ErpException.business("Nomor rekening harus berupa 5–30 digit angka.");
            }
            if (!has(b.accountName())) {
                throw ErpException.business("Nama pemilik rekening wajib diisi.");
            }
            return b;
        }
    }

    /** PUT /payment-runs/party-banks/:partyId — tambah/ubah rekening; rekening pertama otomatis menjadi utama. */
    @ErpTx
    public List<Map<String, Object>> saveBank(String partyId, BankInput b) {
        Integer party = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM parties WHERE id = :id", map("id", partyId), Integer.class);
        if (party == null || party == 0) {
            throw ErpException.notFound("Pihak tidak ditemukan.");
        }
        String number = b.accountNumber().replaceAll("[\\s.-]", "");
        Integer count = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM party_bank_accounts WHERE party_id = :p AND id <> :id",
                map("p", partyId, "id", has(b.id()) ? b.id() : ""), Integer.class);
        boolean makeDefault = Boolean.TRUE.equals(b.isDefault()) || count == null || count == 0;
        if (makeDefault) {
            jdbc.update("UPDATE party_bank_accounts SET is_default = FALSE WHERE party_id = :p", map("p", partyId));
        }
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM party_bank_accounts WHERE party_id = :p AND account_number = :n AND id <> :id",
                map("p", partyId, "n", number, "id", has(b.id()) ? b.id() : ""), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Nomor rekening ini sudah tercatat untuk pihak tersebut.");
        }
        Map<String, Object> p = map("p", partyId, "bank", b.bankName().trim(), "code", trimOrNull(b.bankCode()), "n", number, "name", b.accountName().trim(),
                "def", makeDefault);
        if (has(b.id())) {
            p.put("id", b.id());
            int n = jdbc.update("UPDATE party_bank_accounts SET bank_name = :bank, bank_code = :code, account_number = :n, account_name = :name, "
                    + "is_default = :def OR is_default, updated_at = " + NOW_UTC + " WHERE id = :id AND party_id = :p", p);
            if (n == 0) {
                throw ErpException.notFound("Rekening tidak ditemukan.");
            }
        } else {
            p.put("id", UUID.randomUUID().toString());
            jdbc.update("INSERT INTO party_bank_accounts (id, party_id, bank_name, bank_code, account_number, account_name, is_default, created_at, updated_at) "
                    + "VALUES (:id, :p, :bank, :code, :n, :name, :def, " + NOW_UTC + ", " + NOW_UTC + ")", p);
        }
        return banks(partyId);
    }

    @ErpTx
    public List<Map<String, Object>> deleteBank(String partyId, String id) {
        jdbc.update("DELETE FROM party_bank_accounts WHERE id = :id AND party_id = :p", map("id", id, "p", partyId));
        // Pastikan tetap ada rekening utama bila masih ada rekening.
        jdbc.update("UPDATE party_bank_accounts SET is_default = TRUE WHERE id = (SELECT id FROM party_bank_accounts WHERE party_id = :p "
                + "ORDER BY created_at LIMIT 1) AND NOT EXISTS (SELECT 1 FROM party_bank_accounts WHERE party_id = :p AND is_default = TRUE)", map("p", partyId));
        return banks(partyId);
    }

    // ───────────────────────────── kandidat ─────────────────────────────

    private static final String DUE = "COALESCE(pi.due_date, pi.date)";

    /** GET /payment-runs/candidates?dueUntil — pemasok dengan tagihan jatuh tempo ≤ batas, beserta invoice-nya. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> candidates(String dueUntil) {
        LocalDate until = date(dueUntil, "Batas jatuh tempo");
        String end = ErpDates.localDayRange(null, until.toString())[1].toString();
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Map<String, Object>> byParty = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT pi.id, pi.invoice_number, to_char(pi.date, 'YYYY-MM-DD') AS d, to_char(" + DUE + ", 'YYYY-MM-DD') AS due, "
                + "pi.outstanding, p.id AS party_id, p.name FROM purchase_invoices pi JOIN parties p ON p.id = pi.party_id WHERE pi.status IN " + OPEN
                + " AND pi.outstanding > 0.005 AND " + DUE + " < CAST(:end AS timestamptz) AT TIME ZONE 'UTC' ORDER BY p.name, pi.date, pi.invoice_number",
                map("end", end))) {
            Map<String, Object> party = byParty.computeIfAbsent((String) r.get("party_id"), k -> {
                Map<String, Object> m = map("partyId", k, "partyName", r.get("name"), "dueAmount", BigDecimal.ZERO, "invoices", new ArrayList<Map<String, Object>>());
                out.add(m);
                return m;
            });
            BigDecimal o = money(r.get("outstanding"));
            party.put("dueAmount", ((BigDecimal) party.get("dueAmount")).add(o));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> inv = (List<Map<String, Object>>) party.get("invoices");
            inv.add(map("id", r.get("id"), "invoiceNumber", r.get("invoice_number"), "date", r.get("d"), "dueDate", r.get("due"), "outstanding", o));
        }
        for (Map<String, Object> p : out) {
            String partyId = (String) p.get("partyId");
            p.put("totalOutstanding", openTotal(partyId));
            List<Map<String, Object>> bank = banks(partyId).stream().filter(b -> Boolean.TRUE.equals(b.get("isDefault"))).toList();
            p.put("bank", bank.isEmpty() ? null : bank.get(0));
        }
        return out;
    }

    BigDecimal openTotal(String partyId) {
        return money(jdbc.queryForObject("SELECT COALESCE(SUM(outstanding), 0) FROM purchase_invoices WHERE party_id = :p AND status IN " + OPEN,
                map("p", partyId), BigDecimal.class));
    }

    // ───────────────────────────── usulan ─────────────────────────────

    private static final String COLUMNS = "r.id, r.run_number AS \"runNumber\", to_char(r.payment_date, 'YYYY-MM-DD') AS \"paymentDate\", "
            + "to_char(r.due_until, 'YYYY-MM-DD') AS \"dueUntil\", r.account_id AS \"accountId\", a.account_number AS \"accountNumber\", a.name AS \"accountName\", "
            + "r.status, r.notes, cu.full_name AS \"createdByName\", r.created_by_id AS \"createdById\", au.full_name AS \"approvedByName\", "
            + "to_char(r.approved_at, 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"') AS \"approvedAt\", to_char(r.paid_at, 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"') AS \"paidAt\", "
            + "r.cancel_reason AS \"cancelReason\", (SELECT CAST(count(*) AS int) FROM payment_run_lines l WHERE l.run_id = r.id) AS \"lineCount\", "
            + "(SELECT COALESCE(SUM(l.amount), 0) FROM payment_run_lines l WHERE l.run_id = r.id) AS \"totalAmount\"";
    private static final String FROM = " FROM payment_runs r JOIN accounts a ON a.id = r.account_id LEFT JOIN users cu ON cu.id = r.created_by_id "
            + "LEFT JOIN users au ON au.id = r.approved_by_id";

    /** GET /payment-runs (?status). */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 25, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String status = ListQuery.str(query, "status");
        if (status != null) {
            where.append(" AND r.status = :status");
            p.put("status", status);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (r.run_number ILIKE :like OR EXISTS (SELECT 1 FROM payment_run_lines sl JOIN parties sp ON sp.id = sl.party_id "
                    + "WHERE sl.run_id = r.id AND sp.name ILIKE :like))");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where + " ORDER BY r.created_at DESC LIMIT :limit OFFSET :offset", p);
        rows.forEach(r -> r.put("totalAmount", money(r.get("totalAmount"))));
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** GET /payment-runs/:id — header & baris (dengan sisa tagihan pemasok saat ini dan nomor pembayaran yang dibuat). */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE r.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Usulan pembayaran tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        r.put("totalAmount", money(r.get("totalAmount")));
        List<Map<String, Object>> lines = jdbc.queryForList("SELECT l.id, l.party_id AS \"partyId\", p.name AS \"partyName\", l.amount, l.bank_name AS \"bankName\", "
                + "l.bank_code AS \"bankCode\", l.bank_account_number AS \"bankAccountNumber\", l.bank_account_name AS \"bankAccountName\", l.notes, "
                + "l.payment_id AS \"paymentId\", pay.payment_number AS \"paymentNumber\", pay.status AS \"paymentStatus\" FROM payment_run_lines l "
                + "JOIN parties p ON p.id = l.party_id LEFT JOIN payments pay ON pay.id = l.payment_id WHERE l.run_id = :id ORDER BY p.name", map("id", id));
        for (Map<String, Object> l : lines) {
            l.put("amount", money(l.get("amount")));
            l.put("openOutstanding", openTotal((String) l.get("partyId")));
        }
        r.put("lines", lines);
        return r;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LineInput(String partyId, BigDecimal amount, String notes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RunInput(String paymentDate, String dueUntil, String accountId, String notes, List<LineInput> lines) {
        public static RunInput parse(JsonNode raw) {
            RunInput b = bind(raw, RunInput.class);
            date(b.paymentDate(), "Tanggal bayar");
            date(b.dueUntil(), "Batas jatuh tempo");
            if (!has(b.accountId())) {
                throw ErpException.business("Akun kas/bank sumber wajib dipilih.");
            }
            if (b.lines() != null) {
                Set<String> seen = new HashSet<>();
                for (LineInput l : b.lines()) {
                    if (l == null || !has(l.partyId())) {
                        throw ErpException.business("Setiap baris wajib memilih pemasok.");
                    }
                    if (!seen.add(l.partyId())) {
                        throw ErpException.business("Pemasok yang sama muncul lebih dari sekali.");
                    }
                    if (l.amount() == null || l.amount().signum() <= 0) {
                        throw ErpException.business("Nilai bayar harus lebih dari 0.");
                    }
                }
            }
            return b;
        }
    }

    private void assertCashAccount(String accountId) {
        List<String> number = jdbc.queryForList("SELECT account_number FROM accounts WHERE id = :id", map("id", accountId), String.class);
        if (number.isEmpty() || !systemAccounts.isCashAccount(number.get(0))) {
            throw ErpException.business("Akun sumber harus akun kas/bank.");
        }
    }

    private void writeLines(String runId, List<LineInput> lines) {
        jdbc.update("DELETE FROM payment_run_lines WHERE run_id = :id", map("id", runId));
        for (LineInput l : lines) {
            BigDecimal open = openTotal(l.partyId());
            if (Money.round2(l.amount()).compareTo(open) > 0) {
                String name = jdbc.queryForList("SELECT name FROM parties WHERE id = :id", map("id", l.partyId()), String.class).stream().findFirst().orElse("Pemasok");
                throw ErpException.business(name + ": nilai bayar melebihi sisa tagihan terbuka (" + open.toPlainString() + ").");
            }
            Map<String, Object> bank = banks(l.partyId()).stream().filter(b -> Boolean.TRUE.equals(b.get("isDefault"))).findFirst().orElse(map());
            jdbc.update("INSERT INTO payment_run_lines (id, run_id, party_id, amount, bank_name, bank_code, bank_account_number, bank_account_name, notes) "
                    + "VALUES (:id, :r, :p, :a, :bn, :bc, :ban, :bname, :notes)", map("id", UUID.randomUUID().toString(), "r", runId, "p", l.partyId(),
                    "a", Money.round2(l.amount()), "bn", bank.get("bankName"), "bc", bank.get("bankCode"), "ban", bank.get("accountNumber"),
                    "bname", bank.get("accountName"), "notes", trimOrNull(l.notes())));
        }
    }

    /** POST /payment-runs — tanpa {@code lines}: semua kandidat dengan nilai = tagihan jatuh tempo. */
    @ErpTx
    public Map<String, Object> create(RunInput b, String userId) {
        assertCashAccount(b.accountId());
        List<LineInput> lines = b.lines();
        if (lines == null) {
            lines = new ArrayList<>();
            for (Map<String, Object> c : candidates(b.dueUntil())) {
                lines.add(new LineInput((String) c.get("partyId"), (BigDecimal) c.get("dueAmount"), null));
            }
        }
        if (lines.isEmpty()) {
            throw ErpException.business("Tidak ada tagihan pemasok yang jatuh tempo sampai tanggal itu.");
        }
        LocalDate pay = date(b.paymentDate(), "Tanggal bayar");
        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("UPB", ErpDates.utcStartOfDay(pay), "payment_runs", "run_number");
        jdbc.update("INSERT INTO payment_runs (id, run_number, payment_date, due_until, account_id, status, notes, created_by_id, created_at, updated_at) "
                + "VALUES (:id, :n, CAST(:pay AS date), CAST(:due AS date), :acc, 'Draft', :notes, :uid, " + NOW_UTC + ", " + NOW_UTC + ")",
                map("id", id, "n", number, "pay", pay.toString(), "due", date(b.dueUntil(), "Batas jatuh tempo").toString(), "acc", b.accountId(),
                        "notes", trimOrNull(b.notes()), "uid", userId));
        writeLines(id, lines);
        return get(id);
    }

    private Map<String, Object> lockHeader(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, status, created_by_id, run_number, account_id, to_char(payment_date, 'YYYY-MM-DD') AS pay "
                + "FROM payment_runs WHERE id = :id FOR UPDATE", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Usulan pembayaran tidak ditemukan.");
        }
        return rows.get(0);
    }

    /** PUT /payment-runs/:id — hanya Draft; baris diganti utuh (rekening diambil ulang dari rekening utama pemasok). */
    @ErpTx
    public Map<String, Object> update(String id, RunInput b) {
        Map<String, Object> h = lockHeader(id);
        if (!"Draft".equals(h.get("status"))) {
            throw ErpException.business("Hanya usulan berstatus Draf yang bisa diubah.");
        }
        assertCashAccount(b.accountId());
        if (b.lines() == null || b.lines().isEmpty()) {
            throw ErpException.business("Usulan pembayaran minimal punya satu pemasok.");
        }
        jdbc.update("UPDATE payment_runs SET payment_date = CAST(:pay AS date), due_until = CAST(:due AS date), account_id = :acc, notes = :notes, updated_at = "
                + NOW_UTC + " WHERE id = :id", map("id", id, "pay", date(b.paymentDate(), "Tanggal bayar").toString(),
                "due", date(b.dueUntil(), "Batas jatuh tempo").toString(), "acc", b.accountId(), "notes", trimOrNull(b.notes())));
        writeLines(id, b.lines());
        return get(id);
    }

    /** POST /payment-runs/:id/approve. */
    @ErpTx
    public Map<String, Object> approve(String id, String userId, boolean superAdmin) {
        Map<String, Object> h = lockHeader(id);
        if (!"Draft".equals(h.get("status"))) {
            throw ErpException.business("Hanya usulan berstatus Draf yang bisa disetujui.");
        }
        if (!superAdmin && userId.equals(h.get("created_by_id"))) {
            throw ErpException.business("Usulan pembayaran harus disetujui orang lain selain pembuatnya.");
        }
        List<String> noBank = jdbc.queryForList("SELECT p.name FROM payment_run_lines l JOIN parties p ON p.id = l.party_id WHERE l.run_id = :id "
                + "AND (l.bank_account_number IS NULL OR l.bank_account_number = '') ORDER BY p.name", map("id", id), String.class);
        if (!noBank.isEmpty()) {
            throw ErpException.business("Rekening bank belum diisi untuk: " + String.join(", ", noBank) + ". Lengkapi rekening pemasok lalu simpan ulang usulan.");
        }
        jdbc.update("UPDATE payment_runs SET status = 'Approved', approved_by_id = :uid, approved_at = " + NOW_UTC + ", updated_at = " + NOW_UTC + " WHERE id = :id",
                map("id", id, "uid", userId));
        return get(id);
    }

    /** POST /payment-runs/:id/reopen — Approved → Draft. */
    @ErpTx
    public Map<String, Object> reopen(String id) {
        Map<String, Object> h = lockHeader(id);
        if (!"Approved".equals(h.get("status"))) {
            throw ErpException.business("Hanya usulan yang sudah disetujui dan belum dibayar yang bisa dibuka kembali.");
        }
        jdbc.update("UPDATE payment_runs SET status = 'Draft', approved_by_id = NULL, approved_at = NULL, updated_at = " + NOW_UTC + " WHERE id = :id", map("id", id));
        return get(id);
    }

    /** POST /payment-runs/:id/pay — buat pembayaran (Pay) per baris lewat alur pembayaran biasa. */
    @ErpTx(timeout = 60)
    public Map<String, Object> pay(String id, String userId) {
        Map<String, Object> h = lockHeader(id);
        if (!"Approved".equals(h.get("status"))) {
            throw ErpException.business("Usulan harus disetujui sebelum diproses.");
        }
        String number = (String) h.get("run_number");
        for (Map<String, Object> l : jdbc.queryForList("SELECT l.id, l.party_id, l.amount, p.name FROM payment_run_lines l JOIN parties p ON p.id = l.party_id "
                + "WHERE l.run_id = :id ORDER BY p.name", map("id", id))) {
            BigDecimal amount = money(l.get("amount"));
            BigDecimal open = openTotal((String) l.get("party_id"));
            if (amount.compareTo(open) > 0) {
                throw ErpException.business(l.get("name") + ": sisa tagihan tinggal " + open.toPlainString() + ", lebih kecil dari nilai usulan. "
                        + "Buka kembali usulan dan sesuaikan nilainya.");
            }
            ErpPaymentSubmitService.Submitted s = payments.submit(new CashBankRequests.CreatePayment((String) h.get("pay"), (String) l.get("party_id"), amount,
                    PaymentType.Pay, (String) h.get("account_id"), null, number, "Usulan pembayaran " + number, false, null, null), userId);
            String paymentId = s.payment().path("id").asText();
            em.flush();
            jdbc.update("UPDATE payment_run_lines SET payment_id = :pay WHERE id = :id", map("pay", paymentId, "id", l.get("id")));
        }
        jdbc.update("UPDATE payment_runs SET status = 'Paid', paid_by_id = :uid, paid_at = " + NOW_UTC + ", updated_at = " + NOW_UTC + " WHERE id = :id",
                map("id", id, "uid", userId));
        log.info("Payment run {} diproses oleh {}", number, userId);
        return get(id);
    }

    /** POST /payment-runs/:id/cancel. */
    @ErpTx
    public Map<String, Object> cancel(String id, String reason) {
        Map<String, Object> h = lockHeader(id);
        if (!"Draft".equals(h.get("status")) && !"Approved".equals(h.get("status"))) {
            throw ErpException.business("Usulan yang sudah dibayar tidak bisa dibatalkan; batalkan pembayarannya satu per satu bila perlu.");
        }
        if (!has(reason) || reason.trim().length() < 3) {
            throw ErpException.business("Alasan pembatalan wajib diisi.");
        }
        jdbc.update("UPDATE payment_runs SET status = 'Cancelled', cancel_reason = :r, cancelled_at = " + NOW_UTC + ", updated_at = " + NOW_UTC + " WHERE id = :id",
                map("r", reason.trim(), "id", id));
        return get(id);
    }

    private static String csv(Object v) {
        String s = v == null ? "" : String.valueOf(v);
        return s.contains(",") || s.contains("\"") || s.contains("\n") ? "\"" + s.replace("\"", "\"\"") + "\"" : s;
    }

    /** GET /payment-runs/:id/bank-file — CSV transfer massal (Approved/Paid). */
    @ErpTx(readOnly = true)
    public String bankFile(String id) {
        Map<String, Object> r = get(id);
        if (!"Approved".equals(r.get("status")) && !"Paid".equals(r.get("status"))) {
            throw ErpException.business("File bank hanya untuk usulan yang sudah disetujui.");
        }
        StringBuilder sb = new StringBuilder("No,Nama Bank,Kode Bank,No Rekening,Nama Pemilik Rekening,Jumlah,Berita,Pemasok\r\n");
        int no = 1;
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = (List<Map<String, Object>>) r.get("lines");
        for (Map<String, Object> l : lines) {
            sb.append(no++).append(',').append(csv(l.get("bankName"))).append(',').append(csv(l.get("bankCode"))).append(',')
                    .append(csv(l.get("bankAccountNumber"))).append(',').append(csv(l.get("bankAccountName"))).append(',')
                    .append(((BigDecimal) l.get("amount")).toPlainString()).append(',').append(csv(r.get("runNumber"))).append(',')
                    .append(csv(l.get("partyName"))).append("\r\n");
        }
        return sb.toString();
    }
}
