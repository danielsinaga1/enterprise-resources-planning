package id.neravoxa.erp.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Jadwal kirim Sales Order: jadwal bawaan dari tanggal kirim SO, pecah jadwal (validasi total, tanggal, baris jasa), jadwal
 * ikut saat edit Draft (disesuaikan ke kuantitas baru), alasan wajib setelah submit + riwayat, alokasi FIFO dari Surat
 * Jalan (terlambat, sebagian, batal SJ), rencana kirim lintas SO dengan kekurangan stok, tanda di daftar SO, ketepatan
 * kirim (toleransi, per pelanggan/bulan), dan hak akses.
 */
class DeliveryScheduleFlowTest extends FulfillmentTestSupport {

    static final String DS = "/api/erp/delivery-schedule";
    static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private static Map<String, Object> goods(String itemId, String name, int qty, String sourceItemId) {
        return map("inventoryItemId", itemId, "itemName", name, "quantity", qty, "unit", "kg", "rate", 1000, "amount", qty * 1000,
                "sourceItemId", sourceItemId);
    }

    private static Map<String, Object> row(LocalDate date, Object qty) {
        return map("date", date == null ? null : date.toString(), "quantity", qty);
    }

    private static Map<String, Object> replan(String reason, Object... lines) {
        return map("reason", reason, "lines", List.of(lines));
    }

    private static Map<String, Object> line(String itemId, Object... rows) {
        return map("salesOrderItemId", itemId, "rows", List.of(rows));
    }

    private static JsonNode lineOf(JsonNode schedule, String itemId) {
        for (JsonNode l : schedule.get("lines")) {
            if (itemId.equals(l.get("salesOrderItemId").asText())) {
                return l;
            }
        }
        throw new AssertionError("baris " + itemId + " tidak ada di jadwal");
    }

    private static void assertSlots(JsonNode line, Object... dateQty) {
        JsonNode slots = line.get("slots");
        assertEquals(dateQty.length / 2, slots.size(), String.valueOf(slots));
        for (int i = 0; i < slots.size(); i++) {
            assertEquals(String.valueOf(dateQty[i * 2]), slots.get(i).get("date").asText());
            assertAmount(String.valueOf(dateQty[i * 2 + 1]), slots.get(i).get("quantity"));
        }
    }

    @Test
    void schedules_split_replan_allocate_plan_and_measure_on_time_delivery() throws Exception {
        LocalDate bt = ErpDates.businessToday();
        Assumptions.assumeTrue(bt.getDayOfYear() > 11, "butuh tanggal lampau di tahun fiskal berjalan");
        adminUserId();
        String a = customer(uniq("Cust Jadwal A"));
        String b = customer(uniq("Cust Jadwal B"));
        String nameX = uniq("Urea Jadwal");
        String nameY = uniq("NPK Jadwal");
        String x = item(nameX, "1000", "50");
        String y = item(nameY, "1000", "0");
        LocalDate soDate = bt.minusDays(10);
        LocalDate p1 = bt.minusDays(5);
        LocalDate p2 = bt;
        LocalDate p3 = bt.plusDays(20);
        LocalDate p4 = bt.plusDays(3);

        // ── SO Draft: tanpa jadwal sendiri → satu jadwal bawaan pada tanggal kirim SO; baris jasa tidak dijadwalkan ──
        Map<String, Object> body = map("date", soDate.toString(), "expectedDelivery", bt.minusDays(2).toString(), "partyId", a, "items", List.of(
                goods(x, nameX, 100, null), goods(y, nameY, 10, null),
                map("itemType", "service", "itemName", "Jasa bongkar", "quantity", 1, "unit", "ls", "rate", 20000, "amount", 20000)));
        JsonNode so = ok(post(SO, body));
        String so1 = so.get("id").asText();
        String soNumber = so.get("soNumber").asText();
        String xLine = so.get("items").get(0).get("id").asText();
        String yLine = so.get("items").get(1).get("id").asText();
        String svcLine = so.get("items").get(2).get("id").asText();
        JsonNode sch = ok(get(SO + "/" + so1 + "/schedule"));
        assertEquals(2, sch.get("lines").size());
        assertTrue(sch.get("editable").asBoolean());
        assertFalse(sch.get("reasonRequired").asBoolean());
        JsonNode xl = lineOf(sch, xLine);
        assertFalse(xl.get("explicit").asBoolean());
        assertSlots(xl, bt.minusDays(2), 100);
        assertEquals("Overdue", xl.get("slots").get(0).get("status").asText());
        assertEquals(2, xl.get("slots").get(0).get("daysLate").asInt());
        assertTrue(xl.get("slots").get(0).get("id").isNull());

        // ── Validasi pecah jadwal ──
        String path = SO + "/" + so1 + "/schedule";
        assertEquals("Tidak ada baris jadwal yang dikirim.", call(put(path, map("lines", List.of()))).error());
        assertEquals("Baris " + nameX + ": total jadwal 40 kg harus sama dengan kuantitas pesanan 100 kg.",
                call(put(path, replan(null, line(xLine, row(p1, 40))))).error());
        assertEquals("Baris " + nameX + ", jadwal 1: tanggal kirim tidak boleh sebelum tanggal Sales Order (" + soDate.format(DMY) + ").",
                call(put(path, replan(null, line(xLine, row(soDate.minusDays(1), 100))))).error());
        assertEquals("Baris " + nameX + ": tanggal kirim " + p1.format(DMY) + " dipakai dua kali; gabungkan kuantitasnya.",
                call(put(path, replan(null, line(xLine, row(p1, 50), row(p1, 50))))).error());
        assertEquals("Baris " + nameX + ", jadwal 1: kuantitas harus lebih dari 0.", call(put(path, replan(null, line(xLine, row(p1, 0))))).error());
        assertEquals("Baris " + nameX + ", jadwal 1: tanggal kirim wajib diisi.", call(put(path, replan(null, line(xLine, row(null, 100))))).error());
        assertEquals("Baris jasa tidak punya jadwal kirim; jasa ditagih langsung di invoice.",
                call(put(path, replan(null, line(svcLine, row(p1, 1))))).error());
        assertEquals("Baris Sales Order tidak ditemukan di pesanan ini.", call(put(path, replan(null, line("tidak-ada", row(p1, 1))))).error());

        // ── Pecah X: 40 / 30 / 30 (Draft: tanpa alasan) ──
        sch = ok(put(path, replan(null, line(xLine, row(p3, 30), row(p1, 40), row(p2, 30)))));
        xl = lineOf(sch, xLine);
        assertTrue(xl.get("explicit").asBoolean());
        assertSlots(xl, p1, 40, p2, 30, p3, 30);
        assertEquals("DueToday", xl.get("slots").get(1).get("status").asText());
        assertEquals("Upcoming", xl.get("slots").get(2).get("status").asText());
        assertEquals(1, sch.get("logs").size());
        assertTrue(sch.get("logs").get(0).get("reason").isNull());
        assertTrue(sch.get("logs").get(0).get("changes").get(0).get("before").isNull());
        assertEquals(3, sch.get("logs").get(0).get("changes").get(0).get("after").size());
        // Tanpa perubahan → tidak menambah riwayat.
        assertEquals(1, ok(put(path, replan(null, line(xLine, row(p1, 40), row(p2, 30), row(p3, 30))))).get("logs").size());

        // ── Edit Draft: jadwal ikut baris baru (sourceItemId) dan disesuaikan ke kuantitas baru ──
        body.put("items", List.of(goods(x, nameX, 90, xLine), goods(y, nameY, 10, yLine),
                map("itemType", "service", "itemName", "Jasa bongkar", "quantity", 1, "unit", "ls", "rate", 20000, "amount", 20000)));
        so = ok(put(SO + "/" + so1, body));
        String xLine2 = so.get("items").get(0).get("id").asText();
        assertFalse(xLine2.equals(xLine));
        assertSlots(lineOf(ok(get(path)), xLine2), p1, 40, p2, 30, p3, 20);
        body.put("items", List.of(goods(x, nameX, 100, xLine2), goods(y, nameY, 10, so.get("items").get(1).get("id").asText()),
                map("itemType", "service", "itemName", "Jasa bongkar", "quantity", 1, "unit", "ls", "rate", 20000, "amount", 20000)));
        so = ok(put(SO + "/" + so1, body));
        xLine = so.get("items").get(0).get("id").asText();
        yLine = so.get("items").get(1).get("id").asText();
        assertSlots(lineOf(ok(get(path)), xLine), p1, 40, p2, 30, p3, 30);

        // ── Setelah submit: alasan wajib, riwayat mencatat sebelum → sesudah ──
        ok(post(SO + "/" + so1 + "/submit", map()));
        sch = ok(get(path));
        assertTrue(sch.get("reasonRequired").asBoolean());
        assertEquals("Alasan perubahan jadwal wajib diisi karena Sales Order sudah disubmit.",
                call(put(path, replan("  ", line(yLine, row(p4, 10))))).error());
        sch = ok(put(path, replan("Permintaan pelanggan", line(yLine, row(p4, 10)))));
        assertSlots(lineOf(sch, yLine), p4, 10);
        assertEquals("Soon", lineOf(sch, yLine).get("slots").get(0).get("status").asText());
        JsonNode log = sch.get("logs").get(0);
        assertEquals("Permintaan pelanggan", log.get("reason").asText());
        assertTrue(log.get("changes").get(0).get("before").isNull());
        assertEquals(p4.toString(), log.get("changes").get(0).get("after").get(0).get("date").asText());
        assertFalse(log.get("changedBy").isNull());

        // ── Surat Jalan 45 kg (H-4): jadwal 1 lengkap terlambat 1 hari, jadwal 2 sebagian ──
        JsonNode dOrder = ok(post(SO + "/" + so1 + "/generate-do", map("date", bt.minusDays(4).toString(),
                "items", List.of(map("salesOrderItemId", xLine, "quantity", 45, "warehouseId", defaultWarehouseId())))));
        String doNumber = dOrder.get("doNumber").asText();
        xl = lineOf(ok(get(path)), xLine);
        JsonNode s1 = xl.get("slots").get(0);
        assertEquals("Delivered", s1.get("status").asText());
        assertEquals(bt.minusDays(4).toString(), s1.get("completedOn").asText());
        assertEquals(doNumber, s1.get("completedBy").asText());
        assertFalse(s1.get("onTime").asBoolean());
        assertEquals(1, s1.get("daysLate").asInt());
        JsonNode s2 = xl.get("slots").get(1);
        assertEquals("DueToday", s2.get("status").asText());
        assertTrue(s2.get("partial").asBoolean());
        assertAmount("5", s2.get("delivered"));
        assertAmount("25", s2.get("remaining"));

        // ── SO kedua (pelanggan B), tanggal kirim kemarin → terlambat; stok X tinggal 5 ──
        JsonNode so2 = ok(post(SO, map("date", soDate.toString(), "expectedDelivery", bt.minusDays(1).toString(), "partyId", b,
                "items", List.of(goods(x, nameX, 20, null)))));
        String so2Id = so2.get("id").asText();
        ok(post(SO + "/" + so2Id + "/submit", map()));

        // ── Rencana kirim: urut tanggal, stok dibagi ke jadwal paling awal ──
        JsonNode plan = ok(get(DS + "?search=" + soNumber));
        assertEquals(3, plan.get("total").asInt());
        assertEquals(bt.toString(), plan.get("asOf").asText());
        JsonNode summary = plan.get("summary");
        assertEquals(0, summary.get("overdue").get("rows").asInt());
        assertEquals(1, summary.get("dueToday").get("rows").asInt());
        assertEquals(1, summary.get("dueToday").get("orders").asInt());
        assertEquals(1, summary.get("soon").get("rows").asInt());
        assertEquals(1, summary.get("upcoming").get("rows").asInt());
        assertEquals(3, summary.get("short").get("rows").asInt());
        JsonNode first = plan.get("data").get(0);
        assertEquals(p2.toString(), first.get("plannedDate").asText());
        assertAmount("25", first.get("remaining"));
        assertAmount("25", first.get("shortage")); // 5 kg stok sudah untuk SO B (lebih awal)
        assertAmount("5", first.get("onHand"));
        assertEquals(p4.toString(), plan.get("data").get(1).get("plannedDate").asText());
        assertAmount("10", plan.get("data").get(1).get("shortage"));
        assertEquals(p3.toString(), plan.get("data").get(2).get("plannedDate").asText());

        JsonNode late = ok(get(DS + "?search=" + so2.get("soNumber").asText())).get("data").get(0);
        assertEquals("Overdue", late.get("status").asText());
        assertEquals(1, late.get("daysLate").asInt());
        assertAmount("15", late.get("shortage"));
        assertFalse(late.get("explicit").asBoolean());
        assertTrue(late.get("key").asText().endsWith(":default"));

        assertEquals(3, ok(get(DS + "?status=Short&search=" + soNumber)).get("total").asInt());
        JsonNode due = ok(get(DS + "?status=DueToday&partyId=" + a + "&itemId=" + x));
        assertEquals(1, due.get("total").asInt());
        assertTrue(due.get("data").get(0).get("partial").asBoolean());
        assertEquals(1, ok(get(DS + "?from=" + bt.plusDays(1) + "&to=" + bt.plusDays(5) + "&search=" + soNumber)).get("total").asInt());
        assertEquals("Status jadwal tidak dikenal.", call(get(DS + "?status=Kapan")).error());

        // ── Daftar SO: kirim berikutnya & jadwal terlambat ──
        JsonNode flags = ok(get(SO + "?search=" + so2.get("soNumber").asText())).get("data").get(0).get("deliverySchedule");
        assertEquals(1, flags.get("overdue").asInt());
        assertEquals(bt.minusDays(1).toString(), flags.get("nextDelivery").asText());
        flags = ok(get(SO + "?search=" + soNumber)).get("data").get(0).get("deliverySchedule");
        assertEquals(0, flags.get("overdue").asInt());
        assertEquals(p2.toString(), flags.get("nextDelivery").asText());

        // ── Ketepatan kirim ──
        String perf = DS + "/performance?from=" + soDate + "&to=" + bt.plusDays(30) + "&partyId=" + a;
        JsonNode p = ok(get(perf));
        JsonNode t = p.get("totals");
        assertEquals(4, t.get("rows").asInt());
        assertEquals(0, t.get("onTime").asInt());
        assertEquals(1, t.get("late").asInt());
        assertEquals(3, t.get("notDue").asInt());
        assertAmount("0", t.get("onTimePct"));
        assertAmount("1", t.get("avgDaysLate"));
        assertEquals(1, p.get("lateRows").size());
        assertEquals(doNumber, p.get("lateRows").get(0).get("completedBy").asText());
        assertEquals(a, p.get("byCustomer").get(0).get("partyId").asText());
        assertTrue(p.get("byMonth").toString().contains(p1.toString().substring(0, 7)));
        t = ok(get(perf + "&toleranceDays=1")).get("totals");
        assertEquals(1, t.get("onTime").asInt());
        assertAmount("100", t.get("onTimePct"));
        assertTrue(t.get("avgDaysLate").isNull());
        t = ok(get(DS + "/performance?from=" + soDate + "&to=" + bt + "&partyId=" + b)).get("totals");
        assertEquals(1, t.get("openLate").asInt());
        assertAmount("0", t.get("onTimePct"));
        assertEquals("Toleransi keterlambatan harus 0 sampai 30 hari.", call(get(perf + "&toleranceDays=31")).error());
        assertEquals("Tanggal awal tidak boleh setelah tanggal akhir.",
                call(get(DS + "/performance?from=" + bt + "&to=" + soDate)).error());

        // ── Batal Surat Jalan → alokasi dihitung ulang ──
        ok(post(DO + "/" + dOrder.get("id").asText() + "/cancel", map()));
        xl = lineOf(ok(get(path)), xLine);
        assertEquals("Overdue", xl.get("slots").get(0).get("status").asText());
        assertEquals(5, xl.get("slots").get(0).get("daysLate").asInt());
        assertAmount("0", xl.get("slots").get(1).get("delivered"));

        // ── SO batal tidak bisa dijadwalkan ulang ──
        ok(post(SO + "/" + so2Id + "/cancel", map()));
        assertEquals("Jadwal kirim hanya bisa diubah selama Sales Order belum selesai dikirim atau dibatalkan.",
                call(put(SO + "/" + so2Id + "/schedule", replan("x", line(so2.get("items").get(0).get("id").asText(), row(bt, 20))))).error());
        assertEquals(0, ok(get(DS + "?search=" + so2.get("soNumber").asText())).get("total").asInt());

        // ── Hak akses: viewer membaca, tidak boleh mengubah ──
        asUser("viewer.jadwal@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(DS)).status());
        assertEquals(200, call(get(DS + "/performance")).status());
        assertEquals(200, call(get(path)).status());
        assertEquals(403, call(put(path, replan("x", line(yLine, row(p4, 10))))).status());
    }
}
