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
 * Input scrap Kawasan Berikat: scrap timbul dari barang rusak (barang asal keluar, scrap masuk bernilai, jurnal lawan Selisih
 * Persediaan) dan dari produksi; validasi kelompok KB, barang asal, gudang berikat; laporan mutasi & ringkasan asal/tujuan scrap;
 * pemusnahan → pemeriksaan kelengkapan → tautan BA Pemusnahan (jenis sumber dokumen scrap) → penjaga pembatalan; batal dokumen
 * scrap membalik gerakan (ditolak bila stok scrap sudah terpakai); gerakan scrap terkunci per baris; RBAC.
 */
class KbScrapFlowTest extends ErpIntegrationTest {

    static final String KB = "/api/erp/bonded";

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static void assertNum(String expected, JsonNode actual) {
        assertNotNull(actual, "expected " + expected);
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

    @AfterEach
    void resetScope() {
        jdbc.update("UPDATE kb_settings SET all_warehouses_bonded = TRUE WHERE id = 'default'");
        jdbc.update("DELETE FROM kb_warehouses");
    }

    String item(String name, String category) throws Exception {
        String u = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String id = ok(post("/api/erp/inventory/items", map("code", "KS-" + u, "name", name + " " + u, "unit", "kg"))).get("id").asText();
        if (category != null) {
            ok(put(KB + "/items/" + id, map("category", category, "hsCode", "3915.90.00")));
        }
        return id;
    }

    BigDecimal stock(String itemId) {
        return jdbc.queryForObject("SELECT current_stock FROM inventory_items WHERE id = ?", BigDecimal.class, itemId);
    }

    BigDecimal ledger(String entryNumber, String accountNumber, String side) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(l." + side + "), 0) FROM accounting_ledger_entries l JOIN accounts a ON a.id = l.account_id "
                + "JOIN stock_movements m ON m.journal_entry_id = l.reference_id WHERE m.reference_number = ? AND a.account_number = ? "
                + "AND l.is_cancelled = FALSE", BigDecimal.class, entryNumber, accountNumber);
    }

    @Test
    void scrap_entries_feed_it_inventory_and_customs_documents() throws Exception {
        asAdmin();
        String u = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        String tomorrow = LocalDate.now(ZoneOffset.UTC).plusDays(1).toString();
        String yesterday = LocalDate.now(ZoneOffset.UTC).minusDays(1).toString();
        ok(put(KB + "/settings", map("isEnabled", true, "operatorName", "PT Uji Scrap", "licenseNumber", "KEP-9/KB/2026", "licenseDate", "2025-01-01",
                "customsOffice", "KPPBC Uji", "startDate", yesterday, "allWarehousesBonded", true)));
        String wh = jdbc.queryForObject("SELECT id FROM warehouses WHERE code = 'GDG-UTAMA'", String.class);
        String raw = item("Biji plastik", "BahanBaku");
        String scrap = item("Scrap plastik", "BarangSisa");
        String loose = item("Barang umum", null);
        ok(post("/api/erp/inventory/movements", map("itemId", raw, "warehouseId", wh, "movementType", "In", "quantity", 100, "unitCost", 10000,
                "date", today, "notes", "Saldo awal " + u)));

        // ── Validasi ──
        assertTrue(call(post(KB + "/scrap", map("date", today, "warehouseId", wh, "source", "Process",
                "lines", List.of(map("scrapItemId", loose, "quantity", 1))))).error().contains("Sisa & Scrap"));
        assertTrue(call(post(KB + "/scrap", map("date", today, "warehouseId", wh, "source", "Damaged",
                "lines", List.of(map("scrapItemId", scrap, "quantity", 1))))).error().contains("barang asal"));
        assertTrue(call(post(KB + "/scrap", map("date", today, "warehouseId", wh, "source", "Process", "productionRunId", UUID.randomUUID().toString(),
                "lines", List.of(map("scrapItemId", scrap, "quantity", 1))))).error().contains("scrap dari produksi"));
        assertTrue(call(post(KB + "/scrap", map("kind", "Dispose", "date", today, "warehouseId", wh, "source", "Damaged",
                "lines", List.of(map("scrapItemId", scrap, "quantity", 1))))).error().contains("pengeluaran scrap"));

        // ── Scrap dari barang rusak: 10 kg biji plastik → 8 kg scrap @2.000 ──
        JsonNode damaged = ok(post(KB + "/scrap", map("date", today, "warehouseId", wh, "source", "Damaged", "notes", "Kemasan sobek " + u,
                "lines", List.of(map("scrapItemId", scrap, "quantity", 8, "unitValue", 2000, "sourceItemId", raw, "sourceQuantity", 10,
                        "reason", "Kemasan sobek")))));
        String damagedNo = damaged.get("entryNumber").asText();
        assertTrue(damagedNo.startsWith("KBS-"));
        assertEquals("Posted", damaged.get("status").asText());
        JsonNode line = damaged.get("lines").get(0);
        assertNotNull(line.get("scrapMovementNumber").asText(null));
        assertNotNull(line.get("sourceMovementNumber").asText(null));
        assertNum("100000", line.get("sourceValue"));
        assertNum("16000", line.get("scrapValue"));
        assertEquals(0, new BigDecimal("90").compareTo(stock(raw)));
        assertEquals(0, new BigDecimal("8").compareTo(stock(scrap)));
        assertEquals(0, new BigDecimal("100000").compareTo(ledger(damagedNo, "6.38", "debit")));
        assertEquals(0, new BigDecimal("16000").compareTo(ledger(damagedNo, "6.38", "credit")));

        // ── Scrap dari produksi tanpa nilai (tanpa jurnal) ──
        JsonNode prod = ok(post(KB + "/scrap", map("date", today, "warehouseId", wh, "source", "Production",
                "lines", List.of(map("scrapItemId", scrap, "quantity", 5)))));
        assertEquals(0, new BigDecimal("13").compareTo(stock(scrap)));
        assertTrue(prod.get("offsetAccountId").isNull());

        // ── Laporan mutasi & ringkasan scrap ──
        JsonNode scrapRep = ok(get(KB + "/reports/mutation?group=scrap&startDate=" + yesterday + "&endDate=" + tomorrow));
        JsonNode scrapRow = find(scrapRep.get("data"), "itemId", scrap);
        assertNum("13", scrapRow.get("inbound"));
        JsonNode rawRow = find(ok(get(KB + "/reports/mutation?group=material&startDate=" + yesterday + "&endDate=" + tomorrow)).get("data"), "itemId", raw);
        assertNum("10", rawRow.get("outbound"));
        JsonNode summary = ok(get(KB + "/scrap/summary?startDate=" + yesterday + "&endDate=" + tomorrow));
        JsonNode sumRow = find(summary.get("data"), "itemId", scrap);
        assertNum("8", sumRow.get("fromDamaged"));
        assertNum("5", sumRow.get("fromProductionEntry"));
        assertNum("13", sumRow.get("closing"));

        // ── Pemusnahan 6 kg → pemeriksaan → BA Pemusnahan ──
        JsonNode dispose = ok(post(KB + "/scrap", map("kind", "Dispose", "date", today, "warehouseId", wh, "source", "Destruction",
                "notes", "Pemusnahan disaksikan petugas " + u, "lines", List.of(map("scrapItemId", scrap, "quantity", 6)))));
        String disposeId = dispose.get("id").asText();
        assertNum("12000", dispose.get("lines").get(0).get("scrapValue"));
        assertEquals(0, new BigDecimal("7").compareTo(stock(scrap)));
        assertTrue(call(post(KB + "/scrap", map("kind", "Dispose", "date", today, "warehouseId", wh,
                "lines", List.of(map("scrapItemId", scrap, "quantity", 50))))).error().contains("tidak cukup"));
        JsonNode check = ok(get(KB + "/reports/check?since=" + yesterday));
        assertNotNull(find(check.get("scraps"), "sourceId", disposeId), "pemusnahan tanpa dokumen pabean");
        assertNull(find(check.get("scraps"), "sourceId", damaged.get("id").asText()), "scrap timbul tidak butuh dokumen pabean");
        JsonNode cands = ok(get(KB + "/documents/candidates?direction=Out&since=" + yesterday));
        assertNotNull(find(cands, "sourceId", disposeId));
        String baType = jdbc.queryForObject("SELECT id FROM kb_document_types WHERE code = 'BA Pemusnahan' AND direction = 'Out'", String.class);
        assertTrue(call(post(KB + "/documents", map("direction", "Out", "docTypeId", baType, "registrationNumber", "BAX-" + u,
                "registrationDate", today, "partyName", "KPPBC Uji", "sources", List.of(map("sourceType", "KbScrap",
                        "sourceId", damaged.get("id").asText()))))).error().contains("timbul di dalam kawasan"));
        JsonNode ba = ok(post(KB + "/documents", map("direction", "Out", "docTypeId", baType, "registrationNumber", "BA-" + u,
                "registrationDate", today, "partyName", "KPPBC Uji", "sources", List.of(map("sourceType", "KbScrap", "sourceId", disposeId)))));
        assertEquals("Submitted", ba.get("sources").get(0).get("sourceStatus").asText());
        assertEquals(1, ba.get("lines").size());
        assertNull(find(ok(get(KB + "/reports/check?since=" + yesterday)).get("scraps"), "sourceId", disposeId));
        assertTrue(ok(get(KB + "/scrap/" + disposeId)).get("customsDocument").asText().contains("BA-" + u));
        assertTrue(call(post(KB + "/scrap/" + disposeId + "/cancel", map("reason", "Salah input"))).error().contains("dokumen pabean"));

        // ── Gerakan scrap terkunci per baris ──
        String scrapMove = jdbc.queryForObject("SELECT id FROM stock_movements WHERE reference_type = 'KbScrap' AND reference_id = ? LIMIT 1",
                String.class, prod.get("id").asText());
        assertTrue(call(put("/api/erp/inventory/movements/" + scrapMove + "/cancel", map())).error().contains("dokumen scrap Kawasan Berikat"));

        // ── Batal dokumen scrap ──
        assertTrue(call(post(KB + "/scrap/" + prod.get("id").asText() + "/cancel", map())).error().contains("Alasan"));
        JsonNode cancelled = ok(post(KB + "/scrap/" + prod.get("id").asText() + "/cancel", map("reason", "Jumlah salah")));
        assertEquals("Cancelled", cancelled.get("status").asText());
        assertEquals(0, new BigDecimal("2").compareTo(stock(scrap)));
        assertTrue(call(post(KB + "/scrap/" + damaged.get("id").asText() + "/cancel", map("reason", "Uji"))).error().contains("stok tidak mencukupi"),
                "scrap yang sudah dimusnahkan tidak bisa dibalik");
        assertEquals("Posted", ok(get(KB + "/scrap/" + damaged.get("id").asText())).get("status").asText());

        JsonNode list = ok(get(KB + "/scrap?kind=Generate&search=Scrap plastik"));
        assertTrue(list.get("total").asInt() >= 2);
        assertEquals(1, ok(get(KB + "/scrap?status=Cancelled&search=" + prod.get("entryNumber").asText())).get("total").asInt());
        assertFalse(ok(get(KB + "/scrap?kind=Dispose&search=" + u)).get("data").isEmpty());

        // ── RBAC ──
        asUser("viewer.scrap." + u.toLowerCase() + "@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(KB + "/scrap")).status());
        assertEquals(403, call(post(KB + "/scrap", map("date", today, "warehouseId", wh, "lines", List.of()))).status());
    }
}
