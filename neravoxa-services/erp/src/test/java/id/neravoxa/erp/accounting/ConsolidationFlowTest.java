package id.neravoxa.erp.accounting;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Konsolidasi: induk dari buku besar (tahun fiskal tersendiri agar terisolasi) + entitas anak valas 80% (Full) dan ventura
 * IDR 50% (Proportional) dari neraca saldo impor → pemetaan otomatis (nomor/nama) dan manual → kurs penutup/rata-rata/historis
 * → eliminasi antar perusahaan (piutang induk dari jurnal berpihak, penjualan dari jurnal yang sama, biaya bank di jurnal
 * penerimaan tidak ikut) dengan selisih kurs transaksi → eliminasi investasi (goodwill, KNP, bagian KNP atas selisih
 * penjabaran) → bagian laba KNP → penyesuaian manual → final (terkunci) → buka kembali; RBAC.
 */
class ConsolidationFlowTest extends AccountingTestSupport {

    static final String C = "/api/erp/consolidation";

    static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            out.put((String) kv[i], kv[i + 1]);
        }
        return out;
    }

    static void assertNum(String expected, JsonNode actual) {
        assertNotNull(actual, "expected " + expected + " but node missing");
        assertFalse(actual.isMissingNode() || actual.isNull(), "expected " + expected + " but node missing");
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(actual.asText())), "expected " + expected + " but was " + actual);
    }

    static JsonNode find(JsonNode rows, String field, String value) {
        for (JsonNode r : rows) {
            if (value.equals(r.path(field).asText())) {
                return r;
            }
        }
        throw new AssertionError(field + "=" + value + " tidak ada di " + rows);
    }

    static boolean hasIssue(JsonNode ws, String code) {
        for (JsonNode i : ws.get("issues")) {
            if (code.equals(i.get("code").asText())) {
                return true;
            }
        }
        return false;
    }

    private int freeYear() {
        for (int i = 0; i < 200; i++) {
            int y = ThreadLocalRandom.current().nextInt(1900, 2000);
            Integer used = jdbc.queryForObject("SELECT COUNT(*) FROM fiscal_years WHERE start_date <= make_date(?, 12, 31) "
                    + "AND end_date >= make_date(?, 1, 1)", Integer.class, y, y);
            if (used == 0) {
                return y;
            }
        }
        throw new IllegalStateException("tidak ada tahun kosong");
    }

    @Test
    void consolidates_parent_ledger_with_translated_subsidiary_and_joint_venture() throws Exception {
        adminUserId();
        String u = uniq().toUpperCase();
        int year = freeYear();
        ok(post("/api/erp/fiscal-years", Map.of("name", "FY-K-" + u, "startDate", year + "-01-01", "endDate", year + "-12-31")));
        String period = year + "-03";

        JsonNode invAcc = newAccount("1", "ASSET");
        String inv = invAcc.get("id").asText();
        String arIc = newAccount("1", "ASSET").get("id").asText();
        JsonNode sCashAcc = newAccount("1", "ASSET");
        JsonNode sInvAcc = newAccount("1", "ASSET");
        String apIc = newAccount("2", "LIABILITY").get("id").asText();
        String eqCap = newAccount("3", "EQUITY").get("id").asText();
        String eqRe = newAccount("3", "EQUITY").get("id").asText();
        String revIc = newAccount("4", "REVENUE").get("id").asText();
        String revSub = newAccount("4", "REVENUE").get("id").asText();
        String icExp = newAccount("6", "EXPENSE").get("id").asText();
        String expSub = newAccount("6", "EXPENSE").get("id").asText();
        String bankFee = newAccount("6", "EXPENSE").get("id").asText();
        String jvCash = newAccount("1", "ASSET").get("id").asText();
        String jvEq = newAccount("3", "EQUITY").get("id").asText();
        String jvRev = newAccount("4", "REVENUE").get("id").asText();
        String jvExp = newAccount("6", "EXPENSE").get("id").asText();
        String cash = accountId("1.1.1");
        String party = newParty("Customer");

        // ── Buku induk: investasi 12 jt, jual ke anak 1,6 jt (piutang berpihak), terima 600 rb dengan biaya bank 10 rb ──
        ok(post("/api/erp/journals", journal(year + "-02-10", "Investasi anak " + u, List.of(line(inv, 12000000, 0), line(cash, 0, 12000000)))));
        Map<String, Object> sale = line(arIc, 1600000, 0);
        sale.put("partyId", party);
        ok(post("/api/erp/journals", journal(year + "-03-05", "Jual ke anak " + u, List.of(sale, line(revIc, 0, 1600000)))));
        Map<String, Object> receipt = line(arIc, 0, 600000);
        receipt.put("partyId", party);
        ok(post("/api/erp/journals", journal(year + "-03-25", "Terima dari anak " + u,
                List.of(line(cash, 590000, 0), line(bankFee, 10000, 0), receipt))));

        // ── Entitas ──
        JsonNode parent = find(ok(get(C + "/entities")), "isParent", "true");
        String parentCode = parent.get("code").asText();
        assertEquals("IDR", parent.get("currencyCode").asText());
        assertTrue(call(post(C + "/entities", m("name", "Tanpa kode"))).error().contains("Kode entitas wajib"));
        assertTrue(call(post(C + "/entities", m("code", "X" + u, "name", "X", "ownershipPct", 0))).error().contains("Kepemilikan"));
        assertTrue(call(post(C + "/entities", m("code", "X" + u, "name", "X", "investmentAccountId", inv))).error().contains("sekaligus"));
        String anakCode = "AN" + u;
        JsonNode anak = ok(post(C + "/entities", m("code", anakCode.toLowerCase(), "name", "PT Anak " + u, "currencyCode", "USD",
                "ownershipPct", 80, "method", "Full", "partyId", party, "investmentAccountId", inv, "investmentCost", 12000000,
                "acquisitionDate", year + "-01-01", "acquisitionEquity", 1000, "equityRate", 14000)));
        String anakId = anak.get("id").asText();
        assertEquals(anakCode, anak.get("code").asText());
        assertTrue(call(post(C + "/entities", m("code", anakCode, "name", "Ganda"))).error().contains("sudah dipakai"));
        assertTrue(call(post(C + "/entities", m("code", "Y" + u, "name", "Y", "partyId", party))).error().contains("sudah ditautkan"));
        String jvId = ok(post(C + "/entities", m("code", "JV" + u, "name", "KSO " + u, "ownershipPct", 50, "method", "Proportional")))
                .get("id").asText();
        Result parentUpdate = call(put(C + "/entities/" + parent.get("id").asText(), m("code", parentCode, "name", parent.get("name").asText(),
                "notes", "Induk")));
        assertEquals(200, parentUpdate.status(), String.valueOf(parentUpdate.body()));
        assertEquals("Induk", parentUpdate.data().get("notes").asText());

        // ── Belum ada neraca saldo → tidak bisa final ──
        JsonNode ws = ok(get(C + "/worksheet?period=" + period));
        assertEquals(year + "-01-01", ws.get("fiscalYearStart").asText());
        assertTrue(hasIssue(ws, "IMPORT_MISSING"));
        assertFalse(ws.get("canFinalize").asBoolean());
        assertTrue(call(post(C + "/periods/" + period + "/finalize", m())).error().contains("belum bisa difinalkan"));

        // ── Impor neraca saldo anak (USD) ──
        String sCashNo = sCashAcc.get("accountNumber").asText();
        List<Map<String, Object>> anakLines = List.of(
                m("sourceCode", sCashNo, "sourceName", "Kas", "debit", 962.5, "credit", 0),
                m("sourceCode", "1200", "sourceName", sInvAcc.get("name").asText(), "debit", 500, "credit", 0),
                m("sourceCode", "2100", "sourceName", "Hutang ke induk " + u, "debit", 0, "credit", 62.5, "counterpartyCode", parentCode.toLowerCase()),
                m("sourceCode", "3100", "sourceName", "Modal saham " + u, "debit", 0, "credit", 700),
                m("sourceCode", "3200", "sourceName", "Laba ditahan " + u, "debit", 0, "credit", 300),
                m("sourceCode", "4100", "sourceName", "Penjualan " + u, "debit", 0, "credit", 800),
                m("sourceCode", "5100", "sourceName", "Beban dari induk " + u, "debit", 100, "credit", 0, "counterpartyCode", parentCode),
                m("sourceCode", "6100", "sourceName", "Beban usaha " + u, "debit", 300, "credit", 0));
        String imp = C + "/imports/" + anakId + "/" + period;
        assertTrue(call(put(imp, m("lines", List.of(m("sourceCode", "1", "debit", 10, "credit", 0))))).error().contains("tidak seimbang"));
        assertTrue(call(put(imp, m("lines", List.of(m("sourceCode", "1", "debit", 10, "credit", 0, "counterpartyCode", "ZZ" + u),
                m("sourceCode", "2", "debit", 0, "credit", 10))))).error().contains("tidak dikenal"));
        assertTrue(call(put(imp, m("lines", List.of(m("sourceCode", "1", "debit", 10, "credit", 0, "counterpartyCode", anakCode),
                m("sourceCode", "2", "debit", 0, "credit", 10))))).error().contains("entitas itu sendiri"));
        JsonNode imported = ok(put(imp, m("fileName", "tb-anak.csv", "lines", anakLines)));
        assertEquals(2, imported.get("autoMapped").asInt(), "nomor akun sama + nama akun sama");
        assertEquals(6, imported.get("unmappedCount").asInt());
        assertNum("1862.50", imported.get("totalDebit"));
        assertEquals(8, imported.get("lines").size());

        ws = ok(get(C + "/worksheet?period=" + period));
        assertTrue(hasIssue(ws, "RATE_MISSING"));
        assertTrue(hasIssue(ws, "IMPORT_MISSING"), "ventura belum diimpor");

        // ── Kurs: bawaan dari Valas & Kurs, lalu override periode ──
        for (Object[] r : new Object[][]{{year + "-01-15", 15000}, {year + "-03-20", 15800}, {year + "-04-02", 17000}}) {
            jdbc.update("INSERT INTO exchange_rates (id, currency_code, rate_date, rate, source) VALUES (?, 'USD', CAST(? AS date), ?, 'Manual') "
                    + "ON CONFLICT (currency_code, rate_date) DO UPDATE SET rate = EXCLUDED.rate", UUID.randomUUID().toString(), r[0], r[1]);
        }
        JsonNode usd = find(ok(get(C + "/rates?period=" + period)).get("currencies"), "currencyCode", "USD");
        assertNum("15800", usd.get("defaultClosing"));
        assertEquals(year + "-03-20", usd.get("defaultClosingDate").asText());
        assertNum("15400", usd.get("defaultAverage"));
        assertEquals("daily", usd.get("averageSource").asText());
        assertTrue(usd.get("entities").toString().contains(anakCode));
        assertTrue(call(put(C + "/rates", m("period", period, "currencyCode", "IDR", "closingRate", 1))).error().contains("Rupiah"));
        usd = find(ok(put(C + "/rates", m("period", period, "currencyCode", "USD", "closingRate", 16000, "averageRate", 15000)))
                .get("currencies"), "currencyCode", "USD");
        assertNum("16000", usd.get("effectiveClosing"));
        assertNum("15000", usd.get("effectiveAverage"));

        // ── Pemetaan manual sisa kode anak ──
        String groupAccount = accountId("1");
        assertTrue(call(put(C + "/entities/" + anakId + "/maps", m("maps", List.of(m("sourceCode", "2100", "accountId", groupAccount)))))
                .error().contains("akun detail"));
        JsonNode maps = ok(put(C + "/entities/" + anakId + "/maps", m("maps", List.of(m("sourceCode", "2100", "accountId", apIc),
                m("sourceCode", "3100", "accountId", eqCap), m("sourceCode", "3200", "accountId", eqRe), m("sourceCode", "4100", "accountId", revSub),
                m("sourceCode", "5100", "accountId", icExp), m("sourceCode", "6100", "accountId", expSub)))));
        assertEquals(0, maps.get("unmappedCount").asInt());
        assertEquals(8, maps.get("mappedCount").asInt());

        // ── Ventura IDR 50% ──
        ok(put(C + "/imports/" + jvId + "/" + period, m("lines", List.of(
                m("sourceCode", "K1", "sourceName", "Kas KSO", "debit", "2000000", "credit", 0),
                m("sourceCode", "M1", "sourceName", "Modal KSO", "debit", 0, "credit", 1500000),
                m("sourceCode", "P1", "sourceName", "Pendapatan KSO", "debit", 0, "credit", 1000000),
                m("sourceCode", "B1", "sourceName", "Beban KSO", "debit", 500000, "credit", 0)))));
        ok(put(C + "/entities/" + jvId + "/maps", m("maps", List.of(m("sourceCode", "K1", "accountId", jvCash), m("sourceCode", "M1", "accountId", jvEq),
                m("sourceCode", "P1", "accountId", jvRev), m("sourceCode", "B1", "accountId", jvExp)))));
        JsonNode status = find(ok(get(C + "/imports?period=" + period)).get("entities"), "entityId", anakId);
        assertEquals(8, status.get("lineCount").asInt());
        assertEquals(2, status.get("icLineCount").asInt());
        assertEquals(0, status.get("unmappedCount").asInt());

        // ── Lembar kerja ──
        ws = ok(get(C + "/worksheet?period=" + period));
        assertEquals(0, ws.get("errorCount").asInt(), String.valueOf(ws.get("issues")));
        assertTrue(ws.get("canFinalize").asBoolean());
        assertTrue(hasIssue(ws, "IC_DIFFERENCE"), "penjualan induk 1,6 jt vs beban anak 100 × kurs rata-rata 15.000");
        assertTrue(hasIssue(ws, "ACQUISITION_MISSING"), "ventura tanpa data akuisisi");
        JsonNode rows = ws.get("rows");
        JsonNode sCashRow = find(rows, "key", sCashAcc.get("id").asText());
        assertNum("15400000", sCashRow.get("amounts").get(anakId));
        assertNum("15400000", sCashRow.get("consolidated"));
        assertNum("8000000", find(rows, "key", sInvAcc.get("id").asText()).get("consolidated"));
        JsonNode invRow = find(rows, "key", inv);
        assertNum("12000000", invRow.get("amounts").get(parent.get("id").asText()));
        assertNum("-12000000", invRow.get("elimination"));
        assertNum("0", invRow.get("consolidated"));
        assertNum("1000000", find(rows, "key", arIc).get("amounts").get(parent.get("id").asText()));
        assertNum("0", find(rows, "key", arIc).get("consolidated"));
        assertNum("0", find(rows, "key", apIc).get("consolidated"));
        assertNum("0", find(rows, "key", revIc).get("consolidated"));
        assertNum("0", find(rows, "key", icExp).get("consolidated"));
        assertNum("10000", find(rows, "key", bankFee).get("consolidated"));
        assertNum("0", find(rows, "key", eqCap).get("consolidated"));
        assertNum("9800000", find(rows, "key", eqCap).get("amounts").get(anakId));
        assertNum("12000000", find(rows, "key", revSub).get("consolidated"));
        assertNum("800000", find(rows, "key", "@GOODWILL").get("consolidated"));
        JsonNode ctaRow = find(rows, "key", "@CTA");
        assertNum("2400000", ctaRow.get("amounts").get(anakId));
        assertNum("1920000", ctaRow.get("consolidated"));
        assertNum("4480000", find(rows, "key", "@NCI").get("consolidated"));
        assertNum("1200000", find(rows, "key", "@NCI_PROFIT").get("consolidated"));
        assertNum("-100000", find(rows, "key", "@IC_DIFF_PL").get("consolidated"));
        assertNum("1000000", find(rows, "key", jvCash).get("consolidated"));
        assertNum("750000", find(rows, "key", jvEq).get("consolidated"));
        assertNum("250000", find(rows, "key", jvExp).get("consolidated"));
        JsonNode ic = find(ws.get("eliminations"), "kind", "Intercompany");
        assertNum("0", ic.get("balanceDifference"));
        assertNum("-100000", ic.get("transactionDifference"));
        JsonNode invest = find(ws.get("eliminations"), "kind", "Investment");
        assertNum("800000", invest.get("goodwill"));
        assertNum("14000000", invest.get("acquisitionEquity"));
        assertNum("2800000", invest.get("nciEquity"));
        JsonNode bs = ws.get("statements").get("balanceSheet");
        assertNum("0", bs.get("difference"));
        assertNum("4480000", bs.get("nci"));
        assertNum("1200000", ws.get("statements").get("profitLoss").get("nciProfit"));

        // ── Penyesuaian manual: laba belum terealisasi di persediaan ──
        assertTrue(call(post(C + "/adjustments", m("period", period, "description", "Tidak seimbang", "lines", List.of(
                m("accountId", revSub, "debit", 200000), m("accountId", sInvAcc.get("id").asText(), "credit", 100000))))).error()
                .contains("tidak seimbang"));
        assertTrue(call(post(C + "/adjustments", m("period", period, "description", "Baris khusus salah", "lines", List.of(
                m("specialLine", "XYZ", "debit", 1), m("accountId", revSub, "credit", 1))))).error().contains("tidak dikenal"));
        JsonNode adj = ok(post(C + "/adjustments", m("period", period, "kind", "Elimination", "entityId", anakId,
                "description", "Laba belum terealisasi persediaan", "lines", List.of(
                        m("accountId", revSub, "debit", 200000, "description", "Margin induk"),
                        m("accountId", sInvAcc.get("id").asText(), "credit", 200000)))));
        assertTrue(adj.get("number").asText().startsWith("KON-" + year + "03-"));
        assertNum("200000", adj.get("total"));
        ws = ok(get(C + "/worksheet?period=" + period));
        assertNum("11800000", find(ws.get("rows"), "key", revSub).get("consolidated"));
        assertNum("-200000", find(ws.get("rows"), "key", sInvAcc.get("id").asText()).get("adjustment"));
        assertNum("0", ws.get("statements").get("balanceSheet").get("difference"));

        // ── Final: data periode terkunci ──
        JsonNode fin = ok(post(C + "/periods/" + period + "/finalize", m()));
        assertEquals("Final", fin.get("status").asText());
        assertNotNull(fin.get("finalizedAt"));
        JsonNode again = ok(get(C + "/worksheet?period=" + period));
        assertEquals("Final", again.get("status").asText());
        assertFalse(again.get("canFinalize").asBoolean());
        assertNum("11800000", find(again.get("rows"), "key", revSub).get("consolidated"));
        assertTrue(call(put(imp, m("lines", anakLines))).error().contains("sudah final"));
        assertTrue(call(put(C + "/rates", m("period", period, "currencyCode", "USD", "closingRate", 1))).error().contains("sudah final"));
        assertTrue(call(delete(C + "/adjustments/" + adj.get("id").asText())).error().contains("sudah final"));
        assertTrue(call(post(C + "/periods/" + period + "/finalize", m())).error().contains("sudah final"));

        // ── Buka kembali ──
        assertTrue(call(post(C + "/periods/" + period + "/reopen", m("reason", " "))).error().contains("Alasan"));
        JsonNode reopened = ok(post(C + "/periods/" + period + "/reopen", m("reason", "Koreksi kurs")));
        assertEquals("Open", reopened.get("status").asText());
        assertEquals("Koreksi kurs", reopened.get("reopenReason").asText());
        assertEquals(204, call(delete(C + "/adjustments/" + adj.get("id").asText())).status());
        JsonNode periodRow = find(ok(get(C + "/periods")), "period", period);
        assertEquals("Open", periodRow.get("status").asText());
        assertEquals(2, periodRow.get("importCount").asInt());

        // ── Hapus entitas ──
        assertTrue(call(delete(C + "/entities/" + anakId)).error().contains("Nonaktifkan"));
        assertTrue(call(delete(C + "/entities/" + parent.get("id").asText())).error().contains("induk"));
        String temp = ok(post(C + "/entities", m("code", "TMP" + u, "name", "Sementara"))).get("id").asText();
        assertEquals(204, call(delete(C + "/entities/" + temp)).status());
        assertTrue(call(put(C + "/entities/" + anakId, m("code", anakCode, "name", "PT Anak", "currencyCode", "IDR"))).error()
                .contains("Mata uang tidak bisa diubah"));

        // ── RBAC ──
        asUser("viewer.kon." + uniq() + "@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(C + "/worksheet?period=" + period)).status());
        assertEquals(403, call(post(C + "/entities", m("code", "V" + u, "name", "V"))).status());
        assertEquals(403, call(post(C + "/periods/" + period + "/finalize", m())).status());
    }
}
