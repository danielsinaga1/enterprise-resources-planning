package id.neravoxa.erp.purchase;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pemasok Disetujui (ASL): validasi, barang tanpa ASL bebas pemasok, mode Warn (PO tetap diajukan + peringatan), mode
 * Block (ditolak untuk pemasok belum disetujui / kedaluwarsa / diblokir), bersyarat hanya peringatan, cek untuk form PO,
 * draf tidak diperiksa, RBAC.
 */
class SupplierApprovalFlowTest extends PurchaseTestSupport {

    static final String ASL = "/api/erp/approved-suppliers";

    private Map<String, Object> po(String sup, String wh, String itemId, String saveAs) {
        Map<String, Object> m = map("date", today(), "partyId", sup, "warehouseId", wh,
                "items", List.of(map("inventoryItemId", itemId, "itemName", "Katalis", "quantity", 10, "unit", "kg", "estimatedRate", 50000)));
        if (saveAs != null) {
            m.put("saveAs", saveAs);
        }
        return m;
    }

    @Test
    void approved_supplier_list_warns_or_blocks_purchase_orders() throws Exception {
        asAdmin();
        String u = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String good = supplier("Pemasok Resmi " + u);
        String other = supplier("Pemasok Lain " + u);
        String banned = supplier("Pemasok Hitam " + u);
        String controlled = item("ASL-" + u);
        String free = item("BEBAS-" + u);
        String wh = warehouse();
        try {
            // ── Validasi ──
            assertEquals("Status harus disetujui, bersyarat, atau diblokir.",
                    call(post(ASL, map("itemId", controlled, "partyId", good, "status", "Mungkin"))).error());
            assertEquals("Alasan pemblokiran wajib diisi di catatan.",
                    call(post(ASL, map("itemId", controlled, "partyId", banned, "status", "Blocked"))).error());
            String yesterday = LocalDate.now(ZoneOffset.UTC).minusDays(2).toString();

            JsonNode ok1 = ok(post(ASL, map("itemId", controlled, "partyId", good, "status", "Approved", "supplierItemCode", "CAT-77", "leadTimeDays", 14)));
            assertEquals("Approved", ok1.get("effectiveStatus").asText());
            assertTrue(call(post(ASL, map("itemId", controlled, "partyId", good, "status", "Approved"))).error().contains("sudah ada"));
            ok(post(ASL, map("itemId", controlled, "partyId", banned, "status", "Blocked", "notes", "Mutu tidak konsisten")));

            // Mode Off: tidak diperiksa sama sekali.
            ok(put(ASL + "/settings", map("mode", "Off")));
            assertEquals("Submitted", ok(post("/api/erp/purchase-orders", po(other, wh, controlled, null))).get("status").asText());

            // ── Mode Warn: PO tetap diajukan, respons membawa peringatan ──
            ok(put(ASL + "/settings", map("mode", "Warn")));
            JsonNode warned = ok(post("/api/erp/purchase-orders", po(other, wh, controlled, null)));
            assertEquals("Submitted", warned.get("status").asText());
            assertTrue(warned.get("supplierWarnings").get(0).asText().contains("belum disetujui"), warned.toString());
            JsonNode clean = ok(post("/api/erp/purchase-orders", po(good, wh, controlled, null)));
            assertFalse(clean.has("supplierWarnings"));
            // Barang tanpa ASL: bebas pemasok.
            assertFalse(ok(post("/api/erp/purchase-orders", po(other, wh, free, null))).has("supplierWarnings"));

            // ── Mode Block ──
            ok(put(ASL + "/settings", map("mode", "Block")));
            Result rejected = call(post("/api/erp/purchase-orders", po(other, wh, controlled, null)));
            assertEquals(400, rejected.status());
            assertEquals("SUPPLIER_NOT_APPROVED", rejected.body().get("errorCode").asText());
            Result blocked = call(post("/api/erp/purchase-orders", po(banned, wh, controlled, null)));
            assertTrue(blocked.error().contains("diblokir") && blocked.error().contains("Mutu tidak konsisten"), blocked.error());
            // Draf tidak diperiksa; pengajuan draf diperiksa.
            JsonNode draft = ok(post("/api/erp/purchase-orders", po(other, wh, controlled, "draft")));
            assertEquals("Draft", draft.get("status").asText());
            assertEquals("SUPPLIER_NOT_APPROVED", call(post("/api/erp/purchase-orders/" + draft.get("id").asText() + "/submit", map()))
                    .body().get("errorCode").asText());

            // Bersyarat: lolos dengan peringatan. Kedaluwarsa: ditolak.
            String condId = ok(post(ASL, map("itemId", controlled, "partyId", other, "status", "Conditional", "notes", "Wajib CoA tiap kirim"))).get("id").asText();
            JsonNode cond = ok(post("/api/erp/purchase-orders/" + draft.get("id").asText() + "/submit", map()));
            assertEquals("Submitted", cond.get("status").asText());
            assertTrue(cond.get("supplierWarnings").get(0).asText().contains("Wajib CoA"), cond.toString());
            JsonNode expired = ok(put(ASL + "/" + condId, map("itemId", controlled, "partyId", other, "status", "Approved", "validTo", yesterday,
                    "validFrom", LocalDate.now(ZoneOffset.UTC).minusDays(30).toString())));
            assertEquals("Expired", expired.get("effectiveStatus").asText());
            assertTrue(call(post("/api/erp/purchase-orders", po(other, wh, controlled, null))).error().contains("tidak berlaku"));
            assertTrue(call(put(ASL + "/" + condId, map("itemId", free, "partyId", other, "status", "Approved"))).error().contains("tidak bisa diganti"));

            // ── Cek untuk form PO & daftar ──
            JsonNode check = ok(get(ASL + "/check?partyId=" + good + "&itemIds=" + controlled + "," + free));
            assertEquals("Block", check.get("mode").asText());
            assertEquals("Approved", check.get("items").get(0).get("state").asText());
            assertEquals("Uncontrolled", check.get("items").get(1).get("state").asText());
            JsonNode list = ok(get(ASL + "?search=ASL-" + u));
            assertEquals(3, list.get("total").asInt());
            assertEquals(1, ok(get(ASL + "?status=Blocked&itemId=" + controlled)).get("total").asInt());
            JsonNode settings = ok(get(ASL + "/settings"));
            assertTrue(settings.get("controlledItems").asInt() >= 1);

            // ── RBAC: Viewer hanya membaca ──
            asUser("viewer.asl@test.local", "ERP_VIEWER");
            assertEquals(200, call(get(ASL)).status());
            assertEquals(403, call(post(ASL, map("itemId", free, "partyId", good, "status", "Approved"))).status());
            asAdmin();
            ok(delete(ASL + "/" + condId));
            assertEquals(404, call(delete(ASL + "/" + condId)).status());
        } finally {
            asAdmin();
            ok(put(ASL + "/settings", map("mode", "Off")));
        }
    }
}
