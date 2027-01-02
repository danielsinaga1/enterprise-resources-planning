package id.neravoxa.erp.bonded;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.support.ErpIntegrationTest;
import org.junit.jupiter.api.AfterEach;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kawasan Berikat end-to-end: kelompok barang KB → STT bahan baku + BC 2.3 (valuta asing, nilai dibagi ke baris) →
 * produksi (bahan keluar, barang jadi & scrap masuk) → surat jalan + BC 3.0 → pemusnahan scrap (gerakan manual +
 * BA Pemusnahan) → stock opname → laporan pemasukan/pengeluaran/mutasi/konversi, pemeriksaan kelengkapan, penjaga
 * pembatalan dokumen barang tertaut, cakupan gudang berikat, dan RBAC.
 */
class BondedZoneFlowTest extends ErpIntegrationTest {

    static final String KB = "/api/erp/bonded";

    static String uid() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    static String today() {
        return LocalDate.now(ZoneOffset.UTC).toString();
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
        BigDecimal a = actual instanceof JsonNode n ? new BigDecimal(n.asText())
                : actual instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(actual));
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

    @AfterEach
    void resetScope() {
        jdbc.update("UPDATE kb_settings SET all_warehouses_bonded = TRUE WHERE id = 'default'");
        jdbc.update("DELETE FROM kb_warehouses");
    }

    String wh() {
        return jdbc.queryForObject("SELECT id FROM warehouses WHERE code = 'GDG-UTAMA'", String.class);
    }

    String party(String name, String type) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO parties (id, name, party_type) VALUES (?, ?, ?)", id, name, type);
        return id;
    }

    String item(String name, String category) throws Exception {
        Result r = call(post("/api/erp/inventory/items", map("code", "KB-" + uid(), "name", name + " " + uid(), "unit", "kg")));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        String id = r.data().get("id").asText();
        if (category != null) {
            ok(put(KB + "/items/" + id, map("category", category, "hsCode", "1006.30.30")));
        }
        return id;
    }

    String typeId(String code, String direction) {
        return jdbc.queryForObject("SELECT id FROM kb_document_types WHERE code = ? AND direction = ?", String.class, code, direction);
    }

    JsonNode runProduction(Map<String, Object> body) throws Exception {
        Result d = call(post("/api/erp/inventory/production-runs", body));
        assertEquals(201, d.status(), String.valueOf(d.body()));
        Result r = call(post("/api/erp/inventory/production-runs/drafts/" + d.data().get("draft").get("id").asText() + "/post", map()));
        assertEquals(201, r.status(), String.valueOf(r.body()));
        return r.data();
    }

    @Test
    void customs_documents_drive_inbound_outbound_and_mutation_reports() throws Exception {
        asAdmin();
        String u = uid();
        ok(put(KB + "/settings", map("isEnabled", true, "operatorName", "PT Uji Berikat", "licenseNumber", "KEP-123/KB/2026",
                "licenseDate", day(-400), "customsOffice", "KPPBC Uji", "startDate", day(-30), "allWarehousesBonded", true)));
        String sup = party("Supplier LN " + u, "Supplier");
        String cust = party("Buyer LN " + u, "Customer");
        String raw = item("Gabah KB", "BahanBaku");
        String fg = item("Beras KB", "BarangJadi");
        String scrap = item("Sekam KB", "BarangSisa");
        String loose = item("ATK", null);

        // ── Pemasukan: STT 100 kg @10.000 → BC 2.3 USD 100 (kurs 15.000) ──
        JsonNode gr = ok(post("/api/erp/goods-receipts", map("date", today(), "partyId", sup,
                "items", List.of(map("inventoryItemId", raw, "warehouseId", wh(), "itemName", "Gabah", "quantity", 100,
                        "unit", "kg", "lockedUnitCost", 10000)))));
        String grId = gr.get("id").asText();
        String stt = gr.get("sttNumber").asText();

        JsonNode check = ok(get(KB + "/reports/check"));
        assertNotNull(find(check.get("receipts"), "sourceId", grId), check.toString());

        JsonNode inCand = ok(get(KB + "/documents/candidates?direction=In&search=" + stt));
        JsonNode c = find(inCand, "sourceId", grId);
        assertNotNull(c, inCand.toString());
        assertEquals(1, c.get("kbLineCount").asInt());

        // Arah dan jenis dokumen harus cocok.
        Result wrongType = call(post(KB + "/documents", map("direction", "In", "docTypeId", typeId("BC 3.0", "Out"),
                "registrationNumber", "000001", "registrationDate", today(), "sources", List.of(map("sourceType", "GoodsReceipt", "sourceId", grId)))));
        assertEquals(400, wrongType.status());
        assertTrue(wrongType.error().contains("pengeluaran"), wrongType.error());

        String bc23No = "23" + u.substring(0, 4);
        Result created = call(post(KB + "/documents", map("direction", "In", "docTypeId", typeId("BC 2.3", "In"),
                "ajuNumber", "000023" + u, "registrationNumber", bc23No, "registrationDate", today(), "countryCode", "cn",
                "currency", "usd", "exchangeRate", 15000, "customsValue", 100,
                "sources", List.of(map("sourceType", "GoodsReceipt", "sourceId", grId)))));
        assertEquals(201, created.status(), String.valueOf(created.body()));
        JsonNode bc23 = created.data();
        assertEquals(sup, bc23.get("partyId").asText(), "mitra otomatis dari STT");
        assertEquals("USD", bc23.get("currency").asText());
        assertEquals("CN", bc23.get("countryCode").asText());
        assertEquals(1, bc23.get("lines").size());
        JsonNode line = bc23.get("lines").get(0);
        assertNum("100", line.get("quantity"));
        assertNum("100", line.get("value"));
        assertEquals("USD", line.get("currency").asText());
        assertNum("1500000", line.get("valueIdr"));

        // Satu STT hanya di satu dokumen pabean aktif; STT tertaut tidak bisa dibatalkan.
        Result dup = call(post(KB + "/documents", map("direction", "In", "docTypeId", typeId("BC 4.0", "In"),
                "registrationNumber", "40" + u, "registrationDate", today(), "sources", List.of(map("sourceType", "GoodsReceipt", "sourceId", grId)))));
        assertEquals(400, dup.status());
        assertTrue(dup.error().contains("sudah tercatat"), dup.error());
        Result grCancel = call(post("/api/erp/goods-receipts/" + grId + "/cancel", map()));
        assertEquals(400, grCancel.status());
        assertTrue(grCancel.error().contains("dokumen pabean BC 2.3"), grCancel.error());

        // ── Produksi: 60 kg gabah → 50 kg beras + 5 kg sekam (scrap) ──
        runProduction(map("date", today(), "warehouseId", wh(),
                "inputs", List.of(map("itemId", raw, "quantity", 60)),
                "outputs", List.of(map("itemId", fg, "quantity", 50, "isByProduct", false),
                        map("itemId", scrap, "quantity", 5, "unitPrice", 0, "isByProduct", true))));

        // ── Pengeluaran: surat jalan 30 kg beras → BC 3.0 (tanpa nilai pabean: nilai persediaan IDR) ──
        JsonNode dOrder = ok(post("/api/erp/delivery-orders", map("date", today(), "partyId", cust,
                "items", List.of(map("inventoryItemId", fg, "warehouseId", wh(), "itemName", "Beras", "quantity", 30, "unit", "kg")))));
        String doId = dOrder.get("id").asText();
        JsonNode bc30 = ok(post(KB + "/documents", map("direction", "Out", "docTypeId", typeId("BC 3.0", "Out"),
                "registrationNumber", "30" + u, "registrationDate", today(), "countryCode", "SG",
                "sources", List.of(map("sourceType", "DeliveryOrder", "sourceId", doId)))));
        assertEquals(cust, bc30.get("partyId").asText());
        assertEquals("IDR", bc30.get("lines").get(0).get("currency").asText());
        assertNum("30", bc30.get("lines").get(0).get("quantity"));
        Result doCancel = call(post("/api/erp/delivery-orders/" + doId + "/cancel", map()));
        assertEquals(400, doCancel.status());
        assertTrue(doCancel.error().contains("dokumen pabean BC 3.0"), doCancel.error());

        // ── Pemusnahan 5 kg sekam: gerakan manual Out + BA Pemusnahan ──
        JsonNode destroy = ok(post("/api/erp/inventory/movements", map("itemId", scrap, "warehouseId", wh(), "movementType", "Out",
                "quantity", 5, "date", today(), "notes", "Pemusnahan disaksikan petugas")));
        String destroyId = destroy.get("id").asText();
        ok(post(KB + "/documents", map("direction", "Out", "docTypeId", typeId("BA Pemusnahan", "Out"),
                "registrationNumber", "BA-" + u, "registrationDate", today(), "partyName", "KPPBC Uji",
                "sources", List.of(map("sourceType", "StockMovement", "sourceId", destroyId)))));
        assertEquals(400, call(put("/api/erp/inventory/movements/" + destroyId + "/cancel", map())).status());

        // Gerakan masuk arah salah ditolak.
        JsonNode looseIn = ok(post("/api/erp/inventory/movements", map("itemId", loose, "warehouseId", wh(), "movementType", "In",
                "quantity", 3, "unitCost", 1000, "date", today())));
        Result wrongDir = call(post(KB + "/documents", map("direction", "Out", "docTypeId", typeId("BC 2.5", "Out"),
                "registrationNumber", "25" + u, "registrationDate", today(),
                "sources", List.of(map("sourceType", "StockMovement", "sourceId", looseIn.get("id").asText())))));
        assertEquals(400, wrongDir.status());
        assertTrue(wrongDir.error().contains("pemasukan"), wrongDir.error());

        // ── Stock opname gabah: sistem 40, fisik 39 ──
        ok(post("/api/erp/stock-opname", map("date", today(), "warehouseId", wh(),
                "items", List.of(map("itemId", raw, "actualStock", 39)))));

        // ── Laporan ──
        JsonNode inbound = ok(get(KB + "/reports/inbound?startDate=" + day(-1) + "&endDate=" + day(1)));
        JsonNode inRow = find(inbound.get("data"), "registrationNumber", bc23No);
        assertNotNull(inRow, inbound.toString());
        assertEquals("BC 2.3", inRow.get("docTypeCode").asText());
        assertEquals(stt, inRow.get("sourceNumber").asText());
        assertEquals("1006.30.30".replace(".", ""), inRow.get("hsCode").asText());
        assertNum("100", inRow.get("quantity"));
        assertNum("100", inRow.get("value"));

        JsonNode outbound = ok(get(KB + "/reports/outbound?startDate=" + day(-1) + "&endDate=" + day(1)));
        assertNotNull(find(outbound.get("data"), "registrationNumber", "30" + u));
        assertNotNull(find(outbound.get("data"), "registrationNumber", "BA-" + u));

        JsonNode material = ok(get(KB + "/reports/mutation?group=material&startDate=" + day(-1) + "&endDate=" + day(1)));
        JsonNode m = find(material.get("data"), "itemId", raw);
        assertNotNull(m, material.toString());
        assertNum("0", m.get("opening"));
        assertNum("100", m.get("inbound"));
        assertNum("60", m.get("outbound"));
        assertNum("-1", m.get("adjustment"));
        assertNum("39", m.get("closing"));
        assertNum("39", m.get("opnameQty"));
        assertNum("-1", m.get("difference"));
        assertEquals("Selisih", m.get("note").asText());
        assertNull(find(material.get("data"), "itemId", fg), "barang jadi tidak masuk kelompok bahan baku");

        JsonNode finished = ok(get(KB + "/reports/mutation?group=finished&startDate=" + day(-1) + "&endDate=" + day(1)));
        JsonNode f = find(finished.get("data"), "itemId", fg);
        assertNum("50", f.get("inbound"));
        assertNum("30", f.get("outbound"));
        assertNum("20", f.get("closing"));
        assertTrue(f.get("opnameQty").isNull());

        JsonNode scrapRep = ok(get(KB + "/reports/mutation?group=scrap&startDate=" + day(-1) + "&endDate=" + day(1)));
        JsonNode s = find(scrapRep.get("data"), "itemId", scrap);
        assertNum("5", s.get("inbound"));
        assertNum("5", s.get("outbound"));
        assertNum("0", s.get("closing"));

        // Saldo awal: periode setelah hari ini memulai dari saldo akhir hari ini.
        JsonNode next = ok(get(KB + "/reports/mutation?group=material&startDate=" + day(2) + "&endDate=" + day(3)));
        JsonNode mNext = find(next.get("data"), "itemId", raw);
        assertNum("39", mNext.get("opening"));
        assertNum("39", mNext.get("closing"));

        JsonNode production = ok(get(KB + "/reports/production?startDate=" + day(-1) + "&endDate=" + day(1)));
        assertFalse(production.get("data").isEmpty());

        // Kelengkapan: dokumen barang yang sudah tercatat tidak lagi muncul; item tanpa kelompok terdeteksi.
        JsonNode after = ok(get(KB + "/reports/check"));
        assertNull(find(after.get("receipts"), "sourceId", grId));
        assertNull(find(after.get("deliveries"), "sourceId", doId));
        assertNull(find(after.get("movements"), "sourceId", destroyId));
        assertNotNull(find(after.get("unclassifiedItems"), "itemId", loose), after.toString());

        // Daftar dokumen & pencarian nomor STT.
        JsonNode list = ok(get(KB + "/documents?search=" + stt));
        assertEquals(1, list.get("total").asInt());
        assertEquals(1, list.get("data").get(0).get("lineCount").asInt());
        assertNum("1500000", list.get("data").get(0).get("valueIdr"));

        // Batal dokumen pabean → STT boleh dibatalkan.
        JsonNode cancelled = ok(post(KB + "/documents/" + bc23.get("id").asText() + "/cancel", map("reason", "Salah nomor")));
        assertEquals("Cancelled", cancelled.get("status").asText());
        assertEquals(400, call(put(KB + "/documents/" + bc23.get("id").asText(), map("direction", "In", "docTypeId", typeId("BC 2.3", "In"),
                "registrationNumber", bc23No, "registrationDate", today(), "sources", List.of(map("sourceType", "GoodsReceipt", "sourceId", grId))))).status());
    }

    @Test
    void bonded_warehouse_scope_and_rbac() throws Exception {
        asAdmin();
        String u = uid();
        String raw = item("Benang KB", "BahanPenolong");
        Result w = call(post("/api/erp/warehouses", map("code", "LUAR_" + u, "name", "Gudang Luar " + u)));
        assertEquals(201, w.status(), String.valueOf(w.body()));
        String outside = w.data().get("id").asText();
        ok(post("/api/erp/inventory/movements", map("itemId", raw, "warehouseId", wh(), "movementType", "In", "quantity", 10,
                "unitCost", 500, "date", today())));
        ok(post("/api/erp/inventory/movements", map("itemId", raw, "warehouseId", outside, "movementType", "In", "quantity", 7,
                "unitCost", 500, "date", today())));

        JsonNode all = ok(get(KB + "/reports/mutation?group=material&startDate=" + day(-1) + "&endDate=" + day(1)));
        assertNum("17", find(all.get("data"), "itemId", raw).get("inbound"));

        // Hanya gudang utama yang berikat → gerakan di gudang luar tidak dihitung.
        assertEquals(400, call(put(KB + "/settings", map("allWarehousesBonded", false, "warehouseIds", List.of()))).status());
        JsonNode settings = ok(put(KB + "/settings", map("isEnabled", true, "allWarehousesBonded", false, "warehouseIds", List.of(wh()))));
        assertFalse(settings.get("allWarehousesBonded").asBoolean());
        assertTrue(find(settings.get("warehouses"), "id", wh()).get("isBonded").asBoolean());
        JsonNode scoped = ok(get(KB + "/reports/mutation?group=material&startDate=" + day(-1) + "&endDate=" + day(1)));
        assertNum("10", find(scoped.get("data"), "itemId", raw).get("inbound"));

        // Master: kelompok massal, HS tidak valid, jenis dokumen duplikat.
        String other = item("Plastik KB", null);
        assertEquals(1, ok(post(KB + "/items/bulk", map("itemIds", List.of(other), "category", "BahanPenolong"))).get("updated").asInt());
        assertEquals("BahanPenolong", jdbc.queryForObject("SELECT category FROM kb_item_profiles WHERE item_id = ?", String.class, other));
        assertEquals(400, call(put(KB + "/items/" + other, map("category", "BahanBaku", "hsCode", "12"))).status());
        assertEquals(400, call(post(KB + "/document-types", map("code", "BC 2.3", "direction", "In", "name", "Dup"))).status());
        assertEquals(400, call(get(KB + "/reports/mutation?group=nope&startDate=" + today() + "&endDate=" + today())).status());

        // Viewer: boleh melihat laporan, tidak boleh mencatat dokumen.
        asUser("viewer.kb@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(KB + "/reports/check")).status());
        assertEquals(403, call(post(KB + "/documents", map("direction", "In"))).status());
        assertEquals(403, call(put(KB + "/settings", map("isEnabled", false))).status());
    }
}
