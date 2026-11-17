package id.neravoxa.erp.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reservasi stok & pick list: reservasi SO (otomatis sebanyak tersedia, eksplisit ditolak bila melebihi), stok yang
 * direservasi tidak bisa dipakai dokumen lain (trigger), SO pemilik tetap bisa kirim, reservasi menyusut mengikuti
 * pengiriman, pick list → terambil → Surat Jalan, pelepasan reservasi, fitur nonaktif tidak menjaga, RBAC.
 */
class StockReservationFlowTest extends FulfillmentTestSupport {

    static final String RS = "/api/erp/stock-reservations";
    static final String PL = "/api/erp/pick-lists";

    private JsonNode submittedSo(String party, String item, String name, int qty) throws Exception {
        JsonNode so = ok(post(SO, map("date", today(), "partyId", party, "taxPct", 0, "items", List.of(
                map("inventoryItemId", item, "itemName", name, "quantity", qty, "unit", "kg", "rate", 10000, "discount", 0, "amount", qty * 10000)))));
        ok(post(SO + "/" + so.get("id").asText() + "/submit", map()));
        return so;
    }

    private JsonNode availability(String item) throws Exception {
        JsonNode rows = ok(get(RS + "/availability?warehouseId=" + defaultWarehouseId() + "&search=" + jdbc.queryForObject(
                "SELECT code FROM inventory_items WHERE id = ?", String.class, item))).get("data");
        assertEquals(1, rows.size(), rows.toString());
        return rows.get(0);
    }

    @Test
    void reservations_protect_stock_and_pick_list_becomes_delivery_order() throws Exception {
        adminUserId();
        String wh = defaultWarehouseId();
        String name = uniq("Beras Reservasi");
        String item = item(name, "5000", "100");
        String custA = customer(uniq("Cust Res A"));
        String custB = customer(uniq("Cust Res B"));
        String custC = customer(uniq("Cust Res C"));
        try {
            // Fitur nonaktif → reservasi ditolak dengan petunjuk.
            ok(put(RS + "/settings", map("isEnabled", false)));
            JsonNode soA = submittedSo(custA, item, name, 70);
            String soAId = soA.get("id").asText();
            assertTrue(call(post(RS + "/sources/SalesOrder/" + soAId, map("warehouseId", wh))).error().contains("belum aktif"));
            assertTrue(ok(put(RS + "/settings", map("isEnabled", true))).get("isEnabled").asBoolean());

            // ── SO A: reservasi otomatis semua sisa (70) ──
            JsonNode resA = ok(post(RS + "/sources/SalesOrder/" + soAId, map("warehouseId", wh)));
            assertAmount("70", resA.get("reservedTotal"));
            assertEquals(0, resA.get("shortfalls").size());
            JsonNode av = availability(item);
            assertAmount("100", av.get("stock"));
            assertAmount("70", av.get("reserved"));
            assertAmount("30", av.get("available"));

            // ── SO B: eksplisit 50 melebihi tersedia → ditolak; otomatis → 30 + laporan kekurangan ──
            JsonNode soB = submittedSo(custB, item, name, 50);
            String soBId = soB.get("id").asText();
            String soBLine = soB.get("items").get(0).get("id").asText();
            assertTrue(call(post(RS + "/sources/SalesOrder/" + soBId, map("warehouseId", wh, "lines", List.of(map("lineId", soBLine, "quantity", 50)))))
                    .error().contains("hanya 30"));
            JsonNode resB = ok(post(RS + "/sources/SalesOrder/" + soBId, map("warehouseId", wh)));
            assertAmount("30", resB.get("reservedTotal"));
            assertEquals(1, resB.get("shortfalls").size());
            assertAmount("50", resB.get("shortfalls").get(0).get("needed"));

            // ── Surat Jalan tanpa SO tidak boleh memakai stok yang direservasi ──
            Result manual = call(post(DO, map("date", today(), "partyId", custC,
                    "items", List.of(map("inventoryItemId", item, "itemName", name, "quantity", 5, "unit", "kg")))));
            assertEquals(400, manual.status());
            assertEquals("STOCK_RESERVED", manual.body().get("errorCode").asText(), manual.body().toString());
            // Kuantitas di pesan tanpa nol desimal (bukan "95.000" yang terbaca sembilan puluh lima ribu).
            assertTrue(manual.error().contains("tinggal 95 setelah") && manual.error().contains("sedangkan 100 sudah direservasi"), manual.error());
            assertAmount("100", whStock(item));

            // ── SO A mengirim 60 dari reservasinya sendiri; reservasinya menyusut ke sisa 10 ──
            String soALine = soA.get("items").get(0).get("id").asText();
            ok(post(SO + "/" + soAId + "/generate-do", map("date", today(), "items", List.of(map("salesOrderItemId", soALine, "quantity", 60, "warehouseId", wh)))));
            av = availability(item);
            assertAmount("40", av.get("stock"));
            assertAmount("40", av.get("reserved"));
            assertAmount("0", av.get("available"));
            JsonNode listOpen = ok(get(RS + "?itemId=" + item));
            assertEquals(2, listOpen.get("total").asInt());

            // ── Pick list SO B → terambil 30 → Surat Jalan ──
            JsonNode pl = ok(post(PL, map("salesOrderId", soBId, "warehouseId", wh, "date", today())));
            String plId = pl.get("id").asText();
            assertTrue(pl.get("pickNumber").asText().startsWith("PL-"));
            assertEquals("Open", pl.get("status").asText());
            assertEquals(1, pl.get("lines").size());
            JsonNode line = pl.get("lines").get(0);
            assertAmount("50", line.get("quantity"));
            assertAmount("30", line.get("reservedQty"));
            assertTrue(call(post(PL, map("salesOrderId", soBId, "warehouseId", wh))).error().contains("Masih ada pick list aktif"));
            assertTrue(call(post(PL + "/" + plId + "/deliver", map())).error().contains("Konfirmasi kuantitas terambil"));
            assertTrue(call(put(PL + "/" + plId + "/picked", map("lines", List.of(map("id", line.get("id").asText(), "pickedQty", 60))))).error()
                    .contains("melebihi"));
            JsonNode picked = ok(put(PL + "/" + plId + "/picked", map("lines", List.of(map("id", line.get("id").asText(), "pickedQty", 30)))));
            assertEquals("Picked", picked.get("status").asText());
            JsonNode delivered = ok(post(PL + "/" + plId + "/deliver", map("driverName", "Budi")));
            assertEquals("Delivered", delivered.get("status").asText());
            assertTrue(delivered.get("deliveryOrder").get("doNumber").asText().startsWith("DO-"), delivered.toString());
            assertEquals(delivered.get("deliveryOrder").get("doNumber").asText(), delivered.get("doNumber").asText());
            assertEquals("PartiallyDelivered", jdbc.queryForObject("SELECT status FROM sales_orders WHERE id = ?", String.class, soBId));
            assertAmount("10", whStock(item));
            assertEquals(1, ok(get(PL + "?salesOrderId=" + soBId)).get("total").asInt());

            // ── Lepas reservasi SO A; SO B tetap menahan sisa 20 ──
            JsonNode source = ok(get(RS + "/sources/SalesOrder/" + soBId + "?warehouseId=" + wh));
            assertAmount("20", source.get("reservedTotal"));
            assertEquals(1, ok(post(RS + "/sources/SalesOrder/" + soAId + "/release", map("reason", "Pelanggan menunda"))).get("released").asInt());
            assertEquals("Released", ok(get(RS + "?status=all&sourceId=" + soAId)).get("data").get(0).get("status").asText());
            assertEquals("STOCK_RESERVED", call(post(DO, map("date", today(), "partyId", custC,
                    "items", List.of(map("inventoryItemId", item, "itemName", name, "quantity", 5, "unit", "kg"))))).body().get("errorCode").asText());

            // ── RBAC: Viewer tidak boleh mereservasi ──
            asUser("viewer.res@test.local", "ERP_VIEWER");
            assertEquals(403, call(post(RS + "/sources/SalesOrder/" + soBId, map("warehouseId", wh))).status());
            assertEquals(200, call(get(RS + "/availability")).status());

            // ── Fitur nonaktif → reservasi tidak lagi menjaga stok ──
            asAdmin();
            ok(put(RS + "/settings", map("isEnabled", false)));
            ok(post(DO, map("date", today(), "partyId", custC, "items", List.of(map("inventoryItemId", item, "itemName", name, "quantity", 5, "unit", "kg")))));
            assertAmount("5", whStock(item));
            assertEquals(400, call(get(RS + "/sources/Bogus/" + soBId)).status());
        } finally {
            asAdmin();
            ok(put(RS + "/settings", map("isEnabled", false)));
        }
    }
}
