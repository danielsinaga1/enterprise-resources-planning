package id.neravoxa.erp.manufacturing;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.support.ErpIntegrationTest;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Routing & kapasitas: pusat kerja (validasi, kapasitas harian = jam × unit × efisiensi), routing BOM (biaya konversi
 * standar), operasi SPK dijadwal maju mengikuti kapasitas harian, hari libur menggeser jadwal SPK Draft, beban vs kapasitas
 * (beban SPK bertumpuk → kelebihan beban), antrian kerja, laporan pengerjaan (realisasi jam & biaya, selesai, buka lagi,
 * batal), salin BOM ikut menyalin routing, pusat kerja terpakai tidak bisa dihapus, RBAC.
 */
class RoutingCapacityFlowTest extends ErpIntegrationTest {

    static final String RT = "/api/erp/routing";
    static final String BOMS = "/api/erp/boms";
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
        throw new AssertionError(field + "=" + value + " tidak ada di " + array);
    }

    String item(String name, String unit) throws Exception {
        return ok(post("/api/erp/inventory/items", map("code", "RT-" + uid(), "name", name + " " + uid(), "unit", unit))).get("id").asText();
    }

    @Test
    void routing_schedules_operations_tracks_progress_and_shows_capacity() throws Exception {
        asAdmin();
        String u = uid();
        LocalDate monday = LocalDate.now(ZoneOffset.UTC).plusDays(7).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        String wh = ok(post("/api/erp/warehouses", map("code", "WR" + u, "name", "Gudang Routing " + u))).get("id").asText();
        String fg = item("Lemari Besi", "pcs");
        String plate = item("Pelat Baja", "kg");
        String bomId = ok(post(BOMS, map("itemId", fg, "version", "1", "outputQty", 1,
                "lines", List.of(map("lineType", "Input", "itemId", plate, "quantity", 10))))).get("id").asText();

        // ── Pusat kerja ──
        assertEquals("Pilih minimal satu hari kerja.", call(post(RT + "/work-centers", map("code", "X" + u, "name", "x", "workingDays", "0000000"))).error());
        JsonNode cut = ok(post(RT + "/work-centers", map("code", "CUT" + u, "name", "Potong Laser", "hoursPerDay", 8, "units", 1, "efficiencyPct", 100,
                "workingDays", "1111100", "hourlyCost", 150000)));
        assertNum("8", cut.get("dailyCapacity"));
        JsonNode weld = ok(post(RT + "/work-centers", map("code", "WLD" + u, "name", "Las", "hoursPerDay", 8, "units", 2, "efficiencyPct", 50,
                "hourlyCost", 100000)));
        assertNum("8", weld.get("dailyCapacity"));
        assertTrue(call(post(RT + "/work-centers", map("code", "cut" + u.toLowerCase(), "name", "Duplikat"))).error().contains("sudah dipakai"));
        String cutId = cut.get("id").asText();
        String weldId = weld.get("id").asText();

        // ── Routing BOM ──
        assertTrue(call(put(RT + "/boms/" + bomId, map("operations", List.of(map("opNo", 10, "name", "Potong", "workCenterId", cutId),
                map("opNo", 10, "name", "Las", "workCenterId", weldId))))).error().contains("dipakai dua kali"));
        JsonNode routing = ok(put(RT + "/boms/" + bomId, map("operations", List.of(
                map("opNo", 10, "name", "Potong", "workCenterId", cutId, "setupMinutes", 60, "runMinutes", 30),
                map("opNo", 20, "name", "Las", "workCenterId", weldId, "setupMinutes", 0, "runMinutes", 60)))));
        assertNum("2.5", routing.get("batchHours"));
        assertNum("325000", routing.get("batchCost"));

        // ── SPK 20 unit mulai Senin: potong 11 jam (Senin 8 + Selasa 3); las 20 jam @8/hari mulai Selasa → Kamis ──
        JsonNode spk = ok(post(SPK, map("date", day(0), "itemId", fg, "plannedQty", 20, "warehouseId", wh, "plannedStart", monday.toString(),
                "plannedEnd", monday.plusDays(2).toString())));
        String spkId = spk.get("id").asText();
        JsonNode ops = spk.get("operations");
        assertEquals(2, ops.size());
        assertNum("11", ops.get(0).get("plannedHours"));
        assertEquals(monday.toString(), ops.get(0).get("plannedStart").asText());
        assertEquals(monday.plusDays(1).toString(), ops.get(0).get("plannedEnd").asText());
        assertNum("20", ops.get(1).get("plannedHours"));
        assertEquals(monday.plusDays(1).toString(), ops.get(1).get("plannedStart").asText());
        assertEquals(monday.plusDays(3).toString(), ops.get(1).get("plannedEnd").asText());
        assertTrue(spk.get("routing").get("lateVsPlan").asBoolean(), "jadwal operasi melewati rencana selesai SPK");
        assertNum("3650000", spk.get("routing").get("standardCost"));

        // ── Hari libur Rabu → las bergeser ke Jumat (SPK Draft dijadwal ulang otomatis) ──
        ok(post(RT + "/downtime", map("date", monday.plusDays(2).toString(), "hours", 0, "reason", "Libur nasional " + u)));
        assertEquals(monday.plusDays(4).toString(), ok(get(SPK + "/" + spkId)).get("operations").get(1).get("plannedEnd").asText());

        // ── Kapasitas: beban SPK dirilis; SPK kedua di hari yang sama → kelebihan beban ──
        ok(post(SPK + "/" + spkId + "/release", map()));
        String capUrl = RT + "/capacity?from=" + monday + "&to=" + monday.plusDays(4) + "&workCenterId=" + cutId;
        JsonNode cutRow = ok(get(capUrl)).get("workCenters").get(0);
        assertNum("8", cutRow.get("days").get(0).get("load"));
        assertNum("3", cutRow.get("days").get(1).get("load"));
        assertNum("0", cutRow.get("days").get(2).get("available"));
        assertNum("11", cutRow.get("load"));
        assertNum("32", cutRow.get("available"));
        assertEquals(0, cutRow.get("overloadDays").asInt());
        String spk2 = ok(post(SPK, map("date", day(0), "itemId", fg, "plannedQty", 20, "warehouseId", wh, "plannedStart", monday.toString()))).get("id").asText();
        assertEquals(0, ok(get(capUrl)).get("workCenters").get(0).get("overloadDays").asInt(), "SPK Draft tidak dihitung tanpa includeDraft");
        assertTrue(ok(get(capUrl + "&includeDraft=true")).get("workCenters").get(0).get("overloadDays").asInt() >= 1);
        ok(post(SPK + "/" + spk2 + "/release", map()));
        assertEquals(2, ok(get(RT + "/queue?workCenterId=" + cutId)).size());

        // ── Laporan pengerjaan ──
        String op10 = ops.get(0).get("id").asText();
        assertTrue(call(post(RT + "/operations/" + op10 + "/reports", map("date", day(0), "hours", 0))).error().contains("Isi jam kerja"));
        assertTrue(call(post(RT + "/operations/" + op10 + "/reports", map("date", day(1), "hours", 1))).error().contains("masa depan"));
        JsonNode r1 = ok(post(RT + "/operations/" + op10 + "/reports", map("date", day(0), "hours", 6, "goodQty", 12, "scrapQty", 1, "operator", "Budi")));
        JsonNode o10 = find(r1.get("operations"), "opNo", "10");
        assertEquals("InProgress", o10.get("status").asText());
        assertNum("6", o10.get("actualHours"));
        assertNum("12", o10.get("goodQty"));
        assertNum("900000", o10.get("actualCost"));
        String firstReport = o10.get("reports").get(0).get("id").asText();
        JsonNode r2 = ok(post(RT + "/operations/" + op10 + "/reports", map("date", day(0), "hours", 5, "goodQty", 8, "finish", true)));
        o10 = find(r2.get("operations"), "opNo", "10");
        assertEquals("Done", o10.get("status").asText());
        assertNum("11", o10.get("actualHours"));
        assertEquals(1, r2.get("summary").get("done").asInt());
        assertTrue(call(post(RT + "/operations/" + op10 + "/reports", map("date", day(0), "hours", 1))).error().contains("sudah selesai"));
        assertEquals("InProgress", find(ok(post(RT + "/operations/" + op10 + "/reopen", map())).get("operations"), "opNo", "10").get("status").asText());
        assertNum("5", find(ok(delete(RT + "/reports/" + firstReport)).get("operations"), "opNo", "10").get("actualHours"));
        assertEquals(2, ok(get(RT + "/queue?workCenterId=" + cutId)).size(), "operasi yang dibuka lagi tetap di antrian");

        // ── Salin BOM ikut menyalin routing; pusat kerja terpakai tidak bisa dihapus ──
        String copyId = ok(post(BOMS + "/" + bomId + "/copy", map("version", "2"))).get("id").asText();
        assertEquals(2, ok(get(RT + "/boms/" + copyId)).get("operations").size());
        assertTrue(call(delete(RT + "/work-centers/" + cutId)).error().contains("nonaktifkan saja"));

        // ── RBAC: hak modul Produksi (role viewer bawaan tidak punya modul ini) ──
        asUser("viewer.rt@test.local", "ERP_VIEWER");
        assertEquals(403, call(get(RT + "/work-centers")).status());
        assertEquals(403, call(post(RT + "/work-centers", map("code", "Z" + u, "name", "Z"))).status());
    }
}
