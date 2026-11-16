package id.neravoxa.erp.manufacturing;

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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MRP bertingkat: Beras Kemasan (BOM: beras premium + karung) ← Beras Premium (BOM: gabah). Permintaan SPK produk jadi
 * dipecah ke bahan setengah jadi (saran produksi) lalu ke gabah (saran beli), dikurangi stok & SPP terbuka; stok minimum;
 * struktur BOM bertingkat; BOM melingkar; tindak lanjut SPK/SPP dari MRP; SPK komponen & SPP dari kekurangan SPK.
 */
class MrpFlowTest extends ErpIntegrationTest {

    static final String BOMS = "/api/erp/boms";
    static final String SPK = "/api/erp/production-orders";
    static final String MRP = "/api/erp/mrp";

    static String uid() {
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase();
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
        assertNotNull(actual, "expected " + expected + " but node missing");
        assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(actual.asText())), "expected " + expected + " but was " + actual);
    }

    static JsonNode find(JsonNode array, String field, String value) {
        for (JsonNode n : array) {
            if (value.equals(n.path(field).asText())) {
                return n;
            }
        }
        return null;
    }

    String item(String name, String unit) throws Exception {
        Result r = call(post("/api/erp/inventory/items", map("code", "MR-" + uid(), "name", name + " " + uid(), "unit", unit)));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data().get("id").asText();
    }

    void stockIn(String itemId, String wh, Object qty, Object unitCost) throws Exception {
        Result r = call(post("/api/erp/inventory/movements", map("itemId", itemId, "warehouseId", wh, "movementType", "In", "quantity", qty,
                "unitCost", unitCost, "date", day(0))));
        assertEquals(201, r.status(), String.valueOf(r.body()));
    }

    String bom(String itemId, Object output, List<Map<String, Object>> lines) throws Exception {
        return ok(post(BOMS, map("itemId", itemId, "version", "1", "outputQty", output, "lines", lines))).get("id").asText();
    }

    static Map<String, Object> input(String itemId, Object qty) {
        return map("lineType", "Input", "itemId", itemId, "quantity", qty);
    }

    JsonNode mrp(String query) throws Exception {
        return ok(get(MRP + query));
    }

    @Test
    void multi_level_mrp_cycles_and_follow_up() throws Exception {
        asAdmin();
        String wh = ok(post("/api/erp/warehouses", map("code", "WM" + uid(), "name", "Gudang MRP " + uid()))).get("id").asText();
        String fg = item("Beras Kemasan 5kg", "pcs");
        String beras = item("Beras Premium", "kg");
        String gabah = item("Gabah", "kg");
        String karung = item("Karung 5kg", "pcs");
        stockIn(beras, wh, 20, 9000);
        stockIn(gabah, wh, 100, 5000);
        stockIn(karung, wh, 3, 2000);
        // 10 kemasan ← 50 kg beras + 10 karung; 100 kg beras ← 160 kg gabah.
        String fgBom = bom(fg, 10, List.of(input(beras, 50), input(karung, 10)));
        bom(beras, 100, List.of(input(gabah, 160)));

        // Permintaan: SPK 20 kemasan (Draft) → beras 100 kg, karung 20. Pasokan: SPP draft 1 karung.
        String fgOrder = ok(post(SPK, map("date", day(0), "itemId", fg, "plannedQty", 20, "warehouseId", wh, "plannedStart", day(5)))).get("id").asText();
        Result pr = call(post("/api/erp/purchase-requisitions", map("date", day(0), "items", List.of(map("inventoryItemId", karung, "quantity", 1)))));
        assertEquals(201, pr.status(), String.valueOf(pr.body()));

        JsonNode run = mrp("");
        JsonNode rows = run.get("rows");
        JsonNode rFg = find(rows, "itemId", fg);
        assertEquals("None", rFg.get("action").asText(), "produk jadi tertutup SPK-nya sendiri");
        assertEquals(0, rFg.get("level").asInt());
        assertNum("20", rFg.get("orderSupply"));
        JsonNode rBeras = find(rows, "itemId", beras);
        assertEquals("Produce", rBeras.get("action").asText());
        assertEquals(1, rBeras.get("level").asInt());
        assertNum("100", rBeras.get("orderDemand"));
        assertNum("20", rBeras.get("onHand"));
        assertNum("80", rBeras.get("suggestedQty"));
        JsonNode rGabah = find(rows, "itemId", gabah);
        assertEquals("Buy", rGabah.get("action").asText());
        assertEquals(2, rGabah.get("level").asInt(), "komponen dari komponen = level 2");
        assertNum("128", rGabah.get("dependentDemand"));
        assertNum("28", rGabah.get("suggestedQty"));
        assertTrue(rGabah.get("dependentFrom").toString().contains("Beras Premium"), rGabah.toString());
        JsonNode rKarung = find(rows, "itemId", karung);
        assertEquals("Buy", rKarung.get("action").asText());
        assertNum("1", rKarung.get("requisitionSupply"));
        assertNum("16", rKarung.get("suggestedQty"));

        // Stok minimum gabah 50 → kebutuhan beli 128 + 50 − 100 = 78.
        jdbc.update("UPDATE inventory_items SET minimum_stock = 50 WHERE id = ?", gabah);
        assertNum("78", find(mrp("?includeSafety=true").get("rows"), "itemId", gabah).get("suggestedQty"));
        assertNum("28", find(mrp("").get("rows"), "itemId", gabah).get("suggestedQty"));

        // Struktur bertingkat 20 kemasan: beras 100 (ber-BOM) → gabah 160; karung 20. Bahan dasar: gabah 160, karung 20.
        JsonNode tree = ok(get(BOMS + "/" + fgBom + "/explode?qty=20"));
        JsonNode tBeras = find(tree.get("rows"), "itemId", beras);
        assertEquals(1, tBeras.get("level").asInt());
        assertTrue(tBeras.get("manufactured").asBoolean());
        assertEquals(2, find(tree.get("rows"), "itemId", gabah).get("level").asInt());
        assertNum("160", find(tree.get("materials"), "itemId", gabah).get("quantity"));
        assertNum("20", find(tree.get("materials"), "itemId", karung).get("quantity"));
        assertNull(find(tree.get("materials"), "itemId", beras), "setengah jadi tidak termasuk bahan dasar");
        // 160 × 5.000 + 20 × 2.000 = 840.000 → 42.000 per kemasan
        assertNum("42000", tree.get("unitCost"));

        // BOM melingkar ditolak saat disimpan (gabah ← kemasan ← beras ← gabah).
        Result loop = call(post(BOMS, map("itemId", gabah, "version", "1", "outputQty", 1, "lines", List.of(input(fg, 1)))));
        assertEquals(400, loop.status());
        assertTrue(loop.error().contains("melingkar"), loop.error());
        // Data lama yang terlanjur melingkar (disisipkan langsung): MRP & struktur BOM tetap aman dan melaporkannya.
        String cyclic = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO boms (id, bom_number, item_id, version, output_qty, is_active, is_default) VALUES (?, ?, ?, 'X', 1, TRUE, TRUE)",
                cyclic, "BOM-LOOP-" + uid(), gabah);
        jdbc.update("INSERT INTO bom_lines (id, bom_id, line_no, line_type, item_id, quantity) VALUES (?, ?, 1, 'Input', ?, 1)",
                UUID.randomUUID().toString(), cyclic, fg);
        JsonNode cyc = mrp("");
        assertTrue(cyc.get("warnings").toString().contains("melingkar"), cyc.get("warnings").toString());
        assertNull(find(cyc.get("rows"), "itemId", gabah));
        assertTrue(ok(get(BOMS + "/" + fgBom + "/explode?qty=20")).get("warnings").toString().contains("melingkar"));
        ok(delete(BOMS + "/" + cyclic));
        assertNotNull(find(mrp("").get("rows"), "itemId", gabah));

        // Tindak lanjut: SPK beras 80 dari MRP → beras tertutup; kebutuhan gabah kini dari SPK baru (masih beli 28).
        JsonNode created = ok(post(MRP + "/orders", map("warehouseId", wh, "plannedEnd", day(4),
                "lines", List.of(map("itemId", beras, "quantity", 80)))));
        assertEquals(1, created.get("orders").size());
        assertTrue(created.get("orders").get(0).get("orderNumber").asText().startsWith("SPK-"));
        rows = mrp("").get("rows");
        assertEquals("None", find(rows, "itemId", beras).get("action").asText());
        assertNum("128", find(rows, "itemId", gabah).get("orderDemand"));
        assertNum("28", find(rows, "itemId", gabah).get("suggestedQty"));

        // SPP dari saran beli → gabah & karung tertutup SPP.
        JsonNode req = ok(post(MRP + "/requisition", map("warehouseId", wh, "lines", List.of(
                map("itemId", gabah, "quantity", 28), map("itemId", karung, "quantity", 16)))));
        assertEquals("Draft", req.get("status").asText());
        assertEquals(2, req.get("items").size());
        rows = mrp("").get("rows");
        assertEquals("None", find(rows, "itemId", gabah).get("action").asText());
        assertEquals("None", find(rows, "itemId", karung).get("action").asText());
        assertEquals(400, call(post(MRP + "/orders", map("warehouseId", wh, "lines", List.of()))).status());

        // Dari SPK produk jadi: bahan ber-BOM → SPK komponen; SPP hanya untuk bahan beli.
        JsonNode detail = ok(get(SPK + "/" + fgOrder));
        assertTrue(find(detail.get("lines"), "itemId", beras).get("manufactured").asBoolean());
        assertFalse(find(detail.get("lines"), "itemId", karung).get("manufactured").asBoolean());
        JsonNode subs = ok(post(SPK + "/" + fgOrder + "/sub-orders", map()));
        assertEquals(1, subs.get("orders").size());
        assertNum("80", subs.get("orders").get(0).get("plannedQty"));
        JsonNode sub = ok(get(SPK + "/" + subs.get("orders").get(0).get("id").asText()));
        assertEquals(beras, sub.get("itemId").asText());
        assertEquals(day(5), sub.get("plannedEnd").asText(), "komponen ditargetkan selesai saat induk mulai");
        JsonNode prFromOrder = ok(post(SPK + "/" + fgOrder + "/requisition", map()));
        assertEquals(1, prFromOrder.get("items").size(), prFromOrder.toString());
        assertNum("17", prFromOrder.get("items").get(0).get("quantity"));

        // RBAC: tanpa modul Produksi tidak bisa melihat MRP.
        asUser("viewer.mrp@test.local", "ERP_VIEWER");
        assertEquals(403, call(get(MRP)).status());
    }
}
