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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kanban: validasi sirkuit (BOM wajib untuk produksi, gudang sumber transfer, satu sirkuit per barang × gudang), kartu
 * kosong → peringatan, pengisian produksi (SPK Draft), pembelian (SPP Draft, batal → kartu kosong lagi), transfer (stok
 * pindah, kartu langsung terisi; stok sumber kurang → batal seluruhnya), terima pengisian, pindai kode kartu, ubah jumlah
 * kartu, saran jumlah kartu dari pemakaian, hapus sirkuit berriwayat ditolak, RBAC.
 */
class KanbanFlowTest extends ErpIntegrationTest {

    static final String KB = "/api/erp/kanban";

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

    String item(String name, String unit) throws Exception {
        return ok(post("/api/erp/inventory/items", map("code", "KB-" + uid(), "name", name + " " + uid(), "unit", unit))).get("id").asText();
    }

    String warehouse(String name) throws Exception {
        return ok(post("/api/erp/warehouses", map("code", "WK" + uid(), "name", name + " " + uid()))).get("id").asText();
    }

    void movement(String itemId, String wh, String type, Object qty) throws Exception {
        Result r = call(post("/api/erp/inventory/movements", map("itemId", itemId, "warehouseId", wh, "movementType", type, "quantity", qty,
                "unitCost", 1000, "date", day(0))));
        assertEquals(201, r.status(), String.valueOf(r.body()));
    }

    static String cardId(JsonNode circuit, int no) {
        for (JsonNode k : circuit.get("cards")) {
            if (k.get("cardNo").asInt() == no) {
                return k.get("id").asText();
            }
        }
        throw new AssertionError("kartu " + no + " tidak ada");
    }

    static String status(JsonNode circuit, int no) {
        for (JsonNode k : circuit.get("cards")) {
            if (k.get("cardNo").asInt() == no) {
                return k.get("status").asText();
            }
        }
        throw new AssertionError("kartu " + no + " tidak ada");
    }

    @Test
    void kanban_cards_signal_and_replenish_by_production_purchase_and_transfer() throws Exception {
        asAdmin();
        String whUse = warehouse("Lini Rakit");
        String whSrc = warehouse("Gudang Komponen");
        String fg = item("Rangka Sepeda", "pcs");
        String part = item("Ban Dalam", "pcs");
        String screw = item("Baut M8", "pcs");
        String sup = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO parties (id, name, party_type, is_active, created_at, updated_at) VALUES (?, ?, 'Supplier', true, now(), now())",
                sup, "Pemasok Ban " + uid());
        movement(screw, whSrc, "In", 250);

        // ── Validasi sirkuit ──
        assertTrue(call(post(KB + "/circuits", map("itemId", fg, "warehouseId", whUse, "supplyType", "Production", "containerQty", 10)))
                .error().contains("belum punya BOM aktif"));
        assertTrue(call(post(KB + "/circuits", map("itemId", screw, "warehouseId", whUse, "supplyType", "Transfer", "sourceWarehouseId", whUse,
                "containerQty", 100))).error().contains("harus berbeda"));
        ok(post("/api/erp/boms", map("itemId", fg, "version", "1", "outputQty", 1, "lines", List.of(map("lineType", "Input", "itemId", part, "quantity", 2)))));
        JsonNode a = ok(post(KB + "/circuits", map("itemId", fg, "warehouseId", whUse, "supplyType", "Production", "containerQty", 10, "cardCount", 3,
                "leadTimeDays", 2)));
        assertTrue(a.get("code").asText().startsWith("KB-"));
        assertEquals(3, a.get("cardCount").asInt());
        assertEquals("Ok", a.get("alert").asText());
        String aId = a.get("id").asText();
        JsonNode b = ok(post(KB + "/circuits", map("itemId", part, "warehouseId", whUse, "supplyType", "Purchase", "supplierId", sup, "containerQty", 50,
                "cardCount", 2)));
        JsonNode c = ok(post(KB + "/circuits", map("itemId", screw, "warehouseId", whUse, "supplyType", "Transfer", "sourceWarehouseId", whSrc,
                "containerQty", 100, "cardCount", 2)));
        assertTrue(call(post(KB + "/circuits", map("itemId", part, "warehouseId", whUse, "supplyType", "Purchase", "containerQty", 5)))
                .error().contains("sudah punya sirkuit kanban"));
        assertEquals(3, ok(get(KB + "/circuits?warehouseId=" + whUse)).get("data").size());

        // ── Kartu kosong → perlu diisi; pengisian produksi → SPK Draft 20 ──
        ok(post(KB + "/cards/" + cardId(a, 1) + "/empty", map()));
        a = ok(post(KB + "/cards/" + cardId(a, 2) + "/empty", map()));
        assertEquals("Replenish", a.get("alert").asText());
        assertEquals(2, a.get("empty").asInt());
        assertTrue(call(post(KB + "/cards/" + cardId(a, 1) + "/empty", map())).error().contains("sudah kosong"));
        JsonNode rep = ok(post(KB + "/circuits/" + aId + "/replenish", map()));
        assertEquals("ProductionOrder", rep.get("replenishment").get("documentType").asText());
        assertNum("20", rep.get("replenishment").get("quantity"));
        JsonNode spk = ok(get("/api/erp/production-orders/" + rep.get("replenishment").get("documentId").asText()));
        assertEquals("Draft", spk.get("status").asText());
        assertNum("20", spk.get("plannedQty"));
        assertEquals(whUse, spk.get("warehouseId").asText());
        a = rep.get("circuit");
        assertEquals("InProcess", status(a, 1));
        assertTrue(call(post(KB + "/cards/" + cardId(a, 1) + "/empty", map())).error().contains("sedang dalam pengisian"));
        assertTrue(call(post(KB + "/circuits/" + aId + "/replenish", map())).error().contains("Tidak ada kartu kosong"));
        a = ok(post(KB + "/cards/" + cardId(a, 3) + "/empty", map()));
        assertEquals("Critical", a.get("alert").asText());
        assertEquals(1, ok(get(KB + "/circuits?warehouseId=" + whUse + "&alert=Critical")).get("data").size());
        a = ok(post(KB + "/replenishments/" + rep.get("replenishment").get("id").asText() + "/receive", map()));
        assertEquals("Full", status(a, 1));
        assertEquals("Full", status(a, 2));
        assertEquals("Empty", status(a, 3));
        assertEquals("Received", a.get("replenishments").get(0).get("status").asText());
        assertTrue(a.get("events").toString().contains("Filled"));

        // ── Ubah jumlah kartu: kartu kosong tidak bisa dikurangi ──
        Map<String, Object> aBody = map("supplyType", "Production", "containerQty", 10, "cardCount", 2, "leadTimeDays", 2);
        assertTrue(call(put(KB + "/circuits/" + aId, aBody)).error().contains("Kartu nomor 3 sedang kosong"));
        ok(post(KB + "/cards/" + cardId(a, 3) + "/fill", map()));
        assertEquals(2, ok(put(KB + "/circuits/" + aId, aBody)).get("cardCount").asInt());

        // ── Pembelian: SPP Draft dengan pemasok usulan; batal → kartu kosong lagi ──
        ok(post(KB + "/cards/" + cardId(b, 1) + "/empty", map()));
        JsonNode pr = ok(post(KB + "/circuits/" + b.get("id").asText() + "/replenish", map())).get("replenishment");
        assertEquals("PurchaseRequisition", pr.get("documentType").asText());
        Map<String, Object> prRow = jdbc.queryForMap("SELECT r.status, i.quantity, i.suggested_party_id FROM purchase_requisitions r "
                + "JOIN purchase_requisition_items i ON i.requisition_id = r.id WHERE r.id = ?", pr.get("documentId").asText());
        assertEquals("Draft", prRow.get("status"));
        assertEquals(0, new BigDecimal("50").compareTo((BigDecimal) prRow.get("quantity")));
        assertEquals(sup, prRow.get("suggested_party_id"));
        JsonNode bAfter = ok(post(KB + "/replenishments/" + pr.get("id").asText() + "/cancel", map()));
        assertEquals("Empty", status(bAfter, 1));
        assertTrue(call(post(KB + "/replenishments/" + pr.get("id").asText() + "/receive", map())).error().contains("dibatalkan"));

        // ── Transfer lewat pindai kode: stok pindah dan kartu langsung terisi ──
        String c1 = c.get("code").asText() + "-01";
        String c2 = c.get("code").asText() + "-02";
        assertTrue(call(post(KB + "/scan", map("code", "KB-TIDAK-ADA-01", "action", "empty"))).error().contains("tidak ditemukan"));
        ok(post(KB + "/scan", map("code", c1.toLowerCase(), "action", "empty")));
        ok(post(KB + "/scan", map("code", c2, "action", "empty")));
        JsonNode tr = ok(post(KB + "/circuits/" + c.get("id").asText() + "/replenish", map()));
        assertEquals("StockTransfer", tr.get("replenishment").get("documentType").asText());
        assertEquals("Received", tr.get("replenishment").get("status").asText());
        assertEquals(2, tr.get("circuit").get("full").asInt());
        assertNum("200", tr.get("circuit").get("stock"));
        // Stok sumber tinggal 50: pengisian 200 gagal seluruhnya, kartu tetap kosong.
        ok(post(KB + "/scan", map("code", c1, "action", "empty")));
        ok(post(KB + "/scan", map("code", c2, "action", "empty")));
        assertEquals(400, call(post(KB + "/circuits/" + c.get("id").asText() + "/replenish", map())).status());
        assertEquals(2, ok(get(KB + "/circuits/" + c.get("id").asText())).get("empty").asInt());

        // ── Saran jumlah kartu: pemakaian 90 unit/90 hari = 1/hari; isi 1, lead 2 → ⌈3⌉ + 1 = 4 ──
        movement(part, whUse, "In", 90);
        movement(part, whUse, "Out", 90);
        JsonNode s = ok(get(KB + "/suggest?itemId=" + part + "&warehouseId=" + whUse + "&containerQty=1&leadTimeDays=2"));
        assertNum("1", s.get("dailyUsage"));
        assertEquals(4, s.get("suggestedCards").asInt());

        // ── Hapus sirkuit berriwayat ditolak; RBAC ──
        assertTrue(call(delete(KB + "/circuits/" + aId)).error().contains("nonaktifkan saja"));
        asUser("viewer.kb@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(KB + "/circuits")).status());
        assertEquals(403, call(post(KB + "/cards/" + cardId(a, 1) + "/empty", map())).status());
    }
}
