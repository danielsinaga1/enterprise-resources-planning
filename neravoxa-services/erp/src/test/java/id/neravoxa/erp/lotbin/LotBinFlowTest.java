package id.neravoxa.erp.lotbin;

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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lot & Rak end-to-end: penyimpanan ke rak + lot baru → pengambilan FEFO → saldo & kedaluwarsa → pindah rak → gerakan
 * batal tidak dihitung → saldo rak/lot tidak boleh negatif → pelacakan lot; saldo awal, item tanpa lot di gudang ber-rak,
 * stok belum dialokasikan, dan RBAC.
 */
class LotBinFlowTest extends ErpIntegrationTest {

    static final String LB = "/api/erp/lot-bin";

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

    static void assertNum(String expected, Object actual) {
        assertNotNull(actual, "expected " + expected + " but was null");
        BigDecimal a = actual instanceof JsonNode n ? new BigDecimal(n.asText()) : new BigDecimal(String.valueOf(actual));
        assertEquals(0, new BigDecimal(expected).compareTo(a), "expected " + expected + " but was " + a);
    }

    static JsonNode find(JsonNode array, String field, String value) {
        for (JsonNode n : array) {
            if (value.equals(n.path(field).asText())) {
                return n;
            }
        }
        return null;
    }

    static JsonNode find2(JsonNode array, String f1, String v1, String f2, String v2) {
        for (JsonNode n : array) {
            if (v1.equals(n.path(f1).asText()) && v2.equals(n.path(f2).asText())) {
                return n;
            }
        }
        return null;
    }

    void enable() throws Exception {
        ok(put(LB + "/settings", map("isEnabled", true, "startDate", day(0), "expiryWarningDays", 30)));
    }

    String item(String name) throws Exception {
        Result r = call(post("/api/erp/inventory/items", map("code", "LB-" + uid(), "name", name + " " + uid(), "unit", "kg")));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data().get("id").asText();
    }

    String movement(String itemId, String warehouseId, String type, Object qty, String date) throws Exception {
        Map<String, Object> body = map("itemId", itemId, "warehouseId", warehouseId, "movementType", type, "quantity", qty, "date", date);
        if ("In".equals(type)) {
            body.put("unitCost", 1000);
        }
        Result r = call(post("/api/erp/inventory/movements", body));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data().get("id").asText();
    }

    String warehouse(String name) throws Exception {
        Result r = call(post("/api/erp/warehouses", map("code", "WH" + uid(), "name", name + " " + uid())));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data().get("id").asText();
    }

    String bin(String warehouseId, String code) throws Exception {
        return ok(post(LB + "/bins", map("warehouseId", warehouseId, "code", code))).get("id").asText();
    }

    @Test
    void putaway_fefo_pick_transfer_cancel_and_trace() throws Exception {
        asAdmin();
        enable();
        String u = uid();
        String wh = warehouse("Gudang Rak");
        String a01 = bin(wh, "A-01-" + u);
        String a02 = bin(wh, "A-02-" + u);
        assertEquals(400, call(post(LB + "/bins", map("warehouseId", wh, "code", "a-01-" + u))).status(), "kode rak unik per gudang");
        String item = item("Pupuk NPK");
        ok(put(LB + "/items/" + item, map("trackLots", true, "trackExpiry", true, "shelfLifeDays", 180)));

        // ── Penyimpanan 100 kg: 60 → A-01 lot L1 (exp +30), 40 → A-02 lot L2 (exp +10) ──
        String in = movement(item, wh, "In", 100, day(0));
        JsonNode pendingIn = ok(get(LB + "/pending?direction=In&warehouseId=" + wh)).get("data");
        assertNotNull(find(pendingIn, "id", in), pendingIn.toString());
        assertEquals(400, call(put(LB + "/movements/" + in + "/allocations", map("lines", List.of(
                map("binId", a01, "lotNumber", "L1-" + u, "expiryDate", day(30), "quantity", 101))))).status(), "melebihi kuantitas gerakan");
        assertEquals(400, call(put(LB + "/movements/" + in + "/allocations", map("lines", List.of(map("binId", a01, "quantity", 10))))).status(),
                "item ber-lot wajib lot");
        assertEquals(400, call(put(LB + "/movements/" + in + "/allocations", map("lines", List.of(
                map("lotNumber", "L1-" + u, "expiryDate", day(30), "quantity", 10))))).status(), "gudang ber-rak wajib rak");
        Result noExpiry = call(put(LB + "/movements/" + in + "/allocations", map("lines", List.of(map("binId", a01, "lotNumber", "LX-" + u, "quantity", 10)))));
        assertEquals(400, noExpiry.status(), "kedaluwarsa wajib");
        JsonNode putaway = ok(put(LB + "/movements/" + in + "/allocations", map("lines", List.of(
                map("binId", a01, "lotNumber", "L1-" + u, "mfgDate", day(0), "expiryDate", day(30), "quantity", 60),
                map("binId", a02, "lotNumber", "L2-" + u, "mfgDate", day(0), "expiryDate", day(10), "quantity", 40)))));
        assertNum("0", putaway.get("remaining"));
        String l1 = find(putaway.get("allocations"), "lotNumber", "L1-" + u).get("lotId").asText();
        String l2 = find(putaway.get("allocations"), "lotNumber", "L2-" + u).get("lotId").asText();
        assertNull(find(ok(get(LB + "/pending?direction=In&warehouseId=" + wh)).get("data"), "id", in));

        // ── Pengambilan 50 kg FEFO: L2 (exp +10) habis 40, lalu L1 10 ──
        String out = movement(item, wh, "Out", 50, day(0));
        JsonNode pendingCounts = ok(get(LB + "/pending?direction=In&warehouseId=" + wh)).get("counts");
        assertEquals(1, pendingCounts.get("out").asInt(), "hitungan arah lain tetap dihitung: " + pendingCounts);
        assertEquals(0, pendingCounts.get("in").asInt(), pendingCounts.toString());

        // Saran Asisten AI: gerakan belum dialokasikan & lot L2 (kdl +10) dalam batas peringatan 30 hari.
        JsonNode suggestions = ok(get("/api/erp/assistant/suggestions?route=/lot-bin")).get("suggestions");
        JsonNode toAllocate = find(suggestions, "key", "lotBinToAllocate");
        assertTrue(toAllocate != null && toAllocate.get("count").asInt() >= 1, suggestions.toString());
        assertEquals("/lot-bin?tab=pending", toAllocate.get("link").asText());
        JsonNode expiring = find(suggestions, "key", "lotsExpiring");
        assertTrue(expiring != null && expiring.get("count").asInt() >= 1, suggestions.toString());
        JsonNode picked = ok(post(LB + "/movements/" + out + "/auto", map()));
        assertNum("0", picked.get("remaining"));
        assertNum("40", find(picked.get("allocations"), "lotId", l2).get("quantity"));
        assertNum("10", find(picked.get("allocations"), "lotId", l1).get("quantity"));

        JsonNode stock = ok(get(LB + "/stock?warehouseId=" + wh));
        assertNum("50", find2(stock.get("data"), "lotId", l1, "binId", a01).get("quantity"));
        assertNull(find(stock.get("data"), "lotId", l2), "lot habis tidak tampil");

        JsonNode expiry = ok(get(LB + "/expiry?days=40"));
        JsonNode e1 = find(expiry.get("data"), "lotId", l1);
        assertNotNull(e1);
        assertEquals(30, e1.get("daysLeft").asInt());
        assertNull(find(ok(get(LB + "/expiry?days=5")).get("data"), "lotId", l1));

        // ── Pindah rak 20 kg L1 A-01 → A-02, lalu dibatalkan ──
        assertEquals(400, call(post(LB + "/bin-transfers", map("date", day(0), "itemId", item, "warehouseId", wh, "fromBinId", a01, "toBinId", a02,
                "lotId", l1, "quantity", 51))).status(), "melebihi isi rak");
        JsonNode transfer = ok(post(LB + "/bin-transfers", map("date", day(0), "itemId", item, "warehouseId", wh, "fromBinId", a01, "toBinId", a02,
                "lotId", l1, "quantity", 20)));
        assertTrue(transfer.get("transferNumber").asText().startsWith("PRK-"));
        JsonNode afterMove = ok(get(LB + "/stock?warehouseId=" + wh));
        assertNum("30", find2(afterMove.get("data"), "lotId", l1, "binId", a01).get("quantity"));
        assertNum("20", find2(afterMove.get("data"), "lotId", l1, "binId", a02).get("quantity"));
        ok(post(LB + "/bin-transfers/" + transfer.get("id").asText() + "/cancel", map()));
        assertNum("50", find2(ok(get(LB + "/stock?warehouseId=" + wh)).get("data"), "lotId", l1, "binId", a01).get("quantity"));

        // ── Gerakan keluar dibatalkan → alokasinya tidak dihitung lagi ──
        ok(put("/api/erp/inventory/movements/" + out + "/cancel", map()));
        JsonNode restored = ok(get(LB + "/stock?warehouseId=" + wh));
        assertNum("60", find2(restored.get("data"), "lotId", l1, "binId", a01).get("quantity"));
        assertNum("40", find2(restored.get("data"), "lotId", l2, "binId", a02).get("quantity"));

        // ── Saldo tidak boleh negatif: L2 sudah diambil 40, penyimpanannya tak bisa dikurangi ──
        String out2 = movement(item, wh, "Out", 70, day(0));
        ok(post(LB + "/movements/" + out2 + "/auto", map()));
        Result shrink = call(put(LB + "/movements/" + in + "/allocations", map("lines", List.of(
                map("binId", a01, "lotId", l1, "quantity", 90), map("binId", a02, "lotId", l2, "quantity", 10)))));
        assertEquals(400, shrink.status());
        assertTrue(shrink.error().contains("tidak mencukupi"), shrink.error());

        // ── Gerakan masuk yang lot-nya sudah diambil tidak bisa dibatalkan (trigger saat commit), walau stok gudang cukup ──
        String in3 = movement(item, wh, "In", 100, day(0));
        ok(put(LB + "/movements/" + in3 + "/allocations", map("lines", List.of(
                map("binId", a01, "lotNumber", "L3-" + u, "expiryDate", day(60), "quantity", 100)))));
        Result cancelIn = call(put("/api/erp/inventory/movements/" + in + "/cancel", map()));
        assertEquals(400, cancelIn.status(), String.valueOf(cancelIn.body()));
        assertTrue(cancelIn.error().contains("tidak bisa dibatalkan"), cancelIn.error());
        assertNotNull(find(ok(get(LB + "/stock?warehouseId=" + wh)).get("data"), "lotId", l1), "pembatalan di-rollback");
        // Lot yang belum terpakai: gerakan masuknya tetap bisa dibatalkan dan saldonya hilang.
        ok(put("/api/erp/inventory/movements/" + in3 + "/cancel", map()));
        assertNull(find(ok(get(LB + "/stock?warehouseId=" + wh)).get("data"), "lotNumber", "L3-" + u));

        // ── Pelacakan lot ──
        JsonNode trace = ok(get(LB + "/lots/" + l2 + "/trace"));
        assertEquals("L2-" + u, trace.get("lotNumber").asText());
        assertTrue(trace.get("history").size() >= 2, trace.toString());
        assertNotNull(find(trace.get("history"), "direction", "In"));
        assertNotNull(find(trace.get("history"), "direction", "Out"));
        assertNum("0", trace.get("quantity"));
    }

    @Test
    void opening_balance_untracked_item_unallocated_and_rbac() throws Exception {
        asAdmin();
        LocalDate yesterday = LocalDate.now(ZoneOffset.UTC).minusDays(1);
        jdbc.update("INSERT INTO fiscal_years (id, name, start_date, end_date, is_closed, created_at) VALUES (?, ?, ?, ?, false, now()) "
                + "ON CONFLICT (name) DO NOTHING", UUID.randomUUID().toString(), String.valueOf(yesterday.getYear()),
                java.sql.Timestamp.valueOf(LocalDate.of(yesterday.getYear(), 1, 1).atStartOfDay()),
                java.sql.Timestamp.valueOf(LocalDate.of(yesterday.getYear(), 12, 31).atStartOfDay()));
        enable();
        String u = uid();
        String wh = warehouse("Gudang Saldo Awal");
        String b01 = bin(wh, "B-01-" + u);
        String item = item("Karung");

        // Stok sebelum tanggal mulai → saldo awal, bukan daftar alokasi.
        String old = movement(item, wh, "In", 30, yesterday.toString());
        assertNull(find(ok(get(LB + "/pending?warehouseId=" + wh)).get("data"), "id", old));
        assertEquals(400, call(put(LB + "/movements/" + old + "/allocations", map("lines", List.of(map("binId", b01, "quantity", 30))))).status());
        JsonNode opening = ok(get(LB + "/opening?itemId=" + item + "&warehouseId=" + wh));
        assertNum("30", opening.get("available"));
        assertEquals(false, opening.get("trackLots").asBoolean());
        assertEquals(true, opening.get("hasBins").asBoolean());
        JsonNode opened = ok(post(LB + "/opening", map("itemId", item, "warehouseId", wh, "lines", List.of(map("binId", b01, "quantity", 20)))));
        assertNum("10", opened.get("available"));
        assertEquals(400, call(post(LB + "/opening", map("itemId", item, "warehouseId", wh, "lines", List.of(map("binId", b01, "quantity", 11))))).status());

        // Item tanpa lot di gudang ber-rak: wajib rak, tidak boleh lot.
        String in = movement(item, wh, "In", 5, day(0));
        assertEquals(400, call(put(LB + "/movements/" + in + "/allocations", map("lines", List.of(
                map("binId", b01, "lotNumber", "X", "quantity", 5))))).status());
        ok(put(LB + "/movements/" + in + "/allocations", map("lines", List.of(map("binId", b01, "quantity", 5)))));

        // Stok gudang 35, teralokasi 25 → belum dialokasikan 10.
        JsonNode stock = ok(get(LB + "/stock?warehouseId=" + wh));
        assertNum("25", find(stock.get("data"), "binId", b01).get("quantity"));
        JsonNode un = find(stock.get("unallocated"), "itemId", item);
        assertNotNull(un, stock.toString());
        assertNum("10", un.get("unallocated"));

        // Saldo awal dibatalkan → bisa dialokasikan lagi.
        String openingRow = opened.get("rows").get(0).get("id").asText();
        assertNum("30", ok(post(LB + "/opening/" + openingRow + "/cancel", map())).get("available"));

        // Tanggal mulai terkunci setelah ada alokasi.
        assertEquals(400, call(put(LB + "/settings", map("isEnabled", true, "startDate", day(-5)))).status());
        assertEquals(400, call(put(LB + "/settings", map("isEnabled", false, "startDate", null))).status(), "mengosongkan tanggal juga ditolak");

        // RBAC: viewer boleh melihat, tidak boleh mengalokasikan.
        asUser("viewer.lb@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(LB + "/stock")).status());
        assertEquals(403, call(put(LB + "/movements/" + in + "/allocations", map("lines", List.of()))).status());
    }
}
