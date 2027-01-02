package id.neravoxa.erp.project;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.entity.SalesInvoice;
import id.neravoxa.erp.sales.ErpSalesInvoiceSubmitService;
import id.neravoxa.erp.sales.SalesInvoiceRequests;
import id.neravoxa.erp.sales.SalesItemRequest;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.project.ProjectSql.NOW_UTC;
import static id.neravoxa.erp.project.ProjectSql.day;
import static id.neravoxa.erp.project.ProjectSql.iso;
import static id.neravoxa.erp.project.ProjectSql.money;
import static id.neravoxa.erp.project.ProjectSql.num;
import static id.neravoxa.erp.project.ProjectSql.p;
import static id.neravoxa.erp.project.ProjectSql.parseDay;
import static id.neravoxa.erp.project.ProjectSql.required;
import static id.neravoxa.erp.project.ProjectSql.rupiah;
import static id.neravoxa.erp.project.ProjectSql.text;

/**
 * Rencana penagihan proyek (termin) → invoice penjualan.
 *
 * <pre>
 *   Termin   : nama, rencana tanggal, nilai (sebelum PPN), aktivitas opsional. Bisa diubah/dihapus selama belum ditagih
 *              (atau invoice-nya sudah dibatalkan).
 *   Tagih    : kapabilitas project.manage + hak ubah Invoice Penjualan; proyek Active/Completed dengan pelanggan. Invoice
 *              penjualan satu baris jasa ke akun pendapatan proyek (PPN/PPh/termin proyek); baris pendapatannya otomatis
 *              ditandai ke proyek (+ aktivitas termin). Total termin tertagih tidak boleh melebihi nilai kontrak (bila diisi).
 *   Status   : Planned (belum ditagih) / Invoiced / InvoiceCancelled (invoice dibatalkan di modul penjualan → bisa ditagih ulang).
 * </pre>
 */
@Service
public class ErpProjectBillingService {

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpProjectService projects;
    private final ErpProjectLedgerService ledger;
    private final ErpSalesInvoiceSubmitService salesInvoices;

    public ErpProjectBillingService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpProjectService projects,
                                    ErpProjectLedgerService ledger, ErpSalesInvoiceSubmitService salesInvoices) {
        this.jdbc = jdbc;
        this.projects = projects;
        this.ledger = ledger;
        this.salesInvoices = salesInvoices;
    }

    /** Termin proyek dengan status turunan dan invoice-nya. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> list(String projectId) {
        LocalDate today = ProjectSql.today();
        String status = jdbc.queryForObject("SELECT status FROM projects WHERE id = :id", p("id", projectId), String.class);
        return jdbc.queryForList("SELECT m.id, m.seq, m.name, " + day("m.planned_date") + " AS planned_date, m.amount, m.notes, m.activity_id, "
                + "pa.code AS activity_code, pa.name AS activity_name, m.sales_invoice_id, si.invoice_number, si.status AS invoice_status, si.grand_total, "
                + "si.outstanding, " + iso("m.invoiced_at") + " AS invoiced_at, coalesce(u.full_name, u.username) AS invoiced_by FROM project_milestones m "
                + "LEFT JOIN project_activities pa ON pa.id = m.activity_id LEFT JOIN sales_invoices si ON si.id = m.sales_invoice_id "
                + "LEFT JOIN users u ON u.id = m.invoiced_by_id WHERE m.project_id = :p ORDER BY m.planned_date, m.seq", p("p", projectId)).stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            String st = r.get("sales_invoice_id") == null ? "Planned" : "Cancelled".equals(r.get("invoice_status")) ? "InvoiceCancelled" : "Invoiced";
            m.put("id", r.get("id"));
            m.put("seq", r.get("seq"));
            m.put("name", r.get("name"));
            m.put("plannedDate", r.get("planned_date"));
            m.put("amount", money(r.get("amount")));
            m.put("notes", r.get("notes"));
            m.put("activityId", r.get("activity_id"));
            m.put("activityCode", r.get("activity_code"));
            m.put("activityName", r.get("activity_name"));
            m.put("status", st);
            m.put("overdue", !"Invoiced".equals(st) && "Active".equals(status) && parseDay(r.get("planned_date")).isBefore(today));
            m.put("salesInvoiceId", r.get("sales_invoice_id"));
            m.put("invoiceNumber", r.get("invoice_number"));
            m.put("invoiceStatus", r.get("invoice_status"));
            m.put("invoiceTotal", r.get("grand_total") == null ? null : money(r.get("grand_total")));
            m.put("invoiceOutstanding", r.get("outstanding") == null ? null : money(r.get("outstanding")));
            m.put("invoicedAt", r.get("invoiced_at"));
            m.put("invoicedByName", r.get("invoiced_by"));
            return m;
        }).toList();
    }

    private record MilestoneInput(String name, LocalDate plannedDate, BigDecimal amount, String activityId, String notes) {
    }

    private MilestoneInput input(String projectId, JsonNode b) {
        String name = required(b, "name", 200, "Nama termin", "Nama termin wajib diisi.");
        LocalDate d = ProjectSql.date(b, "plannedDate", "Rencana tanggal");
        if (d == null) {
            throw ErpException.business("Rencana tanggal termin wajib diisi.");
        }
        BigDecimal amount = ProjectSql.number(b, "amount", "Nilai termin");
        if (amount == null || amount.compareTo(new BigDecimal("0.005")) < 0) {
            throw ErpException.business("Nilai termin harus lebih dari 0.");
        }
        String activityId = text(b, "activityId", 64, "Aktivitas");
        ledger.assertActivity(projectId, activityId);
        return new MilestoneInput(name, d, Money.round2(amount), activityId, text(b, "notes", 500, "Catatan"));
    }

    private Map<String, Object> lockMilestone(String projectId, String milestoneId) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT m.id, m.name, m.amount, m.activity_id, m.sales_invoice_id, si.status AS invoice_status, "
                + "si.invoice_number FROM project_milestones m LEFT JOIN sales_invoices si ON si.id = m.sales_invoice_id WHERE m.id = :id "
                + "AND m.project_id = :p FOR UPDATE OF m", p("id", milestoneId, "p", projectId));
        if (r.isEmpty()) {
            throw ErpException.notFound("Termin tidak ditemukan.");
        }
        return r.get(0);
    }

    private static boolean invoiced(Map<String, Object> m) {
        return m.get("sales_invoice_id") != null && !"Cancelled".equals(m.get("invoice_status"));
    }

    private static void assertOpen(Map<String, Object> project) {
        if ("Closed".equals(project.get("status")) || "Cancelled".equals(project.get("status"))) {
            throw ErpException.business("Proyek yang sudah ditutup atau dibatalkan tidak bisa diubah.");
        }
    }

    @ErpTx
    public List<Map<String, Object>> create(String projectId, JsonNode body) {
        assertOpen(projects.lock(projectId));
        MilestoneInput in = input(projectId, body);
        Integer seq = jdbc.queryForObject("SELECT COALESCE(MAX(seq), 0) + 1 FROM project_milestones WHERE project_id = :p", p("p", projectId), Integer.class);
        jdbc.update("INSERT INTO project_milestones (id, project_id, activity_id, seq, name, planned_date, amount, notes, created_at) VALUES (:id, :p, :a, "
                + ":seq, :name, CAST(:d AS date), :amount, :notes, " + NOW_UTC + ")", p("id", UUID.randomUUID().toString(), "p", projectId,
                "a", in.activityId(), "seq", seq, "name", in.name(), "d", in.plannedDate().toString(), "amount", in.amount(), "notes", in.notes()));
        return list(projectId);
    }

    @ErpTx
    public List<Map<String, Object>> update(String projectId, String milestoneId, JsonNode body) {
        assertOpen(projects.lock(projectId));
        Map<String, Object> m = lockMilestone(projectId, milestoneId);
        if (invoiced(m)) {
            throw ErpException.business("Termin " + m.get("name") + " sudah ditagih (" + m.get("invoice_number") + "); batalkan invoice-nya dulu untuk mengubah.");
        }
        MilestoneInput in = input(projectId, body);
        jdbc.update("UPDATE project_milestones SET name = :name, planned_date = CAST(:d AS date), amount = :amount, activity_id = :a, notes = :notes "
                + "WHERE id = :id", p("name", in.name(), "d", in.plannedDate().toString(), "amount", in.amount(), "a", in.activityId(), "notes", in.notes(),
                "id", milestoneId));
        return list(projectId);
    }

    @ErpTx
    public List<Map<String, Object>> delete(String projectId, String milestoneId) {
        assertOpen(projects.lock(projectId));
        Map<String, Object> m = lockMilestone(projectId, milestoneId);
        if (invoiced(m)) {
            throw ErpException.business("Termin " + m.get("name") + " sudah ditagih (" + m.get("invoice_number") + "); tidak bisa dihapus.");
        }
        jdbc.update("DELETE FROM project_milestones WHERE id = :id", p("id", milestoneId));
        return list(projectId);
    }

    /**
     * POST /projects/{id}/milestones/{mid}/invoice — body {@code { date }}: buat invoice penjualan termin (pemanggil sudah
     * memeriksa kapabilitas & hak Invoice Penjualan).
     */
    @ErpTx
    public Map<String, Object> invoice(String projectId, String milestoneId, JsonNode body, String userId) {
        Map<String, Object> pr = projects.lock(projectId);
        if (!List.of("Active", "Completed").contains(String.valueOf(pr.get("status")))) {
            throw ErpException.business("Termin hanya bisa ditagih saat proyek aktif atau selesai.");
        }
        if (pr.get("customer_id") == null) {
            throw ErpException.business("Pilih pelanggan proyek sebelum menagih termin.");
        }
        Map<String, Object> m = lockMilestone(projectId, milestoneId);
        if (invoiced(m)) {
            throw ErpException.business("Termin " + m.get("name") + " sudah ditagih (" + m.get("invoice_number") + ").");
        }
        LocalDate date = ProjectSql.date(body, "date", "Tanggal invoice");
        if (date == null) {
            throw ErpException.business("Tanggal invoice wajib diisi.");
        }
        BigDecimal amount = money(m.get("amount"));
        BigDecimal contractValue = money(pr.get("contract_value"));
        if (contractValue.signum() > 0) {
            BigDecimal billed = money(jdbc.queryForObject("SELECT COALESCE(SUM(m.amount), 0) FROM project_milestones m JOIN sales_invoices si "
                    + "ON si.id = m.sales_invoice_id WHERE m.project_id = :p AND si.status <> 'Cancelled'", p("p", projectId), BigDecimal.class));
            if (billed.add(amount).subtract(contractValue).compareTo(new BigDecimal("0.005")) > 0) {
                throw ErpException.business("Total termin yang ditagih melebihi nilai kontrak proyek " + rupiah(contractValue) + " (sudah ditagih "
                        + rupiah(billed) + "); ubah nilai kontrak dulu.");
            }
        }
        Integer term = pr.get("payment_term_days") == null ? null : ((Number) pr.get("payment_term_days")).intValue();
        String no = (String) pr.get("project_number");
        SalesItemRequest line = new SalesItemRequest(m.get("name") + " — proyek " + no, "service", null, null, null,
                (String) pr.get("revenue_account_id"), BigDecimal.ONE, "ls", amount, BigDecimal.ZERO, num(pr.get("tax_pct")), num(pr.get("pph_pct")),
                text(body, "description", 500, "Keterangan"), null, null, null, null, null);
        SalesInvoiceRequests.Create req = new SalesInvoiceRequests.Create(date.toString(), (String) pr.get("customer_id"), List.of(line),
                term == null ? null : date.plusDays(term).toString(), "Termin proyek " + no + ": " + m.get("name"), no.length() > 100 ? no.substring(0, 100) : no,
                null, null, null, null, null, null, null);
        SalesInvoice si = salesInvoices.submitInTx(req, userId);
        ledger.tagJournal("JV-" + si.getInvoiceNumber(), projectId, (String) m.get("activity_id"), null, null, List.of("REVENUE"), userId);
        jdbc.update("UPDATE project_milestones SET sales_invoice_id = :si, invoiced_at = " + NOW_UTC + ", invoiced_by_id = :u WHERE id = :id",
                p("si", si.getId(), "u", userId, "id", milestoneId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("milestoneId", milestoneId);
        out.put("salesInvoiceId", si.getId());
        out.put("invoiceNumber", si.getInvoiceNumber());
        out.put("grandTotal", money(si.getGrandTotal()));
        return out;
    }
}
