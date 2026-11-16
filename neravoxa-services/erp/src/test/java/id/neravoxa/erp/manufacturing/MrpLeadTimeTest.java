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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MRP berbasis waktu: kebutuhan bertanggal (rencana mulai SPK), lead time produksi & beli, pesanan minimum dan
 * kelipatan, beberapa rencana pesanan per item, penanda terlambat, dan SPK yang dibuat mengikuti jadwal saran.
 */
class MrpLeadTimeTest extends ErpIntegrationTest {

    static final String MRP = "/api/erp/mrp";
    static final String SPK = "/api/erp/production-orders";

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
        Result r = call(post("/api/erp/inventory/items", map("code", "LT-" + uid(), "name", name + " " + uid(), "unit", unit)));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data().get("id").asText();
    }

    void stockIn(String itemId, String wh, Object qty) throws Exception {
        assertEquals(201, call(post("/api/erp/inventory/movements", map("itemId", itemId, "warehouseId", wh, "movementType", "In", "quantity", qty,
                "unitCost", 1000, "date", day(0)))).status());
    }

    @Test
    void lead_times_lot_sizing_and_dated_planned_orders() throws Exception {
        asAdmin();
        String wh = ok(post("/api/erp/warehouses", map("code", "WL" + uid(), "name", "Gudang LT " + uid()))).get("id").asText();
        String fg = item("Kemasan LT", "pcs");
        String beras = item("Beras LT", "kg");
        String gabah = item("Gabah LT", "kg");
        stockIn(beras, wh, 20);
        stockIn(gabah, wh, 100);
        ok(post("/api/erp/boms", map("itemId", fg, "version", "1", "outputQty", 10, "lines", List.of(map("lineType", "Input", "itemId", beras, "quantity", 50)))));
        ok(post("/api/erp/boms", map("itemId", beras, "version", "1", "outputQty", 100, "lines", List.of(map("lineType", "Input", "itemId", gabah, "quantity", 160)))));

        // Parameter perencanaan: validasi & simpan.
        assertEquals(400, call(put(MRP + "/items/" + gabah, map("purchaseLeadDays", -1))).status());
        assertEquals(400, call(put(MRP + "/items/" + gabah, map("orderMultiple", 0))).status());
        ok(put(MRP + "/items/" + beras, map("productionLeadDays", 3)));
        JsonNode gp = ok(put(MRP + "/items/" + gabah, map("purchaseLeadDays", 10, "minOrderQty", 50, "orderMultiple", 25)));
        assertEquals(10, gp.get("purchaseLeadDays").asInt());
        assertNum("25", ok(get(MRP + "/items/" + gabah)).get("orderMultiple"));

        // SPK 20 kemasan mulai H+5 → beras 100 kg dibutuhkan H+5.
        ok(post(SPK, map("date", day(0), "itemId", fg, "plannedQty", 20, "warehouseId", wh, "plannedStart", day(5))));
        JsonNode rows = ok(get(MRP)).get("rows");
        JsonNode rBeras = find(rows, "itemId", beras);
        assertEquals("Produce", rBeras.get("action").asText());
        assertNum("80", rBeras.get("suggestedQty"));
        assertEquals(day(5), rBeras.get("dueDate").asText());
        assertEquals(day(2), rBeras.get("releaseDate").asText(), "mulai = jatuh tempo − lead time produksi 3 hari");
        assertFalse(rBeras.get("late").asBoolean());
        assertEquals(3, rBeras.get("leadDays").asInt());
        // Gabah dibutuhkan saat beras mulai (H+2): kurang 28 → pesanan minimum 50 (kelipatan 25); rilis H−8 = terlambat.
        JsonNode rGabah = find(rows, "itemId", gabah);
        assertEquals("Buy", rGabah.get("action").asText());
        assertNum("50", rGabah.get("suggestedQty"));
        assertEquals(day(2), rGabah.get("dueDate").asText());
        assertEquals(day(-8), rGabah.get("releaseDate").asText());
        assertTrue(rGabah.get("late").asBoolean());
        assertTrue(ok(get(MRP)).get("summary").get("late").asInt() >= 1);

        // SPK kedua mulai H+20 → beras punya dua rencana pesanan; gabah 50 (H+2) lalu 150 (H+17, kelipatan 25).
        ok(post(SPK, map("date", day(0), "itemId", fg, "plannedQty", 20, "warehouseId", wh, "plannedStart", day(20))));
        rows = ok(get(MRP)).get("rows");
        rBeras = find(rows, "itemId", beras);
        assertEquals(2, rBeras.get("plannedOrders").size());
        assertNum("180", rBeras.get("suggestedQty"));
        JsonNode second = rBeras.get("plannedOrders").get(1);
        assertEquals(day(20), second.get("dueDate").asText());
        assertEquals(day(17), second.get("releaseDate").asText());
        rGabah = find(rows, "itemId", gabah);
        assertEquals(2, rGabah.get("plannedOrders").size());
        assertNum("50", rGabah.get("plannedOrders").get(0).get("quantity"));
        assertNum("150", rGabah.get("plannedOrders").get(1).get("quantity"));
        assertEquals(day(7), rGabah.get("plannedOrders").get(1).get("releaseDate").asText());
        assertFalse(rGabah.get("plannedOrders").get(1).get("late").asBoolean());

        // SPK dari saran pertama dengan jadwalnya → kebutuhan H+5 tertutup, tinggal rencana H+20.
        JsonNode created = ok(post(MRP + "/orders", map("warehouseId", wh, "lines", List.of(
                map("itemId", beras, "quantity", 80, "plannedStart", day(2), "plannedEnd", day(5))))));
        JsonNode spk = ok(get(SPK + "/" + created.get("orders").get(0).get("id").asText()));
        assertEquals(day(2), spk.get("plannedStart").asText());
        assertEquals(day(5), spk.get("plannedEnd").asText());
        rBeras = find(ok(get(MRP)).get("rows"), "itemId", beras);
        assertEquals(1, rBeras.get("plannedOrders").size());
        assertNum("100", rBeras.get("suggestedQty"));
        assertEquals(day(20), rBeras.get("dueDate").asText());
        assertEquals(400, call(post(MRP + "/orders", map("warehouseId", wh, "lines", List.of(
                map("itemId", beras, "quantity", 10, "plannedStart", day(5), "plannedEnd", day(2)))))).status(), "selesai sebelum mulai");
    }
}
