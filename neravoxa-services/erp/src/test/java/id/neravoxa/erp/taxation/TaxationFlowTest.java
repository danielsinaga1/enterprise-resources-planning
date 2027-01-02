package id.neravoxa.erp.taxation;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.support.ErpIntegrationTest;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pajak Indonesia end-to-end: faktur pajak keluaran (snapshot, DPP nilai lain, ekspor XML Coretax, nomor faktur,
 * kait pembatalan invoice), mode PKP invoice pembelian (PPN Masukan & Hutang PPh terpisah), faktur pajak masukan
 * (pengkreditan per masa), bukti potong PPh (ekspor XML BPPU), penyelesaian PPN masa, dan RBAC modul tax.
 */
class TaxationFlowTest extends ErpIntegrationTest {

    static final String TAX = "/api/erp/taxation";
    static final String COMPANY_NPWP = "01.234.567.8-901.000";
    static final String COMPANY_NPWP16 = "0012345678901000";

    static String uid() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    static String today() {
        return LocalDate.now(ZoneOffset.UTC).toString();
    }

    static String digits(int n) {
        StringBuilder sb = new StringBuilder();
        while (sb.length() < n) {
            sb.append(Math.abs(UUID.randomUUID().getMostSignificantBits()));
        }
        return sb.substring(0, n);
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static void assertNum(String expected, Object actual) {
        assertNotNull(actual, "expected " + expected + " but was null");
        BigDecimal a = actual instanceof JsonNode n ? new BigDecimal(n.asText())
                : actual instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(actual));
        assertEquals(0, new BigDecimal(expected).compareTo(a), "expected " + expected + " but was " + a);
    }

    String party(String name, String type) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO parties (id, name, party_type, address) VALUES (?, ?, ?, 'Jl. Uji No. 1, Jakarta')", id, name, type);
        return id;
    }

    void company(boolean separatePurchaseTax) throws Exception {
        JsonNode c = ok(put(TAX + "/company", map("isPkp", true, "npwp", COMPANY_NPWP, "taxName", "PT Uji Pajak",
                "taxAddress", "Jl. Pabrik 1", "vatRate", 12, "separatePurchaseTax", separatePurchaseTax)));
        assertEquals(COMPANY_NPWP16, c.get("npwp16").asText());
        assertEquals(COMPANY_NPWP16 + "000000", c.get("nitku22").asText());
        assertEquals(0, c.get("issues").size());
    }

    void resetCompany() {
        jdbc.update("UPDATE tax_company_profile SET separate_purchase_tax = FALSE WHERE id = 'default'");
    }

    BigDecimal jeSum(String entryNumber, String accountNumber, String side) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(ji." + side + "), 0) FROM journal_entry_accounts ji "
                        + "JOIN journal_entries j ON j.id = ji.journal_entry_id JOIN accounts a ON a.id = ji.account_id "
                        + "WHERE j.entry_number = ? AND a.account_number = ?",
                BigDecimal.class, entryNumber, accountNumber);
    }

    JsonNode salesInvoice(String partyId) throws Exception {
        return ok(post("/api/erp/sales/invoices", map("date", today(), "partyId", partyId,
                "items", List.of(map("itemName", "Jasa Giling", "itemType", "service", "quantity", 1, "unit", "jasa",
                        "rate", 5_000_000, "taxPct", 11, "pphPct", 2)))));
    }

    static JsonNode find(JsonNode array, String field, String value) {
        for (JsonNode n : array) {
            if (value.equals(n.path(field).asText())) {
                return n;
            }
        }
        return null;
    }

    @Test
    void output_tax_invoice_exports_coretax_xml_and_guards_invoice_cancel() throws Exception {
        asAdmin();
        company(false);
        String u = uid();
        String cust = party("Pelanggan PKP " + u, "Customer");
        JsonNode inv = salesInvoice(cust);
        String invId = inv.get("id").asText();
        String invNo = inv.get("invoiceNumber").asText();

        // Pembeli belum punya NPWP → kandidat memberi tahu kekurangannya.
        JsonNode cand = find(ok(get(TAX + "/invoices-out/candidates?search=" + invNo)), "id", invId);
        assertNotNull(cand);
        assertNum("5000000", cand.get("dpp"));
        assertNum("550000", cand.get("vat"));
        assertTrue(cand.get("issues").toString().contains("NPWP"), cand.toString());

        String npwp = digits(16);
        JsonNode profile = ok(put(TAX + "/parties/" + cust, map("npwp", npwp, "taxAddress", "Jl. Pembeli & Rekan <1>", "email", "ap@uji.test")));
        assertEquals(npwp + "000000", profile.get("nitku22").asText());
        assertEquals(0, profile.get("issues").size());

        JsonNode gen = ok(post(TAX + "/invoices-out/generate", map("ids", List.of(invId))));
        assertEquals(1, gen.get("created").asInt());
        String fpId = gen.get("ids").get(0).asText();
        // Invoice yang sama tidak dibuatkan faktur dua kali.
        JsonNode again = ok(post(TAX + "/invoices-out/generate", map("ids", List.of(invId))));
        assertEquals(0, again.get("created").asInt());
        assertTrue(again.get("skipped").get(0).get("reason").asText().contains("sudah dibuat"));

        // Tarif baris 11% dengan tarif undang-undang 12% → DPP Nilai Lain 11/12, kode transaksi 04.
        JsonNode fp = ok(get(TAX + "/invoices-out/" + fpId));
        assertEquals("Draft", fp.get("status").asText());
        assertEquals("04", fp.get("trxCode").asText());
        assertNum("5000000", fp.get("dpp"));
        assertNum("4583333.33", fp.get("otherTaxBase"));
        assertNum("550000", fp.get("vat"));
        assertNum("550000", fp.get("invoiceVat"));
        assertEquals(npwp, fp.get("buyerTin").asText());
        assertEquals("B", fp.get("items").get(0).get("opt").asText());
        assertEquals("UM.0030", fp.get("items").get(0).get("unitCode").asText());
        assertEquals(0, fp.get("issues").size(), fp.toString());

        JsonNode exp = ok(post(TAX + "/invoices-out/export", map("ids", List.of(fpId))));
        String xml = exp.get("xml").asText();
        assertEquals(1, exp.get("count").asInt());
        assertTrue(exp.get("fileName").asText().endsWith(".xml"));
        assertTrue(xml.contains("<TaxInvoiceBulk"), xml);
        assertTrue(xml.contains("<TIN>" + COMPANY_NPWP16 + "</TIN>"), xml);
        assertTrue(xml.contains("<TrxCode>04</TrxCode>"), xml);
        assertTrue(xml.contains("<RefDesc>" + invNo + "</RefDesc>"), xml);
        assertTrue(xml.contains("<SellerIDTKU>" + COMPANY_NPWP16 + "000000</SellerIDTKU>"), xml);
        assertTrue(xml.contains("<BuyerTin>" + npwp + "</BuyerTin>"), xml);
        assertTrue(xml.contains("<BuyerDocumentNumber>-</BuyerDocumentNumber>"), xml);
        assertTrue(xml.contains("<BuyerAdress>Jl. Pembeli &amp; Rekan &lt;1&gt;</BuyerAdress>"), xml);
        assertTrue(xml.contains("<TaxBase>5000000</TaxBase>"), xml);
        assertTrue(xml.contains("<OtherTaxBase>4583333.33</OtherTaxBase>"), xml);
        assertTrue(xml.contains("<VATRate>12</VATRate>"), xml);
        assertTrue(xml.contains("<VAT>550000</VAT>"), xml);
        assertEquals("Exported", ok(get(TAX + "/invoices-out/" + fpId)).get("status").asText());

        // Koreksi setelah ekspor mengembalikan faktur ke Draft (berkas lama basi).
        JsonNode edited = ok(put(TAX + "/invoices-out/" + fpId, map("notes", "revisi alamat")));
        assertEquals("Draft", edited.get("status").asText());
        assertEquals(npwp, edited.get("buyerTin").asText());

        // Nomor faktur dari Coretax.
        assertEquals(400, call(post(TAX + "/invoices-out/" + fpId + "/approve", map("number", "123"))).status());
        String fakturNo = "0400" + digits(13);
        JsonNode approved = ok(post(TAX + "/invoices-out/" + fpId + "/approve", map("number", fakturNo)));
        assertEquals("Approved", approved.get("status").asText());
        assertEquals(fakturNo, approved.get("fakturNumber").asText());
        assertEquals(400, call(put(TAX + "/invoices-out/" + fpId, map("notes", "x"))).status());

        // PPh yang dipotong pelanggan: catatan bukti potong masuk.
        JsonNode whCand = find(ok(get(TAX + "/withholdings/candidates?direction=In&search=" + invNo)), "id", invId);
        assertNotNull(whCand);
        assertNum("100000", whCand.get("amount"));
        JsonNode whGen = ok(post(TAX + "/withholdings/generate", map("direction", "In", "ids", List.of(invId))));
        String whId = whGen.get("ids").get(0).asText();
        JsonNode received = ok(post(TAX + "/withholdings/" + whId + "/issue", map("number", "BP-" + u)));
        assertEquals("Received", received.get("status").asText());
        assertEquals("In", received.get("direction").asText());

        // Faktur yang sudah disetujui DJP menahan pembatalan invoice.
        Result blocked = call(post("/api/erp/sales/invoices/" + invId + "/cancel", map()));
        assertEquals(400, blocked.status());
        assertTrue(blocked.error().contains("Faktur Pajak " + fakturNo), blocked.error());
        assertEquals("Submitted", jdbc.queryForObject("SELECT status FROM sales_invoices WHERE id = ?", String.class, invId));

        JsonNode cancelled = ok(post(TAX + "/invoices-out/" + fpId + "/cancel", map("reason", "Salah pembeli")));
        assertEquals("Cancelled", cancelled.get("status").asText());
        ok(post("/api/erp/sales/invoices/" + invId + "/cancel", map()));
        assertEquals("Cancelled", jdbc.queryForObject("SELECT status FROM tax_withholdings WHERE id = ?", String.class, whId));
    }

    @Test
    void non_tin_buyer_and_draft_faktur_follow_invoice_cancel() throws Exception {
        asAdmin();
        company(false);
        String u = uid();
        String cust = party("Pelanggan Perorangan " + u, "Customer");
        ok(put(TAX + "/parties/" + cust, map("idType", "Passport", "idNumber", "X" + u, "country", "SGP")));
        JsonNode inv = salesInvoice(cust);
        String invId = inv.get("id").asText();
        String fpId = ok(post(TAX + "/invoices-out/generate", map("ids", List.of(invId)))).get("ids").get(0).asText();
        String xml = ok(post(TAX + "/invoices-out/export", map("ids", List.of(fpId)))).get("xml").asText();
        assertTrue(xml.contains("<BuyerTin>0000000000000000</BuyerTin>"), xml);
        assertTrue(xml.contains("<BuyerDocument>Passport</BuyerDocument>"), xml);
        assertTrue(xml.contains("<BuyerCountry>SGP</BuyerCountry>"), xml);
        assertTrue(xml.contains("<BuyerDocumentNumber>X" + u + "</BuyerDocumentNumber>"), xml);
        assertTrue(xml.contains("<BuyerIDTKU>000000</BuyerIDTKU>"), xml);

        // Faktur yang belum disetujui ikut batal bersama invoice.
        ok(post("/api/erp/sales/invoices/" + invId + "/cancel", map()));
        assertEquals("Cancelled", ok(get(TAX + "/invoices-out/" + fpId)).get("status").asText());
        assertEquals(400, call(post(TAX + "/invoices-out/export", map("ids", List.of(fpId)))).status());
    }

    @Test
    void pkp_purchase_posts_input_vat_and_withholding_separately() throws Exception {
        asAdmin();
        try {
            company(true);
            String u = uid();
            String sup = party("Pemasok Jasa " + u, "Supplier");
            String supNpwp = digits(16);
            String codeId = jdbc.queryForObject("SELECT id FROM tax_withholding_codes WHERE code = '24-104-02'", String.class);
            ok(put(TAX + "/parties/" + sup, map("npwp", supNpwp, "pphCodeId", codeId)));

            // Jasa 2 × 50.000 + PPN 11% − PPh 2%: harga pokok 100.000, PPN & PPh tidak dilebur.
            JsonNode pi = ok(post("/api/erp/purchase/invoices", map("date", today(), "partyId", sup,
                    "items", List.of(map("itemName", "Jasa teknik mesin", "itemType", "service", "quantity", 2, "rate", 50000,
                            "taxPct", 11, "pphPct", 2)))));
            String piId = pi.get("id").asText();
            String piNo = pi.get("invoiceNumber").asText();
            assertNum("109000", pi.get("grandTotal"));
            String jv = "JV-" + piNo;
            assertNum("100000", jeSum(jv, "1.4.0", "debit"));
            assertNum("11000", jeSum(jv, "1.5.3", "debit"));
            assertNum("2000", jeSum(jv, "2.2.2", "credit"));
            assertNum("109000", jeSum(jv, "2.1.1", "credit"));

            // Faktur pajak masukan.
            JsonNode cand = find(ok(get(TAX + "/invoices-in/candidates?search=" + piNo)), "id", piId);
            assertNotNull(cand);
            assertNum("100000", cand.get("dpp"));
            assertNum("11000", cand.get("vat"));
            String fakturNo = "0400" + digits(13);
            Result created = call(post(TAX + "/invoices-in", map("purchaseInvoiceId", piId, "fakturNumber", fakturNo,
                    "fakturDate", today(), "dpp", 100000, "vat", 11000)));
            assertEquals(201, created.status(), String.valueOf(created.body()));
            String fmId = created.data().get("id").asText();
            assertEquals("Pending", created.data().get("creditStatus").asText());
            assertEquals(supNpwp, created.data().get("sellerTin").asText());
            Result dup = call(post(TAX + "/invoices-in", map("partyId", sup, "fakturNumber", fakturNo, "fakturDate", today(),
                    "dpp", 1, "vat", 0)));
            assertEquals(400, dup.status());
            assertTrue(dup.error().contains("sudah dicatat"), dup.error());

            String period = YearMonth.from(LocalDate.parse(today())).toString();
            Result late = call(post(TAX + "/invoices-in/" + fmId + "/credit",
                    map("status", "Credited", "period", YearMonth.parse(period).plusMonths(4).toString())));
            assertEquals(400, late.status());
            JsonNode credited = ok(post(TAX + "/invoices-in/" + fmId + "/credit", map("status", "Credited", "period", period)));
            assertEquals("Credited", credited.get("creditStatus").asText());
            assertEquals(period, credited.get("creditPeriod").asText());
            assertTrue(find(ok(get(TAX + "/invoices-in/candidates?search=" + piNo)), "id", piId) == null);

            // Bukti potong PPh 23 untuk pemasok.
            JsonNode whCand = find(ok(get(TAX + "/withholdings/candidates?direction=Out&search=" + piNo)), "id", piId);
            assertNotNull(whCand);
            assertNum("2000", whCand.get("amount"));
            JsonNode whGen = ok(post(TAX + "/withholdings/generate", map("direction", "Out", "ids", List.of(piId))));
            assertEquals(1, whGen.get("created").asInt());
            String whId = whGen.get("ids").get(0).asText();
            JsonNode whRow = find(ok(get(TAX + "/withholdings?direction=Out&search=" + piNo)).get("data"), "id", whId);
            assertNotNull(whRow);
            assertEquals("Draft", whRow.get("status").asText());
            assertEquals("24-104-02", whRow.get("taxObjectCode").asText());
            assertEquals("PPh23", whRow.get("article").asText());
            assertNum("100000", whRow.get("taxBase"));
            assertEquals(0, whRow.get("issues").size(), whRow.toString());

            JsonNode exp = ok(post(TAX + "/withholdings/export", map("ids", List.of(whId))));
            String xml = exp.get("xml").asText();
            assertTrue(xml.contains("<BpuBulk"), xml);
            assertTrue(xml.contains("<TIN>" + COMPANY_NPWP16 + "</TIN>"), xml);
            assertTrue(xml.contains("<CounterpartTin>" + supNpwp + "</CounterpartTin>"), xml);
            assertTrue(xml.contains("<TaxObjectCode>24-104-02</TaxObjectCode>"), xml);
            assertTrue(xml.contains("<TaxBase>100000</TaxBase>"), xml);
            assertTrue(xml.contains("<Rate>2</Rate>"), xml);
            assertTrue(xml.contains("<DocumentNumber>" + piNo + "</DocumentNumber>"), xml);

            JsonNode issued = ok(post(TAX + "/withholdings/" + whId + "/issue", map("number", "BPU-" + u)));
            assertEquals("Issued", issued.get("status").asText());

            // Bukti potong terbit menahan pembatalan invoice; setelah dibatalkan, invoice & faktur masukan ikut batal.
            Result blocked = call(post("/api/erp/purchase/invoices/" + piId + "/cancel", map()));
            assertEquals(400, blocked.status());
            assertTrue(blocked.error().contains("bukti potong"), blocked.error());
            ok(post(TAX + "/withholdings/" + whId + "/cancel", map()));
            ok(post("/api/erp/purchase/invoices/" + piId + "/cancel", map()));
            assertTrue(jdbc.queryForObject("SELECT is_cancelled FROM tax_invoices_in WHERE id = ?", Boolean.class, fmId));
            assertEquals("Cancelled", jdbc.queryForObject("SELECT status FROM journal_entries WHERE entry_number = ?", String.class, jv));
        } finally {
            resetCompany();
        }
    }

    @Test
    void vat_settlement_posts_period_journal_and_locks_credited_invoices() throws Exception {
        asAdmin();
        try {
            company(true);
            String u = uid();
            YearMonth prev = YearMonth.from(LocalDate.parse(today())).minusMonths(1);
            String period = prev.toString();
            String cust = party("Pelanggan Masa " + u, "Customer");
            ok(put(TAX + "/parties/" + cust, map("npwp", digits(16))));
            String sup = party("Pemasok Masa " + u, "Supplier");
            ok(put(TAX + "/parties/" + sup, map("npwp", digits(16))));

            JsonNode inv = salesInvoice(cust);
            String fpId = ok(post(TAX + "/invoices-out/generate", map("ids", List.of(inv.get("id").asText()),
                    "date", prev.atDay(15).toString()))).get("ids").get(0).asText();
            assertEquals(prev.atDay(15).toString(), ok(get(TAX + "/invoices-out/" + fpId)).get("fakturDate").asText());

            String fmId = ok(post(TAX + "/invoices-in", map("partyId", sup, "fakturNumber", "0400" + digits(13),
                    "fakturDate", prev.atDay(10).toString(), "dpp", 1_000_000, "vat", 110_000, "creditStatus", "Credited",
                    "creditPeriod", period))).get("id").asText();

            JsonNode preview = ok(get(TAX + "/vat-settlements/preview?period=" + period));
            assertNum("550000", preview.get("outputVat"));
            assertNum("110000", preview.get("inputVat"));
            assertNum("440000", preview.get("net"));
            assertNum("440000", preview.get("payable"));
            assertTrue(preview.get("settlement").isNull());
            assertTrue(preview.get("warnings").toString().contains("belum disetujui"), preview.toString());

            Result posted = call(post(TAX + "/vat-settlements", map("period", period, "journalDate", today())));
            assertEquals(201, posted.status(), String.valueOf(posted.body()));
            JsonNode settlement = posted.data().get("settlement");
            String jv = settlement.get("journalNumber").asText();
            assertEquals("JV-PPN-" + period.replace("-", ""), jv);
            assertNum("550000", jeSum(jv, "2.2.1", "debit"));
            assertNum("110000", jeSum(jv, "1.5.3", "credit"));
            assertNum("440000", jeSum(jv, "2.2.7", "credit"));

            Result twice = call(post(TAX + "/vat-settlements", map("period", period, "journalDate", today())));
            assertEquals(400, twice.status());
            assertTrue(twice.error().contains("sudah diselesaikan"), twice.error());

            // Faktur masukan yang dikreditkan pada masa yang sudah diselesaikan terkunci.
            Result locked = call(post(TAX + "/invoices-in/" + fmId + "/credit", map("status", "NotCredited")));
            assertEquals(400, locked.status());
            assertTrue(locked.error().contains("sudah diselesaikan"), locked.error());

            JsonNode recap = ok(get(TAX + "/recap?period=" + period));
            assertTrue(recap.get("outputs").size() >= 1);
            assertTrue(recap.get("inputs").size() >= 1);

            JsonNode afterCancel = ok(post(TAX + "/vat-settlements/" + settlement.get("id").asText() + "/cancel", map()));
            assertTrue(afterCancel.get("settlement").isNull());
            assertEquals("Cancelled", jdbc.queryForObject("SELECT status FROM journal_entries WHERE entry_number = ?", String.class, jv));
            ok(post(TAX + "/invoices-in/" + fmId + "/credit", map("status", "NotCredited")));

            // Posting ulang memakai nomor jurnal revisi.
            ok(post(TAX + "/invoices-in/" + fmId + "/credit", map("status", "Credited", "period", period)));
            JsonNode reposted = ok(post(TAX + "/vat-settlements", map("period", period, "journalDate", today())));
            assertEquals(jv + "-R2", reposted.get("settlement").get("journalNumber").asText());
            ok(post(TAX + "/vat-settlements/" + reposted.get("settlement").get("id").asText() + "/cancel", map()));
        } finally {
            resetCompany();
        }
    }

    @Test
    void master_data_and_rbac() throws Exception {
        asAdmin();
        String u = uid();
        JsonNode code = ok(post(TAX + "/withholding-codes", map("code", "24-104-" + u, "name", "Jasa uji " + u, "article", "PPh23", "rate", 2)));
        assertEquals(400, call(post(TAX + "/withholding-codes", map("code", "24-104-" + u, "name", "Dup", "article", "PPh23", "rate", 2))).status());
        assertTrue(ok(delete(TAX + "/withholding-codes/" + code.get("id").asText())).get("deleted").asBoolean());

        JsonNode units = ok(put(TAX + "/unit-codes", map("unit", "Zak" + u, "unitCode", "UM.0033")));
        assertNotNull(find(units.get("data"), "unit", ("zak" + u).toLowerCase()));
        assertEquals(400, call(put(TAX + "/unit-codes", map("unit", "x", "unitCode", "KG"))).status());
        assertEquals(400, call(put(TAX + "/company", map("isPkp", false, "separatePurchaseTax", true))).status());
        assertEquals(400, call(put(TAX + "/company", map("npwp", "123"))).status());
        assertFalse(ok(get(TAX + "/parties?limit=5")).get("data").isEmpty());
        assertTrue(ok(get(TAX + "/items?limit=5")).has("total"));

        // Viewer: boleh melihat, tidak boleh mengubah.
        asUser("viewer.tax@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(TAX + "/invoices-out")).status());
        assertEquals(403, call(post(TAX + "/invoices-out/generate", map("ids", List.of("x")))).status());
        assertEquals(403, call(put(TAX + "/company", map("isPkp", true))).status());
    }
}
