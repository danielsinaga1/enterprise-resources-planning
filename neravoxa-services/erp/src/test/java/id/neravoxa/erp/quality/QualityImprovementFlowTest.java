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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Peningkatan mutu: NCR dari pemeriksaan QC gagal (data terisi otomatis, satu NCR per pemeriksaan) → rekomendasi MRB →
 * keputusan disposisi menulis disposisi pemeriksaan → tindakan perbaikan (terlambat) → tutup; NCR manual & batal;
 * FMEA (RPN, wajib tindakan sebelum aktif, nilai ulang setelah tindakan); FAI (penilaian otomatis dari batas, setuju
 * hanya bila semua lolos, tolak wajib alasan, buka kembali, status per barang × pemasok); RBAC.
 */
class QualityImprovementFlowTest extends ErpIntegrationTest {

    static final String QC = "/api/erp/quality";
    static final String QI = "/api/erp/quality-improvement";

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

    static boolean containsId(JsonNode rows, String id) {
        for (JsonNode r : rows) {
            if (id.equals(r.path("id").asText())) {
                return true;
            }
        }
        return false;
    }

    static Map<String, Object> fmeaRow(int s, int o, int d, String action) {
        return map("step", "Potong pelat", "failureMode", "Dimensi kurang", "effect", "Rangka tidak pas", "cause", "Pisau aus", "controls", "Cek awal shift",
                "severity", s, "occurrence", o, "detection", d, "action", action);
    }

    @Test
    void ncr_mrb_fmea_and_first_article_inspection() throws Exception {
        asAdmin();
        String u = uid();
        String wh = jdbc.queryForObject("SELECT id FROM warehouses WHERE code = 'GDG-UTAMA'", String.class);
        String sup = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO parties (id, name, party_type) VALUES (?, ?, 'Supplier')", sup, "Pemasok Baja " + u);
        String item = ok(post("/api/erp/inventory/items", map("code", "QI-" + u, "name", "Baja Plat " + u, "unit", "kg"))).get("id").asText();

        // ── Pemeriksaan QC gagal: 30 kg ditolak ──
        ok(put(QC + "/settings", map("isEnabled", true, "startDate", day(0))));
        JsonNode plan = ok(post(QC + "/plans", map("itemId", item, "stage", "Receipt", "name", "Penerimaan baja", "params", List.of(
                map("name", "Tebal", "kind", "Numeric", "minValue", 4.9, "maxValue", 5.1, "unit", "mm", "isRequired", true)))));
        String tebal = plan.get("params").get(0).get("id").asText();
        JsonNode gr = ok(post("/api/erp/goods-receipts", map("date", day(0), "partyId", sup, "items", List.of(map("inventoryItemId", item,
                "warehouseId", wh, "itemName", "Baja", "quantity", 100, "unit", "kg", "lockedUnitCost", 15000)))));
        String mvId = ok(get(QC + "/pending?stage=Receipt&search=" + gr.get("sttNumber").asText())).get("data").get(0).get("id").asText();
        JsonNode insp = ok(post(QC + "/inspections", map("stockMovementId", mvId, "acceptedQty", 70, "rejectedQty", 30,
                "values", List.of(map("paramId", tebal, "valueNumeric", 5.4)))));
        String inspId = insp.get("id").asText();
        assertTrue(containsId(ok(get(QI + "/ncr/candidates")), inspId));

        // ── NCR dari pemeriksaan ──
        JsonNode ncr = ok(post(QI + "/ncr", map("inspectionId", inspId, "defect", "Tebal di luar toleransi", "severity", "Major")));
        String ncrId = ncr.get("id").asText();
        assertTrue(ncr.get("ncrNumber").asText().startsWith("NCR-"));
        assertEquals("Inspection", ncr.get("source").asText());
        assertEquals(item, ncr.get("itemId").asText());
        assertEquals(sup, ncr.get("partyId").asText());
        assertNum("30", ncr.get("quantity"));
        assertTrue(call(post(QI + "/ncr", map("inspectionId", inspId, "defect", "Lagi"))).error().contains("sudah punya NCR"));
        assertFalse(containsId(ok(get(QI + "/ncr/candidates")), inspId));
        assertEquals("Pilih barang.", call(post(QI + "/ncr", map("source", "Customer", "defect", "Retak", "quantity", 1))).error());

        // ── MRB: rekomendasi → keputusan → disposisi pemeriksaan ──
        JsonNode rv = ok(post(QI + "/ncr/" + ncrId + "/reviews", map("recommendation", "ReturnToSupplier", "comment", "Ketebalan melebihi batas")));
        assertEquals("Review", rv.get("status").asText());
        assertEquals(1, rv.get("tally").get("ReturnToSupplier").asInt());
        assertTrue(call(post(QI + "/ncr/" + ncrId + "/decide", map("disposition", "UseAsIs"))).error().contains("wajib disertai alasan"));
        JsonNode decided = ok(post(QI + "/ncr/" + ncrId + "/decide", map("disposition", "ReturnToSupplier", "note", "Retur 30 kg")));
        assertEquals("Dispositioned", decided.get("status").asText());
        assertEquals("ReturnToSupplier", jdbc.queryForObject("SELECT disposition FROM qc_inspections WHERE id = ?", String.class, inspId));
        assertTrue(call(post(QI + "/ncr/" + ncrId + "/reviews", map("recommendation", "Scrap"))).error().contains("tidak bisa ditinjau"));

        // ── Tindakan perbaikan (terlambat) → tutup ──
        assertTrue(call(post(QI + "/ncr/" + ncrId + "/close", map())).error().contains("akar masalah"));
        JsonNode act = ok(put(QI + "/ncr/" + ncrId + "/actions", map("rootCause", "Setelan rol pemasok bergeser", "correctiveAction", "Kalibrasi rol",
                "preventiveAction", "Sertifikat ukur tiap kiriman", "actionOwner", "QA", "actionDue", day(-1))));
        assertTrue(act.get("isOverdue").asBoolean());
        assertTrue(ok(get(QI + "/ncr?status=open")).get("stats").get("overdue").asInt() >= 1);
        assertEquals("Closed", ok(post(QI + "/ncr/" + ncrId + "/close", map())).get("status").asText());
        assertTrue(call(post(QI + "/ncr/" + ncrId + "/cancel", map("reason", "x"))).error().contains("tidak bisa dibatalkan"));

        // ── NCR manual (keluhan pelanggan) & batal ──
        String manual = ok(post(QI + "/ncr", map("source", "Customer", "itemId", item, "quantity", 2, "defect", "Karat", "severity", "Critical")))
                .get("id").asText();
        assertEquals("Alasan pembatalan wajib diisi.", call(post(QI + "/ncr/" + manual + "/cancel", map())).error());
        assertEquals("Cancelled", ok(post(QI + "/ncr/" + manual + "/cancel", map("reason", "Duplikat keluhan"))).get("status").asText());
        assertTrue(ok(get(QI + "/ncr?search=Baja Plat " + u)).get("total").asInt() >= 2);

        // ── FMEA ──
        assertTrue(call(post(QI + "/fmea", map("title", "FMEA Potong " + u, "status", "Active", "rows", List.of(fmeaRow(8, 5, 4, null)))))
                .error().contains("wajib punya tindakan"));
        assertTrue(call(post(QI + "/fmea", map("title", "x", "rows", List.of(fmeaRow(11, 1, 1, null))))).error().contains("keparahan harus 1–10"));
        JsonNode f = ok(post(QI + "/fmea", map("title", "FMEA Potong " + u, "itemId", item, "processName", "Pemotongan", "rows", List.of(fmeaRow(8, 5, 4, null)))));
        String fId = f.get("id").asText();
        assertEquals(160, f.get("maxRpn").asInt());
        assertEquals(1, f.get("highCount").asInt());
        assertTrue(f.get("rows").get(0).get("needsAction").asBoolean());
        Map<String, Object> improved = fmeaRow(8, 5, 4, "Ganti pisau tiap 5.000 potong");
        improved.put("newSeverity", 8);
        improved.put("newOccurrence", 2);
        improved.put("newDetection", 3);
        assertTrue(call(put(QI + "/fmea/" + fId, map("title", "FMEA Potong " + u, "rows", List.of(improved)))).error().contains("tindakan yang dilakukan"));
        improved.put("actionTaken", "Jadwal ganti pisau dipasang");
        f = ok(put(QI + "/fmea/" + fId, map("title", "FMEA Potong " + u, "status", "Active", "rows", List.of(improved))));
        assertEquals(48, f.get("rows").get(0).get("newRpn").asInt());
        assertEquals(48, f.get("maxRpn").asInt());
        assertEquals(0, f.get("highCount").asInt());
        assertTrue(call(delete(QI + "/fmea/" + fId)).error().contains("arsipkan"));

        // ── FAI ──
        List<Map<String, Object>> chars = List.of(
                map("characteristic", "Diameter lubang", "minValue", 9.95, "maxValue", 10.05, "unit", "mm", "measuredValue", 10.02),
                map("characteristic", "Tebal", "minValue", 1.9, "maxValue", 2.1, "unit", "mm", "measuredValue", 2.3),
                map("characteristic", "Warna", "specification", "Abu RAL 7035", "result", "Pass"));
        JsonNode fai = ok(post(QI + "/fai", map("itemId", item, "partyId", sup, "reason", "NewSupplier", "reference", gr.get("sttNumber").asText(),
                "characteristics", chars)));
        String faiId = fai.get("id").asText();
        assertEquals(2, fai.get("passCount").asInt());
        assertEquals(1, fai.get("failCount").asInt());
        assertTrue(call(post(QI + "/fai/" + faiId + "/decide", map("decision", "Approved"))).error().contains("1 gagal"));
        assertEquals("Alasan penolakan wajib diisi.", call(post(QI + "/fai/" + faiId + "/decide", map("decision", "Rejected"))).error());
        assertEquals("Rejected", ok(post(QI + "/fai/" + faiId + "/decide", map("decision", "Rejected", "note", "Tebal lebih"))).get("status").asText());
        assertTrue(call(put(QI + "/fai/" + faiId, map("itemId", item, "reason", "NewSupplier"))).error().contains("buka kembali"));
        ok(post(QI + "/fai/" + faiId + "/reopen", map()));
        List<Map<String, Object>> retest = List.of(chars.get(0),
                map("characteristic", "Tebal", "minValue", 1.9, "maxValue", 2.1, "unit", "mm", "measuredValue", 2.05), chars.get(2));
        ok(put(QI + "/fai/" + faiId, map("itemId", item, "partyId", sup, "reason", "NewSupplier", "characteristics", retest)));
        assertEquals("Approved", ok(post(QI + "/fai/" + faiId + "/decide", map("decision", "Approved"))).get("status").asText());
        assertEquals("Approved", ok(get(QI + "/fai/status?itemId=" + item + "&partyId=" + sup)).get("status").asText());
        assertEquals("None", ok(get(QI + "/fai/status?itemId=" + item)).get("status").asText());

        // ── RBAC ──
        asUser("viewer.qi@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(QI + "/ncr")).status());
        assertEquals(403, call(post(QI + "/ncr", map("source", "Internal", "itemId", item, "quantity", 1, "defect", "x"))).status());
    }
}
