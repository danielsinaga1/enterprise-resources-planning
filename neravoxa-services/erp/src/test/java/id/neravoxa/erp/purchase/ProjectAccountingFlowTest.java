package id.neravoxa.erp.purchase;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.security.ErpPermissionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Akuntansi proyek (30_project_accounting.sql): WBS & anggaran, penandaan baris jurnal (massal, aturan kategori, dokumen),
 * termin → invoice penjualan, subkontrak proyek (sertifikat → biaya Subcontract, sisa BOQ = terikat), metrik EAC/POC/EV,
 * status (aktif, selesai, tutup, batal, hapus), dan hak akses.
 */
class ProjectAccountingFlowTest extends PurchaseTestSupport {

    private static final String PJ = "/api/erp/projects";
    private static final String KC = "/api/erp/purchase-contracts";
    private static final String PI = "/api/erp/purchase/invoices";

    @Autowired
    ErpPermissionService permissions;

    private static String plus(int days) {
        return LocalDate.now(ZoneOffset.UTC).plusDays(days).toString();
    }

    private static Map<String, Object> with(Map<String, Object> base, Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>(base);
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static JsonNode find(JsonNode arr, String field, String value) {
        for (JsonNode n : arr) {
            if (value.equals(n.path(field).asText())) {
                return n;
            }
        }
        throw new AssertionError(field + "=" + value + " tidak ada di " + arr);
    }

    private void expect(String message, MockHttpServletRequestBuilder req) throws Exception {
        Result r = call(req);
        assertEquals(400, r.status(), String.valueOf(r.body()));
        assertEquals(message, r.error());
    }

    private String account(String number, String name, String type, String parent) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounts (id, name, account_number, account_type, root_type, is_group, is_active, balance, currency, parent_id, "
                + "created_at, updated_at) VALUES (?, ?, ?, ?, ?, false, true, 0, 'IDR', (SELECT id FROM accounts WHERE account_number = ?), now(), now())",
                id, name, number, type, type, parent);
        return id;
    }

    private String customer(String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO parties (id, name, party_type) VALUES (?, ?, 'Customer')", id, name);
        return id;
    }

    /** Invoice pembelian jasa langsung ke akun beban (baris jurnal biaya untuk ditandai). */
    private String expenseInvoice(String sup, String accountId, int amount) throws Exception {
        JsonNode pi = ok(post(PI, map("date", today(), "partyId", sup, "items", List.of(map("itemName", "Biaya " + amount, "itemType", "service",
                "quantity", 1, "rate", amount, "accountId", accountId)))));
        return pi.get("invoiceNumber").asText();
    }

    private String lineId(String invoiceNumber, String accountId) throws Exception {
        JsonNode lines = ok(get(PJ + "/lines?status=all&search=" + invoiceNumber));
        return find(lines.get("data"), "accountId", accountId).get("id").asText();
    }

    private String customRole(Map<String, String> modules) {
        String key = "TEST_PRJ_" + uid();
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO roles (id, key, name, is_system, is_super_admin, is_active, created_at, updated_at) "
                + "VALUES (?, ?, ?, false, false, true, now(), now())", id, key, key);
        modules.forEach((module, action) -> jdbc.update(
                "INSERT INTO role_permissions (id, role_id, module, can_view, can_edit) VALUES (?, ?, ?, true, ?)",
                UUID.randomUUID().toString(), id, module, "edit".equals(action)));
        permissions.invalidate();
        return key;
    }

    @Test
    void project_plan_tagging_billing_subcontract_metrics_and_close() throws Exception {
        asAdmin();
        String u = uid();
        String cust = customer("PT Pemilik Gedung " + u);
        String sup = supplier("CV Pemasok Proyek " + u);
        String revenue = account("4.P" + u, "Pendapatan Proyek " + u, "REVENUE", "4");
        String labor = account("6.PL" + u, "Upah Proyek " + u, "EXPENSE", "6");
        String material = account("6.PM" + u, "Bahan Proyek " + u, "EXPENSE", "6");
        Map<String, Object> body = map("name", "Gudang Beku " + u, "customerId", cust, "startDate", plus(-30), "endDate", plus(90),
                "contractValue", 100000000, "revenueAccountId", revenue, "taxPct", 11, "paymentTermDays", 30,
                "activities", List.of(
                        map("code", "1", "name", "Pekerjaan tanah", "budget", map("Labor", 10000000, "Equipment", 5000000)),
                        map("code", "2", "name", "Struktur", "budget", map("Material", 40000000, "Subcontract", 20000000))));

        // ── Validasi ──
        expect("Nama proyek wajib diisi.", post(PJ, with(body, "name", " ")));
        expect("Tanggal selesai tidak boleh sebelum tanggal mulai.", post(PJ, with(body, "endDate", plus(-31))));
        expect("Mitra yang dipilih bukan pelanggan.", post(PJ, with(body, "customerId", sup)));
        expect("Akun pendapatan proyek harus akun pendapatan yang bukan grup.", post(PJ, with(body, "revenueAccountId", labor)));
        expect("Kode aktivitas 1 dipakai dua kali.", post(PJ, with(body, "activities", List.of(map("code", "1", "name", "A"), map("code", "1", "name", "B")))));
        expect("Aktivitas 1: anggaran tidak boleh negatif.", post(PJ, with(body, "activities", List.of(map("code", "1", "name", "A",
                "budget", map("Labor", -1))))));
        expect("Aktivitas 1: kategori anggaran Bensin tidak dikenal.", post(PJ, with(body, "activities", List.of(map("code", "1", "name", "A",
                "budget", map("Bensin", 1))))));

        // ── Buat & aktifkan ──
        Result created = call(post(PJ, body));
        assertEquals(201, created.status(), String.valueOf(created.body()));
        JsonNode p = created.data();
        String id = p.get("id").asText();
        String no = p.get("projectNumber").asText();
        assertTrue(no.startsWith("PRJ-"), no);
        assertEquals("Planned", p.get("status").asText());
        assertMoney("75000000", p.get("budgetCost").asText());
        String a1 = find(p.get("activities"), "code", "1").get("id").asText();
        String a2 = find(p.get("activities"), "code", "2").get("id").asText();
        expect("Progres hanya bisa diperbarui saat proyek aktif.", put(PJ + "/" + id + "/progress", map("activities", List.of(map("id", a1, "progressPct", 10)))));
        p = ok(post(PJ + "/" + id + "/activate", map()));
        assertEquals("Active", p.get("status").asText());
        expect("Hanya proyek berstatus Rencana yang bisa diaktifkan.", post(PJ + "/" + id + "/activate", map()));

        // ── Penandaan baris jurnal ──
        String pi1 = expenseInvoice(sup, labor, 3000000);
        String l1 = lineId(pi1, labor);
        JsonNode untagged = ok(get(PJ + "/lines?search=" + pi1));
        assertEquals(1, untagged.get("total").asInt(), "hanya baris beban yang belum bertanda (bukan hutang)");
        Map<String, Object> assign = map("lineIds", List.of(l1), "projectId", id, "activityId", a1, "category", "Labor");
        expect("Aktivitas tidak termasuk proyek ini.", post(PJ + "/lines/assign", with(assign, "activityId", UUID.randomUUID().toString())));
        expect("Kategori biaya tidak dikenal.", post(PJ + "/lines/assign", with(assign, "category", "Bensin")));
        String apLine = jdbc.queryForObject("SELECT l.id FROM journal_entry_accounts l JOIN journal_entries j ON j.id = l.journal_entry_id "
                + "JOIN accounts a ON a.id = l.account_id WHERE j.entry_number = ? AND a.account_number = '2.1.1'", String.class, "JV-" + pi1);
        expect("Proyek hanya untuk baris akun pendapatan atau beban.", post(PJ + "/lines/assign", with(assign, "lineIds", List.of(apLine))));
        assertEquals(1, ok(post(PJ + "/lines/assign", assign)).get("updated").asInt());

        // Aturan kategori akun dipakai bila kategori tidak dipilih.
        expect("Kategori biaya proyek hanya untuk akun beban atau aset.", put(PJ + "/category-rules/" + revenue, map("category", "Material")));
        ok(put(PJ + "/category-rules/" + material, map("category", "Material")));
        String pi2 = expenseInvoice(sup, material, 8000000);
        ok(post(PJ + "/lines/assign", map("lineIds", List.of(lineId(pi2, material)), "projectId", id, "activityId", a2)));
        JsonNode tagged = ok(get(PJ + "/lines?projectId=" + id));
        assertEquals(2, tagged.get("total").asInt());
        assertMoney("11000000", tagged.get("totalCost").asText());
        assertEquals("Material", find(tagged.get("data"), "accountId", material).get("category").asText());
        assertEquals("Bulk", find(tagged.get("data"), "accountId", material).get("source").asText());

        // ── Progres fisik (tertimbang anggaran) ──
        expect("Progres 1 harus 0 sampai 100 persen.", put(PJ + "/" + id + "/progress", map("activities", List.of(map("id", a1, "progressPct", 120)))));
        p = ok(put(PJ + "/" + id + "/progress", map("activities", List.of(map("id", a1, "progressPct", 50), map("id", a2, "progressPct", 10)))));
        assertMoney("18", p.get("progressPct").asText());
        assertFalse(find(p.get("activities"), "id", a1).get("progressUpdatedByName").isNull());

        // ── Termin → invoice penjualan ──
        String ms = PJ + "/" + id + "/milestones";
        expect("Nilai termin harus lebih dari 0.", post(ms, map("name", "X", "plannedDate", plus(0), "amount", 0)));
        JsonNode milestones = call(post(ms, map("name", "Uang muka 20%", "plannedDate", plus(-1), "amount", 20000000))).data();
        milestones = call(post(ms, map("name", "Termin struktur", "plannedDate", plus(30), "amount", 30000000, "activityId", a2))).data();
        assertEquals(2, milestones.size());
        String m1 = find(milestones, "name", "Uang muka 20%").get("id").asText();
        assertTrue(find(milestones, "name", "Uang muka 20%").get("overdue").asBoolean());
        Result inv = call(post(ms + "/" + m1 + "/invoice", map("date", today())));
        assertEquals(201, inv.status(), String.valueOf(inv.body()));
        String siId = inv.data().get("salesInvoiceId").asText();
        String siNo = inv.data().get("invoiceNumber").asText();
        assertMoney("22200000", inv.data().get("grandTotal").asText());
        assertMoney("20000000", jeSum("JV-" + siNo, "4.P" + u, "credit"));
        expect("Termin Uang muka 20% sudah ditagih (" + siNo + ").", post(ms + "/" + m1 + "/invoice", map("date", today())));
        expect("Termin Uang muka 20% sudah ditagih (" + siNo + "); batalkan invoice-nya dulu untuk mengubah.",
                put(ms + "/" + m1, map("name", "X", "plannedDate", plus(0), "amount", 1)));
        JsonNode big = call(post(ms, map("name", "Termin besar", "plannedDate", plus(60), "amount", 90000000))).data();
        expect("Total termin yang ditagih melebihi nilai kontrak proyek Rp 100.000.000 (sudah ditagih Rp 20.000.000); ubah nilai kontrak dulu.",
                post(ms + "/" + find(big, "name", "Termin besar").get("id").asText() + "/invoice", map("date", today())));
        ok(delete(ms + "/" + find(big, "name", "Termin besar").get("id").asText()));

        // ── Subkontrak proyek: sertifikat → biaya Subcontract; sisa BOQ = terikat ──
        String subExp = account("6.PS" + u, "Subkon Proyek " + u, "EXPENSE", "6");
        JsonNode k = ok(post(KC, map("kind", "Work", "partyId", sup, "title", "Subkon struktur " + u, "startDate", plus(-30), "endDate", plus(90),
                "expenseAccountId", subExp, "projectId", id, "projectActivityId", a2,
                "lines", List.of(map("description", "Bekisting", "unit", "m2", "quantity", 300, "rate", 100000)))));
        assertEquals(no, k.get("projectNumber").asText());
        assertEquals("2", k.get("projectActivityCode").asText());
        String kid = k.get("id").asText();
        ok(post(KC + "/" + kid + "/activate", map()));
        JsonNode cert = ok(post(KC + "/" + kid + "/certificates", map("certDate", today(), "lines", List.of(map("contractLineId",
                k.get("lines").get(0).get("id").asText(), "qtyToDate", 100)))));
        ok(post(KC + "/" + kid + "/certificates/" + cert.get("id").asText() + "/certify", map()));

        p = ok(get(PJ + "/" + id));
        assertMoney("21000000", p.get("actualCost").asText());
        assertMoney("20000000", p.get("committedCost").asText());
        assertMoney("75000000", p.get("eac").asText());
        assertMoney("28", p.get("costPct").asText());
        assertMoney("28", p.get("pocPct").asText());
        assertMoney("28000000", p.get("earnedRevenue").asText());
        assertMoney("20000000", p.get("billed").asText());
        assertMoney("-8000000", p.get("overUnderBilling").asText());
        assertMoney("25000000", p.get("forecastMargin").asText());
        JsonNode act2 = find(p.get("activities"), "id", a2);
        assertMoney("8000000", act2.get("actual").get("Material").asText());
        assertMoney("10000000", act2.get("actual").get("Subcontract").asText());
        assertMoney("20000000", act2.get("committed").asText());
        assertMoney("3000000", find(p.get("activities"), "id", a1).get("actual").get("Labor").asText());
        assertEquals(1, p.get("contracts").size());
        assertEquals("Invoiced", find(p.get("milestones"), "id", m1).get("status").asText());
        assertTrue(p.get("canInvoice").asBoolean());

        // Aktivitas yang sudah dipakai tidak bisa dihapus dari rencana.
        expect("Aktivitas 2 sudah dipakai baris jurnal, termin, atau subkontrak; tidak bisa dihapus.", put(PJ + "/" + id + "/plan",
                map("activities", List.of(map("id", a1, "code", "1", "name", "Pekerjaan tanah", "budget", map("Labor", 10000000))))));
        p = ok(put(PJ + "/" + id + "/plan", map("activities", List.of(
                map("id", a1, "code", "1", "name", "Pekerjaan tanah", "budget", map("Labor", 12000000, "Equipment", 5000000)),
                map("id", a2, "code", "2", "name", "Struktur", "budget", map("Material", 40000000, "Subcontract", 30000000)),
                map("code", "3", "name", "Finishing", "budget", map("Material", 8000000))))));
        assertMoney("95000000", p.get("budgetCost").asText());
        assertEquals(3, p.get("activities").size());

        // Invoice termin dibatalkan di penjualan → termin bisa ditagih ulang, pendapatan turun.
        ok(post("/api/erp/sales/invoices/" + siId + "/cancel", map()));
        p = ok(get(PJ + "/" + id));
        assertMoney("0", p.get("billed").asText());
        assertEquals("InvoiceCancelled", find(p.get("milestones"), "id", m1).get("status").asText());

        // ── Selesai → tutup (setelah kontrak ditutup); tanda terkunci ──
        expect("Hanya proyek yang sudah selesai yang bisa ditutup.", post(PJ + "/" + id + "/close", map()));
        ok(post(PJ + "/" + id + "/complete", map()));
        ok(post(PJ + "/" + id + "/reopen", map()));
        ok(post(PJ + "/" + id + "/complete", map()));
        expect("Masih ada kontrak terbuka untuk proyek ini (" + k.get("contractNumber").asText() + "); tutup atau akhiri dulu.",
                post(PJ + "/" + id + "/close", map()));
        ok(post(KC + "/" + kid + "/close", map()));
        p = ok(post(PJ + "/" + id + "/close", map()));
        assertEquals("Closed", p.get("status").asText());
        expect("Proyek " + no + " sudah ditutup; baris jurnal tidak bisa ditandai ke proyek ini.",
                post(PJ + "/lines/assign", map("lineIds", List.of(lineId(expenseInvoice(sup, labor, 1000), labor)), "projectId", id)));
        expect("Baris jurnal sudah ditandai ke proyek " + no + " yang sudah ditutup; tandanya tidak bisa diubah.",
                post(PJ + "/lines/assign", map("lineIds", List.of(l1), "projectId", null)));
        expect("Proyek yang sudah ditutup atau dibatalkan tidak bisa diubah.", put(PJ + "/" + id, body));

        // ── Daftar & opsi ──
        JsonNode list = ok(get(PJ + "?search=" + u));
        assertEquals(1, list.get("total").asInt());
        assertEquals("Closed", list.get("data").get(0).get("status").asText());
        assertEquals(0, ok(get(PJ + "?status=Open&search=" + u)).get("total").asInt());
        expect("Status proyek tidak dikenal.", get(PJ + "?status=Kapan"));
        assertFalse(ok(get(PJ + "/options")).toString().contains(id));
    }

    @Test
    void manual_journal_invoice_project_and_committed_with_vat() throws Exception {
        asAdmin();
        String u = uid();
        String sup = supplier("CV Proyek Kas " + u);
        String cash = account("1.PK" + u, "Kas Proyek " + u, "ASSET", "1");
        String labor = account("6.PJ" + u, "Upah Lapangan " + u, "EXPENSE", "6");
        String site = account("6.PX" + u, "Biaya Lokasi " + u, "EXPENSE", "6");
        JsonNode p = ok(post(PJ, map("name", "Jembatan " + u, "startDate", plus(-10), "endDate", plus(60),
                "activities", List.of(map("code", "A", "name", "Pondasi", "budget", map("Labor", 5000000))))));
        String id = p.get("id").asText();
        String a = p.get("activities").get(0).get("id").asText();
        ok(post(PJ + "/" + id + "/activate", map()));

        // Jurnal umum: proyek per baris (hanya baris beban/pendapatan).
        Map<String, Object> journal = map("date", today(), "narration", "Upah harian " + u, "items", List.of(
                map("accountId", labor, "debit", 750000, "credit", 0, "projectId", id, "projectActivityId", a),
                map("accountId", cash, "debit", 0, "credit", 750000)));
        expect("Proyek hanya untuk baris akun pendapatan atau beban.", post("/api/erp/journals", map("date", today(), "narration", "X", "items", List.of(
                map("accountId", labor, "debit", 1, "credit", 0),
                map("accountId", cash, "debit", 0, "credit", 1, "projectId", id)))));
        ok(post("/api/erp/journals", journal));
        JsonNode lines = ok(get(PJ + "/lines?projectId=" + id));
        assertEquals(1, lines.get("total").asInt());
        assertEquals("Manual", lines.get("data").get(0).get("source").asText());
        assertEquals("Other", lines.get("data").get(0).get("category").asText());

        // Invoice pembelian dengan proyek di header: baris beban otomatis bertanda (sumber dokumen), hutang tidak.
        expect("Pilih proyek untuk aktivitas proyek.", post(PI, map("date", today(), "partyId", sup, "projectActivityId", a,
                "items", List.of(map("itemName", "Sewa genset", "itemType", "service", "quantity", 1, "rate", 2000000, "accountId", site)))));
        ok(post(PI, map("date", today(), "partyId", sup, "projectId", id, "projectActivityId", a,
                "items", List.of(map("itemName", "Sewa genset", "itemType", "service", "quantity", 1, "rate", 2000000, "accountId", site)))));
        lines = ok(get(PJ + "/lines?projectId=" + id));
        assertEquals(2, lines.get("total").asInt());
        assertMoney("2750000", lines.get("totalCost").asText());
        assertEquals("Document", find(lines.get("data"), "accountId", site).get("source").asText());
        assertEquals(a, find(lines.get("data"), "accountId", site).get("activityId").asText());

        // Biaya terikat subkontrak tanpa mode PKP: sisa BOQ × (1 + (PPN − PPh)%).
        String subExp = account("6.PZ" + u, "Subkon Jembatan " + u, "EXPENSE", "6");
        JsonNode k = ok(post(KC, map("kind", "Work", "partyId", sup, "title", "Subkon pondasi " + u, "startDate", plus(-10), "endDate", plus(60),
                "expenseAccountId", subExp, "taxPct", 11, "pphPct", 2, "projectId", id, "projectActivityId", a,
                "lines", List.of(map("description", "Bor pile", "unit", "m", "quantity", 100, "rate", 100000)))));
        ok(post(KC + "/" + k.get("id").asText() + "/activate", map()));
        p = ok(get(PJ + "/" + id));
        assertMoney("10900000", p.get("committedCost").asText());
        assertMoney("10900000", p.get("contracts").get(0).get("committed").asText());
    }

    @Test
    void planned_project_cancel_delete_and_permissions() throws Exception {
        asAdmin();
        String u = uid();
        Map<String, Object> body = map("name", "Renovasi kantor " + u, "startDate", plus(0), "endDate", plus(30));
        JsonNode p = ok(post(PJ, body));
        String id = p.get("id").asText();
        assertNull(p.get("costPct").textValue());
        expect("Susun minimal satu aktivitas (WBS) sebelum mengaktifkan proyek.", post(PJ + "/" + id + "/activate", map()));
        expect("Tambahkan minimal satu aktivitas.", put(PJ + "/" + id + "/plan", map("activities", List.of())));
        expect("Alasan pembatalan wajib diisi.", post(PJ + "/" + id + "/cancel", map()));
        assertEquals("Cancelled", ok(post(PJ + "/" + id + "/cancel", map("reason", "Anggaran ditunda"))).get("status").asText());
        expect("Hanya proyek berstatus Rencana yang bisa dihapus.", delete(PJ + "/" + id));
        String id2 = ok(post(PJ, body)).get("id").asText();
        assertEquals("Proyek dihapus.", ok(delete(PJ + "/" + id2)).get("message").asText());
        assertEquals(404, call(get(PJ + "/" + id2)).status());

        // Hak akses: lihat saja → tulis 403; ubah tanpa kapabilitas → aktivasi 403; opsi proyek untuk pengguna PO.
        String id3 = ok(post(PJ, with(body, "activities", List.of(map("code", "A", "name", "Bongkar"))))).get("id").asText();
        asUser("pengamat." + u.toLowerCase() + "@test.local", customRole(Map.of("project", "view")));
        ok(get("/api/erp/me"));
        assertEquals(200, call(get(PJ + "/" + id3)).status());
        assertEquals(403, call(post(PJ, body)).status());
        asUser("pm." + u.toLowerCase() + "@test.local", customRole(Map.of("project", "edit")));
        ok(get("/api/erp/me"));
        assertFalse(ok(get(PJ + "/" + id3)).get("canManage").asBoolean());
        assertEquals(403, call(post(PJ + "/" + id3 + "/activate", map())).status());
        assertEquals(200, call(put(PJ + "/" + id3 + "/plan", map("activities", List.of(map("code", "A", "name", "Bongkar total"))))).status());
        asUser("beli." + u.toLowerCase() + "@test.local", customRole(Map.of("purchase_order", "view")));
        ok(get("/api/erp/me"));
        assertEquals(200, call(get(PJ + "/options")).status());
        assertEquals(403, call(get(PJ)).status());
    }
}
