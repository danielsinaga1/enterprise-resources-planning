package id.neravoxa.erp.eam.ops;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Izin kerja (PTW): langkah pengamanan bawaan per jenis pekerjaan, isolasi LOTO (pasang–verifikasi–lepas), uji gas (gagal saat
 * aktif → ditangguhkan), terbit/lanjut/perpanjang/serah kembali/tutup/batal dengan kapabilitas, serta penjaga mulai, tutup,
 * dan batal work order. Pemantauan kondisi: validasi batas, status pembacaan, WO otomatis saat alarm (tanpa duplikat),
 * notifikasi, terlambat dibaca, dan aturan hapus.
 */
class WorkPermitConditionFlowTest extends GaOpsTestSupport {

    static final String PT = MT + "/permits";
    static final String CP = MT + "/condition";

    private static String at(Duration offset) {
        return Instant.now().plus(offset).toString();
    }

    private Map<String, Object> permitBody(String woId, String title, List<String> types, Object... extra) {
        Map<String, Object> b = body("workOrderId", woId, "title", title, "workTypes", types, "validFrom", at(Duration.ofHours(-1)),
                "validTo", at(Duration.ofHours(8)), "receiverName", "Budi (CV Las Jaya)", "contractor", "CV Las Jaya", "crewCount", 3);
        for (int i = 0; i + 1 < extra.length; i += 2) {
            b.put((String) extra[i], extra[i + 1]);
        }
        return b;
    }

    private String workOrder(String asset, String title, String assignee) throws Exception {
        String id = ok(post(MT + "/work-orders", body("assetId", asset, "title", title))).get("id").asText();
        ok(patch(MT + "/work-orders/" + id + "/assign", body("assignedToId", assignee)));
        return id;
    }

    private JsonNode confirmAll(String permitId) throws Exception {
        JsonNode p = ok(get(PT + "/" + permitId));
        for (JsonNode c : p.get("checks")) {
            if (!c.get("confirmed").asBoolean()) {
                p = ok(post(PT + "/" + permitId + "/checks/" + c.get("id").asText(), body("confirmed", true)));
            }
        }
        return p;
    }

    private static String isolationId(JsonNode permit, String point) {
        for (JsonNode i : permit.get("isolations")) {
            if (i.get("point").asText().equals(point)) {
                return i.get("id").asText();
            }
        }
        throw new AssertionError("titik isolasi " + point + " tidak ada");
    }

    private static boolean hasEvent(JsonNode permit, String event) {
        for (JsonNode e : permit.get("events")) {
            if (event.equals(e.get("event").asText())) {
                return true;
            }
        }
        return false;
    }

    private static Map<String, Object> gas(double o2, double lel, double h2s, double co) {
        return body("o2Pct", o2, "lelPct", lel, "h2sPpm", h2s, "coPpm", co);
    }

    @Test
    void permit_lifecycle_with_isolation_gas_test_and_work_order_guards() throws Exception {
        String t = tag();
        String admin = adminId();
        String noCap = customRole(Map.of("ga_maintenance", "edit"));
        String asset = asset(t, "MESIN_PRODUKSI");
        String wo = workOrder(asset, "Ganti seal pompa P-101 " + t, admin);
        String woCode = jdbc.queryForObject("SELECT code FROM ga_work_orders WHERE id = ?", String.class, wo);

        // ── Validasi ──
        expectError(400, "Pilih minimal satu jenis pekerjaan.", post(PT, permitBody(wo, "Las pipa", List.of())));
        expectError(400, "Jenis pekerjaan tidak dikenal: MENYELAM.", post(PT, permitBody(wo, "Las pipa", List.of("MENYELAM"))));
        expectError(400, "Akhir masa berlaku harus setelah awal masa berlaku.", post(PT, permitBody(wo, "Las pipa", List.of("HOT_WORK"),
                "validTo", at(Duration.ofHours(-2)))));
        expectError(400, "Masa berlaku izin kerja maksimal 7 hari.", post(PT, permitBody(wo, "Las pipa", List.of("HOT_WORK"),
                "validTo", at(Duration.ofDays(8)))));
        expectError(400, "Penanggung jawab pelaksana wajib diisi.", post(PT, permitBody(wo, "Las pipa", List.of("HOT_WORK"), "receiverName", " ")));
        expectError(400, "Titik isolasi 1: jenis energi tidak dikenal.", post(PT, permitBody(wo, "Las pipa", List.of("HOT_WORK"),
                "isolations", List.of(body("point", "Breaker", "energyType", "Nuklir")))));
        expectError(400, "Isi work order, aset, atau lokasi pekerjaan.", post(PT, permitBody(null, "Las pipa", List.of("HOT_WORK"))));

        // ── Draft: langkah bawaan COMMON + HOT_WORK + ELECTRICAL + tambahan, dua titik isolasi ──
        String mcc = "MCC-3 breaker pompa P-101";
        String valve = "Valve suction V-12";
        Result created = call(post(PT, permitBody(wo, "Las ulang flange pompa P-101", List.of("ELECTRICAL", "HOT_WORK"),
                "customChecks", List.of(body("label", "Tirai las terpasang", "required", true)),
                "isolations", List.of(body("point", mcc, "energyType", "Electrical", "method", "Breaker OFF + gembok"),
                        body("point", valve, "energyType", "Hydraulic")))));
        assertEquals(201, created.status(), String.valueOf(created.body()));
        JsonNode p = created.data();
        String id = p.get("id").asText();
        String number = p.get("permitNumber").asText();
        assertTrue(number.startsWith("PTW-"));
        assertEquals("Draft", p.get("status").asText());
        assertEquals(List.of("HOT_WORK", "ELECTRICAL"), List.of(p.get("workTypes").get(0).asText(), p.get("workTypes").get(1).asText()));
        assertEquals(asset, p.get("assetId").asText());
        assertEquals(11, p.get("checks").size()); // 2 umum + 4 panas + 4 listrik + 1 tambahan
        assertTrue(p.get("gasRequired").asBoolean());
        String blockers = p.get("issueBlockers").toString();
        assertTrue(blockers.contains("11 langkah pengamanan wajib belum diperiksa."), blockers);
        assertTrue(blockers.contains("Titik isolasi " + mcc + " belum dipasang."), blockers);
        assertTrue(blockers.contains("Uji gas belum dilakukan"), blockers);
        assertEquals(Boolean.TRUE, jdbc.queryForObject("SELECT permit_required FROM ga_work_orders WHERE id = ?", Boolean.class, wo));

        // ── WO belum boleh mulai ──
        JsonNode forWo = ok(get(PT + "/work-orders/" + wo));
        assertTrue(forWo.get("required").asBoolean());
        assertFalse(forWo.get("startAllowed").asBoolean());
        expectError(400, "Work order belum bisa dimulai: izin kerja " + number + " belum terbit.",
                patch(MT + "/work-orders/" + wo + "/start", Map.of()));

        // ── Ubah Draft: jenis listrik dihapus, pemeriksaan langkah yang tersisa dipertahankan ──
        String firstCheck = p.get("checks").get(0).get("id").asText();
        ok(post(PT + "/" + id + "/checks/" + firstCheck, body("confirmed", true)));
        List<Map<String, Object>> isoKeep = new ArrayList<>();
        for (JsonNode i : p.get("isolations")) {
            isoKeep.add(body("id", i.get("id").asText(), "point", i.get("point").asText(), "energyType", i.get("energyType").asText(),
                    "method", i.get("method").isNull() ? null : i.get("method").asText()));
        }
        String customId = p.get("checks").get(10).get("id").asText();
        p = ok(put(PT + "/" + id, permitBody(wo, "Las ulang flange pompa P-101", List.of("HOT_WORK"),
                "customChecks", List.of(body("id", customId, "label", "Tirai las terpasang", "required", true)), "isolations", isoKeep)));
        assertEquals(7, p.get("checks").size());
        assertTrue(p.get("checks").get(0).get("confirmed").asBoolean());
        assertEquals(customId, p.get("checks").get(6).get("id").asText());

        // ── Belum siap terbit ──
        Result notReady = call(post(PT + "/" + id + "/issue", Map.of()));
        assertEquals(400, notReady.status());
        assertTrue(notReady.error().startsWith("Izin kerja belum bisa diterbitkan:"), notReady.error());
        assertTrue(notReady.error().contains("6 langkah pengamanan wajib belum diperiksa."), notReady.error());

        // ── Periksa langkah, pasang & verifikasi isolasi, uji gas ──
        confirmAll(id);
        expectError(400, "Nomor gembok/tag wajib diisi.", post(PT + "/" + id + "/isolations/" + isolationId(p, mcc) + "/isolate", body()));
        expectError(400, "Titik isolasi " + mcc + " belum terpasang.", post(PT + "/" + id + "/isolations/" + isolationId(p, mcc) + "/verify", Map.of()));
        p = ok(post(PT + "/" + id + "/isolations/" + isolationId(p, mcc) + "/isolate", body("lockNumber", "LOCK-07")));
        assertEquals("Isolated", p.get("isolations").get(0).get("state").asText());
        p = ok(post(PT + "/" + id + "/isolations/" + isolationId(p, mcc) + "/verify", Map.of()));
        assertEquals("Verified", p.get("isolations").get(0).get("state").asText());
        ok(post(PT + "/" + id + "/isolations/" + isolationId(p, valve) + "/isolate", body("lockNumber", "TAG-12")));
        ok(post(PT + "/" + id + "/isolations/" + isolationId(p, valve) + "/verify", Map.of()));
        expectError(400, "Kadar O2 wajib diisi.", post(PT + "/" + id + "/gas-tests", body("lelPct", 0)));
        p = ok(post(PT + "/" + id + "/gas-tests", gas(18.0, 0, 0, 0)));
        assertFalse(p.get("gasTests").get(0).get("passed").asBoolean());
        assertTrue(p.get("issueBlockers").toString().contains("Uji gas terakhir gagal"));
        p = ok(post(PT + "/" + id + "/gas-tests", gas(20.9, 0, 0, 2)));
        assertEquals(0, p.get("issueBlockers").size(), p.get("issueBlockers").toString());

        // ── Terbit: butuh kapabilitas ──
        provision(email("petugas"), noCap);
        assertEquals(403, call(post(PT + "/" + id + "/issue", Map.of())).status());
        adminId();
        p = ok(post(PT + "/" + id + "/issue", Map.of()));
        assertEquals("Issued", p.get("status").asText());
        assertFalse(p.get("issuedByName").isNull());
        assertTrue(hasEvent(p, "Issued"));
        assertTrue(ok(get(PT + "/work-orders/" + wo)).get("startAllowed").asBoolean());
        assertEquals("IN_PROGRESS", ok(patch(MT + "/work-orders/" + wo + "/start", Map.of())).get("status").asText());

        // ── Selama pekerjaan: isolasi tidak boleh dilepas; uji gas gagal → ditangguhkan ──
        expectError(400, "Isolasi tidak boleh dilepas selama pekerjaan berjalan. Serahkan kembali izin kerja dulu.",
                post(PT + "/" + id + "/isolations/" + isolationId(p, mcc) + "/remove", Map.of()));
        p = ok(post(PT + "/" + id + "/gas-tests", gas(20.9, 12, 0, 0)));
        assertEquals("Suspended", p.get("status").asText());
        assertTrue(p.get("suspendReason").asText().startsWith("Uji gas gagal: LEL 12%"), p.get("suspendReason").asText());
        Result resume = call(post(PT + "/" + id + "/resume", Map.of()));
        assertEquals(400, resume.status());
        assertTrue(resume.error().startsWith("Izin kerja belum bisa dilanjutkan:"), resume.error());
        ok(post(PT + "/" + id + "/gas-tests", gas(20.9, 0, 0, 0)));
        assertEquals("Issued", ok(post(PT + "/" + id + "/resume", Map.of())).get("status").asText());

        // ── Perpanjang ──
        expectError(400, "Masa berlaku izin kerja maksimal 7 hari.", post(PT + "/" + id + "/extend",
                body("validTo", at(Duration.ofDays(7)), "reason", "Lanjut besok")));
        expectError(400, "Alasan perpanjangan wajib diisi.", post(PT + "/" + id + "/extend", body("validTo", at(Duration.ofHours(12)))));
        p = ok(post(PT + "/" + id + "/extend", body("validTo", at(Duration.ofHours(12)), "reason", "Pekerjaan bertambah")));
        assertTrue(hasEvent(p, "Extended"));

        // ── WO selesai tetapi belum bisa ditutup sebelum izin ditutup ──
        ok(patch(MT + "/work-orders/" + wo + "/complete", body("resolution", "Seal diganti")));
        expectError(400, "Izin kerja " + number + " (aktif) belum ditutup. Tutup atau batalkan izin kerjanya (lepas semua isolasi) sebelum work order ditutup.",
                patch(MT + "/work-orders/" + wo + "/close", Map.of()));

        // ── Serah kembali → lepas isolasi → tutup izin → tutup WO ──
        p = ok(post(PT + "/" + id + "/hand-back", body("notes", "Area bersih, peralatan dibawa keluar")));
        assertEquals("HandedBack", p.get("status").asText());
        assertEquals(2, p.get("closeBlockers").size());
        expectError(400, "Lepas dulu isolasi yang masih terpasang: " + mcc + ", " + valve + ".", post(PT + "/" + id + "/close", Map.of()));
        ok(post(PT + "/" + id + "/isolations/" + isolationId(p, mcc) + "/remove", Map.of()));
        p = ok(post(PT + "/" + id + "/isolations/" + isolationId(p, valve) + "/remove", Map.of()));
        assertEquals("Removed", p.get("isolations").get(1).get("state").asText());
        p = ok(post(PT + "/" + id + "/close", Map.of()));
        assertEquals("Closed", p.get("status").asText());
        assertEquals("CLOSED", ok(patch(MT + "/work-orders/" + wo + "/close", Map.of())).get("status").asText());

        // ── Notifikasi terbit ke pembuat izin tidak terkirim ke pelaku sendiri ──
        assertEquals(0, (int) jdbc.queryForObject("SELECT count(*) FROM notifications WHERE user_id = ? AND type = 'permit_issued' "
                + "AND metadata->>'permitId' = ?", Integer.class, admin, id));
        assertNotNull(woCode);
    }

    @Test
    void permit_cancel_standalone_requirement_and_access() throws Exception {
        String t = tag();
        String admin = adminId();
        String noCap = customRole(Map.of("ga_maintenance", "edit"));
        String viewOnly = customRole(Map.of("ga_maintenance", "view"));
        String asset = asset(t, "MESIN_PRODUKSI");

        // ── WO ditandai wajib izin tanpa izin → tidak bisa mulai ──
        String wo = workOrder(asset, "Bersihkan tangki T-2 " + t, admin);
        assertTrue(ok(put(PT + "/work-orders/" + wo + "/requirement", body("required", true))).get("required").asBoolean());
        expectError(400, "Work order ini wajib izin kerja. Terbitkan izin kerja dulu sebelum mulai.", patch(MT + "/work-orders/" + wo + "/start", Map.of()));

        // ── Izin lepas (tanpa WO/aset) jenis umum: tanpa uji gas, tanpa isolasi ──
        JsonNode s = ok(post(PT, permitBody(null, "Cat ulang pagar gudang " + t, List.of("GENERAL"), "location", "Pagar timur gudang B")));
        String sid = s.get("id").asText();
        assertFalse(s.get("gasRequired").asBoolean());
        assertEquals(4, s.get("checks").size());
        confirmAll(sid);
        assertEquals("Issued", ok(post(PT + "/" + sid + "/issue", Map.of())).get("status").asText());
        provision(email("petugas"), noCap);
        expectError(403, "Membatalkan izin kerja yang sudah terbit butuh hak penerbit izin kerja.", post(PT + "/" + sid + "/cancel", body("reason", "x")));
        adminId();
        expectError(400, "Alasan pembatalan wajib diisi.", post(PT + "/" + sid + "/cancel", body()));
        assertEquals("Cancelled", ok(post(PT + "/" + sid + "/cancel", body("reason", "Ditunda musim hujan"))).get("status").asText());

        // ── Izin WO dengan isolasi terpasang menahan batal WO & batal izin ──
        JsonNode d = ok(post(PT, permitBody(wo, "Masuk tangki T-2 " + t, List.of("CONFINED_SPACE"),
                "isolations", List.of(body("point", "Blind flange inlet T-2", "energyType", "Chemical")))));
        String did = d.get("id").asText();
        String dno = d.get("permitNumber").asText();
        ok(post(PT + "/" + did + "/isolations/" + isolationId(d, "Blind flange inlet T-2") + "/isolate", body("lockNumber", "BL-01")));
        expectError(400, "Izin kerja " + dno + " (belum terbit) belum ditutup. Tutup atau batalkan izin kerjanya (lepas semua isolasi) sebelum work order dibatalkan.",
                patch(MT + "/work-orders/" + wo + "/cancel", body("reason", "Batal")));
        Result cancelBlocked = call(post(PT + "/" + did + "/cancel", body("reason", "Batal")));
        assertTrue(cancelBlocked.error().startsWith("Lepas dulu isolasi yang masih terpasang: Blind flange inlet T-2."), cancelBlocked.error());
        ok(post(PT + "/" + did + "/isolations/" + isolationId(d, "Blind flange inlet T-2") + "/remove", Map.of()));
        ok(post(PT + "/" + did + "/cancel", body("reason", "Batal")));
        assertEquals("CANCELLED", ok(patch(MT + "/work-orders/" + wo + "/cancel", body("reason", "Batal"))).get("status").asText());
        expectError(400, "Hanya izin kerja Draft yang bisa diubah.", put(PT + "/" + did, permitBody(null, "X", List.of("GENERAL"), "location", "X")));

        // ── Daftar & ringkasan ──
        JsonNode list = ok(get(PT + "?search=" + t));
        assertEquals(2, list.get("total").asInt());
        assertEquals(0, list.get("summary").get("active").asInt());
        assertEquals(2, ok(get(PT + "?status=Cancelled&search=" + t)).get("total").asInt());
        assertEquals("Status izin kerja tidak dikenal.", call(get(PT + "?status=Kapan")).error());

        // ── Hak akses: lihat saja ──
        provision(email("pengamat"), viewOnly);
        assertEquals(200, call(get(PT + "?search=" + t)).status());
        assertEquals(403, call(post(PT, permitBody(null, "X", List.of("GENERAL"), "location", "X"))).status());
    }

    @Test
    void condition_points_readings_alarm_work_orders_and_overdue() throws Exception {
        String t = tag();
        adminId();
        String techRole = customRole(Map.of("ga_maintenance", "edit"));
        String tech = provision(email("teknisi"), techRole);
        adminId();
        String asset = asset(t, "MESIN_PRODUKSI");

        // ── Validasi titik ──
        Map<String, Object> pt = body("assetId", asset, "name", "Getaran bearing motor " + t, "parameter", "Vibration", "unit", "mm/s",
                "warningHigh", 4.5, "alarmHigh", 7.1, "intervalDays", 7, "autoWorkOrder", true, "woPriority", "URGENT");
        expectError(400, "Isi minimal satu batas waspada atau alarm.", post(CP + "/points", body("assetId", asset, "name", "X",
                "parameter", "Vibration", "unit", "mm/s")));
        expectError(400, "Batas harus berurutan: alarm bawah ≤ waspada bawah < waspada atas ≤ alarm atas.", post(CP + "/points",
                body("assetId", asset, "name", "X", "parameter", "Vibration", "unit", "mm/s", "warningHigh", 10, "alarmHigh", 5)));
        expectError(400, "Parameter pemantauan tidak dikenal.", post(CP + "/points", body("assetId", asset, "name", "X", "parameter", "Bau",
                "unit", "-", "alarmHigh", 1)));
        String pid = ok(post(CP + "/points", pt)).get("id").asText();

        // ── Pembacaan: normal → waspada → alarm (WO otomatis) → alarm lagi (tanpa WO baru) ──
        String path = CP + "/points/" + pid + "/readings";
        assertEquals("Normal", ok(post(path, body("value", 2.1, "readingAt", at(Duration.ofDays(-3))))).get("reading").get("status").asText());
        JsonNode w = ok(post(path, body("value", 5, "readingAt", at(Duration.ofDays(-2)))));
        assertEquals("Warning", w.get("reading").get("status").asText());
        assertTrue(w.get("workOrder").isNull());
        JsonNode a1 = ok(post(path, body("value", "7,5", "notes", "Bunyi kasar")));
        assertEquals("Alarm", a1.get("reading").get("status").asText());
        String woCode = a1.get("workOrder").get("code").asText();
        String woId = a1.get("workOrder").get("id").asText();
        Map<String, Object> wo = jdbc.queryForMap("SELECT type, priority, title, status FROM ga_work_orders WHERE id = ?", woId);
        assertEquals("CORRECTIVE", wo.get("type"));
        assertEquals("URGENT", wo.get("priority"));
        assertEquals("Alarm kondisi: Getaran bearing motor " + t + " 7.5 mm/s", wo.get("title"));
        assertEquals(1, (int) jdbc.queryForObject("SELECT count(*) FROM notifications WHERE user_id = ? AND type = 'condition_alarm' "
                + "AND metadata->>'pointId' = ?", Integer.class, tech, pid));
        JsonNode a2 = ok(post(path, body("value", 8)));
        assertTrue(a2.get("workOrder").isNull());
        assertEquals(woCode, a2.get("existingWorkOrder").get("code").asText());
        assertEquals(woCode, a2.get("point").get("openWorkOrder").get("code").asText());
        // Pembacaan alarm susulan (bukan terbaru) tidak membuat WO.
        JsonNode late = ok(post(path, body("value", 9, "readingAt", at(Duration.ofDays(-4)))));
        assertTrue(late.get("workOrder").isNull());
        assertTrue(late.get("existingWorkOrder").isNull());
        expectError(400, "Waktu pembacaan tidak boleh di masa depan.", post(path, body("value", 1, "readingAt", at(Duration.ofHours(2)))));

        // ── Daftar, ringkasan, tren ──
        JsonNode list = ok(get(CP + "/points?assetId=" + asset));
        assertEquals(1, list.get("summary").get("alarm").asInt());
        JsonNode row = list.get("data").get(0);
        assertEquals("Alarm", row.get("lastStatus").asText());
        assertEquals(5, row.get("trend").size());
        assertEquals(new BigDecimal("9").compareTo(row.get("trend").get(0).get("value").decimalValue()), 0);
        assertFalse(row.get("overdue").asBoolean());

        // ── Terlambat dibaca ──
        String daily = ok(post(CP + "/points", body("assetId", asset, "name", "Suhu gearbox " + t, "parameter", "Temperature", "unit", "°C",
                "warningHigh", 80, "alarmHigh", 95, "intervalDays", 1))).get("id").asText();
        ok(post(CP + "/points/" + daily + "/readings", body("value", 60, "readingAt", at(Duration.ofDays(-3)))));
        JsonNode overdue = ok(get(CP + "/points?status=Overdue&assetId=" + asset));
        assertEquals(1, overdue.get("total").asInt());
        assertEquals(daily, overdue.get("data").get(0).get("id").asText());
        assertEquals(1, ok(get(CP + "/points?assetId=" + asset)).get("summary").get("overdue").asInt());

        // ── Hapus & nonaktif ──
        expectError(400, "Titik pemantauan sudah punya pembacaan. Nonaktifkan saja.", delete(CP + "/points/" + pid));
        JsonNode detail = ok(get(CP + "/points/" + pid));
        String alarmReading = null;
        String normalReading = null;
        for (JsonNode r : detail.get("readings")) {
            if (!r.get("workOrderId").isNull()) {
                alarmReading = r.get("id").asText();
            }
            if ("Normal".equals(r.get("status").asText())) {
                normalReading = r.get("id").asText();
            }
        }
        expectError(400, "Pembacaan ini sudah membuat work order " + woCode + "; batalkan work order-nya bila pembacaan keliru.",
                delete(CP + "/readings/" + alarmReading));
        ok(delete(CP + "/readings/" + normalReading));
        Map<String, Object> inactive = new java.util.LinkedHashMap<>(pt);
        inactive.put("isActive", false);
        ok(put(CP + "/points/" + pid, inactive));
        expectError(400, "Titik pemantauan nonaktif; aktifkan dulu untuk mencatat pembacaan.", post(path, body("value", 1)));
        assertEquals(1, ok(get(CP + "/points?status=Inactive&assetId=" + asset)).get("total").asInt());
    }
}
