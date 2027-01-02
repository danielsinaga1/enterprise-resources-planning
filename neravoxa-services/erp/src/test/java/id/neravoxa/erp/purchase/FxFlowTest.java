package id.neravoxa.erp.purchase;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Valas: kurs (validasi, kurs terakhir ≤ tanggal), tanda valas invoice beli & jual, revaluasi akhir bulan (laba/rugi belum
 * terealisasi + jurnal balik, tidak bisa dua kali), pelunasan valas (pembayaran mengenai invoice valas lebih dulu, selisih
 * kurs terealisasi rugi/laba), pelunasan berlebih ditolak, RBAC.
 */
class FxFlowTest extends PurchaseTestSupport {

    static final String FX = "/api/erp/fx";

    private static void money(String expected, JsonNode actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(actual.asText())), "expected " + expected + " but was " + actual);
    }

    private String purchaseInvoice(String sup, LocalDate date, int amount) throws Exception {
        return ok(post("/api/erp/purchase/invoices", map("date", date.toString(), "dueDate", date.plusDays(30).toString(), "partyId", sup,
                "items", List.of(map("itemName", "Katalis impor", "itemType", "service", "quantity", 1, "rate", amount))))).get("id").asText();
    }

    private JsonNode line(JsonNode lines, String docId) {
        for (JsonNode l : lines) {
            if (docId.equals(l.path("fxDocumentId").asText())) {
                return l;
            }
        }
        throw new AssertionError(docId + " tidak ada di " + lines);
    }

    @Test
    void foreign_invoices_revalue_and_settle_with_exchange_differences() throws Exception {
        asAdmin();
        String u = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        YearMonth prev = YearMonth.now(ZoneOffset.UTC).minusMonths(1);
        LocalDate d1 = prev.atDay(5);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        String cash = jdbc.queryForObject("SELECT id FROM accounts WHERE account_number = '1.1.1'", String.class);

        // ── Kurs ──
        assertEquals("Kurs harus lebih dari 0.", call(post(FX + "/rates", map("currencyCode", "USD", "rateDate", d1.toString(), "rate", 0))).error());
        assertEquals("Kurs Rupiah selalu 1.", call(post(FX + "/rates", map("currencyCode", "IDR", "rateDate", d1.toString(), "rate", 1))).error());
        ok(post(FX + "/rates", map("currencyCode", "USD", "rateDate", d1.toString(), "rate", 15000, "source", "BI")));
        ok(post(FX + "/rates", map("currencyCode", "USD", "rateDate", prev.atEndOfMonth().toString(), "rate", 15600)));
        ok(post(FX + "/rates", map("currencyCode", "USD", "rateDate", today.toString(), "rate", 15300)));
        JsonNode r = ok(get(FX + "/rate?currency=USD&date=" + d1.plusDays(3)));
        money("15000", r.get("rate"));
        assertEquals(d1.toString(), r.get("rateDate").asText());

        // ── Invoice valas ──
        String sup = supplier("Pemasok Impor " + u);
        String older = purchaseInvoice(sup, d1.minusDays(1), 5000000);
        String pi = purchaseInvoice(sup, d1, 15000000);
        String cust = jdbc.queryForObject("SELECT gen_random_uuid()::text", String.class);
        jdbc.update("INSERT INTO parties (id, name, party_type, created_at, updated_at) VALUES (?, ?, 'Customer', now(), now())", cust, "Pembeli Ekspor " + u);
        String si = ok(post("/api/erp/sales/invoices", map("date", d1.toString(), "partyId", cust,
                "items", List.of(map("itemName", "Jasa ekspor", "itemType", "service", "quantity", 1, "rate", 30000000))))).get("id").asText();

        JsonNode piDoc = ok(post(FX + "/documents", map("docType", "PurchaseInvoice", "docId", pi, "currencyCode", "USD")));
        money("15000", piDoc.get("rate"));
        money("1000", piDoc.get("foreignTotal"));
        assertTrue(call(post(FX + "/documents", map("docType", "PurchaseInvoice", "docId", pi, "currencyCode", "USD"))).error().contains("sudah ditandai"));
        JsonNode siDoc = ok(post(FX + "/documents", map("docType", "SalesInvoice", "docId", si, "currencyCode", "USD", "foreignTotal", 2000)));
        money("15000", siDoc.get("rate"));
        boolean listed = false;
        for (JsonNode c : ok(get(FX + "/documents/candidates?docType=PurchaseInvoice&search=Impor " + u))) {
            listed |= pi.equals(c.get("id").asText());
        }
        assertTrue(!listed, "invoice yang sudah ditandai tidak muncul lagi sebagai kandidat");

        // ── Revaluasi akhir bulan ──
        JsonNode pv = ok(get(FX + "/revaluations/preview?period=" + prev));
        JsonNode lSi = line(pv.get("lines"), siDoc.get("id").asText());
        money("31200000", lSi.get("revaluedIdr"));
        money("1200000", lSi.get("gain"));
        money("-600000", line(pv.get("lines"), piDoc.get("id").asText()).get("gain"));
        JsonNode rev = ok(post(FX + "/revaluations", map("period", prev.toString())));
        assertNotNull(rev.get("journalNumber").asText(null));
        assertNotNull(rev.get("reversalNumber").asText(null));
        assertTrue(call(post(FX + "/revaluations", map("period", prev.toString()))).error().contains("sudah diposting"));
        BigDecimal arAdj = jdbc.queryForObject("SELECT COALESCE(SUM(l.debit - l.credit), 0) FROM journal_entry_accounts l JOIN accounts a ON a.id = l.account_id "
                + "JOIN journal_entries j ON j.id = l.journal_entry_id WHERE a.account_number = '1.2.9' AND j.narration = ?", BigDecimal.class,
                "Revaluasi valas " + prev);
        assertEquals(0, arAdj.compareTo(new BigDecimal("1200000")), "penyesuaian piutang didebit sebesar laba revaluasi: " + arAdj);

        // ── Pelunasan hutang valas: kurs naik → rugi; invoice valas didahulukan ──
        JsonNode paid = ok(post(FX + "/documents/" + piDoc.get("id").asText() + "/settle", map("date", today.toString(), "foreignAmount", 1000, "accountId", cash)));
        money("0", paid.get("foreignOutstanding"));
        JsonNode st = paid.get("settlements").get(0);
        money("15000000", st.get("idrAtDocumentRate"));
        money("15300000", st.get("idrAtPaymentRate"));
        money("-300000", st.get("fxGain"));
        assertTrue(st.get("journalNumber").asText().startsWith("JV-"));
        assertEquals(0, new BigDecimal("5000000").compareTo(jdbc.queryForObject("SELECT outstanding FROM purchase_invoices WHERE id = ?", BigDecimal.class, older)),
                "invoice lama tidak tersentuh pelunasan valas");
        assertEquals("Paid", jdbc.queryForObject("SELECT status FROM purchase_invoices WHERE id = ?", String.class, pi));

        // ── Pelunasan piutang valas sebagian: kurs bayar lebih tinggi → laba ──
        assertTrue(call(post(FX + "/documents/" + siDoc.get("id").asText() + "/settle", map("date", today.toString(), "foreignAmount", 2500, "accountId", cash)))
                .error().contains("melebihi sisa"));
        JsonNode part = ok(post(FX + "/documents/" + siDoc.get("id").asText() + "/settle",
                map("date", today.toString(), "foreignAmount", 500, "rate", 15800, "accountId", cash)));
        money("1500", part.get("foreignOutstanding"));
        money("400000", part.get("settlements").get(0).get("fxGain"));
        money("400000", part.get("realizedGain"));
        assertTrue(call(delete(FX + "/documents/" + siDoc.get("id").asText())).error().contains("sudah punya pelunasan"));

        // ── Mata uang ──
        assertEquals("Kode mata uang harus 3 huruf (ISO 4217), mis. USD.", call(put(FX + "/currencies", map("code", "US", "name", "x"))).error());
        JsonNode cur = ok(put(FX + "/currencies", map("code", "THB", "name", "Baht Thailand", "symbol", "฿", "decimals", 2)));
        assertTrue(cur.toString().contains("THB"));

        // ── RBAC ──
        asUser("viewer.fx@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(FX + "/currencies")).status());
        assertEquals(403, call(post(FX + "/rates", map("currencyCode", "USD", "rateDate", today.toString(), "rate", 1))).status());
    }
}
