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
 * BOM & Perintah Produksi end-to-end: BOM (validasi, default, salin, estimasi biaya) → SPK (kebutuhan, ketersediaan,
 * kekurangan antar-SPK, SPP dari kekurangan) → draft data produksi dari SPK → posting (InProgress, realisasi & selisih)
 * → validasi tautan → selesai / buka kembali → batal run mengembalikan status → batal SPK, guard hapus, RBAC.
 */
class ManufacturingFlowTest extends ErpIntegrationTest {

    static final String BOMS = "/api/erp/boms";
    static final String SPK = "/api/erp/production-orders";
    static final String DRAFTS = "/api/erp/inventory/production-runs/drafts";
    static final String RUNS = "/api/erp/inventory/production-runs";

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
        assertFalse(actual.isNull(), "expected " + expected + " but was null");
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
        Result r = call(post("/api/erp/inventory/items", map("code", "MF-" + uid(), "name", name + " " + uid(), "unit", unit)));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data().get("id").asText();
    }

    String warehouse() throws Exception {
        Result r = call(post("/api/erp/warehouses", map("code", "WP" + uid(), "name", "Gudang Produksi " + uid())));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data().get("id").asText();
    }

    void stockIn(String itemId, String wh, Object qty, Object unitCost) throws Exception {
        Result r = call(post("/api/erp/inventory/movements", map("itemId", itemId, "warehouseId", wh, "movementType", "In", "quantity", qty,
                "unitCost", unitCost, "date", day(0))));
        assertEquals(201, r.status(), String.valueOf(r.body()));
    }

    static Map<String, Object> line(String type, String itemId, Object qty, Object scrap, Object value) {
        return map("lineType", type, "itemId", itemId, "quantity", qty, "scrapPct", scrap, "unitValue", value);
    }

    @Test
    void bom_order_requirements_runs_progress_and_status_flow() throws Exception {
        asAdmin();
        String wh = warehouse();
        String beras = item("Beras Premium", "kg");
        String gabah = item("Gabah", "kg");
        String karung = item("Karung", "pcs");
        String dedak = item("Dedak", "kg");
        stockIn(gabah, wh, 1000, 5000);
        stockIn(karung, wh, 10, 2000);

        // ── BOM: validasi ──
        assertEquals(400, call(post(BOMS, map("itemId", beras, "version", "1", "outputQty", 100,
                "lines", List.of(line("ByProduct", dedak, 30, null, 1500))))).status(), "wajib ada bahan");
        assertEquals(400, call(post(BOMS, map("itemId", beras, "version", "1", "outputQty", 100,
                "lines", List.of(line("Input", beras, 1, null, null))))).status(), "produk tidak boleh jadi bahan");
        assertEquals(400, call(post(BOMS, map("itemId", beras, "version", "1", "outputQty", 100,
                "lines", List.of(line("Input", gabah, 1, null, null), line("Input", gabah, 2, null, null))))).status(), "item ganda");

        // ── BOM v1: 100 kg beras ← 160 kg gabah + 2 karung (susut 5%), produk samping 30 kg dedak @1.500 ──
        JsonNode v1 = ok(post(BOMS, map("itemId", beras, "version", "1", "name", "Standar", "outputQty", 100, "lines", List.of(
                line("Input", gabah, 160, 0, null), line("Input", karung, 2, 5, null), line("ByProduct", dedak, 30, null, 1500)))));
        String v1Id = v1.get("id").asText();
        assertTrue(v1.get("bomNumber").asText().startsWith("BOM-"));
        assertTrue(v1.get("isDefault").asBoolean(), "BOM pertama otomatis default");
        // (160 × 5.000 + 2 × 1,05 × 2.000 − 30 × 1.500) / 100 = 7.592
        assertNum("7592", v1.get("cost").get("unitCost"));
        assertEquals(400, call(post(BOMS, map("itemId", beras, "version", "1", "outputQty", 50,
                "lines", List.of(line("Input", gabah, 1, null, null))))).status(), "versi unik per produk");

        JsonNode v2 = ok(post(BOMS + "/" + v1Id + "/copy", map("version", "2")));
        String v2Id = v2.get("id").asText();
        assertFalse(v2.get("isDefault").asBoolean());
        assertEquals(3, v2.get("lines").size());
        assertTrue(ok(post(BOMS + "/" + v2Id + "/default", map())).get("isDefault").asBoolean());
        assertFalse(ok(get(BOMS + "/" + v1Id)).get("isDefault").asBoolean(), "default berpindah");
        ok(delete(BOMS + "/" + v2Id));
        assertTrue(ok(get(BOMS + "/" + v1Id)).get("isDefault").asBoolean(), "default kembali ke BOM aktif yang tersisa");
        assertEquals(1, ok(get(BOMS + "/options?itemId=" + beras)).size());

        // ── SPK 1: 500 kg (BOM default) → gabah 800, karung 10,5, dedak 150 ──
        JsonNode spk = ok(post(SPK, map("date", day(0), "itemId", beras, "plannedQty", 500, "warehouseId", wh,
                "plannedStart", day(0), "plannedEnd", day(3))));
        String spkId = spk.get("id").asText();
        assertTrue(spk.get("orderNumber").asText().startsWith("SPK-"));
        assertEquals("Draft", spk.get("status").asText());
        assertEquals(v1Id, spk.get("bomId").asText());
        JsonNode lGabah = find(spk.get("lines"), "itemId", gabah);
        JsonNode lKarung = find(spk.get("lines"), "itemId", karung);
        assertNum("800", lGabah.get("requiredQty"));
        assertNum("10.5", lKarung.get("requiredQty"));
        assertNum("150", find(spk.get("lines"), "itemId", dedak).get("requiredQty"));
        assertNum("0", lGabah.get("shortage"));
        assertNum("0.5", lKarung.get("shortage"));
        assertEquals(400, call(post(SPK + "/" + spkId + "/runs", map("quantity", 100))).status(), "belum dirilis");

        // Draft boleh diubah: rencana 400 → kebutuhan dihitung ulang, lalu kembali 500.
        assertNum("640", find(ok(put(SPK + "/" + spkId, map("date", day(0), "itemId", beras, "plannedQty", 400, "warehouseId", wh)))
                .get("lines"), "itemId", gabah).get("requiredQty"));
        ok(put(SPK + "/" + spkId, map("date", day(0), "itemId", beras, "plannedQty", 500, "warehouseId", wh, "plannedStart", day(0),
                "plannedEnd", day(3))));
        assertEquals("Released", ok(post(SPK + "/" + spkId + "/release", map())).get("status").asText());

        // ── SPK 2 (Released, 250 kg) ikut menghitung kekurangan semua SPK di gudang yang sama ──
        String spk2Id = ok(post(SPK, map("date", day(0), "itemId", beras, "bomId", v1Id, "plannedQty", 250, "warehouseId", wh))).get("id").asText();
        ok(post(SPK + "/" + spk2Id + "/release", map()));
        JsonNode detail = ok(get(SPK + "/" + spkId));
        lGabah = find(detail.get("lines"), "itemId", gabah);
        assertNum("400", lGabah.get("otherDemand"));
        assertNum("0", lGabah.get("shortage"));
        assertNum("200", lGabah.get("shortageAll"));

        // ── SPP dari kekurangan SPK 1: karung 0,5 ──
        JsonNode pr = ok(post(SPK + "/" + spkId + "/requisition", map()));
        assertTrue(pr.get("prNumber").asText().startsWith("SPP-"), pr.toString());
        assertEquals("Draft", pr.get("status").asText());
        assertEquals(1, pr.get("items").size());
        assertNum("0.5", pr.get("items").get(0).get("quantity"));
        assertEquals(1, ok(get(SPK + "/" + spkId)).get("requisitions").size());

        // ── Draft data produksi 200 kg dari SPK 1 ──
        JsonNode created = ok(post(SPK + "/" + spkId + "/runs", map("quantity", 200)));
        JsonNode draft = created.get("draft");
        String draftId = draft.get("id").asText();
        JsonNode payload = draft.get("payload");
        assertEquals(spkId, payload.get("productionOrderId").asText());
        assertNum("320", find(payload.get("inputs"), "itemId", gabah).get("quantity"));
        assertNum("4.2", find(payload.get("inputs"), "itemId", karung).get("quantity"));
        JsonNode outDedak = find(payload.get("outputs"), "itemId", dedak);
        assertNum("60", outDedak.get("quantity"));
        assertTrue(outDedak.get("isByProduct").asBoolean());
        assertEquals(0, created.get("warnings").size(), created.toString());
        detail = ok(get(SPK + "/" + spkId));
        assertEquals(1, detail.get("drafts").size());
        assertNum("200", detail.get("summary").get("inDraftQty"));
        assertNum("300", detail.get("summary").get("suggestedRunQty"));
        Result cancelBlocked = call(post(SPK + "/" + spkId + "/cancel", map("note", "Tidak jadi")));
        assertEquals(400, cancelBlocked.status());
        assertTrue(cancelBlocked.error().contains("draft"), cancelBlocked.error());

        // Posting draft → SPK InProgress, realisasi tercatat.
        Result posted = call(post(DRAFTS + "/" + draftId + "/post", map()));
        assertEquals(201, posted.status(), String.valueOf(posted.body()));
        String runId = posted.data().get("id").asText();
        assertEquals(spkId, posted.data().get("productionOrderId").asText());
        detail = ok(get(SPK + "/" + spkId));
        assertEquals("InProgress", detail.get("status").asText());
        assertNum("200", detail.get("producedQty"));
        assertNum("40", detail.get("progressPct"));
        assertEquals(0, detail.get("drafts").size());
        lGabah = find(detail.get("lines"), "itemId", gabah);
        assertNum("320", lGabah.get("actualQty"));
        assertNum("320", lGabah.get("standardQty"));
        assertNum("0", lGabah.get("varianceQty"));
        assertNum("480", lGabah.get("remainingQty"));
        assertNum("60", find(detail.get("lines"), "itemId", dedak).get("actualQty"));
        // 320 × 5.000 + 4,2 × 2.000
        assertNum("1608400", detail.get("summary").get("actualMaterialCost"));

        // ── Validasi tautan: hasil utama harus produk SPK ──
        JsonNode wrong = ok(post(RUNS, map("date", day(0), "warehouseId", wh, "productionOrderId", spkId,
                "inputs", List.of(map("itemId", gabah, "quantity", 10)), "outputs", List.of(map("itemId", dedak, "quantity", 5)))));
        assertTrue(wrong.get("warnings").toString().contains("Hasil utama"), wrong.toString());
        Result wrongPost = call(post(DRAFTS + "/" + wrong.get("draft").get("id").asText() + "/post", map()));
        assertEquals(400, wrongPost.status());
        assertTrue(wrongPost.error().contains("Hasil utama"), wrongPost.error());
        ok(delete(DRAFTS + "/" + wrong.get("draft").get("id").asText()));

        // ── Selesai: kurang dari rencana wajib catatan; SPK selesai tidak bisa dikerjakan; buka kembali ──
        assertEquals(400, call(post(SPK + "/" + spkId + "/complete", map())).status());
        JsonNode done = ok(post(SPK + "/" + spkId + "/complete", map("note", "Gabah habis, sisa dipindah ke SPK berikutnya")));
        assertEquals("Completed", done.get("status").asText());
        assertNum("0", find(done.get("lines"), "itemId", gabah).get("remainingQty"));
        assertEquals(400, call(post(SPK + "/" + spkId + "/runs", map("quantity", 10))).status());
        assertEquals("InProgress", ok(post(SPK + "/" + spkId + "/reopen", map())).get("status").asText());

        // ── Batal data produksi → SPK kembali Released ──
        ok(put(RUNS + "/" + runId + "/cancel", map()));
        detail = ok(get(SPK + "/" + spkId));
        assertEquals("Released", detail.get("status").asText());
        assertNum("0", detail.get("producedQty"));

        // ── Saran Asisten AI: SPK 2 terlambat (jadwal dimundurkan) & SPK 1 kekurangan karung ──
        ok(put(SPK + "/" + spk2Id, map("date", day(0), "itemId", beras, "plannedQty", 250, "warehouseId", wh, "plannedStart", day(-3),
                "plannedEnd", day(-1))));
        assertTrue(ok(get(SPK + "?late=true")).findValuesAsText("id").contains(spk2Id));
        JsonNode suggestions = ok(get("/api/erp/assistant/suggestions?route=/production-orders")).get("suggestions");
        JsonNode late = find(suggestions, "key", "productionOrdersLate");
        assertTrue(late != null && late.get("count").asInt() >= 1, suggestions.toString());
        JsonNode shortage = find(suggestions, "key", "productionOrdersShortage");
        assertTrue(shortage != null && shortage.get("count").asInt() >= 1, suggestions.toString());

        // ── Batal SPK 2, guard hapus & BOM terpakai ──
        assertEquals(400, call(post(SPK + "/" + spk2Id + "/cancel", map())).status(), "alasan wajib");
        assertEquals("Cancelled", ok(post(SPK + "/" + spk2Id + "/cancel", map("note", "Pesanan dibatalkan"))).get("status").asText());
        assertEquals(400, call(delete(SPK + "/" + spkId)).status(), "hanya Draft yang bisa dihapus");
        assertEquals(400, call(delete(BOMS + "/" + v1Id)).status(), "BOM terpakai SPK");

        JsonNode list = ok(get(SPK + "?status=Released&search=" + spk.get("orderNumber").asText()));
        assertEquals(1, list.get("total").asInt());
        assertTrue(list.get("counts").get("Released").asInt() >= 1);
        assertEquals(1, ok(get(SPK + "/options")).findValuesAsText("id").stream().filter(spkId::equals).count());

        // ── RBAC: hak modul Produksi. Role viewer bawaan tidak punya modul ini. ──
        asUser("viewer.mfg@test.local", "ERP_VIEWER");
        assertEquals(403, call(get(SPK)).status());
        assertEquals(403, call(get(BOMS)).status());
        assertEquals(403, call(post(SPK + "/" + spkId + "/release", map())).status());
    }
}
