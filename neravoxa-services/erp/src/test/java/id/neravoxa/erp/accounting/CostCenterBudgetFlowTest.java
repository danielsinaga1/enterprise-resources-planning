package id.neravoxa.erp.accounting;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pusat biaya & anggaran: master pusat biaya, aturan akun (tanda otomatis), pusat biaya per baris jurnal manual, penandaan
 * massal baris yang belum dialokasi, laba rugi per pusat biaya, anggaran (validasi, simpan, setujui/kunci, buka, salin) dan
 * anggaran vs realisasi, RBAC.
 */
class CostCenterBudgetFlowTest extends AccountingTestSupport {

    static final String CA = "/api/erp/cost-accounting";

    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            out.put((String) kv[i], kv[i + 1]);
        }
        return out;
    }

    private static void money(String expected, JsonNode actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(actual.asText())), "expected " + expected + " but was " + actual);
    }

    private static JsonNode row(JsonNode rows, String field, String value) {
        for (JsonNode r : rows) {
            if (value.equals(r.path(field).asText())) {
                return r;
            }
        }
        throw new AssertionError(field + "=" + value + " tidak ada di " + rows);
    }

    @Test
    void cost_centers_tag_journal_lines_and_budgets_compare_to_actuals() throws Exception {
        adminUserId();
        String u = uniq().toUpperCase();
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        String month = YearMonth.now(ZoneOffset.UTC).toString();
        String branch = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ga_branches (id, code, name, is_active, created_at) VALUES (?, ?, ?, TRUE, now())", branch, "BR-" + u, "Cabang Uji " + u);

        // ── Master pusat biaya ──
        assertEquals("Kode pusat biaya wajib diisi (maksimal 30 karakter).", call(post(CA + "/cost-centers", m("name", "X", "branchId", branch))).error());
        String prod = ok(post(CA + "/cost-centers", m("code", "PRD-" + u, "name", "Produksi", "branchId", branch))).get("id").asText();
        String adm = ok(post(CA + "/cost-centers", m("code", "ADM-" + u, "name", "Administrasi", "branchId", branch))).get("id").asText();
        assertTrue(call(post(CA + "/cost-centers", m("code", "prd-" + u.toLowerCase(), "name", "Ganda", "branchId", branch))).error().contains("sudah dipakai"));

        String expA = newAccount("6", "EXPENSE").get("id").asText();
        String expB = newAccount("6", "EXPENSE").get("id").asText();
        String rev = newAccount("4", "REVENUE").get("id").asText();
        String cash = accountId("1.1.1");

        // ── Aturan akun: baris baru akun A otomatis ke Produksi ──
        assertTrue(call(put(CA + "/rules/" + cash, m("costCenterId", prod))).error().contains("pendapatan atau beban"));
        ok(put(CA + "/rules/" + expA, m("costCenterId", prod)));
        ok(post("/api/erp/journals", journal(today, "Listrik pabrik " + u, List.of(line(expA, 1000000, 0), line(cash, 0, 1000000)))));

        // ── Pusat biaya per baris jurnal manual ──
        Map<String, Object> tagged = line(expB, 400000, 0);
        tagged.put("costCenterId", adm);
        Map<String, Object> badTag = line(cash, 0, 500000);
        badTag.put("costCenterId", adm);
        assertTrue(call(post("/api/erp/journals", journal(today, "ATK " + u, List.of(tagged, line(expB, 100000, 0), badTag)))).error()
                .contains("hanya untuk baris akun pendapatan atau beban"));
        ok(post("/api/erp/journals", journal(today, "ATK " + u, List.of(tagged, line(expB, 100000, 0), line(cash, 0, 500000)))));
        ok(post("/api/erp/journals", journal(today, "Jual jasa " + u, List.of(line(cash, 2000000, 0), line(rev, 0, 2000000)))));

        // ── Baris belum dialokasi → penandaan massal ──
        JsonNode untagged = ok(get(CA + "/lines?startDate=" + today + "&endDate=" + today + "&accountId=" + expB));
        assertEquals(1, untagged.get("total").asInt(), untagged.toString());
        money("100000", untagged.get("totalAmount"));
        String lineId = untagged.get("data").get(0).get("id").asText();
        String cashLine = jdbc.queryForObject("SELECT l.id FROM journal_entry_accounts l JOIN journal_entries j ON j.id = l.journal_entry_id "
                + "WHERE j.narration = ? AND l.account_id = ?", String.class, "ATK " + u, cash);
        assertTrue(call(post(CA + "/lines/assign", m("lineIds", List.of(cashLine), "costCenterId", prod))).error().contains("pendapatan atau beban"));
        assertEquals(1, ok(post(CA + "/lines/assign", m("lineIds", List.of(lineId), "costCenterId", prod))).get("updated").asInt());
        assertEquals(0, ok(get(CA + "/lines?startDate=" + today + "&endDate=" + today + "&accountId=" + expB)).get("total").asInt());
        JsonNode taggedA = ok(get(CA + "/lines?status=tagged&startDate=" + today + "&endDate=" + today + "&accountId=" + expA)).get("data").get(0);
        assertEquals("Rule", taggedA.get("source").asText());
        assertEquals(prod, taggedA.get("costCenterId").asText());

        // ── Laba rugi per pusat biaya ──
        JsonNode pl = ok(get(CA + "/reports/profit-loss?startDate=" + today + "&endDate=" + today));
        JsonNode rowA = row(pl.get("rows"), "accountId", expA);
        money("1000000", rowA.get("byCostCenter").get(prod));
        JsonNode rowB = row(pl.get("rows"), "accountId", expB);
        money("400000", rowB.get("byCostCenter").get(adm));
        money("100000", rowB.get("byCostCenter").get(prod));
        money("500000", rowB.get("total"));
        money("2000000", row(pl.get("rows"), "accountId", rev).get("byCostCenter").get(""));
        assertTrue(pl.get("costCenters").toString().contains("PRD-" + u));

        // ── Anggaran ──
        String fy = currentFiscalYearId();
        JsonNode budget = ok(post(CA + "/budgets", m("fiscalYearId", fy, "name", "Anggaran Uji " + u)));
        String budgetId = budget.get("id").asText();
        assertEquals(12, budget.get("periods").size());
        assertTrue(call(post(CA + "/budgets", m("fiscalYearId", fy, "name", "anggaran uji " + u.toLowerCase()))).error().contains("sudah dipakai"));
        assertTrue(call(put(CA + "/budgets/" + budgetId, m("rows", List.of(m("accountId", expA, "amounts", Map.of("1999-01", 1)))))).error()
                .contains("di luar tahun fiskal"));
        assertTrue(call(put(CA + "/budgets/" + budgetId, m("rows", List.of(m("accountId", accountId("6"), "amounts", Map.of(month, 1)))))).error()
                .contains("bukan akun induk"));
        assertTrue(call(put(CA + "/budgets/" + budgetId, m("rows", List.of(m("accountId", expA), m("accountId", expA))))).error().contains("lebih dari sekali"));
        JsonNode saved = ok(put(CA + "/budgets/" + budgetId, m("notes", "Uji", "rows", List.of(
                m("accountId", expA, "costCenterId", prod, "amounts", Map.of(month, 900000)),
                m("accountId", expB, "amounts", Map.of(month, 600000)),
                m("accountId", rev, "amounts", Map.of(month, 1500000))))));
        assertEquals(3, saved.get("rows").size());
        money("1500000", saved.get("expenseTotal"));

        JsonNode vs = ok(get(CA + "/budgets/" + budgetId + "/vs-actual?upTo=" + month));
        JsonNode vA = row(vs.get("rows"), "accountId", expA);
        money("900000", vA.get("budgetToDate"));
        money("1000000", vA.get("actualToDate"));
        money("-100000", vA.get("variance"));
        assertTrue(vA.get("isOver").asBoolean());
        money("111.1", vA.get("usedPct"));
        JsonNode vB = row(vs.get("rows"), "accountId", expB);
        money("500000", vB.get("actualToDate"));
        assertTrue(!vB.get("isOver").asBoolean());
        JsonNode vR = row(vs.get("rows"), "accountId", rev);
        money("2000000", vR.get("actualToDate"));
        assertTrue(!vR.get("isOver").asBoolean(), "pendapatan di atas anggaran bukan pelampauan");

        // ── Setujui → terkunci; buka kembali; salin ──
        String noCap = customRole(Map.of("journal", "edit", "reports", "view"));
        asUser("anggaran.uji@test.local", noCap);
        assertEquals(403, call(post(CA + "/budgets/" + budgetId + "/approve", m())).status());
        asAdmin();
        assertEquals("Approved", ok(post(CA + "/budgets/" + budgetId + "/approve", m())).get("status").asText());
        assertTrue(call(put(CA + "/budgets/" + budgetId, m("rows", List.of()))).error().contains("terkunci"));
        assertTrue(call(delete(CA + "/budgets/" + budgetId)).error().contains("terkunci"));
        JsonNode copy = ok(post(CA + "/budgets", m("fiscalYearId", fy, "name", "Revisi " + u, "copyFromId", budgetId)));
        assertEquals(3, copy.get("rows").size());
        assertEquals("Draft", ok(post(CA + "/budgets/" + budgetId + "/reopen", m())).get("status").asText());
        ok(delete(CA + "/budgets/" + copy.get("id").asText()));

        // ── Pusat biaya nonaktif tidak bisa dipakai; aturan dihapus ──
        ok(put(CA + "/cost-centers/" + adm, m("code", "ADM-" + u, "name", "Administrasi", "isActive", false)));
        assertTrue(call(post(CA + "/lines/assign", m("lineIds", List.of(lineId), "costCenterId", adm))).error().contains("nonaktif"));
        ok(put(CA + "/rules/" + expA, m("costCenterId", null)));
        assertTrue(ok(get(CA + "/rules")).toString().indexOf(expA) < 0);

        // ── RBAC: Viewer membaca laporan, tidak bisa menandai ──
        asUser("viewer.biaya@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(CA + "/reports/profit-loss?startDate=" + today + "&endDate=" + today)).status());
        assertEquals(403, call(post(CA + "/lines/assign", m("lineIds", List.of(lineId), "costCenterId", prod))).status());
    }
}
