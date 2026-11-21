package id.neravoxa.erp.taxation;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.support.ErpIntegrationTest;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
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
 * PPh pembelian per pemasok × barang: aturan (jenis PPh, tarif khusus, tidak dipotong) menimpa jenis PPh barang; default pemasok
 * hanya untuk baris tanpa barang; jenis PPh nonaktif dilewati; bukti potong memakai jenis PPh aturan; jenis PPh yang dipakai aturan
 * dinonaktifkan, bukan dihapus; RBAC (default PPh lewat izin faktur pembelian).
 */
class PphRuleFlowTest extends ErpIntegrationTest {

    static final String TAX = "/api/erp/taxation";

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static void assertNum(String expected, JsonNode actual) {
        assertNotNull(actual, "expected " + expected);
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(actual.asText())), "expected " + expected + " but was " + actual);
    }

    String party(String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO parties (id, name, party_type) VALUES (?, ?, 'Supplier')", id, name);
        return id;
    }

    String code(String code) {
        return jdbc.queryForObject("SELECT id FROM tax_withholding_codes WHERE code = ?", String.class, code);
    }

    @Test
    void supplier_item_rules_drive_purchase_withholding() throws Exception {
        asAdmin();
        String u = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        String sewa = code("24-104-01");
        String teknik = code("24-104-02");
        String bangunan = code("28-403-02");
        String itemA = ok(post("/api/erp/inventory/items", map("code", "PA-" + u, "name", "Sewa alat " + u, "unit", "unit"))).get("id").asText();
        String itemB = ok(post("/api/erp/inventory/items", map("code", "PB-" + u, "name", "Suku cadang " + u, "unit", "pcs"))).get("id").asText();
        String itemC = ok(post("/api/erp/inventory/items", map("code", "PC-" + u, "name", "Bahan " + u, "unit", "kg"))).get("id").asText();
        String s1 = party("Pemasok Satu " + u);
        String s2 = party("Pemasok Dua " + u);

        // Default per barang (A) dan per pemasok (S1).
        ok(put(TAX + "/items/inventory/" + itemA, map("pphCodeId", sewa)));
        ok(put(TAX + "/parties/" + s1, map("pphCodeId", teknik)));

        // ── Aturan pemasok × barang ──
        assertTrue(call(put(TAX + "/pph-rules", map("itemId", itemA, "pphCodeId", bangunan))).error().contains("Pemasok wajib"));
        assertTrue(call(put(TAX + "/pph-rules", map("partyId", s1, "itemId", itemA, "rateOverride", 4))).error().contains("bersama jenis PPh"));
        assertTrue(call(put(TAX + "/pph-rules", map("partyId", s1, "itemId", itemA, "pphCodeId", bangunan, "rateOverride", 150))).error()
                .contains("antara 0 dan 100"));
        JsonNode r1 = ok(put(TAX + "/pph-rules", map("partyId", s1, "itemId", itemA, "pphCodeId", bangunan, "rateOverride", 4, "notes", "SKB sebagian")));
        assertNum("4", r1.get("rate"));
        assertFalse(r1.get("exempt").asBoolean());
        JsonNode r1b = ok(put(TAX + "/pph-rules", map("partyId", s1, "itemId", itemA, "pphCodeId", bangunan)));
        assertEquals(r1.get("id").asText(), r1b.get("id").asText(), "satu aturan per pasangan (upsert)");
        assertNum("10", r1b.get("rate"));
        JsonNode r2 = ok(put(TAX + "/pph-rules", map("partyId", s1, "itemId", itemB)));
        assertTrue(r2.get("exempt").asBoolean());
        assertNum("0", r2.get("rate"));
        assertEquals(2, ok(get(TAX + "/pph-rules?partyId=" + s1)).get("total").asInt());
        assertEquals(1, ok(get(TAX + "/pph-rules?search=Suku cadang " + u)).get("total").asInt());

        // ── Penentuan PPh untuk faktur pembelian ──
        JsonNode d1 = ok(get("/api/erp/purchase/invoices/pph-defaults?partyId=" + s1 + "&itemIds=" + itemA + "," + itemB + "," + itemC));
        assertEquals("28-403-02", d1.get("items").get(itemA).get("code").asText());
        assertEquals("party-item", d1.get("items").get(itemA).get("source").asText());
        assertNum("10", d1.get("items").get(itemA).get("rate"));
        assertEquals("party-item-exempt", d1.get("items").get(itemB).get("source").asText());
        assertTrue(d1.get("items").get(itemB).get("codeId").isNull());
        assertTrue(d1.get("items").get(itemC).isNull(), "barang tanpa aturan tidak ikut default pemasok");
        assertEquals("24-104-02", d1.get("party").get("code").asText());
        JsonNode d2 = ok(get("/api/erp/purchase/invoices/pph-defaults?partyId=" + s2 + "&itemIds=" + itemA + "," + itemB));
        assertEquals("item", d2.get("items").get(itemA).get("source").asText());
        assertEquals("24-104-01", d2.get("items").get(itemA).get("code").asText());
        assertTrue(d2.get("items").get(itemB).isNull());
        assertTrue(d2.get("party").isNull());

        // ── Bukti potong memakai jenis PPh aturan (bukan jenis PPh barang) ──
        String wh = jdbc.queryForObject("SELECT id FROM warehouses WHERE code = 'GDG-UTAMA'", String.class);
        JsonNode gr = ok(post("/api/erp/goods-receipts", map("date", today, "partyId", s1, "items", List.of(map("inventoryItemId", itemA,
                "warehouseId", wh, "itemName", "Sewa alat", "quantity", 2, "unit", "unit", "lockedUnitCost", 500000)))));
        String grItem = ok(get("/api/erp/goods-receipts/" + gr.get("id").asText())).get("items").get(0).get("id").asText();
        JsonNode pi = ok(post("/api/erp/purchase/invoices", map("date", today, "partyId", s1, "items", List.of(map("itemName", "Sewa alat",
                "inventoryItemId", itemA, "warehouseId", wh, "quantity", 2, "unit", "unit", "rate", 500000, "pphPct", 10,
                "goodsReceiptItemId", grItem)))));
        String piId = pi.get("id").asText();
        JsonNode gen = ok(post(TAX + "/withholdings/generate", map("direction", "Out", "ids", List.of(piId))));
        assertEquals(1, gen.get("created").asInt());
        JsonNode wh1 = ok(get(TAX + "/withholdings?direction=Out&search=" + pi.get("invoiceNumber").asText())).get("data").get(0);
        assertEquals("28-403-02", wh1.get("taxObjectCode").asText());
        assertNum("100000", wh1.get("amount"));

        // ── Jenis PPh nonaktif dilewati; jenis yang dipakai aturan tidak dihapus ──
        jdbc.update("UPDATE tax_withholding_codes SET is_active = FALSE WHERE id = ?", bangunan);
        try {
            JsonNode d3 = ok(get("/api/erp/purchase/invoices/pph-defaults?partyId=" + s1 + "&itemIds=" + itemA));
            assertEquals("item", d3.get("items").get(itemA).get("source").asText());
            assertTrue(call(put(TAX + "/pph-rules", map("partyId", s2, "itemId", itemA, "pphCodeId", bangunan))).error().contains("nonaktif"));
        } finally {
            jdbc.update("UPDATE tax_withholding_codes SET is_active = TRUE WHERE id = ?", bangunan);
        }
        String temp = ok(post(TAX + "/withholding-codes", map("code", "T-" + u, "name", "Uji " + u, "article", "PPh23", "rate", 2)))
                .get("id").asText();
        ok(put(TAX + "/pph-rules", map("partyId", s2, "itemId", itemC, "pphCodeId", temp)));
        JsonNode del = ok(delete(TAX + "/withholding-codes/" + temp));
        assertFalse(del.get("deleted").asBoolean(), "dipakai aturan → dinonaktifkan");

        // ── Hapus aturan ──
        assertEquals(204, call(delete(TAX + "/pph-rules/" + r2.get("id").asText())).status());
        assertEquals(404, call(delete(TAX + "/pph-rules/" + r2.get("id").asText())).status());

        // ── RBAC: default PPh lewat izin faktur pembelian; aturan butuh hak modul Pajak ──
        asUser("viewer.pph." + u.toLowerCase() + "@test.local", "ERP_VIEWER");
        assertEquals(403, call(get("/api/erp/purchase/invoices/pph-defaults?partyId=" + s1)).status(), "viewer tanpa izin faktur pembelian");
        assertEquals(200, call(get(TAX + "/pph-rules")).status());
        assertEquals(403, call(put(TAX + "/pph-rules", map("partyId", s1, "itemId", itemC, "pphCodeId", teknik))).status());
    }
}
