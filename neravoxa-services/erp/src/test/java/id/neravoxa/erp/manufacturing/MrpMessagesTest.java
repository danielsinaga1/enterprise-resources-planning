package id.neravoxa.erp.manufacturing;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.support.ErpIntegrationTest;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pesan tindakan MRP: pasokan terjadwal yang datang setelah dibutuhkan disarankan dimajukan (bukan pesanan baru), dan
 * pasokan yang tidak dibutuhkan ditandai berlebih.
 */
class MrpMessagesTest extends ErpIntegrationTest {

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

    static JsonNode find(JsonNode array, String field, String value) {
        for (JsonNode n : array) {
            if (value.equals(n.path(field).asText())) {
                return n;
            }
        }
        return null;
    }

    String item(String name, String unit) throws Exception {
        Result r = call(post("/api/erp/inventory/items", map("code", "MM-" + uid(), "name", name + " " + uid(), "unit", unit)));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data().get("id").asText();
    }

    String requisition(String itemId, Object qty, String neededBy) throws Exception {
        Result r = call(post("/api/erp/purchase-requisitions", map("date", day(0), "neededBy", neededBy,
                "items", List.of(map("inventoryItemId", itemId, "quantity", qty)))));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data().get("prNumber").asText();
    }

    @Test
    void late_supply_is_rescheduled_in_and_unneeded_supply_is_excess() throws Exception {
        asAdmin();
        String wh = ok(post("/api/erp/warehouses", map("code", "WM" + uid(), "name", "Gudang Pesan " + uid()))).get("id").asText();
        String product = item("Produk Pesan", "pcs");
        String raw = item("Bahan Pesan", "kg");
        ok(post("/api/erp/boms", map("itemId", product, "version", "1", "outputQty", 1,
                "lines", List.of(map("lineType", "Input", "itemId", raw, "quantity", 10)))));
        // Kebutuhan bahan 100 kg pada H+3.
        ok(post("/api/erp/production-orders", map("date", day(0), "itemId", product, "plannedQty", 10, "warehouseId", wh, "plannedStart", day(3))));
        // SPP 100 kg baru dibutuhkan H+10 (terlambat), SPP 50 kg H+15 (tidak dibutuhkan).
        String late = requisition(raw, 100, day(10));
        String extra = requisition(raw, 50, day(15));

        JsonNode run = ok(get("/api/erp/mrp"));
        JsonNode row = find(run.get("rows"), "itemId", raw);
        assertNotNull(row, run.toString());
        assertEquals("None", row.get("action").asText(), "pasokan dimajukan, bukan pesanan baru");
        assertEquals(0, row.get("plannedOrders").size());
        JsonNode resched = find(row.get("messages"), "refNumber", late);
        assertNotNull(resched, row.toString());
        assertEquals("RescheduleIn", resched.get("type").asText());
        assertEquals("REQUISITION", resched.get("source").asText());
        assertEquals(day(10), resched.get("fromDate").asText());
        assertEquals(day(3), resched.get("toDate").asText());
        JsonNode excess = find(row.get("messages"), "refNumber", extra);
        assertNotNull(excess, row.toString());
        assertEquals("Excess", excess.get("type").asText());
        int excessCount = 0;
        for (JsonNode m : row.get("messages")) {
            excessCount += "Excess".equals(m.get("type").asText()) ? 1 : 0;
        }
        assertEquals(1, excessCount, "hanya SPP terakhir yang berlebih: " + row.get("messages"));
        assertNull(excess.get("toDate").isNull() ? null : excess.get("toDate"));
        assertTrue(run.get("summary").get("messages").asInt() >= 2);
    }
}
