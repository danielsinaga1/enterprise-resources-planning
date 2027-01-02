package id.neravoxa.erp.quality;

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
 * Mutu (QC) end-to-end: rencana pemeriksaan (validasi) → STT masuk antrian → pemeriksaan (wajib isi, evaluasi batas,
 * hasil override bersyarat) → tindak lanjut → hasil produksi diperiksa lolos → pembatalan mengembalikan antrian →
 * laporan pemasok/item & tren → saran asisten → RBAC.
 */
class QualityFlowTest extends ErpIntegrationTest {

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

    String wh() {
        return jdbc.queryForObject("SELECT id FROM warehouses WHERE code = 'GDG-UTAMA'", String.class);
    }

    String party(String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO parties (id, name, party_type) VALUES (?, ?, 'Supplier')", id, name);
        return id;
    }

    String item(String name) throws Exception {
        Result r = call(post("/api/erp/inventory/items", map("code", "QC-" + uid(), "name", name + " " + uid(), "unit", "kg")));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data().get("id").asText();
    }

    static Map<String, Object> param(String name, String kind, Object min, Object max, String unit, boolean required) {
        return map("name", name, "kind", kind, "minValue", min, "maxValue", max, "unit", unit, "isRequired", required);
    }

    static Map<String, Object> value(String paramId, Object numeric, Boolean pass, String text) {
        return map("paramId", paramId, "valueNumeric", numeric, "valuePass", pass, "valueText", text);
    }

    @Test
    void plans_inspections_disposition_reports_and_rbac() throws Exception {
        asAdmin();
        ok(put(QC + "/settings", map("isEnabled", true, "startDate", today())));
        String u = uid();
        String sup = party("Pemasok Gabah " + u);
        String gabah = item("Gabah QC");
        String beras = item("Beras QC");

        // ── Rencana: validasi ──
        assertEquals(400, call(post(QC + "/plans", map("itemId", gabah, "stage", "Receipt", "params", List.of()))).status(), "minimal satu parameter");
        assertEquals(400, call(post(QC + "/plans", map("itemId", gabah, "stage", "Receipt",
                "params", List.of(param("Kadar air", "Numeric", 15, 10, "%", true))))).status(), "maks < min");
        JsonNode plan = ok(post(QC + "/plans", map("itemId", gabah, "stage", "Receipt", "name", "Penerimaan gabah", "params", List.of(
                param("Kadar air", "Numeric", null, 14, "%", true),
                param("Butir hampa", "Numeric", 0, 3, "%", true),
                param("Bau apek", "PassFail", null, null, null, true),
                param("Catatan visual", "Text", null, null, null, false)))));
        assertEquals(4, plan.get("params").size());
        assertEquals(400, call(post(QC + "/plans", map("itemId", gabah, "stage", "Receipt",
                "params", List.of(param("X", "PassFail", null, null, null, true))))).status(), "satu rencana per item × tahap");
        ok(post(QC + "/plans", map("itemId", beras, "stage", "Production", "params", List.of(param("Butir patah", "Numeric", null, 5, "%", true)))));
        String air = find(plan.get("params"), "name", "Kadar air").get("id").asText();
        String hampa = find(plan.get("params"), "name", "Butir hampa").get("id").asText();
        String bau = find(plan.get("params"), "name", "Bau apek").get("id").asText();

        // ── STT 100 kg gabah → antrian penerimaan ──
        JsonNode gr = ok(post("/api/erp/goods-receipts", map("date", today(), "partyId", sup, "items", List.of(map("inventoryItemId", gabah,
                "warehouseId", wh(), "itemName", "Gabah", "quantity", 100, "unit", "kg", "lockedUnitCost", 5000)))));
        JsonNode pending = ok(get(QC + "/pending?stage=Receipt&search=" + gr.get("sttNumber").asText()));
        assertEquals(1, pending.get("data").size(), pending.toString());
        JsonNode mv = pending.get("data").get(0);
        String mvId = mv.get("id").asText();
        assertEquals("Pemasok Gabah " + u, mv.get("partyName").asText());
        assertTrue(pending.get("counts").get("Receipt").asInt() >= 1);
        JsonNode form = ok(get(QC + "/movements/" + mvId + "/form"));
        assertEquals(4, form.get("plan").get("params").size());

        // Saran asisten: ada yang menunggu pemeriksaan.
        JsonNode sug = ok(get("/api/erp/assistant/suggestions?route=/quality")).get("suggestions");
        assertTrue(find(sug, "key", "qcPending") != null, sug.toString());

        // ── Pemeriksaan: wajib isi, evaluasi batas, override ──
        Result missing = call(post(QC + "/inspections", map("stockMovementId", mvId, "values", List.of(value(air, 13, null, null)))));
        assertEquals(400, missing.status());
        assertTrue(missing.error().contains("Butir hampa"), missing.error());
        List<Map<String, Object>> outOfSpec = List.of(value(air, 15.2, null, null), value(hampa, 2, null, null), value(bau, null, true, null));
        assertEquals(400, call(post(QC + "/inspections", map("stockMovementId", mvId, "result", "Passed", "values", outOfSpec))).status(),
                "di luar spesifikasi tidak bisa Lolos");
        assertEquals(400, call(post(QC + "/inspections", map("stockMovementId", mvId, "result", "Conditional", "values", outOfSpec))).status(),
                "bersyarat wajib catatan");
        JsonNode insp = ok(post(QC + "/inspections", map("stockMovementId", mvId, "result", "Conditional", "sampleQty", 2,
                "notes", "Kadar air sedikit di atas batas; dikeringkan ulang", "values", outOfSpec)));
        String inspId = insp.get("id").asText();
        assertTrue(insp.get("inspectionNumber").asText().startsWith("QC-"));
        assertEquals("Conditional", insp.get("result").asText());
        assertNum("100", insp.get("acceptedQty"));
        assertNum("0", insp.get("rejectedQty"));
        JsonNode rAir = find(insp.get("results"), "name", "Kadar air");
        assertEquals(false, rAir.get("passed").asBoolean());
        assertNum("15.2", rAir.get("valueNumeric"));
        assertNum("14", rAir.get("maxValue"));
        assertNull(find(ok(get(QC + "/pending?stage=Receipt")).get("data"), "id", mvId), "sudah diperiksa");
        assertEquals(400, call(post(QC + "/inspections", map("stockMovementId", mvId, "values", outOfSpec))).status(), "satu pemeriksaan aktif");
        assertTrue(find(ok(get("/api/erp/assistant/suggestions?route=/quality")).get("suggestions"), "key", "qcOpenNonconformance") != null);

        // Tindak lanjut.
        JsonNode disp = ok(put(QC + "/inspections/" + inspId + "/disposition", map("disposition", "Rework", "note", "Dijemur ulang 1 hari")));
        assertEquals("Rework", disp.get("disposition").asText());
        assertEquals(1, ok(get(QC + "/inspections?search=" + insp.get("inspectionNumber").asText())).get("total").asInt());
        assertEquals(0, ok(get(QC + "/inspections?open=true&search=" + insp.get("inspectionNumber").asText())).get("total").asInt());

        // ── Hasil produksi diperiksa: lolos, tanpa tindak lanjut ──
        Result draft = call(post("/api/erp/inventory/production-runs", map("date", today(), "warehouseId", wh(),
                "inputs", List.of(map("itemId", gabah, "quantity", 50)), "outputs", List.of(map("itemId", beras, "quantity", 30)))));
        assertEquals(201, draft.status(), String.valueOf(draft.body()));
        Result run = call(post("/api/erp/inventory/production-runs/drafts/" + draft.data().get("draft").get("id").asText() + "/post", map()));
        assertEquals(201, run.status(), String.valueOf(run.body()));
        JsonNode prod = ok(get(QC + "/pending?stage=Production&search=" + run.data().get("runNumber").asText()));
        assertEquals(1, prod.get("data").size(), prod.toString());
        String outMv = prod.get("data").get(0).get("id").asText();
        String patah = ok(get(QC + "/movements/" + outMv + "/form")).get("plan").get("params").get(0).get("id").asText();
        JsonNode passed = ok(post(QC + "/inspections", map("stockMovementId", outMv, "values", List.of(value(patah, 3.5, null, null)))));
        assertEquals("Passed", passed.get("result").asText());
        assertEquals("Production", passed.get("stage").asText());
        assertEquals(400, call(put(QC + "/inspections/" + passed.get("id").asText() + "/disposition", map("disposition", "Scrap"))).status());
        // Gagal sebagian: 10 dari 30 ditolak.
        ok(post(QC + "/inspections/" + passed.get("id").asText() + "/cancel", map("reason", "Salah sampel")));
        assertNotNull(find(ok(get(QC + "/pending?stage=Production")).get("data"), "id", outMv), "kembali ke antrian");
        JsonNode partial = ok(post(QC + "/inspections", map("stockMovementId", outMv, "acceptedQty", 20, "rejectedQty", 10,
                "values", List.of(value(patah, 7, null, null)))));
        assertEquals("Failed", partial.get("result").asText());
        assertNum("10", partial.get("rejectedQty"));
        assertEquals(400, call(put(QC + "/inspections/" + partial.get("id").asText() + "/disposition", map("disposition", "ReturnToSupplier"))).status(),
                "retur pemasok hanya untuk penerimaan");
        assertEquals(400, call(post(QC + "/inspections", map("stockMovementId", outMv, "values", List.of(value(patah, 7, null, null))))).status(),
                "gerakan sudah punya pemeriksaan aktif");

        // ── Laporan ──
        JsonNode summary = ok(get(QC + "/reports/summary"));
        JsonNode s1 = find(summary.get("suppliers"), "partyId", sup);
        assertEquals(1, s1.get("inspections").asInt());
        assertEquals(1, s1.get("conditional").asInt());
        assertNum("0", s1.get("passRate"));
        assertNum("100", s1.get("acceptRate"));
        JsonNode trend = ok(get(QC + "/reports/trend?itemId=" + gabah + "&param=Kadar air"));
        assertEquals(1, trend.get("data").size());
        assertNum("15.2", trend.get("data").get(0).get("value"));
        assertTrue(trend.get("params").toString().contains("Butir hampa"));

        // ── RBAC: viewer boleh melihat, tidak boleh menulis ──
        asUser("viewer.qc@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(QC + "/pending")).status());
        assertEquals(403, call(post(QC + "/plans", map("itemId", gabah, "stage", "Production", "params", List.of()))).status());
    }
}
