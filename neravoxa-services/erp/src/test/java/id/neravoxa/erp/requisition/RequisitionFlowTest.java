package id.neravoxa.erp.requisition;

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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Permintaan pembelian end-to-end: matriks otorisasi 2 level per jabatan → SPP diajukan → L1 → L2 lewat pengganti →
 * PO langsung (sebagian) → RFQ 2 pemasok (pemenang termurah) → PO per pemasok → SPP terpesan penuh & ditutup;
 * minta revisi & ajukan ulang (putaran baru), tolak; validasi matriks & RBAC.
 */
class RequisitionFlowTest extends ErpIntegrationTest {

    static final String PR = "/api/erp/purchase-requisitions";
    static final String APPROVALS = "/api/erp/pr-approvals";
    static final String MATRIX = "/api/erp/approval-matrix";
    static final String RFQ = "/api/erp/rfqs";

    static String uid() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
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
        BigDecimal a = actual instanceof JsonNode n ? new BigDecimal(n.asText()) : new BigDecimal(String.valueOf(actual));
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

    String login(String email, String role) throws Exception {
        asUser(email, role);
        ok(get("/api/erp/me"));
        return jdbc.queryForObject("SELECT id FROM users WHERE lower(email) = lower(?)", String.class, email);
    }

    String supplier(String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO parties (id, name, party_type) VALUES (?, ?, 'Supplier')", id, name);
        return id;
    }

    int notifications(String userId, String type, String prId) {
        return jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM notifications WHERE user_id = ? AND type = ? "
                + "AND metadata->>'requisitionId' = ?", Integer.class, userId, type, prId);
    }

    /** Matriks: L1 jabatan A ≥ 0, L2 jabatan B ≥ 10 jt. Matriks lama diganti (kembali dipasang tiap tes). */
    String[] setupMatrix(String u, String supervisor, String manager) throws Exception {
        asAdmin();
        String kabag = ok(post(MATRIX + "/positions", map("code", "KBG-" + u, "name", "Kepala Bagian " + u))).get("id").asText();
        String mgr = ok(post(MATRIX + "/positions", map("code", "MGR-" + u, "name", "Manajer " + u))).get("id").asText();
        ok(put(MATRIX + "/positions/" + kabag + "/members", map("userIds", List.of(supervisor))));
        ok(put(MATRIX + "/positions/" + mgr + "/members", map("userIds", List.of(manager))));
        ok(put(MATRIX + "/levels", map("levels", List.of(map("levelNo", 1, "positionId", kabag, "minAmount", 0),
                map("levelNo", 2, "positionId", mgr, "minAmount", 10_000_000)))));
        return new String[]{kabag, mgr};
    }

    @Test
    void two_level_approval_with_delegation_then_po_and_rfq() throws Exception {
        String u = uid();
        String requester = login("req." + u + "@test.local", "ERP_PRODUCTION");
        String supervisor = login("kabag." + u + "@test.local", "ERP_VIEWER");
        String manager = login("mgr." + u + "@test.local", "ERP_VIEWER");
        String deputy = login("wakil." + u + "@test.local", "ERP_VIEWER");
        setupMatrix(u, supervisor, manager);
        String supA = supplier("Pemasok A " + u);
        String supB = supplier("Pemasok B " + u);
        String wh = jdbc.queryForObject("SELECT id FROM warehouses WHERE code = 'GDG-UTAMA'", String.class);
        Result itemRes = call(post("/api/erp/inventory/items", map("code", "PR-" + u, "name", "Bearing " + u, "unit", "pcs")));
        assertEquals(201, itemRes.status(), String.valueOf(itemRes.body()));
        String bearing = itemRes.data().get("id").asText();

        // ── SPP 12 jt: 100 pcs bearing @100.000 + jasa servis 2.000.000 → wajib L1 & L2 ──
        asUser("req." + u + "@test.local", "ERP_PRODUCTION");
        Result created = call(post(PR + "?submit=true", map("date", day(0), "department", "Maintenance", "neededBy", day(14),
                "warehouseId", wh, "purpose", "Overhaul mesin giling",
                "items", List.of(map("inventoryItemId", bearing, "quantity", 100, "estimatedRate", 100_000),
                        map("itemName", "Jasa servis gearbox", "quantity", 1, "unit", "ls", "estimatedRate", 2_000_000)))));
        assertEquals(201, created.status(), String.valueOf(created.body()));
        JsonNode pr = created.data();
        String prId = pr.get("id").asText();
        assertTrue(pr.get("prNumber").asText().startsWith("SPP-"));
        assertEquals("PendingApproval", pr.get("status").asText());
        assertNum("12000000", pr.get("totalEstimated"));
        assertEquals("pcs", pr.get("items").get(0).get("unit").asText(), "satuan dari master item");
        assertEquals(2, pr.get("steps").size());
        assertEquals("Pending", pr.get("steps").get(0).get("status").asText());
        assertEquals("Waiting", pr.get("steps").get(1).get("status").asText());
        assertFalse(pr.get("canDecide").asBoolean());
        assertEquals(1, notifications(supervisor, "pr_approval_pending", prId));

        // Pengaju & pemegang level lain tidak boleh memutuskan.
        assertEquals(403, call(post(APPROVALS + "/" + prId + "/approve", map())).status());
        asUser("mgr." + u + "@test.local", "ERP_VIEWER");
        assertNull(find(ok(get(APPROVALS + "/inbox")), "id", prId));
        assertEquals(403, call(post(APPROVALS + "/" + prId + "/approve", map())).status());

        // ── L1: kepala bagian ──
        asUser("kabag." + u + "@test.local", "ERP_VIEWER");
        assertNotNull(find(ok(get(APPROVALS + "/inbox")), "id", prId));
        assertTrue(ok(get(APPROVALS + "/requisitions/" + prId)).get("canDecide").asBoolean());
        assertEquals(400, call(post(APPROVALS + "/" + prId + "/reject", map())).status(), "catatan wajib saat menolak");
        JsonNode l1 = ok(post(APPROVALS + "/" + prId + "/approve", map("note", "Oke")));
        assertEquals("PendingApproval", l1.get("status").asText());
        assertEquals(2, l1.get("currentLevel").asInt());
        assertEquals(1, notifications(manager, "pr_approval_pending", prId));

        // ── L2 lewat pengganti: manajer cuti, diwakili wakil ──
        asUser("mgr." + u + "@test.local", "ERP_VIEWER");
        assertEquals(400, call(post(APPROVALS + "/delegations", map("toUserId", manager, "startDate", day(0), "endDate", day(3)))).status());
        ok(post(APPROVALS + "/delegations", map("toUserId", deputy, "startDate", day(0), "endDate", day(3), "reason", "Cuti")));
        asUser("wakil." + u + "@test.local", "ERP_VIEWER");
        assertNotNull(find(ok(get(APPROVALS + "/inbox")), "id", prId));
        JsonNode l2 = ok(post(APPROVALS + "/" + prId + "/approve", map()));
        assertEquals("Approved", l2.get("status").asText());
        JsonNode step2 = find(l2.get("steps"), "levelNo", "2");
        assertEquals(deputy, step2.get("decidedById").asText());
        assertEquals(manager, step2.get("onBehalfOfId").asText());
        assertEquals(1, notifications(requester, "pr_approved", prId));

        // ── PO langsung 40 pcs bearing ke pemasok A ──
        asUser("req." + u + "@test.local", "ERP_PRODUCTION");
        JsonNode items = ok(get(PR + "/" + prId)).get("items");
        String bearingLine = items.get(0).get("id").asText();
        String serviceLine = items.get(1).get("id").asText();
        Result over = call(post(PR + "/" + prId + "/purchase-orders", map("partyId", supA, "date", day(0),
                "lines", List.of(map("requisitionItemId", bearingLine, "quantity", 101)))));
        assertEquals(400, over.status());
        assertTrue(over.error().contains("melebihi sisa"), over.error());
        JsonNode po1 = ok(post(PR + "/" + prId + "/purchase-orders", map("partyId", supA, "date", day(0),
                "lines", List.of(map("requisitionItemId", bearingLine, "quantity", 40, "rate", 95_000, "taxPct", 11)))));
        assertEquals("Draft", po1.get("status").asText());
        String po1Id = po1.get("purchaseOrderId").asText();
        assertEquals(supA, jdbc.queryForObject("SELECT party_id FROM purchase_orders WHERE id = ?", String.class, po1Id));
        assertEquals(wh, jdbc.queryForObject("SELECT warehouse_id FROM purchase_orders WHERE id = ?", String.class, po1Id), "gudang dari SPP");
        JsonNode afterPo = ok(get(PR + "/" + prId));
        assertNum("40", afterPo.get("items").get(0).get("orderedQty"));
        assertNum("60", afterPo.get("items").get(0).get("remainingQty"));
        assertEquals("Partial", afterPo.get("fulfillment").asText());
        assertEquals(1, afterPo.get("purchaseOrders").size());

        // ── RFQ sisa (60 pcs + jasa) ke A & B ──
        JsonNode rfq = ok(post(RFQ, map("requisitionId", prId, "date", day(0), "dueDate", day(5), "supplierIds", List.of(supA, supB))));
        String rfqId = rfq.get("id").asText();
        assertTrue(rfq.get("rfqNumber").asText().startsWith("RFQ-"));
        assertEquals(2, rfq.get("items").size());
        assertNum("60", rfq.get("items").get(0).get("quantity"));
        String rfqBearing = rfq.get("items").get(0).get("id").asText();
        String rfqService = rfq.get("items").get(1).get("id").asText();
        String sA = find(rfq.get("suppliers"), "partyId", supA).get("id").asText();
        String sB = find(rfq.get("suppliers"), "partyId", supB).get("id").asText();
        ok(put(RFQ + "/" + rfqId + "/suppliers/" + sA, map("quoteRef", "QA-1", "leadDays", 7, "paymentTermDays", 30,
                "prices", List.of(map("rfqItemId", rfqBearing, "unitPrice", 98_000, "taxPct", 11),
                        map("rfqItemId", rfqService, "unitPrice", 1_900_000)))));
        JsonNode quoted = ok(put(RFQ + "/" + rfqId + "/suppliers/" + sB, map("quoteRef", "QB-7", "leadDays", 3,
                "prices", List.of(map("rfqItemId", rfqBearing, "unitPrice", 92_000, "taxPct", 11)))));
        assertEquals(sB, find(quoted.get("items"), "id", rfqBearing).get("lowestSupplierId").asText());
        assertEquals(sA, find(quoted.get("items"), "id", rfqService).get("lowestSupplierId").asText());
        Result badAward = call(put(RFQ + "/" + rfqId + "/award", map("awards", List.of(map("rfqItemId", rfqService, "rfqSupplierId", sB)))));
        assertEquals(400, badAward.status(), "B tidak menawar jasa");
        JsonNode awarded = ok(put(RFQ + "/" + rfqId + "/award", map("auto", true)));
        assertEquals(sB, find(awarded.get("items"), "id", rfqBearing).get("awardedSupplierId").asText());

        JsonNode gen = ok(post(RFQ + "/" + rfqId + "/purchase-orders", map("date", day(0))));
        assertEquals("Awarded", gen.get("status").asText());
        assertEquals(2, gen.get("createdPurchaseOrders").size());
        String poB = find(gen.get("items"), "id", rfqBearing).get("purchaseOrderId").asText();
        assertEquals(supB, jdbc.queryForObject("SELECT party_id FROM purchase_orders WHERE id = ?", String.class, poB));
        assertNum("92000", jdbc.queryForObject("SELECT estimated_rate FROM purchase_order_items WHERE purchase_order_id = ?", BigDecimal.class, poB));
        assertEquals(30, jdbc.queryForObject("SELECT payment_term_days FROM purchase_orders WHERE id = (SELECT purchase_order_id FROM rfq_items WHERE id = ?)",
                Integer.class, rfqService), "termin dari penawaran pemenang");

        JsonNode full = ok(get(PR + "/" + prId));
        assertEquals("Full", full.get("fulfillment").asText());
        assertEquals(3, full.get("purchaseOrders").size());
        Result cancelOrdered = call(post(PR + "/" + prId + "/cancel", map()));
        assertEquals(400, cancelOrdered.status());

        // PO draf dihapus → kuantitasnya kembali menjadi sisa SPP.
        asAdmin();
        ok(delete("/api/erp/purchase-orders/" + po1Id));
        asUser("req." + u + "@test.local", "ERP_PRODUCTION");
        JsonNode afterCancel = ok(get(PR + "/" + prId));
        assertNum("40", afterCancel.get("items").get(0).get("remainingQty"));
        assertEquals("Partial", afterCancel.get("fulfillment").asText());
        JsonNode closed = ok(post(PR + "/" + prId + "/close", map("note", "Sisa tidak dibutuhkan")));
        assertEquals("Closed", closed.get("status").asText());
        assertEquals(400, call(post(PR + "/" + prId + "/purchase-orders", map("partyId", supA, "date", day(0),
                "lines", List.of(map("requisitionItemId", bearingLine, "quantity", 1))))).status());
    }

    @Test
    void revise_resubmit_reject_and_matrix_rules() throws Exception {
        String u = uid();
        login("req2." + u + "@test.local", "ERP_PRODUCTION");
        String supervisor = login("kabag2." + u + "@test.local", "ERP_VIEWER");
        String manager = login("mgr2." + u + "@test.local", "ERP_VIEWER");
        String[] pos = setupMatrix(u, supervisor, manager);

        // Batas nilai tidak boleh turun saat level naik; jabatan nonaktif yang dipakai ditolak.
        assertEquals(400, call(put(MATRIX + "/levels", map("levels", List.of(map("levelNo", 1, "positionId", pos[0], "minAmount", 5_000_000),
                map("levelNo", 2, "positionId", pos[1], "minAmount", 1_000))))).status());
        assertEquals(400, call(put(MATRIX + "/positions/" + pos[1], map("code", "MGR-" + u, "name", "Manajer", "isActive", false))).status());

        // SPP kecil (≤ 10 jt) cukup L1.
        asUser("req2." + u + "@test.local", "ERP_PRODUCTION");
        JsonNode pr = ok(post(PR, map("date", day(0), "items", List.of(map("itemName", "Sarung tangan", "quantity", 10, "unit", "psg",
                "estimatedRate", 25_000)))));
        String prId = pr.get("id").asText();
        assertEquals("Draft", pr.get("status").asText());
        JsonNode submitted = ok(post(PR + "/" + prId + "/submit", map()));
        assertEquals(1, submitted.get("steps").size());
        assertEquals(400, call(put(PR + "/" + prId, map("date", day(0), "items", List.of(map("itemName", "X", "quantity", 1, "unit", "pcs"))))).status());

        asUser("kabag2." + u + "@test.local", "ERP_VIEWER");
        JsonNode revised = ok(post(APPROVALS + "/" + prId + "/revise", map("note", "Tambah ukuran")));
        assertEquals("Draft", revised.get("status").asText());
        assertEquals("Revision", find(revised.get("steps"), "round", "1").get("status").asText());

        asUser("req2." + u + "@test.local", "ERP_PRODUCTION");
        ok(put(PR + "/" + prId, map("date", day(0), "items", List.of(map("itemName", "Sarung tangan ukuran L", "quantity", 12, "unit", "psg",
                "estimatedRate", 25_000)))));
        JsonNode resubmitted = ok(post(PR + "/" + prId + "/submit", map()));
        assertEquals(2, resubmitted.get("approvalRound").asInt());
        assertEquals("Pending", find(resubmitted.get("steps"), "round", "2").get("status").asText());

        asUser("kabag2." + u + "@test.local", "ERP_VIEWER");
        JsonNode rejected = ok(post(APPROVALS + "/" + prId + "/reject", map("note", "Stok gudang masih ada")));
        assertEquals("Rejected", rejected.get("status").asText());
        assertEquals(400, call(post(APPROVALS + "/" + prId + "/approve", map())).status());

        // Level tanpa pemegang selain pengaju → SPP tidak bisa diajukan.
        asAdmin();
        ok(put(MATRIX + "/positions/" + pos[0] + "/members", map("userIds", List.of())));
        asUser("req2." + u + "@test.local", "ERP_PRODUCTION");
        JsonNode pr2 = ok(post(PR, map("date", day(0), "items", List.of(map("itemName", "Oli", "quantity", 1, "unit", "drum", "estimatedRate", 1)))));
        Result noApprover = call(post(PR + "/" + pr2.get("id").asText() + "/submit", map()));
        assertEquals(400, noApprover.status());
        assertTrue(noApprover.error().contains("belum punya pemegang jabatan"), noApprover.error());
        assertEquals("Cancelled", ok(post(PR + "/" + pr2.get("id").asText() + "/cancel", map("note", "Batal"))).get("status").asText());

        // Tanpa matriks: SPP langsung disetujui.
        asAdmin();
        ok(put(MATRIX + "/levels", map("levels", List.of())));
        JsonNode auto = ok(post(PR + "?submit=true", map("date", day(0), "items", List.of(map("itemName", "Kertas", "quantity", 5, "unit", "rim",
                "estimatedRate", 50_000)))));
        assertEquals("Approved", auto.get("status").asText());

        // RBAC: viewer tidak bisa membuat SPP atau mengubah matriks, tapi boleh melihat.
        asUser("kabag2." + u + "@test.local", "ERP_VIEWER");
        assertEquals(403, call(post(PR, map("date", day(0)))).status());
        assertEquals(403, call(put(MATRIX + "/levels", map("levels", List.of()))).status());
        assertEquals(200, call(get(MATRIX + "/levels")).status());
        assertEquals(200, call(get(PR)).status());
    }
}
