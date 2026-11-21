package id.neravoxa.erp.fulfillment;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Grup diskon, rebate, dan komisi penjualan: grup pelanggan/barang (anggota pindah grup), aturan diskon paling spesifik
 * digabung dengan diskon daftar harga (bertingkat/dijumlah), rebate retro & progresif per pelanggan/grup → kredit
 * pelanggan (batal, kelebihan, kunci perjanjian), komisi per baris invoice (aturan khusus sales, tarif terkunci, koreksi
 * invoice batal, dasar lunas, batal perhitungan), sales di invoice & Sales Order, serta hak akses.
 */
class SalesIncentiveFlowTest extends FulfillmentTestSupport {

    static final String SP = "/api/erp/sales-pricing";
    static final String SI = "/api/erp/sales-incentives";

    private String serviceItem(String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO service_items (id, code, name, unit, default_rate, account_id, is_active, created_at, updated_at) "
                + "VALUES (?, ?, ?, 'jasa', 0, ?, true, now(), now())", id, uniq("SVC"), name, accountId("4.2"));
        return id;
    }

    private String supplier(String name) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO parties (id, name, party_type, is_active, created_at, updated_at) VALUES (?, ?, 'Supplier', true, now(), now())", id, name);
        return id;
    }

    private static Map<String, Object> line(String serviceItemId, String name, int qty, long rate) {
        return map("itemName", name, "itemType", "service", "serviceItemId", serviceItemId, "quantity", qty, "unit", "jasa", "rate", rate, "taxPct", 0);
    }

    @SafeVarargs
    private String invoice(String partyId, long potongan, Map<String, Object>... lines) throws Exception {
        return ok(post(INVOICES, map("date", today(), "partyId", partyId, "potongan", potongan, "items", List.of(lines)))).get("id").asText();
    }

    private String journalParty(String entryNumber, String accountNumber, String side) {
        return jdbc.queryForObject("SELECT ji.party_id FROM journal_entry_accounts ji JOIN journal_entries j ON j.id = ji.journal_entry_id "
                + "JOIN accounts a ON a.id = ji.account_id WHERE j.entry_number = ? AND a.account_number = ? AND ji." + side + " > 0 LIMIT 1",
                String.class, entryNumber, accountNumber);
    }

    private static Map<String, Object> copy(Map<String, Object> m, Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>(m);
        for (int i = 0; i + 1 < kv.length; i += 2) {
            out.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return out;
    }

    @Test
    void discount_groups_and_rules_pick_most_specific_and_combine_with_price_list() throws Exception {
        adminUserId();
        String a = customer(uniq("Dist A"));
        String c = customer(uniq("Dist C"));
        String b = customer(uniq("Retail B"));
        String item1 = item(uniq("Urea"), "1000", "0");
        String item2 = item(uniq("NPK"), "1000", "0");

        // ── Grup pelanggan & grup barang ──
        assertEquals("Kode grup pelanggan wajib diisi.", call(post(SP + "/customer-groups", map("name", "X"))).error());
        assertEquals("Anggota grup pelanggan harus pelanggan, bukan pemasok.",
                call(post(SP + "/customer-groups", map("code", uniq("X"), "name", "X", "memberIds", List.of(supplier(uniq("Pemasok")))))).error());
        String dist = uniq("DIST");
        JsonNode g = ok(post(SP + "/customer-groups", map("code", dist, "name", "Distributor", "memberIds", List.of(a, c))));
        String distId = g.get("id").asText();
        assertEquals(2, g.get("memberCount").asInt());
        assertEquals(2, g.get("members").size());
        assertTrue(call(post(SP + "/customer-groups", map("code", dist.toLowerCase(), "name", "Ganda"))).error().contains("sudah dipakai"));

        assertEquals("Anggota 2: barang/jasa yang sama sudah ada di daftar.", call(post(SP + "/item-groups", map("code", uniq("X"), "name", "X",
                "members", List.of(map("inventoryItemId", item1), map("inventoryItemId", item1))))).error());
        String pupuk = uniq("PUPUK");
        JsonNode ig = ok(post(SP + "/item-groups", map("code", pupuk, "name", "Pupuk", "members",
                List.of(map("inventoryItemId", item1), map("inventoryItemId", item2)))));
        String pupukId = ig.get("id").asText();
        assertEquals(2, ig.get("members").size());

        // ── Validasi aturan diskon ──
        assertEquals("Diskon harus lebih dari 0 dan paling besar 100 persen.",
                call(post(SP + "/discount-rules", map("code", uniq("R"), "name", "R", "discountPct", 0))).error());
        assertEquals("Pilih pelanggan atau grup pelanggan, tidak keduanya.", call(post(SP + "/discount-rules", map("code", uniq("R"), "name", "R",
                "discountPct", 1, "partyId", a, "customerGroupId", distId))).error());
        assertEquals("Pilih satu cakupan barang: barang, jasa, atau grup barang.", call(post(SP + "/discount-rules", map("code", uniq("R"), "name", "R",
                "discountPct", 1, "itemGroupId", pupukId, "inventoryItemId", item1))).error());

        // ── Distributor × Pupuk 3%: berlaku walau barang tidak ada di daftar harga (harga tetap dari form) ──
        Map<String, Object> r1Body = map("code", uniq("DIST-PUPUK"), "name", "Distributor pupuk", "customerGroupId", distId, "itemGroupId", pupukId,
                "discountPct", 3);
        String r1 = ok(post(SP + "/discount-rules", r1Body)).get("id").asText();
        JsonNode p = ok(get(SP + "/price?partyId=" + c + "&inventoryItemId=" + item2 + "&quantity=10"));
        assertTrue(p.get("found").asBoolean());
        assertTrue(p.get("rate").isNull());
        assertAmount("3", p.get("discount"));
        assertAmount("3", p.get("ruleDiscount"));
        assertFalse(ok(get(SP + "/price?partyId=" + b + "&inventoryItemId=" + item2 + "&quantity=10")).get("found").asBoolean());

        // ── Pelanggan A × semua barang 2% mengalahkan grup × grup (sama spesifik, pelanggan lebih dulu) ──
        String r2Code = uniq("A-ALL");
        ok(post(SP + "/discount-rules", map("code", r2Code, "name", "Khusus A", "partyId", a, "discountPct", 2)));
        String plId = ok(post(SP + "/price-lists", map("code", uniq("PL-A"), "name", "Harga A", "items",
                List.of(map("inventoryItemId", item1, "minQty", 0, "price", 10000, "discountPct", 5))))).get("id").asText();
        ok(put(SP + "/customers/" + a, map("priceListId", plId)));
        p = ok(get(SP + "/price?partyId=" + a + "&inventoryItemId=" + item1 + "&quantity=10"));
        assertAmount("10000", p.get("rate"));
        assertAmount("5", p.get("listDiscount"));
        assertEquals(r2Code, p.get("ruleCode").asText());
        assertEquals("Cascade", p.get("discountMode").asText());
        assertAmount("6.9", p.get("discount")); // bertingkat: 100 − 95 × 98 / 100

        // ── A × Urea 4% mulai 100 kg: paling spesifik bila kuantitas tercapai ──
        String r3Code = uniq("A-UREA");
        ok(post(SP + "/discount-rules", map("code", r3Code, "name", "A urea volume", "partyId", a, "inventoryItemId", item1, "minQty", 100,
                "discountPct", 4)));
        assertEquals(r2Code, ok(get(SP + "/price?partyId=" + a + "&inventoryItemId=" + item1 + "&quantity=99")).get("ruleCode").asText());
        p = ok(get(SP + "/price?partyId=" + a + "&inventoryItemId=" + item1 + "&quantity=100"));
        assertEquals(r3Code, p.get("ruleCode").asText());
        assertAmount("8.8", p.get("discount")); // 100 − 95 × 96 / 100

        // ── Cara gabung dijumlah ──
        assertEquals(400, call(put(SP + "/incentive-settings", map("discountMode", "Kadang"))).status());
        ok(put(SP + "/incentive-settings", map("discountMode", "Additive")));
        assertAmount("9", ok(get(SP + "/price?partyId=" + a + "&inventoryItemId=" + item1 + "&quantity=100")).get("discount"));
        ok(put(SP + "/incentive-settings", map("discountMode", "Cascade")));

        // ── Grup nonaktif & aturan kedaluwarsa diabaikan; tanggal dokumen di dalam masa berlaku tetap kena ──
        ok(put(SP + "/customer-groups/" + distId, map("code", dist, "name", "Distributor", "isActive", false)));
        assertFalse(ok(get(SP + "/price?partyId=" + c + "&inventoryItemId=" + item2)).get("found").asBoolean());
        ok(put(SP + "/customer-groups/" + distId, map("code", dist, "name", "Distributor", "isActive", true)));
        assertEquals(2, ok(get(SP + "/customer-groups/" + distId)).get("memberCount").asInt());
        ok(put(SP + "/discount-rules/" + r1, copy(r1Body, "validFrom", "2020-01-01", "validTo", "2020-12-31")));
        assertFalse(ok(get(SP + "/price?partyId=" + c + "&inventoryItemId=" + item2)).get("found").asBoolean());
        assertTrue(ok(get(SP + "/price?partyId=" + c + "&inventoryItemId=" + item2 + "&date=2020-06-01")).get("found").asBoolean());

        JsonNode rules = ok(get(SP + "/discount-rules?customerGroupId=" + distId));
        assertEquals(1, rules.get("total").asInt());
        assertEquals("Expired", rules.get("data").get(0).get("status").asText());
        assertEquals(dist, rules.get("data").get(0).get("customerGroupCode").asText());
        assertEquals(pupuk, rules.get("data").get(0).get("itemGroupCode").asText());
        assertTrue(call(delete(SP + "/customer-groups/" + distId)).error().contains("masih dipakai 1 aturan diskon"));
        assertTrue(call(delete(SP + "/item-groups/" + pupukId)).error().contains("masih dipakai 1 aturan diskon"));

        // ── Anggota pindah grup; grup & sales bawaan lewat syarat pelanggan ──
        String key = ok(post(SP + "/customer-groups", map("code", uniq("KEY"), "name", "Key account", "memberIds", List.of(c)))).get("id").asText();
        assertEquals(1, ok(get(SP + "/customer-groups/" + distId)).get("memberCount").asInt());
        assertEquals("Kode sales wajib diisi.", call(post(SP + "/salespeople", map("name", "X"))).error());
        String spId = ok(post(SP + "/salespeople", map("code", uniq("S"), "name", "Budi"))).get("id").asText();
        JsonNode terms = ok(put(SP + "/customers/" + b, map("customerGroupId", key, "salespersonId", spId)));
        assertEquals(key, terms.get("customerGroupId").asText());
        assertEquals("Budi", terms.get("salespersonName").asText());
        assertEquals(2, ok(get(SP + "/customers?customerGroupId=" + key)).get("total").asInt());
        assertEquals(1, ok(get(SP + "/salespeople/" + spId)).get("customerCount").asInt());

        // ── Hak akses: viewer boleh membaca, tidak boleh mengubah ──
        asUser("viewer.diskon@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(SP + "/discount-rules")).status());
        assertEquals(403, call(post(SP + "/discount-rules", map("code", uniq("V"), "name", "V", "discountPct", 1))).status());
        assertEquals(403, call(post(SP + "/customer-groups", map("code", uniq("V"), "name", "V"))).status());
    }

    @Test
    void rebate_agreements_settle_to_customer_credit_retro_progressive_and_cancel() throws Exception {
        adminUserId();
        String x = customer(uniq("Cust Rebate"));
        String s1 = serviceItem(uniq("Jasa Giling"));
        String s2 = serviceItem(uniq("Jasa Angkut"));
        String grp = ok(post(SP + "/item-groups", map("code", uniq("GIL"), "name", "Giling", "members", List.of(map("serviceItemId", s1)))))
                .get("id").asText();
        LocalDate today = LocalDate.parse(today());
        String from = today.minusDays(10).toString();
        String to = today.plusDays(200).toString();
        List<Map<String, Object>> tiers = List.of(map("threshold", 0, "ratePct", 1), map("threshold", 10000000, "ratePct", 2));

        // ── Validasi ──
        Map<String, Object> base = map("code", uniq("RB"), "name", "Rebate giling", "partyId", x, "itemGroupId", grp, "basis", "Value",
                "method", "Retro", "validFrom", from, "validTo", to);
        assertEquals("Isi minimal satu tingkat rebate.", call(post(SI + "/rebates", base)).error());
        assertEquals("Pilih pelanggan atau grup pelanggan.", call(post(SI + "/rebates", copy(base, "partyId", null, "tiers", tiers))).error());
        assertEquals("Dasar kuantitas butuh cakupan barang, jasa, atau grup barang dengan satuan yang sebanding.",
                call(post(SI + "/rebates", copy(base, "itemGroupId", null, "basis", "Quantity", "tiers", tiers))).error());
        assertEquals("Tingkat 2: tarif rebate harus lebih dari 0 dan paling besar 100 persen.", call(post(SI + "/rebates", copy(base, "tiers",
                List.of(map("threshold", 0, "ratePct", 1), map("threshold", 5, "ratePct", 0))))).error());
        assertEquals("Masa berlaku perjanjian rebate wajib diisi.", call(post(SI + "/rebates", copy(base, "validTo", null, "tiers", tiers))).error());

        base.put("tiers", tiers);
        JsonNode ag = ok(post(SI + "/rebates", base));
        String agId = ag.get("id").asText();
        assertEquals(2, ag.get("tiers").size());
        assertEquals("Active", ag.get("status").asText());

        // ── Invoice 1: Giling 6 jt (dalam cakupan) + Angkut 1 jt (di luar cakupan) → tingkat 1% ──
        invoice(x, 0, line(s1, "Giling", 1, 6_000_000), line(s2, "Angkut", 1, 1_000_000));
        JsonNode st = ok(get(SI + "/rebates/" + agId + "/statement"));
        JsonNode l = st.get("lines").get(0);
        assertAmount("6000000", l.get("basisValue"));
        assertAmount("1", l.get("ratePct"));
        assertAmount("60000", l.get("earned"));
        assertAmount("60000", l.get("due"));
        assertAmount("10000000", l.get("nextThreshold"));
        assertAmount("4000000", l.get("toNextTier"));

        assertEquals("Tanggal penyelesaian tidak boleh melewati hari ini.",
                call(post(SI + "/rebates/" + agId + "/settle", map("date", today.plusDays(1).toString()))).error());
        assertEquals("Tanggal penyelesaian lebih awal dari masa berlaku perjanjian.",
                call(post(SI + "/rebates/" + agId + "/settle", map("date", today.minusDays(20).toString()))).error());

        BigDecimal depositBefore = partyColumn(x, "customer_deposit_balance");
        BigDecimal rebateBefore = balance("4.5");
        BigDecimal liabilityBefore = balance("2.1.2");
        JsonNode set1 = ok(post(SI + "/rebates/" + agId + "/settle", map("date", today(), "notes", "Rebate berjalan")));
        String set1Id = set1.get("id").asText();
        String no1 = set1.get("settlementNumber").asText();
        assertTrue(no1.startsWith("RBT-"), no1);
        assertAmount("60000", set1.get("totalAmount"));
        assertAmount("60000", assertBalancedJournal("JV-" + no1, "Submitted"));
        assertAmount("-60000", balance("4.5").subtract(rebateBefore));
        assertAmount("60000", balance("2.1.2").subtract(liabilityBefore));
        assertEquals(x, journalParty("JV-" + no1, "2.1.2", "credit"));
        assertAmount("60000", partyColumn(x, "customer_deposit_balance").subtract(depositBefore));
        String dep1 = set1.get("lines").get(0).get("depositPaymentId").asText();
        Map<String, Object> pay = jdbc.queryForMap("SELECT payment_type, reference_number, status FROM payments WHERE id = ?", dep1);
        assertEquals("CustomerDeposit", pay.get("payment_type"));
        assertEquals(no1, pay.get("reference_number"));

        // ── Invoice 2: 5 jt dengan potongan 500 rb → DPP 4,5 jt; kumulatif 10,5 jt → retro 2% = 210.000 ──
        String inv2 = invoice(x, 500_000, line(s1, "Giling", 1, 5_000_000));
        l = ok(get(SI + "/rebates/" + agId + "/statement")).get("lines").get(0);
        assertAmount("10500000", l.get("basisValue"));
        assertAmount("2", l.get("ratePct"));
        assertAmount("210000", l.get("earned"));
        assertAmount("60000", l.get("previouslySettled"));
        assertAmount("150000", l.get("due"));
        assertTrue(l.get("nextThreshold").isNull());
        JsonNode set2 = ok(post(SI + "/rebates/" + agId + "/settle", map("date", today())));
        String set2Id = set2.get("id").asText();
        String no2 = set2.get("settlementNumber").asText();
        assertAmount("150000", set2.get("totalAmount"));

        // ── Setelah ada penyelesaian: syarat inti terkunci, perjanjian tidak bisa dihapus ──
        assertTrue(call(put(SI + "/rebates/" + agId, copy(base, "method", "Progressive"))).error().contains("tidak bisa diubah"));
        assertEquals("Perjanjian sudah punya penyelesaian rebate. Nonaktifkan saja.", call(delete(SI + "/rebates/" + agId)).error());
        ok(put(SI + "/rebates/" + agId, copy(base, "validTo", today.plusDays(300).toString())));

        // ── Invoice 2 dibatalkan → kelebihan rebate ditampilkan, tidak ada yang perlu diselesaikan ──
        ok(post(INVOICES + "/" + inv2 + "/cancel", map()));
        l = ok(get(SI + "/rebates/" + agId + "/statement")).get("lines").get(0);
        assertAmount("60000", l.get("earned"));
        assertAmount("150000", l.get("overSettled"));
        assertAmount("0", l.get("due"));
        assertEquals("Tidak ada rebate yang perlu diselesaikan s.d. tanggal ini.", call(post(SI + "/rebates/" + agId + "/settle", map("date", today()))).error());

        // ── Batal penyelesaian kedua (kredit belum dipakai): jurnal & kredit pelanggan dibalik ──
        assertEquals("Alasan pembatalan wajib diisi.", call(post(SI + "/rebate-settlements/" + set2Id + "/cancel", map())).error());
        JsonNode c2 = ok(post(SI + "/rebate-settlements/" + set2Id + "/cancel", map("reason", "Invoice dibatalkan")));
        assertEquals("Cancelled", c2.get("status").asText());
        assertEquals("Invoice dibatalkan", c2.get("cancelReason").asText());
        assertBalancedJournal("JV-" + no2, "Cancelled");
        assertEquals("Cancelled", jdbc.queryForObject("SELECT status FROM payments WHERE id = ?", String.class,
                c2.get("lines").get(0).get("depositPaymentId").asText()));
        assertAmount("60000", partyColumn(x, "customer_deposit_balance").subtract(depositBefore));
        assertEquals("Penyelesaian rebate sudah dibatalkan.", call(post(SI + "/rebate-settlements/" + set2Id + "/cancel", map("reason", "x"))).error());
        l = ok(get(SI + "/rebates/" + agId + "/statement")).get("lines").get(0);
        assertAmount("0", l.get("overSettled"));

        // ── Kredit rebate dipakai di invoice → pembatalan penyelesaian ditolak ──
        String inv3 = invoice(x, 0, line(s2, "Angkut", 1, 100_000));
        ok(post("/api/erp/customer-deposits/apply", map("depositPaymentId", dep1, "salesInvoiceId", inv3, "amount", 50_000)));
        assertTrue(call(post(SI + "/rebate-settlements/" + set1Id + "/cancel", map("reason", "x"))).error().contains("sudah dipakai di invoice"));
        assertAmount("50000", ok(get(SI + "/rebate-settlements/" + set1Id)).get("lines").get(0).get("applied"));

        // ── Grup pelanggan, progresif: tiap anggota dihitung sendiri ──
        String y = customer(uniq("Cust Y"));
        String z = customer(uniq("Cust Z"));
        String cg = ok(post(SP + "/customer-groups", map("code", uniq("MITRA"), "name", "Mitra", "memberIds", List.of(y, z)))).get("id").asText();
        String agG = ok(post(SI + "/rebates", map("code", uniq("RBG"), "name", "Rebate mitra", "customerGroupId", cg, "serviceItemId", s2,
                "basis", "Value", "method", "Progressive", "validFrom", from, "validTo", to,
                "tiers", List.of(map("threshold", 0, "ratePct", 1), map("threshold", 1_000_000, "ratePct", 3))))).get("id").asText();
        invoice(y, 0, line(s2, "Angkut", 1, 3_000_000));
        invoice(z, 0, line(s2, "Angkut", 1, 500_000));
        st = ok(get(SI + "/rebates/" + agG + "/statement"));
        assertEquals(2, st.get("lines").size());
        assertEquals(y, st.get("lines").get(0).get("partyId").asText());
        assertAmount("70000", st.get("lines").get(0).get("earned")); // 1 jt × 1% + 2 jt × 3%
        assertAmount("2.3333", st.get("lines").get(0).get("ratePct"));
        assertAmount("5000", st.get("lines").get(1).get("earned"));
        assertAmount("75000", st.get("totals").get("due"));
        JsonNode setG = ok(post(SI + "/rebates/" + agG + "/settle", map("date", today())));
        assertEquals(2, setG.get("lines").size());
        assertAmount("75000", setG.get("totalAmount"));
        assertAmount("75000", assertBalancedJournal("JV-" + setG.get("settlementNumber").asText(), "Submitted"));

        JsonNode list = ok(get(SI + "/rebates?customerGroupId=" + cg));
        assertEquals(1, list.get("total").asInt());
        assertAmount("75000", list.get("data").get(0).get("settledTotal"));
        assertEquals(2, list.get("data").get(0).get("memberCount").asInt());
        assertEquals(1, ok(get(SI + "/rebate-settlements?partyId=" + y)).get("total").asInt());
        assertEquals(2, ok(get(SI + "/rebate-settlements?agreementId=" + agId)).get("total").asInt());
        assertTrue(call(delete(SP + "/customer-groups/" + cg)).error().contains("1 perjanjian rebate"));

        // ── Hak akses: posting butuh kapabilitas; viewer hanya membaca ──
        asUser("akuntan.rebate@test.local", "ERP_ACCOUNTANT");
        assertEquals(200, call(get(SI + "/rebates/" + agG + "/statement")).status());
        assertEquals(403, call(post(SI + "/rebates/" + agG + "/settle", map("date", today()))).status());
        assertEquals(403, call(post(SI + "/rebate-settlements/" + set1Id + "/cancel", map("reason", "x"))).status());
        asUser("viewer.rebate@test.local", "ERP_VIEWER");
        assertEquals(200, call(get(SI + "/rebates")).status());
        assertEquals(403, call(post(SI + "/rebates", copy(base, "code", uniq("V")))).status());
    }

    @Test
    void commission_runs_lock_rates_adjust_for_cancelled_invoices_and_respect_basis() throws Exception {
        adminUserId();
        ok(put(SP + "/incentive-settings", map("commissionBasis", "Invoiced", "discountMode", "Cascade")));
        JsonNode settings = ok(get(SP + "/incentive-settings"));
        assertEquals("6.2", settings.get("commissionExpenseAccountNumber").asText());
        assertEquals("2.2.8", settings.get("commissionPayableAccountNumber").asText());
        assertEquals("4.5", settings.get("rebateAccountNumber").asText());
        assertTrue(settings.get("canPost").asBoolean());
        assertEquals("Akun beban komisi harus akun beban.",
                call(put(SP + "/incentive-settings", map("commissionExpenseAccountId", accountId("2.2.8")))).error());

        String agent = supplier(uniq("Agen Andi"));
        String andiCode = uniq("AND");
        String andi = ok(post(SP + "/salespeople", map("code", andiCode, "name", "Andi", "partyId", agent))).get("id").asText();
        String bayuCode = uniq("BAY");
        String bayu = ok(post(SP + "/salespeople", map("code", bayuCode, "name", "Bayu"))).get("id").asText();
        String k = customer(uniq("Cust Komisi"));
        ok(put(SP + "/customers/" + k, map("salespersonId", andi)));
        String s1 = serviceItem(uniq("Jasa Giling K"));
        String s2 = serviceItem(uniq("Jasa Angkut K"));
        String grp = ok(post(SP + "/item-groups", map("code", uniq("GILK"), "name", "Giling K", "members", List.of(map("serviceItemId", s1)))))
                .get("id").asText();

        // ── Aturan: semua sales 2% untuk pelanggan K; khusus Andi 5% untuk grup Giling ──
        assertEquals("Tarif komisi harus antara 0 dan 100 persen.", call(post(SI + "/commission-rules", map("ratePct", 101))).error());
        ok(post(SI + "/commission-rules", map("partyId", k, "ratePct", 2)));
        Map<String, Object> andiRule = map("salespersonId", andi, "itemGroupId", grp, "ratePct", 5);
        String r5 = ok(post(SI + "/commission-rules", andiRule)).get("id").asText();
        assertEquals(2, ok(get(SI + "/commission-rules?salespersonId=" + andi)).get("total").asInt());

        // ── Invoice 1 (sales dari pelanggan): Giling 1 jt × 5% + Angkut 1 jt × 2% = 70.000 ──
        String i1 = invoice(k, 0, line(s1, "Giling", 1, 1_000_000), line(s2, "Angkut", 1, 1_000_000));
        JsonNode pv = ok(get(SI + "/commission/preview?salespersonId=" + andi));
        assertAmount("70000", pv.get("totals").get("amount"));
        assertEquals(2, pv.get("lines").size());
        assertEquals("New", pv.get("lines").get(0).get("kind").asText());
        assertEquals("Tanggal hitung komisi tidak boleh melewati hari ini.", call(post(SI + "/commission-runs",
                map("date", LocalDate.parse(today()).plusDays(1).toString()))).error());

        BigDecimal expenseBefore = balance("6.2");
        JsonNode run1 = ok(post(SI + "/commission-runs", map("date", today(), "salespersonId", andi)));
        String run1No = run1.get("runNumber").asText();
        assertTrue(run1No.startsWith("KMS-"), run1No);
        assertAmount("70000", run1.get("totalAmount"));
        assertAmount("70000", assertBalancedJournal("JV-" + run1No, "Submitted"));
        assertAmount("70000", balance("6.2").subtract(expenseBefore));
        assertEquals(agent, journalParty("JV-" + run1No, "2.2.8", "credit"));
        assertEquals(1, run1.get("salespeople").size());
        assertEquals(0, ok(get(SI + "/commission/preview?salespersonId=" + andi)).get("lines").size());

        // ── Tarif terkunci: aturan diubah, baris yang sudah dihitung tidak dihitung ulang ──
        ok(put(SI + "/commission-rules/" + r5, copy(andiRule, "ratePct", 10)));
        assertEquals(0, ok(get(SI + "/commission/preview?salespersonId=" + andi)).get("lines").size());

        // ── Sales invoice: sumber pelanggan, terkunci setelah komisi dihitung ──
        JsonNode isp = ok(get(INVOICES + "/" + i1 + "/salesperson"));
        assertEquals(andi, isp.get("salespersonId").asText());
        assertEquals("Customer", isp.get("source").asText());
        assertTrue(isp.get("locked").asBoolean());
        assertAmount("70000", isp.get("commission"));
        assertTrue(call(put(INVOICES + "/" + i1 + "/salesperson", map("salespersonId", bayu))).error().contains("sudah dihitung di " + run1No));

        // ── Invoice 2 diganti ke Bayu: aturan khusus Andi tidak berlaku, pakai 2% ──
        String i2 = invoice(k, 0, line(s1, "Giling", 1, 500_000));
        JsonNode isp2 = ok(put(INVOICES + "/" + i2 + "/salesperson", map("salespersonId", bayu)));
        assertEquals("Invoice", isp2.get("source").asText());
        assertEquals("Tidak ada komisi baru maupun koreksi s.d. tanggal ini.",
                call(post(SI + "/commission-runs", map("date", today(), "salespersonId", andi))).error());
        assertAmount("10000", ok(get(SI + "/commission/preview?salespersonId=" + bayu)).get("totals").get("amount"));
        ok(post(SI + "/commission-runs", map("date", today(), "salespersonId", bayu)));

        // ── Invoice 1 dibatalkan → koreksi −70.000 dengan tarif terkunci; jurnal membalik arah ──
        ok(post(INVOICES + "/" + i1 + "/cancel", map()));
        pv = ok(get(SI + "/commission/preview?salespersonId=" + andi));
        assertAmount("-70000", pv.get("totals").get("amount"));
        assertEquals("Adjustment", pv.get("lines").get(0).get("kind").asText());
        JsonNode adj = ok(post(SI + "/commission-runs", map("date", today(), "salespersonId", andi)));
        String adjNo = adj.get("runNumber").asText();
        assertAmount("-70000", adj.get("totalAmount"));
        assertAmount("70000", assertBalancedJournal("JV-" + adjNo, "Submitted"));
        assertEquals(agent, journalParty("JV-" + adjNo, "2.2.8", "debit"));
        assertAmount("10000", balance("6.2").subtract(expenseBefore)); // 70.000 (Andi) + 10.000 (Bayu) − 70.000 (koreksi)

        // ── Batal perhitungan koreksi → koreksi muncul lagi di pratinjau ──
        String adjId = adj.get("id").asText();
        assertEquals("Alasan pembatalan wajib diisi.", call(post(SI + "/commission-runs/" + adjId + "/cancel", map())).error());
        assertEquals("Cancelled", ok(post(SI + "/commission-runs/" + adjId + "/cancel", map("reason", "Salah tanggal"))).get("status").asText());
        assertBalancedJournal("JV-" + adjNo, "Cancelled");
        assertAmount("-70000", ok(get(SI + "/commission/preview?salespersonId=" + andi)).get("totals").get("amount"));

        // ── Dasar "lunas": invoice yang belum lunas tidak dihitung (koreksi tetap) ──
        ok(put(SP + "/incentive-settings", map("commissionBasis", "Paid")));
        String i3 = invoice(k, 0, line(s2, "Angkut", 1, 300_000));
        pv = ok(get(SI + "/commission/preview?salespersonId=" + andi));
        assertAmount("-70000", pv.get("totals").get("amount"));
        List<String> invoiceIds = new ArrayList<>();
        pv.get("lines").forEach(n -> invoiceIds.add(n.get("invoiceId").asText()));
        assertFalse(invoiceIds.contains(i3));
        ok(put(SP + "/incentive-settings", map("commissionBasis", "Invoiced")));
        assertAmount("-64000", ok(get(SI + "/commission/preview?salespersonId=" + andi)).get("totals").get("amount"));

        JsonNode runs = ok(get(SI + "/commission-runs?salespersonId=" + andi));
        assertEquals(2, runs.get("total").asInt());
        JsonNode detail = ok(get(SI + "/commission-runs/" + run1.get("id").asText()));
        assertEquals(2, detail.get("lines").size());
        assertAmount("70000", detail.get("salespeople").get(0).get("amount"));

        // ── Sales Order: sales bawaan pelanggan, pilihan, dan sales nonaktif ditolak ──
        String item = item(uniq("Beras Komisi"), "5000", "0");
        Map<String, Object> soBody = map("date", today(), "partyId", k, "taxPct", 0, "items", List.of(map("inventoryItemId", item, "itemName", "Beras",
                "quantity", 1, "unit", "kg", "rate", 10000, "discount", 0, "amount", 10000)));
        JsonNode so = ok(post(SO, soBody));
        assertEquals(andi, so.get("salespersonId").asText());
        JsonNode so2 = ok(post(SO, copy(soBody, "salespersonId", bayu)));
        assertEquals("Bayu", ok(get(SO + "/" + so2.get("id").asText())).get("salespersonName").asText());
        ok(put(SP + "/salespeople/" + bayu, map("code", bayuCode, "name", "Bayu", "isActive", false)));
        assertEquals("Sales nonaktif; pilih sales yang aktif.", call(post(SO, copy(soBody, "salespersonId", bayu))).error());
        assertTrue(call(delete(SP + "/salespeople/" + andi)).error().contains("Nonaktifkan saja"));

        // ── Hak akses: posting & pengaturan akun butuh kapabilitas; cara gabung diskon cukup izin Sales Order ──
        asUser("akuntan.komisi@test.local", "ERP_ACCOUNTANT");
        assertEquals(200, call(get(SI + "/commission/preview?salespersonId=" + andi)).status());
        assertEquals(403, call(post(SI + "/commission-runs", map("date", today()))).status());
        assertEquals(403, call(put(SP + "/incentive-settings", map("commissionBasis", "Paid"))).status());
        assertEquals(200, call(put(SP + "/incentive-settings", map("discountMode", "Cascade"))).status());
        assertFalse(ok(get(SP + "/incentive-settings")).get("canPost").asBoolean());
    }
}
