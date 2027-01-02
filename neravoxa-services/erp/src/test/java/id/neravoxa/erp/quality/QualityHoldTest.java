package id.neravoxa.erp.quality;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.support.ErpIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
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
 * Penahanan stok QC: barang yang menunggu pemeriksaan dan kuantitas ditolak tanpa tindak lanjut tidak bisa
 * dikeluarkan (trigger saat commit); lolos/diterima melepas, tindak lanjut melepas yang ditolak; nonaktif = bebas.
 */
class QualityHoldTest extends ErpIntegrationTest {

    static final String QC = "/api/erp/quality";

    static String uid() {
        return UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    }

    static String today() {
        return LocalDate.now(ZoneOffset.UTC).toString();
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

    @AfterEach
    void releaseHold() {
        jdbc.update("UPDATE qc_settings SET hold_enabled = FALSE WHERE id = 'default'");
    }

    BigDecimal stock(String itemId, String wh) {
        List<BigDecimal> r = jdbc.queryForList("SELECT current_stock FROM inventory_stocks WHERE item_id = ? AND warehouse_id = ?", BigDecimal.class,
                itemId, wh);
        return r.isEmpty() ? BigDecimal.ZERO : r.get(0);
    }

    Result out(String itemId, String wh, Object qty) throws Exception {
        return call(post("/api/erp/inventory/movements", map("itemId", itemId, "warehouseId", wh, "movementType", "Out", "quantity", qty,
                "date", today())));
    }

    JsonNode receive(String sup, String itemId, String wh, Object qty) throws Exception {
        return ok(post("/api/erp/goods-receipts", map("date", today(), "partyId", sup, "items", List.of(map("inventoryItemId", itemId,
                "warehouseId", wh, "itemName", "Gabah", "quantity", qty, "unit", "kg", "lockedUnitCost", 5000)))));
    }

    @Test
    void held_stock_cannot_be_issued_until_inspected_or_disposed() throws Exception {
        asAdmin();
        ok(put(QC + "/settings", map("isEnabled", true, "startDate", today(), "holdEnabled", true)));
        assertTrue(ok(get(QC + "/settings")).get("holdEnabled").asBoolean());
        String u = uid();
        String sup = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO parties (id, name, party_type) VALUES (?, ?, 'Supplier')", sup, "Pemasok Tahan " + u);
        String wh = ok(post("/api/erp/warehouses", map("code", "WQ" + u, "name", "Gudang QC " + u))).get("id").asText();
        String gabah = ok(post("/api/erp/inventory/items", map("code", "QH-" + u, "name", "Gabah Tahan " + u, "unit", "kg"))).get("id").asText();
        JsonNode plan = ok(post(QC + "/plans", map("itemId", gabah, "stage", "Receipt", "params", List.of(
                map("name", "Kadar air", "kind", "Numeric", "maxValue", 14, "unit", "%", "isRequired", true)))));
        String air = plan.get("params").get(0).get("id").asText();

        // ── 100 kg masuk, belum diperiksa → seluruhnya ditahan ──
        JsonNode gr = receive(sup, gabah, wh, 100);
        JsonNode hold = find(ok(get(QC + "/holds")).get("data"), "itemId", gabah);
        assertNotNull(hold);
        assertNum("100", hold.get("pendingQty"));
        assertNum("0", hold.get("freeQty"));
        Result blocked = out(gabah, wh, 10);
        assertEquals(400, blocked.status(), String.valueOf(blocked.body()));
        assertTrue(blocked.error().contains("ditahan QC"), blocked.error());
        assertEquals(0, new BigDecimal("100").compareTo(stock(gabah, wh)), "gerakan keluar di-rollback");

        // ── Diterima bersyarat 70, ditolak 30 tanpa tindak lanjut → 30 tetap ditahan ──
        String mv = ok(get(QC + "/pending?stage=Receipt&search=" + gr.get("sttNumber").asText())).get("data").get(0).get("id").asText();
        String insp = ok(post(QC + "/inspections", map("stockMovementId", mv, "result", "Conditional", "acceptedQty", 70, "rejectedQty", 30,
                "notes", "Sebagian basah, dipisahkan", "values", List.of(map("paramId", air, "valueNumeric", 15))))).get("id").asText();
        hold = find(ok(get(QC + "/holds")).get("data"), "itemId", gabah);
        assertNum("0", hold.get("pendingQty"));
        assertNum("30", hold.get("rejectedQty"));
        assertNum("70", hold.get("freeQty"));
        assertEquals(400, out(gabah, wh, 80).status(), "melebihi stok bebas 70");
        assertEquals(201, out(gabah, wh, 70).status());

        // ── Tindak lanjut melepas yang ditolak (retur dicatat sebagai gerakan keluar) ──
        assertEquals(400, out(gabah, wh, 30).status());
        ok(put(QC + "/inspections/" + insp + "/disposition", map("disposition", "ReturnToSupplier", "note", "Dikembalikan ke truk")));
        assertNull(find(ok(get(QC + "/holds")).get("data"), "itemId", gabah));
        assertEquals(201, out(gabah, wh, 30).status());
        assertEquals(0, BigDecimal.ZERO.compareTo(stock(gabah, wh)));

        // ── Penahanan nonaktif: barang belum diperiksa boleh keluar ──
        receive(sup, gabah, wh, 50);
        assertEquals(400, out(gabah, wh, 10).status());
        ok(put(QC + "/settings", map("isEnabled", true, "startDate", today(), "holdEnabled", false)));
        assertEquals(201, out(gabah, wh, 10).status());
        assertEquals(0, ok(get(QC + "/holds")).get("data").size());
    }
}
