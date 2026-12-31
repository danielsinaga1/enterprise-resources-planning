package id.neravoxa.erp.barcode;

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
import java.util.concurrent.ThreadLocalRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Barcode gudang: barcode barang & kemasan (unik, GTIN disamakan panjangnya), pengenalan kode hasil pindai (label ERP dan
 * kode biasa, termasuk kode ganda), stok hasil pindai, data label, alokasi bertahap, dan RBAC.
 */
class BarcodeFlowTest extends ErpIntegrationTest {

    static final String BC = "/api/erp/barcodes";
    static final String LB = "/api/erp/lot-bin";

    static String uid() {
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    static String digits(int n) {
        StringBuilder s = new StringBuilder(String.valueOf(ThreadLocalRandom.current().nextInt(1, 10)));
        while (s.length() < n) {
            s.append(ThreadLocalRandom.current().nextInt(10));
        }
        return s.toString();
    }

    static String day(int offset) {
        return LocalDate.now(ZoneOffset.UTC).plusDays(offset).toString();
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static void assertNum(String expected, JsonNode actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(actual.asText())), "expected " + expected + " but was " + actual);
    }

    String item(String code) throws Exception {
        Result r = call(post("/api/erp/inventory/items", map("code", code, "name", "Barang " + code, "unit", "pcs")));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data().get("id").asText();
    }

    String warehouse() throws Exception {
        Result r = call(post("/api/erp/warehouses", map("code", "WH" + uid(), "name", "Gudang Pindai " + uid())));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data().get("id").asText();
    }

    String bin(String warehouseId, String code) throws Exception {
        return ok(post(LB + "/bins", map("warehouseId", warehouseId, "code", code))).get("id").asText();
    }

    JsonNode matches(String code) throws Exception {
        return ok(get(BC + "/resolve").param("code", code)).get("matches");
    }

    @Test
    void item_barcodes_are_unique_and_gtin_length_does_not_matter() throws Exception {
        asAdmin();
        String codeA = "BC-" + uid();
        String a = item(codeA);
        String b = item("BC-" + uid());
        String upc = digits(12);

        JsonNode created = ok(post(BC + "/items", map("itemId", a, "barcode", " " + upc + " ", "label", "Dus 12", "packQty", 12)));
        assertEquals(upc, created.get("barcode").asText());
        assertNum("12", created.get("packQty"));

        for (String scanned : List.of(upc, "0" + upc, "00" + upc)) {
            JsonNode m = matches(scanned);
            assertEquals(1, m.size(), m.toString());
            assertEquals("item", m.get(0).get("type").asText());
            assertEquals(a, m.get(0).get("itemId").asText());
            assertNum("12", m.get(0).get("packQty"));
            assertEquals("Dus 12", m.get(0).get("packLabel").asText());
        }

        assertTrue(call(post(BC + "/items", map("itemId", b, "barcode", "0" + upc))).error().contains("sudah dipakai " + codeA));
        assertTrue(call(post(BC + "/items", map("itemId", b, "barcode", codeA.toLowerCase()))).error().contains("sama dengan kode barang"));
        assertEquals("Isi per pindai harus lebih dari 0.", call(post(BC + "/items", map("itemId", b, "barcode", digits(13), "packQty", 0))).error());
        assertTrue(call(post(BC + "/items", map("itemId", b, "barcode", "NVX1:I:" + b))).error().contains("label cetakan ERP"));
        assertEquals("Barang tidak ditemukan.", call(post(BC + "/items", map("itemId", "tidak-ada", "barcode", digits(13)))).error());

        // Kode barang tetap dikenali dengan isi 1; barcode = kode sendiri hanya muncul sekali dan membawa isi kemasannya.
        assertNum("1", matches(codeA.toLowerCase()).get(0).get("packQty"));
        ok(post(BC + "/items", map("itemId", a, "barcode", codeA, "packQty", 5)));
        assertEquals(1, matches(codeA).size());
        assertNum("5", matches(codeA).get(0).get("packQty"));

        String id = created.get("id").asText();
        assertNum("24", ok(put(BC + "/items/" + id, map("itemId", a, "barcode", upc, "packQty", 24))).get("packQty"));
        assertTrue(call(put(BC + "/items/" + id, map("itemId", b, "barcode", upc))).error().contains("tidak bisa diganti"));
        assertEquals(2, ok(get(BC + "/items").param("itemId", a)).get("total").asInt());
        ok(delete(BC + "/items/" + id));
        assertEquals(0, matches(upc).size());
        assertEquals(404, call(delete(BC + "/items/" + id)).status());

        assertEquals("Kode kosong.", call(get(BC + "/resolve").param("code", "  ")).error());
        assertEquals(400, call(get(BC + "/resolve").param("code", "x".repeat(201))).status());
    }

    @Test
    void labels_resolve_to_one_record_while_plain_codes_may_be_ambiguous() throws Exception {
        asAdmin();
        ok(put(LB + "/settings", map("isEnabled", true, "startDate", day(0), "expiryWarningDays", 30)));
        String u = uid();
        String wh1 = warehouse();
        String wh2 = warehouse();
        String bin1 = bin(wh1, "R-" + u);
        String bin2 = bin(wh2, "R-" + u);

        JsonNode plain = ok(get(BC + "/resolve").param("code", "r-" + u).param("warehouseId", wh2)).get("matches");
        assertEquals(2, plain.size(), plain.toString());
        assertEquals(bin2, plain.get(0).get("id").asText(), "rak gudang yang sedang dipakai didahulukan");

        JsonNode label = ok(get(BC + "/labels").param("type", "bin").param("warehouseId", wh1)).get("data");
        assertEquals(1, label.size());
        assertEquals("NVX1:B:" + bin1, label.get(0).get("payload").asText());
        JsonNode one = ok(get(BC + "/resolve").param("code", label.get(0).get("payload").asText()));
        assertTrue(one.get("isLabel").asBoolean());
        assertEquals(1, one.get("matches").size());
        assertEquals(bin1, one.get("matches").get(0).get("id").asText());
        assertEquals(wh1, one.get("matches").get(0).get("warehouseId").asText());

        assertEquals(0, matches("NVX1:L:tidak-ada").size());
        assertFalse(ok(get(BC + "/resolve").param("code", "NVX1:X:1")).get("isLabel").asBoolean());
        assertTrue(call(get(BC + "/labels").param("type", "mobil")).error().contains("Jenis label"));
        for (String type : List.of("item", "lot", "serial")) {
            assertEquals(200, call(get(BC + "/labels").param("type", type).param("search", u)).status(), type);
        }
    }

    @Test
    void scanned_putaway_appends_and_stock_shows_where_it_went() throws Exception {
        asAdmin();
        ok(put(LB + "/settings", map("isEnabled", true, "startDate", day(0), "expiryWarningDays", 30)));
        String u = uid();
        String wh = warehouse();
        String b1 = bin(wh, "P1-" + u);
        String b2 = bin(wh, "P2-" + u);
        String item = item("PA-" + u);
        ok(put(LB + "/items/" + item, map("trackLots", true, "trackExpiry", false)));
        Result mv = call(post("/api/erp/inventory/movements", map("itemId", item, "warehouseId", wh, "movementType", "In", "quantity", 10,
                "unitCost", 1000, "date", day(0))));
        assertEquals(201, mv.status(), String.valueOf(mv.body()));
        String url = LB + "/movements/" + mv.data().get("id").asText() + "/allocations";

        assertNum("6", ok(post(url, map("lines", List.of(map("binId", b1, "lotNumber", "LOT-" + u, "quantity", 4))))).get("remaining"));
        String lot = matches("lot-" + u).get(0).get("lotId").asText();
        assertTrue(call(post(url, map("lines", List.of(map("binId", b2, "lotId", lot, "quantity", 7))))).error().contains("melebihi"));
        JsonNode done = ok(post(url, map("lines", List.of(map("binId", b2, "lotId", lot, "quantity", 6)))));
        assertNum("0", done.get("remaining"));
        assertEquals(2, done.get("allocations").size(), "baris pertama tidak tertimpa");
        assertEquals("Isi minimal satu baris alokasi.", call(post(url, map("lines", List.of()))).error());

        JsonNode byItem = ok(get(BC + "/stock").param("type", "item").param("id", item));
        assertNum("10", byItem.get("warehouses").get(0).get("quantity"));
        assertEquals(2, byItem.get("locations").size());
        assertEquals(2, ok(get(BC + "/stock").param("type", "lot").param("id", lot)).get("locations").size());
        JsonNode byBin = ok(get(BC + "/stock").param("type", "bin").param("id", b2));
        assertEquals(1, byBin.get("locations").size());
        assertNum("6", byBin.get("locations").get(0).get("quantity"));
        assertEquals(404, call(get(BC + "/stock").param("type", "lot").param("id", "tidak-ada")).status());
        assertEquals(400, call(get(BC + "/stock").param("type", "pick").param("id", "x")).status());
    }

    @Test
    void viewer_can_scan_but_not_register_barcodes() throws Exception {
        asAdmin();
        String code = "RB-" + uid();
        String item = item(code);
        asUser("viewer-barcode@neravoxa.test", "ERP_VIEWER");
        assertEquals(200, call(get(BC + "/resolve").param("code", code)).status());
        assertEquals(403, call(post(BC + "/items", map("itemId", item, "barcode", digits(13)))).status());
        assertEquals(403, call(delete(BC + "/items/x")).status());
    }
}
