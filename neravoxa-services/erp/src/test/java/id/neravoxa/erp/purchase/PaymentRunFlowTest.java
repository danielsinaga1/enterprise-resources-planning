package id.neravoxa.erp.purchase;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Usulan pembayaran massal: rekening bank pemasok, kandidat jatuh tempo, validasi nilai & akun kas, persetujuan wajib
 * rekening lengkap, file bank, proses → pembayaran FIFO per pemasok, pembatalan, RBAC.
 */
class PaymentRunFlowTest extends PurchaseTestSupport {

    static final String PR = "/api/erp/payment-runs";

    private String invoice(String sup, String date, String due, int amount) throws Exception {
        return ok(post("/api/erp/purchase/invoices", map("date", date, "dueDate", due, "partyId", sup,
                "items", List.of(map("itemName", "Jasa angkut", "itemType", "service", "quantity", 1, "rate", amount))))).get("id").asText();
    }

    private static JsonNode find(JsonNode arr, String partyId) {
        for (JsonNode n : arr) {
            if (partyId.equals(n.path("partyId").asText())) {
                return n;
            }
        }
        return null;
    }

    private static void money(String expected, JsonNode actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(actual.asText())), "expected " + expected + " but was " + actual);
    }

    @Test
    void payment_run_pays_due_suppliers_and_exports_bank_file() throws Exception {
        asAdmin();
        String u = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        String supA = supplier("Pemasok Bayar A " + u);
        String supB = supplier("Pemasok Bayar B " + u);
        String pi1 = invoice(supA, today.minusDays(10).toString(), today.toString(), 1000000);
        invoice(supA, today.toString(), today.plusDays(30).toString(), 500000);
        invoice(supB, today.minusDays(3).toString(), today.toString(), 2000000);
        String cash = jdbc.queryForObject("SELECT id FROM accounts WHERE account_number = '1.1.1'", String.class);
        String nonCash = jdbc.queryForObject("SELECT id FROM accounts WHERE account_number = '5.1'", String.class);

        // ── Rekening bank pemasok ──
        assertEquals("Nomor rekening harus berupa 5–30 digit angka.",
                call(put(PR + "/party-banks/" + supA, map("bankName", "BCA", "accountNumber", "12-AB", "accountName", "PT A"))).error());
        JsonNode banks = ok(put(PR + "/party-banks/" + supA, map("bankName", "BCA", "bankCode", "014", "accountNumber", "123 456 7890", "accountName", "PT A " + u)));
        assertEquals("1234567890", banks.get(0).get("accountNumber").asText());
        assertTrue(banks.get(0).get("isDefault").asBoolean());

        // ── Kandidat jatuh tempo sampai hari ini ──
        JsonNode cands = ok(get(PR + "/candidates?dueUntil=" + today));
        JsonNode cA = find(cands, supA);
        money("1000000", cA.get("dueAmount"));
        money("1500000", cA.get("totalOutstanding"));
        assertEquals(1, cA.get("invoices").size());
        assertEquals("1234567890", cA.get("bank").get("accountNumber").asText());
        assertTrue(find(cands, supB).get("bank").isNull());

        // ── Validasi usulan ──
        Map<String, Object> body = map("paymentDate", today.toString(), "dueUntil", today.toString(), "accountId", nonCash,
                "lines", List.of(map("partyId", supA, "amount", 1000000), map("partyId", supB, "amount", 2000000)));
        assertEquals("Akun sumber harus akun kas/bank.", call(post(PR, body)).error());
        body.put("accountId", cash);
        body.put("lines", List.of(map("partyId", supA, "amount", 2000000)));
        assertTrue(call(post(PR, body)).error().contains("melebihi sisa tagihan"));
        body.put("lines", List.of(map("partyId", supA, "amount", 1000000), map("partyId", supB, "amount", 2000000)));
        JsonNode run = ok(post(PR, body));
        String runId = run.get("id").asText();
        assertTrue(run.get("runNumber").asText().startsWith("UPB-"));
        assertEquals("Draft", run.get("status").asText());
        money("3000000", run.get("totalAmount"));

        // ── Persetujuan wajib rekening lengkap; rekening diambil ulang saat usulan disimpan ──
        assertEquals(400, call(get(PR + "/" + runId + "/bank-file")).status());
        assertTrue(call(post(PR + "/" + runId + "/approve", map())).error().contains("Pemasok Bayar B " + u));
        ok(put(PR + "/party-banks/" + supB, map("bankName", "Mandiri", "bankCode", "008", "accountNumber", "9876543210", "accountName", "PT B, Tbk")));
        ok(put(PR + "/" + runId, body));
        JsonNode approved = ok(post(PR + "/" + runId + "/approve", map()));
        assertEquals("Approved", approved.get("status").asText());

        MvcResult file = mvc.perform(get(PR + "/" + runId + "/bank-file").with(r -> {
            r.setUserPrincipal(org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication());
            return r;
        })).andReturn();
        assertEquals(200, file.getResponse().getStatus());
        String csv = file.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(csv.contains("1234567890,PT A " + u + ",1000000.00"), csv);
        assertTrue(csv.contains("\"PT B, Tbk\",2000000.00"), csv);

        // ── Proses: satu pembayaran per pemasok, FIFO ke invoice terlama ──
        JsonNode paid = ok(post(PR + "/" + runId + "/pay", map()));
        assertEquals("Paid", paid.get("status").asText());
        for (JsonNode l : paid.get("lines")) {
            assertTrue(l.get("paymentNumber").asText().length() > 3, l.toString());
        }
        money("500000", find(paid.get("lines"), supA).get("openOutstanding"));
        money("0", find(paid.get("lines"), supB).get("openOutstanding"));
        assertEquals("Paid", jdbc.queryForObject("SELECT status FROM purchase_invoices WHERE id = ?", String.class, pi1));
        assertTrue(call(post(PR + "/" + runId + "/pay", map())).error().contains("disetujui"));
        assertTrue(call(post(PR + "/" + runId + "/cancel", map("reason", "salah"))).error().contains("sudah dibayar"));

        // ── Usulan otomatis dari kandidat & pembatalan ──
        JsonNode auto = ok(post(PR, map("paymentDate", today.toString(), "dueUntil", today.plusDays(31).toString(), "accountId", cash)));
        assertTrue(find(auto.get("lines"), supA) != null);
        assertNull(find(auto.get("lines"), supB));
        assertEquals("Alasan pembatalan wajib diisi.", call(post(PR + "/" + auto.get("id").asText() + "/cancel", map())).error());
        assertEquals("Cancelled", ok(post(PR + "/" + auto.get("id").asText() + "/cancel", map("reason", "Ditunda"))).get("status").asText());
        assertTrue(ok(get(PR + "?status=Paid")).get("total").asInt() >= 1);
        assertEquals(1, ok(get(PR + "?status=Paid&search=Bayar B " + u)).get("total").asInt());

        // ── RBAC: Viewer hanya membaca ──
        asUser("viewer.bayar@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(PR + "/" + runId)).status());
        assertEquals(403, call(post(PR, body)).status());
    }
}
