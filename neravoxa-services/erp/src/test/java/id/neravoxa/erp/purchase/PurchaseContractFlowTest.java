package id.neravoxa.erp.purchase;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.security.ErpPermissionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kontrak pembelian (29_purchase_contracts.sql): kontrak pasokan/payung dengan PO call-off (harga, sisa komitmen, plafon,
 * masa berlaku, pemasok), adendum, tutup; subkontrak pekerjaan dengan BOQ, sertifikat progres → invoice pembelian
 * (PPN/PPh kontrak + retensi ke Hutang Retensi), pembatalan, pelepasan retensi, kunci invoice kontrak; hak akses.
 */
class PurchaseContractFlowTest extends PurchaseTestSupport {

    private static final String KC = "/api/erp/purchase-contracts";
    private static final String PO = "/api/erp/purchase-orders";
    private static final String PI = "/api/erp/purchase/invoices";
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final String LOCKED = ") dan tidak bisa dibatalkan langsung; batalkan sertifikat atau pelepasan retensinya di kontrak.";

    @Autowired
    ErpPermissionService permissions;

    private static String plus(int days) {
        return LocalDate.now(ZoneOffset.UTC).plusDays(days).toString();
    }

    private static String dmy(int days) {
        return LocalDate.now(ZoneOffset.UTC).plusDays(days).format(DMY);
    }

    private static Map<String, Object> with(Map<String, Object> base, Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>(base);
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static JsonNode find(JsonNode arr, String field, String value) {
        for (JsonNode n : arr) {
            if (value.equals(n.path(field).asText())) {
                return n;
            }
        }
        throw new AssertionError(field + "=" + value + " tidak ada di " + arr);
    }

    private void expect(String message, MockHttpServletRequestBuilder req) throws Exception {
        Result r = call(req);
        assertEquals(400, r.status(), String.valueOf(r.body()));
        assertEquals(message, r.error());
    }

    private String accountId(String number) {
        return jdbc.queryForObject("SELECT id FROM accounts WHERE account_number = ?", String.class, number);
    }

    /** Akun beban uji (bukan grup) di bawah grup 6 — nomor unik agar jurnal mudah diperiksa. */
    private String expenseAccount(String u) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO accounts (id, name, account_number, account_type, root_type, is_group, is_active, balance, currency, parent_id, "
                + "created_at, updated_at) VALUES (?, ?, ?, 'EXPENSE', 'EXPENSE', false, true, 0, 'IDR', "
                + "(SELECT id FROM accounts WHERE account_number = '6'), now(), now())", id, "Beban Subkontrak " + u, "6.K" + u);
        return id;
    }

    private String customRole(Map<String, String> modules) {
        String key = "TEST_KTR_" + uid();
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO roles (id, key, name, is_system, is_super_admin, is_active, created_at, updated_at) "
                + "VALUES (?, ?, ?, false, false, true, now(), now())", id, key, key);
        modules.forEach((module, action) -> jdbc.update(
                "INSERT INTO role_permissions (id, role_id, module, can_view, can_edit) VALUES (?, ?, ?, true, ?)",
                UUID.randomUUID().toString(), id, module, "edit".equals(action)));
        permissions.invalidate();
        return key;
    }

    private void provision(String email, String role) throws Exception {
        asUser(email, role);
        ok(get("/api/erp/me"));
    }

    // ───────────────────────────── kontrak pasokan ─────────────────────────────

    @Test
    void supply_contract_call_off_limits_amendment_and_close() throws Exception {
        asAdmin();
        String u = uid();
        String sup = supplier("Pemasok Kontrak " + u);
        String other = supplier("Pemasok Lain " + u);
        String itemA = item("KA-" + u);
        String nameA = "Item KA-" + u;
        Map<String, Object> body = map("kind", "Supply", "partyId", sup, "title", "Pasokan gabah " + u, "referenceNo", "SP/" + u,
                "startDate", plus(-30), "endDate", plus(180), "valueCap", 25000000, "paymentTermDays", 30, "taxPct", 11,
                "lines", List.of(map("inventoryItemId", itemA, "unit", "kg", "quantity", 1000, "rate", 10000),
                        map("description", "Karung goni", "unit", "pcs", "rate", 5000)));

        // ── Validasi input ──
        String customer = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO parties (id, name, party_type) VALUES (?, ?, 'Customer')", customer, "Pelanggan " + u);
        expect("Pilih jenis kontrak: pasokan (payung) atau subkontrak pekerjaan.", post(KC, with(body, "kind", "Lain")));
        expect("Pemasok wajib dipilih.", post(KC, with(body, "partyId", null)));
        expect("Mitra yang dipilih bukan pemasok.", post(KC, with(body, "partyId", customer)));
        expect("Judul kontrak wajib diisi.", post(KC, with(body, "title", "  ")));
        expect("Masa berlaku kontrak wajib diisi.", post(KC, with(body, "endDate", null)));
        expect("Tanggal berakhir tidak boleh sebelum tanggal mulai.", post(KC, with(body, "endDate", plus(-31))));
        expect("Plafon nilai harus lebih dari 0, atau kosongkan.", post(KC, with(body, "valueCap", 0)));
        expect("Tambahkan minimal satu baris kontrak.", post(KC, with(body, "lines", List.of())));
        expect("Baris 2: harga wajib diisi dan tidak boleh negatif.", post(KC, with(body, "lines", List.of(
                map("inventoryItemId", itemA, "unit", "kg", "quantity", 1, "rate", 1), map("description", "X", "unit", "pcs", "rate", -1)))));
        expect("Baris 1: uraian wajib diisi.", post(KC, with(body, "lines", List.of(map("unit", "pcs", "rate", 1)))));
        expect("Baris 1: satuan wajib diisi.", post(KC, with(body, "lines", List.of(map("description", "X", "rate", 1)))));

        // ── Draft: buat, ubah, belum bisa dipesan ──
        JsonNode c = ok(post(KC, body));
        String id = c.get("id").asText();
        String no = c.get("contractNumber").asText();
        assertTrue(no.startsWith("KTR-"), no);
        assertEquals("Draft", c.get("status").asText());
        assertEquals(nameA, c.get("lines").get(0).get("description").asText());
        assertTrue(c.get("lines").get(1).get("quantity").isNull());
        assertMoney("25000000", c.get("contractValue").asText());
        String co = KC + "/" + id + "/purchase-orders";
        Map<String, Object> callOff = map("date", today(), "saveAs", "submit", "items", List.of(
                map("contractLineId", c.get("lines").get(0).get("id").asText(), "quantity", 600),
                map("contractLineId", c.get("lines").get(1).get("id").asText(), "quantity", 100)));
        expect("Kontrak belum aktif atau sudah selesai.", post(co, callOff));

        c = ok(put(KC + "/" + id, with(body, "title", "Pasokan gabah & karung " + u)));
        assertEquals("Pasokan gabah & karung " + u, c.get("title").asText());
        String l1 = c.get("lines").get(0).get("id").asText();
        String l2 = c.get("lines").get(1).get("id").asText();
        callOff = with(callOff, "items", List.of(map("contractLineId", l1, "quantity", 600), map("contractLineId", l2, "quantity", 100)));

        // ── Aktifkan ──
        c = ok(post(KC + "/" + id + "/activate", map()));
        assertEquals("Active", c.get("status").asText());
        assertFalse(c.get("activatedByName").isNull());
        expect("Hanya kontrak Draft yang bisa diubah langsung; untuk kontrak aktif gunakan adendum.", put(KC + "/" + id, body));
        expect("Hanya kontrak Draft yang bisa diaktifkan.", post(KC + "/" + id + "/activate", map()));
        expect("Hanya kontrak Draft yang bisa dihapus; kontrak aktif ditutup atau diakhiri.", delete(KC + "/" + id));

        // ── PO call-off: validasi lalu buat ──
        expect("Pilih minimal satu baris kontrak untuk dipesan.", post(co, with(callOff, "items", List.of())));
        expect("Baris " + nameA + " dipilih dua kali.", post(co, with(callOff, "items", List.of(
                map("contractLineId", l1, "quantity", 1), map("contractLineId", l1, "quantity", 2)))));
        expect("Kuantitas Karung goni harus lebih dari 0.", post(co, with(callOff, "items", List.of(map("contractLineId", l2, "quantity", 0)))));
        expect("Baris kontrak tidak ditemukan di kontrak ini.", post(co, with(callOff, "items", List.of(
                map("contractLineId", UUID.randomUUID().toString(), "quantity", 1)))));
        expect("Tanggal PO di luar masa berlaku kontrak (" + dmy(-30) + " – " + dmy(180) + ").", post(co, with(callOff, "date", plus(-31))));

        Result created = call(post(co, callOff));
        assertEquals(201, created.status(), String.valueOf(created.body()));
        assertEquals("Submitted", created.data().get("status").asText());
        String poId = created.data().get("id").asText();
        JsonNode poDetail = ok(get(PO + "/" + poId));
        assertEquals(no + " / SP/" + u, poDetail.get("supplierQuoteRef").asText());
        JsonNode poLine = find(poDetail.get("items"), "contractLineId", l1);
        assertEquals(no, poLine.get("contractNumber").asText());
        assertEquals(id, poLine.get("contractId").asText());
        assertMoney("10000", poLine.get("estimatedRate").asText());
        assertMoney("600", poLine.get("quantity").asText());

        c = ok(get(KC + "/" + id));
        assertMoney("600", find(c.get("lines"), "id", l1).get("orderedQty").asText());
        assertMoney("400", find(c.get("lines"), "id", l1).get("remainingQty").asText());
        assertMoney("100", find(c.get("lines"), "id", l2).get("orderedQty").asText());
        assertTrue(find(c.get("lines"), "id", l2).get("remainingQty").isNull());
        assertMoney("6500000", c.get("totals").get("orderedValue").asText());
        assertMoney("18500000", c.get("totals").get("capRemaining").asText());
        assertMoney("26", c.get("usagePct").asText());
        assertEquals(1, c.get("purchaseOrders").size());
        assertMoney("6500000", c.get("purchaseOrders").get(0).get("amount").asText());

        // ── Batas kontrak dijaga di PO (call-off maupun PO langsung) ──
        expect("Baris PO " + nameA + ": kuantitas melebihi sisa kontrak " + no + " — sisa 400 kg.",
                post(co, with(callOff, "items", List.of(map("contractLineId", l1, "quantity", 401)))));
        expect("Nilai PO dari kontrak " + no + " melebihi plafon kontrak — sisa plafon Rp 18.500.000.",
                post(co, with(callOff, "items", List.of(map("contractLineId", l2, "quantity", 4000)))));
        Map<String, Object> directLine = map("inventoryItemId", itemA, "itemName", "Gabah kontrak", "quantity", 50, "unit", "kg",
                "estimatedRate", 11000, "contractLineId", l1);
        Map<String, Object> direct = map("date", today(), "partyId", sup, "items", List.of(directLine));
        expect("Baris PO Gabah kontrak: harga Rp 11.000 melebihi harga kontrak " + no + " Rp 10.000.", post(PO, direct));
        directLine = with(directLine, "estimatedRate", 9500);
        expect("Baris PO Gabah kontrak: pemasok PO berbeda dengan pemasok kontrak " + no + ".",
                post(PO, with(direct, "partyId", other, "items", List.of(directLine))));
        expect("Baris kontrak pada PO tidak ditemukan.", post(PO, with(direct, "items", List.of(
                with(directLine, "contractLineId", UUID.randomUUID().toString())))));
        expect("Baris PO Gabah kontrak: barang harus sama dengan baris kontrak " + no + " (" + nameA + ").",
                post(PO, with(direct, "items", List.of(with(directLine, "inventoryItemId", item("KB-" + u))))));
        expect("Baris PO Gabah kontrak: satuan harus sama dengan kontrak " + no + " (kg).",
                post(PO, with(direct, "items", List.of(with(directLine, "unit", "Ton")))));

        // ── Ubah PO call-off: kuantitas turun mengembalikan sisa; naik melebihi komitmen ditolak ──
        Map<String, Object> upd = map("date", today(), "partyId", sup, "items", List.of(
                map("inventoryItemId", itemA, "itemName", nameA, "quantity", 500, "unit", "kg", "estimatedRate", 10000, "taxPct", 11,
                        "contractLineId", l1),
                map("itemName", "Karung goni", "quantity", 100, "unit", "pcs", "estimatedRate", 5000, "taxPct", 11, "contractLineId", l2)));
        ok(put(PO + "/" + poId, upd));
        assertMoney("500", find(ok(get(KC + "/" + id)).get("lines"), "id", l1).get("orderedQty").asText());
        Map<String, Object> onlyA = map("date", today(), "partyId", sup, "items", List.of(
                map("inventoryItemId", itemA, "itemName", nameA, "quantity", 1001, "unit", "kg", "estimatedRate", 10000, "contractLineId", l1)));
        expect("Baris PO " + nameA + ": kuantitas melebihi sisa kontrak " + no + " — sisa 1.000 kg.", put(PO + "/" + poId, onlyA));

        // PO langsung dengan harga di bawah kontrak boleh; dibatalkan → pemakaian kembali.
        JsonNode po2 = ok(post(PO, with(direct, "items", List.of(directLine))));
        c = ok(get(KC + "/" + id));
        assertMoney("550", find(c.get("lines"), "id", l1).get("orderedQty").asText());
        assertMoney("5975000", c.get("totals").get("orderedValue").asText());
        ok(post(PO + "/" + po2.get("id").asText() + "/cancel", map()));
        assertMoney("5500000", ok(get(KC + "/" + id)).get("totals").get("orderedValue").asText());

        // ── Adendum ──
        String am = KC + "/" + id + "/amend";
        List<Map<String, Object>> amendLines = new ArrayList<>(List.of(
                map("id", l1, "inventoryItemId", itemA, "unit", "kg", "quantity", 400, "rate", 10000),
                map("id", l2, "description", "Karung goni", "unit", "pcs", "rate", 5000)));
        Map<String, Object> amendBody = map("reason", "Tambah komitmen musim panen", "valueCap", 30000000, "lines", amendLines);
        expect("Alasan adendum wajib diisi.", post(am, with(amendBody, "reason", " ")));
        expect("Baris " + nameA + ": kuantitas 400 di bawah yang sudah dipesan (500 kg).", post(am, amendBody));
        amendLines.set(0, with(amendLines.get(0), "quantity", 1500));
        expect("Baris Karung goni sudah dipakai PO; tidak bisa dihapus.", post(am, with(amendBody, "lines", List.of(amendLines.get(0)))));
        expect("Plafon baru di bawah nilai PO yang sudah dibuat (Rp 5.500.000).", post(am, with(amendBody, "valueCap", 5000000)));
        expect("Tidak ada perubahan pada adendum.", post(am, map("reason", "Tanpa perubahan", "lines", List.of(
                map("id", l1, "inventoryItemId", itemA, "unit", "kg", "quantity", 1000, "rate", 10000),
                map("id", l2, "description", "Karung goni", "unit", "pcs", "rate", 5000)))));
        amendLines.add(map("description", "Tali rafia", "unit", "roll", "quantity", 50, "rate", 2000));
        c = ok(post(am, with(amendBody, "endDate", plus(200))));
        assertEquals(3, c.get("lines").size());
        assertEquals(plus(200), c.get("endDate").asText());
        assertMoney("1500", find(c.get("lines"), "id", l1).get("quantity").asText());
        assertMoney("1000", find(c.get("lines"), "id", l1).get("remainingQty").asText());
        JsonNode amendment = c.get("amendments").get(0);
        assertEquals(1, amendment.get("seq").asInt());
        assertEquals("Tambah komitmen musim panen", amendment.get("reason").asText());
        assertMoney("25000000", amendment.get("valueBefore").asText());
        assertMoney("30000000", amendment.get("valueAfter").asText());
        List<String> types = new ArrayList<>();
        amendment.get("changes").forEach(ch -> types.add(ch.get("type").asText()));
        assertEquals(List.of("Changed", "Added", "EndDate", "ValueCap"), types);
        // Komitmen baru langsung berlaku untuk call-off.
        Result more = call(post(co, with(callOff, "items", List.of(map("contractLineId", l1, "quantity", 900)))));
        assertEquals(201, more.status(), String.valueOf(more.body()));

        // ── Kontrak yang belum berlaku / sudah lewat ──
        Map<String, Object> futureBody = with(body, "title", "Pasokan berikutnya " + u, "startDate", plus(2), "endDate", plus(60), "valueCap", null,
                "lines", List.of(map("inventoryItemId", itemA, "unit", "kg", "quantity", 10, "rate", 1000)));
        JsonNode future = ok(post(KC, futureBody));
        ok(post(KC + "/" + future.get("id").asText() + "/activate", map()));
        expect("Baris PO Gabah: tanggal PO di luar masa berlaku kontrak " + future.get("contractNumber").asText() + " (" + dmy(2) + " – "
                        + dmy(60) + ").",
                post(PO, map("date", today(), "partyId", sup, "items", List.of(map("inventoryItemId", itemA, "itemName", "Gabah", "quantity", 1,
                        "unit", "kg", "estimatedRate", 1000, "contractLineId", future.get("lines").get(0).get("id").asText())))));
        JsonNode past = ok(post(KC, with(futureBody, "startDate", plus(-30), "endDate", plus(-2))));
        expect("Masa berlaku kontrak sudah lewat; ubah tanggal berakhirnya dulu.", post(KC + "/" + past.get("id").asText() + "/activate", map()));
        assertEquals("Kontrak dihapus.", ok(delete(KC + "/" + past.get("id").asText())).get("message").asText());

        // ── Tutup: tidak bisa dipesan lagi, PO tertaut tidak bisa diubah ──
        c = ok(post(KC + "/" + id + "/close", map()));
        assertEquals("Closed", c.get("status").asText());
        assertFalse(c.get("closedByName").isNull());
        expect("Kontrak belum aktif atau sudah selesai.", post(co, callOff));
        expect("Baris PO " + nameA + ": kontrak " + no + " tidak aktif.", put(PO + "/" + poId, with(onlyA, "items", List.of(
                map("inventoryItemId", itemA, "itemName", nameA, "quantity", 10, "unit", "kg", "estimatedRate", 10000, "contractLineId", l1)))));
        expect("Hanya kontrak aktif yang bisa ditutup.", post(KC + "/" + id + "/close", map()));

        // ── Daftar & ringkasan ──
        JsonNode list = ok(get(KC + "?search=" + u));
        assertEquals(2, list.get("total").asInt());
        assertEquals(1, list.get("summary").get("active").asInt());
        assertEquals(0, list.get("summary").get("draft").asInt());
        assertEquals(1, ok(get(KC + "?status=Closed&search=" + u)).get("total").asInt());
        assertEquals(1, ok(get(KC + "?kind=Supply&status=Open&search=" + u)).get("total").asInt());
        expect("Status kontrak tidak dikenal.", get(KC + "?status=Kapan"));
        expect("Jenis kontrak tidak dikenal.", get(KC + "?kind=Jasa"));
        assertEquals(404, call(get(KC + "/" + UUID.randomUUID())).status());
    }

    // ───────────────────────────── subkontrak ─────────────────────────────

    @Test
    void work_contract_certificates_retention_and_invoice_locks() throws Exception {
        asAdmin();
        String u = uid();
        String sup = supplier("Subkon " + u);
        String exp = expenseAccount(u);
        String expNo = "6.K" + u;
        Map<String, Object> body = map("kind", "Work", "partyId", sup, "title", "Pondasi gudang " + u, "referenceNo", "SPK/" + u,
                "startDate", plus(-30), "endDate", plus(20), "paymentTermDays", 14, "retentionPct", 5, "taxPct", 11, "pphPct", 2,
                "expenseAccountId", exp,
                "lines", List.of(map("description", "Galian tanah", "unit", "m3", "quantity", 200, "rate", 50000),
                        map("description", "Pondasi batu kali", "unit", "m3", "quantity", 100, "rate", 300000)));
        expect("Baris 1: kuantitas BOQ wajib diisi.", post(KC, with(body, "lines", List.of(map("description", "Galian", "unit", "m3", "rate", 1)))));
        expect("Retensi harus 0 sampai 50 persen.", post(KC, with(body, "retentionPct", 60)));
        expect("Akun beban/aset subkontrak harus akun beban atau aset yang bukan grup.", post(KC, with(body, "expenseAccountId", accountId("2.2.9"))));

        // Tanpa akun beban: tersimpan sebagai Draft tetapi tidak bisa diaktifkan.
        JsonNode noAccount = ok(post(KC, with(body, "expenseAccountId", null)));
        expect("Pilih akun beban/aset subkontrak sebelum mengaktifkan kontrak.", post(KC + "/" + noAccount.get("id").asText() + "/activate", map()));
        assertEquals("Kontrak dihapus.", ok(delete(KC + "/" + noAccount.get("id").asText())).get("message").asText());

        JsonNode c = ok(post(KC, body));
        String id = c.get("id").asText();
        String no = c.get("contractNumber").asText();
        String g = c.get("lines").get(0).get("id").asText();
        String pf = c.get("lines").get(1).get("id").asText();
        assertMoney("40000000", c.get("contractValue").asText());
        String cert = KC + "/" + id + "/certificates";
        expect("Kontrak belum aktif atau sudah ditutup.", post(cert, map("certDate", today(), "lines", List.of())));
        c = ok(post(KC + "/" + id + "/activate", map()));
        assertEquals("2.2.9", c.get("retentionAccountNumber").asText());
        assertEquals(expNo, c.get("expenseAccountNumber").asText());
        assertTrue(c.get("expiringSoon").asBoolean());
        assertEquals(1, ok(get(KC + "?status=Expiring&search=" + u)).get("total").asInt());

        // Subkontrak tidak lewat PO.
        expect("PO hanya bisa dibuat dari kontrak pasokan; subkontrak ditagih lewat sertifikat progres.",
                post(KC + "/" + id + "/purchase-orders", map("date", today(), "items", List.of(map("contractLineId", g, "quantity", 1)))));
        expect("Baris PO Galian: kontrak " + no + " adalah subkontrak pekerjaan, bukan kontrak pasokan.",
                post(PO, map("date", today(), "partyId", sup, "items", List.of(map("itemName", "Galian", "quantity", 1, "unit", "m3",
                        "estimatedRate", 1, "contractLineId", g)))));

        // ── Sertifikat 1: Draft → ubah → sahkan ──
        expect("Tanggal sertifikat wajib diisi.", post(cert, map("lines", List.of())));
        expect("Tanggal sertifikat tidak boleh di masa depan.", post(cert, map("certDate", plus(3), "lines", List.of())));
        expect("Tanggal sertifikat sebelum kontrak mulai (" + dmy(-30) + ").", post(cert, map("certDate", plus(-31), "lines", List.of())));
        expect("Baris 1. Galian tanah: kuantitas s.d. sekarang (250) melebihi kuantitas BOQ (200 m3); buat adendum dulu.",
                post(cert, map("certDate", today(), "lines", List.of(map("contractLineId", g, "qtyToDate", 250)))));
        Result r1 = call(post(cert, map("certDate", today(), "lines", List.of(map("contractLineId", g, "qtyToDate", 80)))));
        assertEquals(201, r1.status(), String.valueOf(r1.body()));
        String c1Id = r1.data().get("id").asText();
        String c1No = r1.data().get("certNumber").asText();
        assertTrue(c1No.startsWith("BAP-"), c1No);
        assertEquals("Draft", r1.data().get("status").asText());
        assertMoney("4000000", r1.data().get("grossAmount").asText());
        expect("Masih ada sertifikat progres Draft; selesaikan dulu.", post(cert, map("certDate", today(), "lines", List.of())));
        expect("Masih ada sertifikat progres Draft; sahkan atau hapus dulu.", post(KC + "/" + id + "/close", map()));
        JsonNode c1 = ok(put(cert + "/" + c1Id, map("certDate", today(), "notes", "Termin 1", "lines", List.of(
                map("contractLineId", g, "qtyToDate", 100), map("contractLineId", pf, "qtyToDate", 20)))));
        assertMoney("11000000", c1.get("grossAmount").asText());
        assertMoney("550000", c1.get("retentionAmount").asText());
        assertMoney("50", find(c1.get("lines"), "contractLineId", g).get("progressPct").asText());
        assertEquals("Termin 1", c1.get("notes").asText());

        JsonNode s1 = ok(post(cert + "/" + c1Id + "/certify", map()));
        assertEquals("Certified", s1.get("status").asText());
        assertFalse(s1.get("certifiedByName").isNull());
        String inv1 = s1.get("invoiceId").asText();
        // Nilai 11.000.000 + PPN 11% − PPh 2% = 11.990.000; retensi 5% (550.000) ditahan → hutang usaha 11.440.000.
        assertMoney("11440000", s1.get("invoiceTotal").asText());
        String jv1 = "JV-" + s1.get("invoiceNumber").asText();
        assertMoney("11990000", jeSum(jv1, expNo, "debit"));
        assertMoney("550000", jeSum(jv1, "2.2.9", "credit"));
        assertMoney("11440000", jeSum(jv1, "2.1.1", "credit"));
        assertMoney("11440000", outstanding(sup));
        expect("Hanya sertifikat Draft yang bisa disahkan.", post(cert + "/" + c1Id + "/certify", map()));
        expect("Hanya sertifikat Draft yang bisa diubah.", put(cert + "/" + c1Id, map("certDate", today(), "lines", List.of())));

        // Invoice dari kontrak terkunci: batal & revisi harga hanya lewat kontrak.
        expect("Invoice ini dibuat dari kontrak (" + c1No + LOCKED, post(PI + "/" + inv1 + "/cancel", map()));
        JsonNode invoice = ok(get(PI + "/" + inv1));
        assertEquals(3, invoice.get("items").size());
        expect("Invoice ini dibuat dari kontrak (" + c1No + ") dan tidak bisa direvisi harganya; ubah lewat kontraknya.",
                post(PI + "/" + inv1 + "/revise-price", map("lines", List.of(map("itemId", invoice.get("items").get(0).get("id").asText(),
                        "newRate", 1)), "reason", "Koreksi tarif subkontraktor")));

        // ── Sertifikat 2 (kumulatif; baris yang tidak dikirim tetap) & sertifikat tanpa progres ──
        expect("Baris 1. Galian tanah: kuantitas s.d. sekarang (50) di bawah yang sudah disahkan (100 m3).",
                post(cert, map("certDate", today(), "lines", List.of(map("contractLineId", g, "qtyToDate", 50)))));
        JsonNode c2 = ok(post(cert, map("certDate", today(), "lines", List.of(map("contractLineId", g, "qtyToDate", 200)))));
        String c2Id = c2.get("id").asText();
        assertMoney("16000000", c2.get("grossToDate").asText());
        assertMoney("11000000", c2.get("previousGross").asText());
        assertMoney("5000000", c2.get("grossAmount").asText());
        assertMoney("250000", c2.get("retentionAmount").asText());
        assertMoney("20", find(c2.get("lines"), "contractLineId", pf).get("qtyToDate").asText());
        assertMoney("0", find(c2.get("lines"), "contractLineId", pf).get("amount").asText());
        JsonNode s2 = ok(post(cert + "/" + c2Id + "/certify", map()));
        assertMoney("5200000", s2.get("invoiceTotal").asText());
        assertEquals(2, ok(get(PI + "/" + s2.get("invoiceId").asText())).get("items").size());

        JsonNode c3 = ok(post(cert, map("certDate", today(), "lines", List.of())));
        assertMoney("0", c3.get("grossAmount").asText());
        expect("Tidak ada progres baru sejak sertifikat sah sebelumnya.", post(cert + "/" + c3.get("id").asText() + "/certify", map()));
        assertEquals("Draft sertifikat dihapus.", ok(delete(cert + "/" + c3.get("id").asText())).get("message").asText());
        expect("Hanya sertifikat Draft yang bisa dihapus; sertifikat sah dibatalkan.", delete(cert + "/" + c1Id));

        c = ok(get(KC + "/" + id));
        assertMoney("16000000", c.get("totals").get("certifiedGross").asText());
        assertMoney("800000", c.get("totals").get("retentionBalance").asText());
        assertMoney("100", find(c.get("lines"), "id", g).get("progressPct").asText());
        assertMoney("40", c.get("usagePct").asText());
        assertEquals(2, c.get("certificates").size());
        assertEquals(c2Id, c.get("certificates").get(0).get("id").asText());

        // ── Pelepasan retensi ──
        String rel = KC + "/" + id + "/retention-releases";
        expect("Nilai pelepasan melebihi saldo retensi Rp 800.000.", post(rel, map("releaseDate", today(), "amount", 900000)));
        expect("Tanggal pelepasan tidak boleh di masa depan.", post(rel, map("releaseDate", plus(3), "amount", 1)));
        expect("Nilai pelepasan retensi harus lebih dari 0.", post(rel, map("releaseDate", today(), "amount", 0)));
        Result released = call(post(rel, map("releaseDate", today(), "amount", 700000, "notes", "Serah terima pertama")));
        assertEquals(201, released.status(), String.valueOf(released.body()));
        String releaseId = released.data().get("id").asText();
        String releaseInvoice = released.data().get("invoiceId").asText();
        String jvRelease = "JV-" + released.data().get("invoiceNumber").asText();
        assertMoney("700000", jeSum(jvRelease, "2.2.9", "debit"));
        assertMoney("700000", jeSum(jvRelease, "2.1.1", "credit"));
        expect("Invoice ini dibuat dari kontrak (" + no + LOCKED, post(PI + "/" + releaseInvoice + "/cancel", map()));

        // ── Pembatalan sertifikat: hanya yang terakhir, retensinya belum dilepas ──
        expect("Hanya sertifikat sah terakhir yang bisa dibatalkan.", post(cert + "/" + c1Id + "/cancel", map("reason", "Salah")));
        expect("Alasan pembatalan wajib diisi.", post(cert + "/" + c2Id + "/cancel", map()));
        expect("Retensi sertifikat ini sudah dilepas; batalkan pelepasan retensinya dulu.",
                post(cert + "/" + c2Id + "/cancel", map("reason", "Volume salah hitung")));
        assertEquals("Cancelled", ok(post(rel + "/" + releaseId + "/cancel", map())).get("status").asText());
        expect("Pelepasan retensi sudah dibatalkan.", post(rel + "/" + releaseId + "/cancel", map()));
        assertEquals("Cancelled", ok(get(PI + "/" + releaseInvoice)).get("status").asText());
        JsonNode x2 = ok(post(cert + "/" + c2Id + "/cancel", map("reason", "Volume salah hitung")));
        assertEquals("Cancelled", x2.get("status").asText());
        assertEquals("Cancelled", x2.get("invoiceStatus").asText());
        assertEquals("Volume salah hitung", x2.get("cancelReason").asText());
        c = ok(get(KC + "/" + id));
        assertMoney("100", find(c.get("lines"), "id", g).get("certifiedQty").asText());
        assertMoney("550000", c.get("totals").get("retentionBalance").asText());
        assertMoney("11440000", outstanding(sup));

        // ── Adendum subkontrak ──
        String am = KC + "/" + id + "/amend";
        expect("Baris Galian tanah: tarif baris yang sudah disertifikasi tidak bisa diubah; tambahkan baris baru.", post(am, map("reason", "Revisi tarif",
                "lines", List.of(map("id", g, "description", "Galian tanah", "unit", "m3", "quantity", 200, "rate", 55000),
                        map("id", pf, "description", "Pondasi batu kali", "unit", "m3", "quantity", 100, "rate", 300000)))));
        expect("Baris Galian tanah: kuantitas 50 di bawah yang sudah disahkan (100 m3).", post(am, map("reason", "Kurangi volume",
                "lines", List.of(map("id", g, "description", "Galian tanah", "unit", "m3", "quantity", 50, "rate", 50000),
                        map("id", pf, "description", "Pondasi batu kali", "unit", "m3", "quantity", 100, "rate", 300000)))));
        c = ok(post(am, map("reason", "Tambah volume pondasi", "lines", List.of(
                map("id", g, "description", "Galian tanah", "unit", "m3", "quantity", 200, "rate", 50000),
                map("id", pf, "description", "Pondasi batu kali", "unit", "m3", "quantity", 120, "rate", 300000)))));
        assertMoney("46000000", c.get("contractValue").asText());
        assertMoney("40000000", c.get("amendments").get(0).get("valueBefore").asText());

        // ── Pengaturan akun retensi ──
        JsonNode settings = ok(get(KC + "/settings"));
        assertEquals("2.2.9", settings.get("retentionAccountNumber").asText());
        assertTrue(settings.get("canManage").asBoolean());
        expect("Akun Hutang Retensi harus akun kewajiban yang bukan grup.", put(KC + "/settings", map("retentionAccountId", exp)));
        expect("Akun Hutang Retensi wajib dipilih.", put(KC + "/settings", map()));
        assertEquals("2.2.9", ok(put(KC + "/settings", map("retentionAccountId", accountId("2.2.9")))).get("retentionAccountNumber").asText());

        // ── Akhiri: sertifikat berhenti, retensi tetap bisa dilepas ──
        expect("Alasan pengakhiran kontrak wajib diisi.", post(KC + "/" + id + "/terminate", map()));
        c = ok(post(KC + "/" + id + "/terminate", map("reason", "Subkontraktor wanprestasi")));
        assertEquals("Terminated", c.get("status").asText());
        assertEquals("Subkontraktor wanprestasi", c.get("terminationReason").asText());
        expect("Kontrak belum aktif atau sudah ditutup.", post(cert, map("certDate", today(), "lines", List.of())));
        assertEquals(201, call(post(rel, map("releaseDate", today(), "amount", 550000))).status());
        assertMoney("0", ok(get(KC + "/" + id)).get("totals").get("retentionBalance").asText());
    }

    // ───────────────────────────── hak akses ─────────────────────────────

    @Test
    void contract_permissions_and_capability() throws Exception {
        asAdmin();
        String u = uid();
        String sup = supplier("Pemasok Akses " + u);
        String buyer = customRole(Map.of("purchase_order", "edit"));
        String viewer = customRole(Map.of("purchase_order", "view"));
        String none = customRole(Map.of());
        Map<String, Object> body = map("kind", "Supply", "partyId", sup, "title", "Kontrak akses " + u, "startDate", plus(-1),
                "endDate", plus(30), "lines", List.of(map("description", "Solar", "unit", "liter", "quantity", 100, "rate", 7000)));

        // Hak ubah PO: boleh menyusun Draft, tetapi aktivasi butuh kapabilitas purchase.contract_manage.
        provision("pembeli." + u.toLowerCase() + "@test.local", buyer);
        Result created = call(post(KC, body));
        assertEquals(201, created.status(), String.valueOf(created.body()));
        String id = created.data().get("id").asText();
        assertFalse(ok(get(KC + "/settings")).get("canManage").asBoolean());
        assertEquals(403, call(post(KC + "/" + id + "/activate", map())).status());
        assertEquals(403, call(post(KC + "/" + id + "/amend", map("reason", "x"))).status());
        assertEquals(403, call(put(KC + "/settings", map("retentionAccountId", accountId("2.2.9")))).status());

        // Hak lihat saja.
        provision("pengamat." + u.toLowerCase() + "@test.local", viewer);
        assertEquals(200, call(get(KC + "/" + id)).status());
        assertEquals(403, call(post(KC, body)).status());
        assertEquals(403, call(delete(KC + "/" + id)).status());

        // Tanpa izin Purchase Order.
        provision("lain." + u.toLowerCase() + "@test.local", none);
        assertEquals(403, call(get(KC)).status());

        asAdmin();
        assertEquals("Kontrak dihapus.", ok(delete(KC + "/" + id)).get("message").asText());
    }
}
