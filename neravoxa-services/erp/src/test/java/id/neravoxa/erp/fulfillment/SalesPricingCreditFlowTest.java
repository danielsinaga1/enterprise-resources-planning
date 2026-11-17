package id.neravoxa.erp.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harga jual & batas kredit: daftar harga (validasi, tingkat kuantitas, daftar pelanggan → bawaan, masa berlaku, satu
 * bawaan, hapus saat dipakai) dan batas kredit (pengelola saja, pemakaian = piutang + pesanan terbuka, mode tolak /
 * peringatan, persetujuan pelampauan, penahanan kredit menolak SO & Surat Jalan).
 */
class SalesPricingCreditFlowTest extends FulfillmentTestSupport {

    static final String SP = "/api/erp/sales-pricing";

    private JsonNode salesOrder(String party, String item, String name, int qty, int rate) throws Exception {
        return ok(post(SO, map("date", today(), "partyId", party, "taxPct", 0, "items", List.of(
                map("inventoryItemId", item, "itemName", name, "quantity", qty, "unit", "kg", "rate", rate, "discount", 0, "amount", qty * rate)))));
    }

    private String soStatus(String soId) {
        return jdbc.queryForObject("SELECT status FROM sales_orders WHERE id = ?", String.class, soId);
    }

    private static Map<String, Object> priceRow(String item, Object minQty, Object price, Object discount) {
        return map("inventoryItemId", item, "minQty", minQty, "price", price, "discountPct", discount);
    }

    @Test
    void price_lists_resolve_customer_list_then_default_with_tiers_and_validity() throws Exception {
        adminUserId();
        String cust = customer(uniq("Cust Harga"));
        String vip = customer(uniq("Cust VIP"));
        String name = uniq("Beras Harga");
        String item = item(name, "5000", "0");

        // ── Validasi ──
        assertEquals("Kode daftar harga wajib diisi.", call(post(SP + "/price-lists", map("name", "X"))).error());
        assertEquals("Baris 1: pilih satu barang atau satu jasa.",
                call(post(SP + "/price-lists", map("code", uniq("X"), "name", "X", "items", List.of(map("price", 1))))).error());
        assertEquals("Baris 2: barang/jasa dengan kuantitas minimum yang sama sudah ada di daftar ini.",
                call(post(SP + "/price-lists", map("code", uniq("X"), "name", "X", "items",
                        List.of(priceRow(item, 0, 100, 0), priceRow(item, "0.000", 90, 0))))).error());
        assertEquals("Tanggal berlaku sampai lebih awal dari tanggal berlaku mulai.",
                call(post(SP + "/price-lists", map("code", uniq("X"), "name", "X", "validFrom", "2026-02-01", "validTo", "2026-01-01"))).error());
        assertEquals("Baris 1: diskon harus antara 0 dan 100 persen.",
                call(post(SP + "/price-lists", map("code", uniq("X"), "name", "X", "items", List.of(priceRow(item, 0, 100, 120))))).error());

        // ── Daftar bawaan dengan dua tingkat kuantitas ──
        String stdCode = uniq("STD");
        Result created = call(post(SP + "/price-lists", map("code", stdCode, "name", "Harga standar", "isDefault", true,
                "items", List.of(priceRow(item, 0, 10000, 0), priceRow(item, 100, 9000, 2)))));
        assertEquals(201, created.status(), String.valueOf(created.body()));
        JsonNode std = created.data();
        String stdId = std.get("id").asText();
        assertEquals(2, std.get("items").size());
        assertEquals("Active", std.get("status").asText());
        assertTrue(std.get("isDefault").asBoolean());
        assertTrue(call(post(SP + "/price-lists", map("code", stdCode.toLowerCase(), "name", "Ganda"))).error().contains("sudah dipakai"));

        JsonNode p = ok(get(SP + "/price?partyId=" + cust + "&inventoryItemId=" + item + "&quantity=10"));
        assertTrue(p.get("found").asBoolean());
        assertAmount("10000", p.get("rate"));
        assertEquals("Default", p.get("source").asText());
        p = ok(get(SP + "/price?partyId=" + cust + "&inventoryItemId=" + item + "&quantity=150"));
        assertAmount("9000", p.get("rate"));
        assertAmount("2", p.get("discount"));
        assertAmount("100", p.get("minQty"));

        // ── Daftar harga pelanggan menang atas bawaan ──
        String vipCode = uniq("VIP");
        Map<String, Object> vipBody = map("code", vipCode, "name", "Harga VIP", "items", List.of(priceRow(item, 0, 8000, 5)));
        String vipId = ok(post(SP + "/price-lists", vipBody)).get("id").asText();
        JsonNode terms = ok(put(SP + "/customers/" + vip, map("priceListId", vipId)));
        assertEquals(vipCode, terms.get("priceListCode").asText());
        p = ok(get(SP + "/price?partyId=" + vip + "&inventoryItemId=" + item + "&quantity=150"));
        assertAmount("8000", p.get("rate"));
        assertAmount("5", p.get("discount"));
        assertEquals("Customer", p.get("source").asText());
        assertEquals(vipCode, p.get("priceListCode").asText());

        // Masa berlaku lewat → kembali ke daftar bawaan; tanggal dokumen di dalam masa berlaku → daftar pelanggan.
        vipBody.put("validFrom", "2020-01-01");
        vipBody.put("validTo", "2020-12-31");
        assertEquals("Expired", ok(put(SP + "/price-lists/" + vipId, vipBody)).get("status").asText());
        p = ok(get(SP + "/price?partyId=" + vip + "&inventoryItemId=" + item + "&quantity=1"));
        assertEquals("Default", p.get("source").asText());
        assertAmount("10000", p.get("rate"));
        p = ok(get(SP + "/price?partyId=" + vip + "&inventoryItemId=" + item + "&quantity=1&date=2020-06-01"));
        assertEquals("Customer", p.get("source").asText());

        JsonNode list = ok(get(SP + "/price-lists?search=" + vipCode));
        assertEquals(1, list.get("total").asInt());
        assertEquals(1, list.get("data").get(0).get("customerCount").asInt());
        assertEquals(1, list.get("data").get(0).get("itemCount").asInt());
        assertTrue(call(delete(SP + "/price-lists/" + vipId)).error().contains("masih dipakai 1 pelanggan"));

        // Hanya satu daftar bawaan: bawaan baru melepas yang lama.
        Map<String, Object> std2Body = map("code", uniq("STD2"), "name", "Harga 2027", "isDefault", true, "items", List.of(priceRow(item, 0, 11000, 0)));
        String std2Id = ok(post(SP + "/price-lists", std2Body)).get("id").asText();
        assertFalse(ok(get(SP + "/price-lists/" + stdId)).get("isDefault").asBoolean());
        assertAmount("11000", ok(get(SP + "/price?partyId=" + cust + "&inventoryItemId=" + item + "&quantity=150")).get("rate"));

        // Daftar bawaan nonaktif → tidak ada harga usulan.
        std2Body.put("isActive", false);
        ok(put(SP + "/price-lists/" + std2Id, std2Body));
        assertFalse(ok(get(SP + "/price?partyId=" + cust + "&inventoryItemId=" + item + "&quantity=1")).get("found").asBoolean());
        ok(delete(SP + "/price-lists/" + std2Id));
        assertEquals(404, call(get(SP + "/price-lists/" + std2Id)).status());

        // RBAC: Viewer boleh membaca harga usulan, tidak boleh mengubah daftar harga.
        asUser("viewer.harga@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(SP + "/price?inventoryItemId=" + item)).status());
        assertEquals(403, call(post(SP + "/price-lists", map("code", uniq("V"), "name", "V"))).status());
    }

    @Test
    void credit_limit_blocks_warns_overrides_and_hold_stops_sales_documents() throws Exception {
        adminUserId();
        String custName = uniq("Cust Kredit");
        String cust = customer(custName);
        String name = uniq("Beras Kredit");
        String item = item(name, "5000", "1000");
        try {
            // ── Hanya pengelola kredit (sales.credit_manage) yang boleh mengatur batas & penahanan ──
            asUser("akuntan.kredit@test.local", "ERP_ACCOUNTANT");
            assertFalse(ok(get(SP + "/settings")).get("canManageCredit").asBoolean());
            assertEquals(403, call(put(SP + "/settings", map("mode", "Block"))).status());
            assertEquals(403, call(put(SP + "/customers/" + cust, map("creditLimit", 1000000))).status());

            asAdmin();
            assertEquals(400, call(put(SP + "/settings", map("mode", "Kadang"))).status());
            JsonNode settings = ok(put(SP + "/settings", map("mode", "Block", "includeOpenOrders", true)));
            assertEquals("Block", settings.get("mode").asText());
            assertTrue(settings.get("canManageCredit").asBoolean());
            JsonNode terms = ok(put(SP + "/customers/" + cust, map("creditLimit", 1000000)));
            assertAmount("1000000", terms.get("creditLimit"));
            assertAmount("0", terms.get("exposure"));
            assertAmount("1000000", terms.get("available"));

            // ── SO 1 (800.000) lolos; nilainya ikut terhitung sebagai pesanan terbuka ──
            JsonNode so1 = salesOrder(cust, item, name, 80, 10000);
            String so1Id = so1.get("id").asText();
            JsonNode s1 = ok(post(SO + "/" + so1Id + "/submit", map()));
            assertTrue(s1.path("creditWarning").isMissingNode());
            terms = ok(get(SP + "/customers/" + cust));
            assertAmount("800000", terms.get("openOrders"));
            assertAmount("800000", terms.get("exposure"));

            // ── SO 2 (300.000) melampaui batas → ditolak ──
            String so2Id = salesOrder(cust, item, name, 30, 10000).get("id").asText();
            Result r = call(post(SO + "/" + so2Id + "/submit", map()));
            assertEquals(400, r.status());
            assertEquals("CREDIT_LIMIT", r.body().get("errorCode").asText());
            assertTrue(r.error().contains("lebih Rp 100.000"), r.error());
            // Akuntan tanpa kapabilitas tidak bisa menyetujui pelampauan.
            asUser("akuntan.kredit@test.local", "ERP_ACCOUNTANT");
            assertEquals("CREDIT_LIMIT", call(post(SO + "/" + so2Id + "/submit", map("creditOverride", true))).body().get("errorCode").asText());
            assertEquals("Draft", soStatus(so2Id));
            // Pengelola kredit menyetujui; persetujuan tercatat.
            asAdmin();
            JsonNode s2 = ok(post(SO + "/" + so2Id + "/submit", map("creditOverride", true)));
            assertEquals("Submitted", s2.get("status").asText());
            assertTrue(s2.get("creditWarning").asText().startsWith("Pelampauan batas kredit"), s2.toString());
            JsonNode d2 = ok(get(SO + "/" + so2Id));
            assertFalse(d2.path("creditOverrideBy").asText("").isBlank(), d2.toString());
            assertFalse(d2.path("creditOverrideAt").asText("").isBlank());
            JsonNode over = ok(get(SP + "/customers?filter=over&search=" + custName));
            assertEquals(1, over.get("total").asInt());
            assertTrue(over.get("data").get(0).get("isOverLimit").asBoolean());

            // ── Kirim & tagih 50 kg dari SO 1: pesanan terbuka turun, piutang naik ──
            String so1Item = so1.get("items").get(0).get("id").asText();
            JsonNode dlv = ok(post(SO + "/" + so1Id + "/generate-do", map("date", today(), "items", List.of(map("salesOrderItemId", so1Item, "quantity", 50)))));
            JsonNode dlvItem = dlv.get("items").get(0);
            ok(post(INVOICES, map("date", today(), "partyId", cust, "items", List.of(map("itemName", name, "itemType", "product",
                    "inventoryItemId", item, "warehouseId", dlvItem.get("warehouseId").asText(), "quantity", 50, "unit", "kg", "rate", 10000,
                    "taxPct", 0, "deliveryOrderItemId", dlvItem.get("id").asText())))));
            terms = ok(get(SP + "/customers/" + cust));
            assertAmount("500000", terms.get("arOutstanding"));
            assertAmount("600000", terms.get("openOrders"));
            assertAmount("1100000", terms.get("exposure"));
            assertAmount("-100000", terms.get("available"));

            // ── Mode peringatan: SO tetap tersimpan, respons membawa peringatan ──
            ok(put(SP + "/settings", map("mode", "Warn")));
            String so3Id = salesOrder(cust, item, name, 1, 10000).get("id").asText();
            JsonNode s3 = ok(post(SO + "/" + so3Id + "/submit", map()));
            assertTrue(s3.get("creditWarning").asText().contains("melampaui batas kredit"), s3.toString());

            // ── Penahanan kredit: wajib alasan; SO & Surat Jalan ditolak apa pun mode-nya ──
            assertEquals("Alasan penahanan kredit wajib diisi.", call(put(SP + "/customers/" + cust, map("isOnHold", true))).error());
            JsonNode held = ok(put(SP + "/customers/" + cust, map("isOnHold", true, "holdReason", "Giro tolak")));
            assertTrue(held.get("isOnHold").asBoolean());
            ok(put(SP + "/settings", map("mode", "Off")));
            String so4Id = salesOrder(cust, item, name, 1, 10000).get("id").asText();
            Result h = call(post(SO + "/" + so4Id + "/submit", map()));
            assertEquals("CREDIT_HOLD", h.body().get("errorCode").asText());
            assertTrue(h.error().contains("Giro tolak"), h.error());
            Result hd = call(post(DO, map("date", today(), "partyId", cust,
                    "items", List.of(map("inventoryItemId", item, "itemName", name, "quantity", 1, "unit", "kg")))));
            assertEquals("CREDIT_HOLD", hd.body().get("errorCode").asText());
            Result hg = call(post(SO + "/" + so1Id + "/generate-do", map("date", today(), "items", List.of(map("salesOrderItemId", so1Item, "quantity", 1)))));
            assertEquals("CREDIT_HOLD", hg.body().get("errorCode").asText());
            assertTrue(ok(get(SP + "/settings")).get("customersOnHold").asInt() >= 1);

            // ── Lepas penahanan → dokumen jalan lagi; batas dikosongkan = tanpa batas ──
            JsonNode released = ok(put(SP + "/customers/" + cust, map("isOnHold", false)));
            assertFalse(released.get("isOnHold").asBoolean());
            assertTrue(released.get("holdReason").isNull());
            assertEquals("Submitted", ok(post(SO + "/" + so4Id + "/submit", map())).get("status").asText());
            JsonNode unlimited = ok(put(SP + "/customers/" + cust, map("creditLimit", null)));
            assertTrue(unlimited.get("creditLimit").isNull());
            assertTrue(unlimited.get("available").isNull());
        } finally {
            asAdmin();
            ok(put(SP + "/settings", map("mode", "Off", "includeOpenOrders", true)));
        }
    }
}
