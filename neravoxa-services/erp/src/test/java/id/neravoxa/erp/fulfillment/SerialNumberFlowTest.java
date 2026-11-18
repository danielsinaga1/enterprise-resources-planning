package id.neravoxa.erp.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Nomor seri: pengaturan barang, saldo awal (batas stok per tanggal mulai), STT → daftarkan nomor (duplikat, nomor yang
 * masih di stok, kelebihan ditolak), surat jalan → pilih nomor dari stok gudang + pilih otomatis FIFO, status Terkirim &
 * garansi, transfer (nomor keluar ikut ke transfer masuk), lepas nomor, pembatalan gerakan yang nomornya sudah keluar
 * diblokir trigger, RBAC.
 */
class SerialNumberFlowTest extends FulfillmentTestSupport {

    static final String SN = "/api/erp/serial-numbers";

    private static JsonNode bySerial(JsonNode rows, String serialNo) {
        for (JsonNode r : rows) {
            if (serialNo.equalsIgnoreCase(r.path("serialNo").asText())) {
                return r;
            }
        }
        throw new AssertionError(serialNo + " tidak ada di " + rows);
    }

    private String pendingMovement(String itemId, String direction) throws Exception {
        JsonNode rows = ok(get(SN + "/pending?direction=" + direction + "&itemId=" + itemId)).get("data");
        assertEquals(1, rows.size(), rows.toString());
        return rows.get(0).get("id").asText();
    }

    @Test
    void serial_numbers_follow_receipts_deliveries_and_transfers() throws Exception {
        adminUserId();
        String wh = defaultWarehouseId();
        String tag = uniq("SN");
        String item = item(tag + " Pompa Air", "1500000", "2");
        String custName = "Pelanggan " + tag;
        String cust = customer(custName);
        String sup = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO parties (id, name, party_type, is_active, created_at, updated_at) VALUES (?, ?, 'Supplier', true, now(), now())",
                sup, "Pemasok " + tag);

        // ── Pengaturan barang ──
        assertEquals("Masa garansi harus 0–600 bulan.", call(put(SN + "/items/" + item, map("trackSerial", true, "trackedSince", today(),
                "warrantyMonths", 700))).error());
        JsonNode it = ok(put(SN + "/items/" + item, map("trackSerial", true, "trackedSince", today(), "warrantyMonths", 12, "serialPrefix", "PMP-")));
        assertEquals(12, it.get("warrantyMonths").asInt());
        assertEquals(0, new java.math.BigDecimal("2").compareTo(it.get("stock").decimalValue()));

        // ── Saldo awal: stok sebelum tanggal mulai = 2 ──
        assertEquals(2, ok(get(SN + "/opening?itemId=" + item + "&warehouseId=" + wh)).get("available").asInt());
        assertTrue(call(post(SN + "/opening", map("itemId", item, "warehouseId", wh, "serials", List.of("PMP-0001", "PMP-0002", "PMP-0003"))))
                .error().contains("tinggal 2 unit"));
        JsonNode open = ok(post(SN + "/opening", map("itemId", item, "warehouseId", wh, "serials", List.of("PMP-0001", "PMP-0002"))));
        assertEquals(0, open.get("available").asInt());
        assertEquals(2, open.get("rows").size());

        // ── STT 3 unit → perlu 3 nomor seri ──
        String grId = ok(post("/api/erp/goods-receipts", map("date", today(), "partyId", sup, "items", List.of(map("inventoryItemId", item, "warehouseId", wh,
                "itemName", "Pompa", "quantity", 3, "unit", "kg", "lockedUnitCost", 1500000))))).get("id").asText();
        String grMove = pendingMovement(item, "In");
        JsonNode mv = ok(get(SN + "/movements/" + grMove));
        assertEquals(3, mv.get("remaining").asInt());
        assertEquals("PMP-", mv.get("sequence").get("prefix").asText());
        assertEquals(3, mv.get("sequence").get("next").asInt());
        assertEquals(4, mv.get("sequence").get("width").asInt());
        String target = SN + "/movements/" + grMove + "/serials";
        assertTrue(call(put(target, map("serials", List.of("PMP-0003", "pmp-0003")))).error().contains("tertulis dua kali"));
        assertTrue(call(put(target, map("serials", List.of("pmp-0001")))).error().contains("masih tercatat di stok"));
        assertTrue(call(put(target, map("serials", List.of("A1", "A2", "A3", "A4")))).error().contains("hanya butuh 3"));
        assertEquals(1, ok(put(target, map("serials", List.of("PMP-0003", "PMP-0004")))).get("remaining").asInt());
        mv = ok(put(target, map("serials", List.of("PMP-0005"))));
        assertEquals(0, mv.get("remaining").asInt());
        assertEquals(0, ok(get(SN + "/pending?direction=In&itemId=" + item)).get("data").size());

        // ── Surat jalan 2 unit → pilih dari stok gudang (teks pindai + otomatis FIFO) ──
        ok(post(DO, map("date", today(), "partyId", cust, "items", List.of(map("inventoryItemId", item, "itemName", "Pompa", "quantity", 2,
                "unit", "kg", "warehouseId", wh)))));
        String doMove = pendingMovement(item, "Out");
        JsonNode dm = ok(get(SN + "/movements/" + doMove));
        assertEquals(5, dm.get("available").size());
        assertEquals("PMP-0001", dm.get("available").get(0).get("serialNo").asText(), "saldo awal paling lama masuk");
        assertTrue(call(put(SN + "/movements/" + doMove + "/serials", map("serials", List.of("PMP-9999")))).error().contains("tidak terdaftar"));
        ok(put(SN + "/movements/" + doMove + "/serials", map("serials", List.of("pmp-0004"))));
        dm = ok(post(SN + "/movements/" + doMove + "/auto", map()));
        assertEquals(0, dm.get("remaining").asInt());
        Set<String> out = new HashSet<>();
        dm.get("serials").forEach(s -> out.add(s.get("serialNo").asText()));
        assertEquals(Set.of("PMP-0001", "PMP-0004"), out);

        // ── Status, garansi, pencarian, riwayat ──
        JsonNode delivered = ok(get(SN + "?itemId=" + item + "&status=Delivered")).get("data");
        assertEquals(2, delivered.size());
        JsonNode d4 = bySerial(delivered, "PMP-0004");
        assertEquals(custName, d4.get("partyName").asText());
        assertEquals(LocalDate.parse(today()).plusMonths(12).toString(), d4.get("warrantyUntil").asText());
        assertTrue(d4.get("warrantyActive").asBoolean());
        assertEquals(3, ok(get(SN + "?itemId=" + item + "&status=InStock")).get("total").asInt());
        assertEquals(2, ok(get(SN + "?search=" + custName)).get("total").asInt());
        JsonNode det = ok(get(SN + "/" + d4.get("id").asText()));
        assertEquals(2, det.get("events").size());
        assertEquals("GoodsReceipt", det.get("events").get(0).get("referenceType").asText());
        assertEquals("DeliveryOrder", det.get("events").get(1).get("referenceType").asText());

        // ── Lepas nomor: yang sudah keluar ditolak; yang masih di stok boleh (nomor tanpa riwayat dihapus) ──
        String ev4 = bySerial(mv.get("serials"), "PMP-0004").get("eventId").asText();
        assertTrue(call(delete(SN + "/events/" + ev4)).error().contains("sudah keluar"));
        ok(delete(SN + "/events/" + bySerial(mv.get("serials"), "PMP-0005").get("eventId").asText()));
        assertEquals(0, ok(get(SN + "?itemId=" + item + "&search=PMP-0005")).get("total").asInt());
        assertEquals(1, ok(get(SN + "/movements/" + grMove)).get("remaining").asInt());

        // ── Pembatalan STT diblokir: PMP-0004 sudah terkirim (trigger saat commit) ──
        Result cancel = call(post("/api/erp/goods-receipts/" + grId + "/cancel", map()));
        assertEquals(400, cancel.status(), String.valueOf(cancel.body()));
        assertTrue(cancel.error().contains("PMP-0004"), cancel.error());
        assertTrue(cancel.body().toString().contains("SERIAL_IN_USE"), cancel.body().toString());

        // ── Transfer: nomor yang keluar dari gudang asal ikut masuk ke gudang tujuan ──
        String whB = ok(post("/api/erp/warehouses", map("code", "SNB" + tag.replaceAll("[^A-Za-z0-9]", ""), "name", "Gudang Cabang " + tag))).get("id").asText();
        ok(post("/api/erp/stock-transfers", map("date", today(), "fromWarehouseId", wh, "toWarehouseId", whB, "notes", "uji nomor seri",
                "items", List.of(map("itemId", item, "quantity", 1)))));
        String tOut = pendingMovement(item, "Out");
        String p2 = bySerial(ok(get(SN + "?itemId=" + item + "&search=PMP-0002")).get("data"), "PMP-0002").get("id").asText();
        JsonNode tm = ok(put(SN + "/movements/" + tOut + "/serials", map("serialIds", List.of(p2))));
        assertEquals(0, tm.get("remaining").asInt());
        JsonNode pendingIn = ok(get(SN + "/pending?direction=In&itemId=" + item)).get("data");
        assertEquals(1, pendingIn.size(), "hanya STT (PMP-0005 dilepas); transfer masuk sudah otomatis terisi");
        assertEquals(grMove, pendingIn.get(0).get("id").asText());
        JsonNode p2Row = ok(get(SN + "/" + p2));
        assertEquals("InStock", p2Row.get("status").asText());
        assertEquals(whB, p2Row.get("warehouseId").asText());
        // Melepas dari transfer keluar ikut melepas pasangan masuknya → nomor kembali ke gudang asal.
        String evT = tm.get("serials").get(0).get("eventId").asText();
        ok(delete(SN + "/events/" + evT));
        assertEquals(wh, ok(get(SN + "/" + p2)).get("warehouseId").asText());

        // ── RBAC ──
        asUser("viewer.sn@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(SN + "/items")).status());
        assertEquals(403, call(put(SN + "/items/" + item, map("trackSerial", false))).status());
    }
}
