package id.neravoxa.erp.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hitung siklus: pengaturan, kelas ABC (nilai keluar, kelas manual), jatuh tempo per gudang, lembar hitung (bentrok
 * lembar terbuka, wajib lengkap), submit → Stok Opname penyesuaian, akurasi dengan toleransi, pembatalan, RBAC.
 */
class CycleCountFlowTest extends FulfillmentTestSupport {

    static final String CC = "/api/erp/cycle-counts";

    private static JsonNode row(JsonNode rows, String itemId) {
        for (JsonNode r : rows) {
            if (itemId.equals(r.path("itemId").asText())) {
                return r;
            }
        }
        throw new AssertionError(itemId + " tidak ada di " + rows);
    }

    @Test
    void stale_count_or_notes_reject_the_entire_save() throws Exception {
        adminUserId();
        String first = item(uniq("CC-A"), "100", "5");
        String second = item(uniq("CC-B"), "100", "6");
        JsonNode sheet = ok(post(CC, map("warehouseId", defaultWarehouseId(), "itemIds", List.of(first, second))));
        String url = CC + "/" + sheet.get("id").asText();
        String a = row(sheet.get("lines"), first).get("id").asText();
        String b = row(sheet.get("lines"), second).get("id").asText();
        var blank = map("countedQty", null, "notes", null);
        ok(put(url + "/counts", map("lines", List.of(map("id", b, "countedQty", 0, "notes", "Kosong", "previous", blank)))));

        for (var stale : List.of(blank, map("countedQty", 0, "notes", null))) {
            var response = call(put(url + "/counts", map("lines", List.of(
                    map("id", a, "countedQty", 1, "previous", blank), map("id", b, "countedQty", 2, "previous", stale)))));
            assertEquals(409, response.status());
            JsonNode lines = ok(get(url)).get("lines");
            assertTrue(row(lines, first).get("countedQty").isNull());
            assertAmount("0", row(lines, second).get("countedQty"));
            assertEquals("Kosong", row(lines, second).get("notes").asText());
        }
        JsonNode updated = ok(put(url + "/counts", map("lines", List.of(
                map("id", b, "countedQty", 3, "previous", map("countedQty", 0, "notes", "Kosong"))))));
        assertAmount("3", row(updated.get("lines"), second).get("countedQty"));
    }

    @Test
    void abc_classes_drive_due_counts_and_submitted_counts_adjust_stock() throws Exception {
        adminUserId();
        String wh = defaultWarehouseId();
        String tag = uniq("CC");
        String fast = item(tag + " Pupuk Urea", "100000", "100");
        String slow = item(tag + " Karung", "1000", "100");
        String idle = item(tag + " Label", "10", "50");
        String cust = customer(uniq("Cust CC"));
        ok(post(DO, map("date", today(), "partyId", cust, "items", List.of(
                map("inventoryItemId", fast, "itemName", "Urea", "quantity", 50, "unit", "kg", "warehouseId", wh),
                map("inventoryItemId", slow, "itemName", "Karung", "quantity", 20, "unit", "kg", "warehouseId", wh)))));

        // ── Pengaturan ──
        assertEquals("Batas kelas harus 0 < A < B ≤ 100 persen.", call(put(CC + "/settings", map("classAPct", 90, "classBPct", 80, "basisDays", 365,
                "freqADays", 30, "freqBDays", 90, "freqCDays", 180, "tolerancePct", 2))).error());
        JsonNode settings = ok(put(CC + "/settings", map("classAPct", 80, "classBPct", 95, "basisDays", 365, "freqADays", 30, "freqBDays", 90,
                "freqCDays", 180, "tolerancePct", 2)));
        assertEquals(30, settings.get("freqADays").asInt());

        // ── Kelas ABC: nilai keluar; tanpa pergerakan = C; kelas manual menimpa ──
        JsonNode classes = ok(get(CC + "/classes?search=" + tag)).get("data");
        assertAmount("5000000", row(classes, fast).get("value"));
        assertEquals("C", row(classes, idle).get("autoClass").asText());
        assertEquals("Kelas harus A, B, atau C.", call(put(CC + "/classes/" + slow, map("abcClass", "D"))).error());
        ok(put(CC + "/classes/" + slow, map("abcClass", "A")));
        JsonNode slowRow = row(ok(get(CC + "/classes?search=" + tag)).get("data"), slow);
        assertEquals("A", slowRow.get("abcClass").asText());
        assertEquals("A", slowRow.get("manualClass").asText());

        // ── Jatuh tempo: belum pernah dihitung ──
        JsonNode due = ok(get(CC + "/due?warehouseId=" + wh)).get("data");
        JsonNode dFast = row(due, fast);
        assertTrue(dFast.get("isDue").asBoolean());
        assertTrue(dFast.get("lastCounted").isNull());
        assertAmount("50", dFast.get("stock"));

        // ── Lembar hitung ──
        JsonNode sheet = ok(post(CC, map("warehouseId", wh, "date", today(), "itemIds", List.of(fast, slow, idle), "countedBy", "Budi")));
        String sheetId = sheet.get("id").asText();
        assertTrue(sheet.get("countNumber").asText().startsWith("CC-"));
        assertEquals(3, sheet.get("lines").size());
        assertAmount("80", row(sheet.get("lines"), slow).get("snapshotStock"));
        assertEquals("A", row(sheet.get("lines"), slow).get("abcClass").asText());
        assertTrue(call(post(CC, map("warehouseId", wh, "itemIds", List.of(fast)))).error().contains("sudah ada di lembar hitung"));
        assertEquals(sheet.get("countNumber").asText(), row(ok(get(CC + "/due?warehouseId=" + wh)).get("data"), fast).get("openCount").asText());

        String lFast = row(sheet.get("lines"), fast).get("id").asText();
        String lSlow = row(sheet.get("lines"), slow).get("id").asText();
        String lIdle = row(sheet.get("lines"), idle).get("id").asText();
        ok(put(CC + "/" + sheetId + "/counts", map("lines", List.of(map("id", lFast, "countedQty", 50)))));
        assertTrue(call(post(CC + "/" + sheetId + "/submit", map())).error().contains("Belum dihitung"));
        assertEquals("Hasil hitung tidak boleh negatif.", call(put(CC + "/" + sheetId + "/counts", map("lines", List.of(map("id", lSlow, "countedQty", -1))))).error());
        ok(put(CC + "/" + sheetId + "/counts", map("lines", List.of(map("id", lSlow, "countedQty", 78, "notes", "2 karung sobek"), map("id", lIdle, "countedQty", 50)))));

        // ── Submit → Stok Opname penyesuaian ──
        JsonNode done = ok(post(CC + "/" + sheetId + "/submit", map()));
        assertEquals("Submitted", done.get("status").asText());
        assertTrue(done.get("opnameNumber").asText().length() > 3, done.toString());
        assertAmount("78", whStock(slow));
        JsonNode dSlow = row(done.get("lines"), slow);
        assertAmount("-2", dSlow.get("difference"));
        assertTrue(!dSlow.get("isAccurate").asBoolean(), "2/80 = 2,5% > toleransi 2%");
        assertTrue(row(done.get("lines"), fast).get("isAccurate").asBoolean());
        assertAmount("-2000", dSlow.get("varianceValue"));
        assertTrue(call(post(CC + "/" + sheetId + "/submit", map())).error().contains("sudah selesai"));

        // Sudah dihitung hari ini → tidak jatuh tempo.
        JsonNode after = row(ok(get(CC + "/due?warehouseId=" + wh)).get("data"), fast);
        assertEquals(today(), after.get("lastCounted").asText());
        assertTrue(!after.get("isDue").asBoolean());

        // ── Akurasi ──
        JsonNode acc = ok(get(CC + "/accuracy?days=1&warehouseId=" + wh));
        assertTrue(acc.get("lines").asInt() >= 3);
        assertTrue(acc.get("accurate").asInt() < acc.get("lines").asInt());

        // ── Pembatalan ──
        String other = ok(post(CC, map("warehouseId", wh, "itemIds", List.of(idle)))).get("id").asText();
        assertEquals("Alasan pembatalan wajib diisi.", call(post(CC + "/" + other + "/cancel", map())).error());
        assertEquals("Cancelled", ok(post(CC + "/" + other + "/cancel", map("reason", "Gudang ditutup"))).get("status").asText());

        // ── RBAC: Viewer tanpa izin Stok Opname ──
        asUser("viewer.cc@test.local", "ERP_VIEWER");
        assertEquals(403, call(get(CC + "/due?warehouseId=" + wh)).status());
        asAdmin();
        ok(put(CC + "/classes/" + slow, map("abcClass", null)));
    }
}
