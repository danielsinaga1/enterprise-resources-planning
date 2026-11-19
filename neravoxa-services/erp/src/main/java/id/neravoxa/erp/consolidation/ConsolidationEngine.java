package id.neravoxa.erp.consolidation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Mesin lembar kerja konsolidasi — murni (tanpa DB), dipanggil {@link ErpConsolidationWorksheetService}.
 *
 * <pre>
 *   Kolom entitas : neraca saldo per kunci baris (id akun grup atau baris khusus "@...") dalam Rupiah, debit positif.
 *                   Entitas anak valas dijabarkan: aset & liabilitas kurs penutup, ekuitas kurs historis (bawaan kurs
 *                   penutup), laba rugi kurs rata-rata; selisihnya ke @CTA (selisih kurs penjabaran). Metode Proportional
 *                   mengalikan seluruh baris dengan % kepemilikan.
 *   Eliminasi     : (1) antar perusahaan per pasangan entitas — semua saldo/transaksi bertanda lawan entitas dibalik;
 *                   sisa yang tidak saling hapus ke @IC_DIFF_BS (neraca) / @IC_DIFF_PL (laba rugi), tanpa efek laba.
 *                   (2) investasi — ekuitas entitas anak dihapus, akun investasi induk dikredit sebesar biaya investasi,
 *                   goodwill = biaya − kepemilikan × ekuitas saat akuisisi (negatif → laba ditahan), bagian KNP atas
 *                   ekuitas → @NCI, bagian induk atas perubahan ekuitas pasca-akuisisi → laba ditahan, bagian KNP atas
 *                   selisih penjabaran → @NCI. (3) bagian laba KNP → @NCI_PROFIT (atribusi di bawah laba bersih).
 *   Penyesuaian   : jurnal manual konsolidasi (seimbang).
 *   Konsolidasi   : jumlah semua kolom; neraca seimbang karena setiap kontribusi seimbang.
 * </pre>
 */
final class ConsolidationEngine {

    static final String GOODWILL = "@GOODWILL";
    static final String NCI = "@NCI";
    static final String CTA = "@CTA";
    static final String NCI_PROFIT = "@NCI_PROFIT";
    static final String IC_DIFF_BS = "@IC_DIFF_BS";
    static final String IC_DIFF_PL = "@IC_DIFF_PL";
    static final String UNMAPPED = "@UNMAPPED";
    static final String PROFIT = "@PROFIT";

    static final List<String> SECTIONS = List.of("ASSET", "LIABILITY", "EQUITY", "REVENUE", "EXPENSE", "ATTRIBUTION");
    static final Map<String, String> SPECIAL_NAMES = Map.of(
            GOODWILL, "Goodwill",
            NCI, "Kepentingan nonpengendali",
            CTA, "Selisih kurs penjabaran laporan keuangan",
            NCI_PROFIT, "Laba yang diatribusikan ke kepentingan nonpengendali",
            IC_DIFF_BS, "Selisih rekonsiliasi antar perusahaan",
            IC_DIFF_PL, "Selisih eliminasi transaksi antar perusahaan",
            UNMAPPED, "Belum dipetakan / selisih neraca saldo",
            PROFIT, "Laba tahun berjalan (pemilik entitas induk)");

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal TOLERANCE = BigDecimal.ONE;
    private static final BigDecimal CENT_TOLERANCE = new BigDecimal("0.01");

    record Account(String id, String number, String name, String rootType, boolean isGroup) {
    }

    /** Saldo/transaksi antar perusahaan entitas ini dengan {@code counterpartyId}: kunci baris + nilai lokal (debit positif). */
    record Ic(String counterpartyId, String key, BigDecimal net) {
    }

    record Entity(String id, String code, String name, boolean parent, String currency, BigDecimal ownershipPct, String method,
                  String investmentAccountId, BigDecimal investmentCost, BigDecimal acquisitionEquity, BigDecimal equityRate,
                  BigDecimal closingRate, BigDecimal averageRate, boolean hasData, Map<String, BigDecimal> lines, List<Ic> ic) {
    }

    record AdjLine(String key, String description, BigDecimal debit, BigDecimal credit) {
    }

    record Adjustment(String id, String number, String kind, String description, String entityId, String entityCode, List<AdjLine> lines) {
    }

    record Issue(String severity, String code, String message, String entityId) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("severity", severity);
            m.put("code", code);
            m.put("message", message);
            m.put("entityId", entityId);
            return m;
        }
    }

    /** Entri eliminasi otomatis (seimbang) — kunci baris → debit positif. */
    private record Entry(String id, String kind, String title, List<String> entityIds, Map<String, BigDecimal> net,
                         Map<String, Object> extra) {
    }

    private final Map<String, Account> accounts;
    private final String retainedEarningsId;
    private final List<Entity> entities;
    private final List<Adjustment> adjustments;
    private final List<Issue> issues;
    private final Map<String, Entity> byId = new LinkedHashMap<>();
    private final Map<String, Integer> order = new HashMap<>();

    ConsolidationEngine(Map<String, Account> accounts, String retainedEarningsId, List<Entity> entities, List<Adjustment> adjustments,
                        List<Issue> issues) {
        this.accounts = accounts;
        this.retainedEarningsId = retainedEarningsId;
        this.entities = entities;
        this.adjustments = adjustments;
        this.issues = new ArrayList<>(issues);
        for (int i = 0; i < entities.size(); i++) {
            byId.put(entities.get(i).id(), entities.get(i));
            order.put(entities.get(i).id(), i);
        }
    }

    // ───────────────────────────── helper ─────────────────────────────

    static BigDecimal r2(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    private static void add(Map<String, BigDecimal> m, String key, BigDecimal v) {
        if (v == null || v.signum() == 0) {
            return;
        }
        BigDecimal n = m.getOrDefault(key, BigDecimal.ZERO).add(v);
        if (n.signum() == 0) {
            m.remove(key);
        } else {
            m.put(key, n);
        }
    }

    private static BigDecimal sum(Map<String, BigDecimal> m) {
        BigDecimal s = BigDecimal.ZERO;
        for (BigDecimal v : m.values()) {
            s = s.add(v);
        }
        return s;
    }

    static String money(BigDecimal v) {
        BigDecimal a = r2(v.abs());
        String whole = String.format(Locale.ROOT, "%,d", a.toBigInteger()).replace(',', '.');
        int cents = a.remainder(BigDecimal.ONE).movePointRight(2).intValue();
        return (v.signum() < 0 ? "-Rp " : "Rp ") + whole + (cents == 0 ? "" : "," + String.format(Locale.ROOT, "%02d", cents));
    }

    String section(String key) {
        return switch (key) {
            case GOODWILL, IC_DIFF_BS, UNMAPPED -> "ASSET";
            case CTA, NCI -> "EQUITY";
            case IC_DIFF_PL -> "EXPENSE";
            case NCI_PROFIT -> "ATTRIBUTION";
            default -> {
                Account a = accounts.get(key);
                yield a == null ? "ASSET" : a.rootType();
            }
        };
    }

    private static boolean debitNatural(String section) {
        return "ASSET".equals(section) || "EXPENSE".equals(section) || "ATTRIBUTION".equals(section);
    }

    /** Debit positif → tanda alami bagiannya (aset/beban debit positif; liabilitas/ekuitas/pendapatan kredit positif). */
    BigDecimal natural(String key, BigDecimal net) {
        return debitNatural(section(key)) ? net : net.negate();
    }

    private boolean isProfitAndLoss(String key) {
        String s = section(key);
        return "REVENUE".equals(s) || "EXPENSE".equals(s) || "ATTRIBUTION".equals(s);
    }

    private static boolean idr(Entity e) {
        return e.parent() || "IDR".equals(e.currency());
    }

    /** Kurs penjabaran per jenis baris. */
    BigDecimal rate(Entity e, String key) {
        if (idr(e)) {
            return BigDecimal.ONE;
        }
        return switch (section(key)) {
            case "REVENUE", "EXPENSE" -> e.averageRate();
            case "EQUITY" -> e.equityRate() != null ? e.equityRate() : e.closingRate();
            default -> e.closingRate();
        };
    }

    private BigDecimal equityRate(Entity e) {
        if (idr(e)) {
            return BigDecimal.ONE;
        }
        return e.equityRate() != null ? e.equityRate() : e.closingRate();
    }

    static BigDecimal own(Entity e) {
        return e.ownershipPct().divide(HUNDRED, 8, RoundingMode.HALF_UP);
    }

    static BigDecimal factor(Entity e) {
        return "Proportional".equals(e.method()) ? own(e) : BigDecimal.ONE;
    }

    private void issue(String severity, String code, String message, String entityId) {
        issues.add(new Issue(severity, code, message, entityId));
    }

    // ───────────────────────────── perhitungan ─────────────────────────────

    Map<String, Object> run() {
        Map<String, Map<String, BigDecimal>> columns = new LinkedHashMap<>();
        for (Entity e : entities) {
            Map<String, BigDecimal> col = translate(e);
            if (col != null) {
                columns.put(e.id(), col);
            }
        }

        List<Entry> entries = new ArrayList<>();
        entries.addAll(intercompany(columns));
        for (Entity e : entities) {
            if (!e.parent() && columns.containsKey(e.id())) {
                entries.addAll(investment(e, columns.get(e.id())));
            }
        }
        investmentBalanceCheck(columns);

        Map<String, BigDecimal> elimination = new LinkedHashMap<>();
        for (Entry en : entries) {
            en.net().forEach((k, v) -> add(elimination, k, v));
        }
        Map<String, BigDecimal> adjustment = new LinkedHashMap<>();
        for (Adjustment a : adjustments) {
            for (AdjLine l : a.lines()) {
                add(adjustment, l.key(), l.debit().subtract(l.credit()));
            }
        }
        Map<String, BigDecimal> consolidated = new LinkedHashMap<>();
        columns.values().forEach(c -> c.forEach((k, v) -> add(consolidated, k, v)));
        elimination.forEach((k, v) -> add(consolidated, k, v));
        adjustment.forEach((k, v) -> add(consolidated, k, v));
        BigDecimal imbalance = sum(consolidated);
        if (imbalance.abs().compareTo(CENT_TOLERANCE) > 0) {
            issue("error", "UNBALANCED", "Lembar kerja konsolidasi tidak seimbang (selisih " + money(imbalance) + ").", null);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entities", entityRows(columns));
        List<Map<String, Object>> rows = rows(columns, elimination, adjustment, consolidated);
        out.put("rows", rows);
        out.put("totals", totals(columns, elimination, adjustment, consolidated));
        out.put("statements", statements(rows));
        List<Map<String, Object>> elims = new ArrayList<>();
        for (Entry en : entries) {
            elims.add(entryMap(en));
        }
        out.put("eliminations", elims);
        out.put("adjustments", adjustments.stream().map(this::adjustmentMap).toList());
        List<Map<String, Object>> issueRows = new ArrayList<>();
        issues.forEach(i -> issueRows.add(i.toMap()));
        out.put("issues", issueRows);
        out.put("errorCount", issues.stream().filter(i -> "error".equals(i.severity())).count());
        return out;
    }

    /** Kolom entitas dalam Rupiah (null bila belum bisa dihitung). */
    private Map<String, BigDecimal> translate(Entity e) {
        if (!e.hasData()) {
            return null;
        }
        if (!idr(e) && (e.closingRate() == null || e.averageRate() == null)) {
            issue("error", "RATE_MISSING", "Kurs " + e.currency() + " (penutup/rata-rata) belum tersedia — " + e.code()
                    + " belum bisa dijabarkan. Isi kurs di Valas & Kurs atau lewat tombol Kurs penjabaran.", e.id());
            return null;
        }
        Map<String, BigDecimal> col = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Map.Entry<String, BigDecimal> l : e.lines().entrySet()) {
            BigDecimal v = r2(l.getValue().multiply(rate(e, l.getKey())));
            add(col, l.getKey(), v);
            total = total.add(v);
        }
        if (total.signum() != 0) {
            if (e.parent()) {
                add(col, UNMAPPED, total.negate());
                issue("error", "PARENT_UNBALANCED", "Neraca saldo induk dari buku besar tidak seimbang (selisih " + money(total)
                        + "). Jalankan Cek Kesehatan Data.", e.id());
            } else {
                add(col, CTA, total.negate());
            }
        }
        BigDecimal f = factor(e);
        if (f.compareTo(BigDecimal.ONE) != 0) {
            Map<String, BigDecimal> scaled = new LinkedHashMap<>();
            BigDecimal scaledTotal = BigDecimal.ZERO;
            for (Map.Entry<String, BigDecimal> l : col.entrySet()) {
                BigDecimal v = r2(l.getValue().multiply(f));
                add(scaled, l.getKey(), v);
                scaledTotal = scaledTotal.add(v);
            }
            add(scaled, CTA, scaledTotal.negate());
            col = scaled;
        }
        return col;
    }

    // ───────────────────────────── antar perusahaan ─────────────────────────────

    private static final class Pair {
        final Entity a;
        final Entity b;
        final Map<String, BigDecimal> amounts = new LinkedHashMap<>();
        final Map<String, BigDecimal[]> perEntity = new LinkedHashMap<>();

        Pair(Entity a, Entity b) {
            this.a = a;
            this.b = b;
            perEntity.put(a.id(), new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            perEntity.put(b.id(), new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
        }
    }

    private List<Entry> intercompany(Map<String, Map<String, BigDecimal>> columns) {
        Map<String, Pair> pairs = new LinkedHashMap<>();
        Map<String, BigDecimal> skipped = new LinkedHashMap<>();
        for (Entity e : entities) {
            if (!columns.containsKey(e.id())) {
                continue;
            }
            for (Ic ic : e.ic()) {
                if (ic.net().signum() == 0 || e.id().equals(ic.counterpartyId())) {
                    continue;
                }
                Entity c = byId.get(ic.counterpartyId());
                if (c == null || !columns.containsKey(c.id())) {
                    String k = e.id() + "|" + ic.counterpartyId();
                    skipped.merge(k, ic.net().abs(), BigDecimal::add);
                    continue;
                }
                BigDecimal v = r2(ic.net().multiply(rate(e, ic.key())).multiply(factor(e)).multiply(factor(c)));
                boolean aFirst = order.get(e.id()) < order.get(c.id());
                Entity first = aFirst ? e : c;
                Entity second = aFirst ? c : e;
                Pair p = pairs.computeIfAbsent(first.id() + "|" + second.id(), x -> new Pair(first, second));
                add(p.amounts, ic.key(), v);
                BigDecimal[] acc = p.perEntity.get(e.id());
                if (isProfitAndLoss(ic.key())) {
                    acc[1] = acc[1].add(v);
                } else {
                    acc[0] = acc[0].add(v);
                }
            }
        }
        for (Map.Entry<String, BigDecimal> s : skipped.entrySet()) {
            String[] ids = s.getKey().split("\\|", 2);
            Entity e = byId.get(ids[0]);
            Entity c = byId.get(ids[1]);
            String name = c == null ? "entitas tidak aktif/tidak dikenal" : c.code();
            issue("warning", "IC_COUNTERPARTY", "Saldo antar perusahaan " + e.code() + " dengan " + name + " (" + money(s.getValue())
                    + ") tidak dieliminasi karena lawan entitas belum masuk konsolidasi periode ini.", e.id());
        }

        List<Entry> out = new ArrayList<>();
        for (Pair p : pairs.values()) {
            Map<String, BigDecimal> net = new LinkedHashMap<>();
            p.amounts.forEach((k, v) -> add(net, k, v.negate()));
            BigDecimal bs = BigDecimal.ZERO;
            BigDecimal pl = BigDecimal.ZERO;
            for (Map.Entry<String, BigDecimal> l : net.entrySet()) {
                if (isProfitAndLoss(l.getKey())) {
                    pl = pl.add(l.getValue());
                } else {
                    bs = bs.add(l.getValue());
                }
            }
            add(net, IC_DIFF_BS, bs.negate());
            add(net, IC_DIFF_PL, pl.negate());
            // Selisih = jumlah saldo bertanda kedua sisi (debit positif); 0 bila saling hapus.
            BigDecimal bsDiff = bs.negate();
            BigDecimal plDiff = pl.negate();
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("balanceDifference", r2(bsDiff));
            extra.put("transactionDifference", r2(plDiff));
            List<Map<String, Object>> sides = new ArrayList<>();
            for (Entity e : List.of(p.a, p.b)) {
                BigDecimal[] acc = p.perEntity.get(e.id());
                Map<String, Object> side = new LinkedHashMap<>();
                side.put("entityId", e.id());
                side.put("code", e.code());
                side.put("balance", r2(acc[0]));
                side.put("transaction", r2(acc[1]));
                sides.add(side);
            }
            extra.put("sides", sides);
            String pairName = p.a.code() + " ↔ " + p.b.code();
            if (bsDiff.abs().compareTo(TOLERANCE) > 0) {
                issue("warning", "IC_DIFFERENCE", "Saldo antar perusahaan " + pairName + " tidak cocok: selisih " + money(bsDiff)
                        + " dibukukan ke " + SPECIAL_NAMES.get(IC_DIFF_BS) + ".", p.b.id());
            }
            if (plDiff.abs().compareTo(TOLERANCE) > 0) {
                issue("warning", "IC_DIFFERENCE", "Transaksi antar perusahaan " + pairName + " tidak cocok: selisih " + money(plDiff)
                        + " dibukukan ke " + SPECIAL_NAMES.get(IC_DIFF_PL) + " (tanpa efek laba).", p.b.id());
            }
            out.add(new Entry("ic-" + p.a.code() + "-" + p.b.code(), "Intercompany", "Eliminasi antar perusahaan " + pairName,
                    List.of(p.a.id(), p.b.id()), net, extra));
        }
        return out;
    }

    // ───────────────────────────── investasi & KNP ─────────────────────────────

    private boolean hasAcquisition(Entity e) {
        return e.investmentAccountId() != null && e.investmentCost() != null && e.acquisitionEquity() != null;
    }

    private List<Entry> investment(Entity e, Map<String, BigDecimal> col) {
        List<Entry> out = new ArrayList<>();
        BigDecimal own = own(e);
        BigDecimal nciShare = BigDecimal.ONE.subtract(own);
        boolean full = !"Proportional".equals(e.method());
        Map<String, BigDecimal> equity = new LinkedHashMap<>();
        BigDecimal equityTotal = BigDecimal.ZERO;
        BigDecimal profit = BigDecimal.ZERO;
        for (Map.Entry<String, BigDecimal> l : col.entrySet()) {
            String s = section(l.getKey());
            if ("EQUITY".equals(s) && !l.getKey().startsWith("@")) {
                BigDecimal credit = l.getValue().negate();
                equity.put(l.getKey(), credit);
                equityTotal = equityTotal.add(credit);
            } else if ("REVENUE".equals(s) || "EXPENSE".equals(s)) {
                profit = profit.subtract(l.getValue());
            }
        }
        BigDecimal cta = col.getOrDefault(CTA, BigDecimal.ZERO).negate();

        if (hasAcquisition(e) && retainedEarningsId != null) {
            BigDecimal acquisition = r2(e.acquisitionEquity().multiply(equityRate(e)));
            BigDecimal ownAcq = r2(own.multiply(acquisition));
            Map<String, BigDecimal> net = new LinkedHashMap<>();
            equity.forEach((k, v) -> add(net, k, v));
            add(net, e.investmentAccountId(), e.investmentCost().negate());
            BigDecimal goodwill = r2(e.investmentCost().subtract(ownAcq));
            if (goodwill.signum() > 0) {
                add(net, GOODWILL, goodwill);
            } else {
                add(net, retainedEarningsId, goodwill);
            }
            BigDecimal nciEquity = BigDecimal.ZERO;
            BigDecimal postAcquisition;
            if (full) {
                nciEquity = r2(nciShare.multiply(equityTotal));
                add(net, NCI, nciEquity.negate());
                postAcquisition = r2(own.multiply(equityTotal.subtract(acquisition)));
                BigDecimal nciCta = r2(nciShare.multiply(cta));
                add(net, CTA, nciCta);
                add(net, NCI, nciCta.negate());
            } else {
                postAcquisition = r2(equityTotal.subtract(ownAcq));
            }
            add(net, retainedEarningsId, postAcquisition.negate());
            BigDecimal residual = sum(net);
            add(net, retainedEarningsId, residual.negate());
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("investmentCost", r2(e.investmentCost()));
            extra.put("acquisitionEquity", acquisition);
            extra.put("ownershipPct", e.ownershipPct());
            extra.put("goodwill", goodwill);
            extra.put("equityAtPeriodEnd", r2(equityTotal));
            extra.put("postAcquisitionShare", postAcquisition);
            extra.put("nciEquity", nciEquity);
            out.add(new Entry("inv-" + e.code(), "Investment", "Eliminasi investasi pada " + e.code(), List.of(e.id()), net, extra));
        } else {
            String why = retainedEarningsId == null ? "akun Laba Ditahan belum dipetakan di Akun Sistem"
                    : "akun investasi, biaya investasi, dan ekuitas saat akuisisi belum diisi";
            issue("warning", "ACQUISITION_MISSING", "Investasi pada " + e.code() + " belum dieliminasi: " + why + ".", e.id());
            if (full && nciShare.signum() > 0) {
                Map<String, BigDecimal> net = new LinkedHashMap<>();
                BigDecimal moved = BigDecimal.ZERO;
                for (Map.Entry<String, BigDecimal> l : equity.entrySet()) {
                    BigDecimal v = r2(nciShare.multiply(l.getValue()));
                    add(net, l.getKey(), v);
                    moved = moved.add(v);
                }
                BigDecimal nciCta = r2(nciShare.multiply(cta));
                add(net, CTA, nciCta);
                add(net, NCI, moved.add(nciCta).negate());
                if (!net.isEmpty()) {
                    out.add(new Entry("nci-eq-" + e.code(), "NciEquity", "Bagian kepentingan nonpengendali atas ekuitas " + e.code(),
                            List.of(e.id()), net, new LinkedHashMap<>()));
                }
            }
        }

        if (full && nciShare.signum() > 0) {
            BigDecimal nciProfit = r2(nciShare.multiply(profit));
            if (nciProfit.signum() != 0) {
                Map<String, BigDecimal> net = new LinkedHashMap<>();
                add(net, NCI_PROFIT, nciProfit);
                add(net, NCI, nciProfit.negate());
                Map<String, Object> extra = new LinkedHashMap<>();
                extra.put("profit", r2(profit));
                extra.put("nciPct", r2(nciShare.multiply(HUNDRED)));
                out.add(new Entry("nci-pl-" + e.code(), "NciProfit", "Bagian laba kepentingan nonpengendali " + e.code(), List.of(e.id()),
                        net, extra));
            }
        }
        return out;
    }

    /** Saldo akun investasi di buku induk vs total biaya investasi entitas anak yang memakai akun itu. */
    private void investmentBalanceCheck(Map<String, Map<String, BigDecimal>> columns) {
        Entity parent = entities.stream().filter(Entity::parent).findFirst().orElse(null);
        if (parent == null || !columns.containsKey(parent.id())) {
            return;
        }
        Map<String, BigDecimal> costs = new LinkedHashMap<>();
        for (Entity e : entities) {
            if (!e.parent() && columns.containsKey(e.id()) && hasAcquisition(e)) {
                costs.merge(e.investmentAccountId(), e.investmentCost(), BigDecimal::add);
            }
        }
        for (Map.Entry<String, BigDecimal> c : costs.entrySet()) {
            BigDecimal book = columns.get(parent.id()).getOrDefault(c.getKey(), BigDecimal.ZERO);
            if (book.subtract(c.getValue()).abs().compareTo(TOLERANCE) > 0) {
                Account a = accounts.get(c.getKey());
                String label = a == null ? c.getKey() : a.number() + " " + a.name();
                issue("warning", "INVESTMENT_MISMATCH", "Saldo akun investasi " + label + " di buku induk " + money(book)
                        + " berbeda dengan total biaya investasi entitas anak " + money(c.getValue()) + ".", parent.id());
            }
        }
    }

    // ───────────────────────────── keluaran ─────────────────────────────

    private List<Map<String, Object>> entityRows(Map<String, Map<String, BigDecimal>> columns) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Entity e : entities) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", e.id());
            m.put("code", e.code());
            m.put("name", e.name());
            m.put("isParent", e.parent());
            m.put("currencyCode", e.currency());
            m.put("ownershipPct", e.ownershipPct());
            m.put("method", e.method());
            m.put("factor", factor(e));
            m.put("closingRate", idr(e) ? BigDecimal.ONE : e.closingRate());
            m.put("averageRate", idr(e) ? BigDecimal.ONE : e.averageRate());
            m.put("equityRate", idr(e) ? BigDecimal.ONE : (e.equityRate() != null ? e.equityRate() : e.closingRate()));
            m.put("hasData", e.hasData());
            m.put("included", columns.containsKey(e.id()));
            out.add(m);
        }
        return out;
    }

    private Comparator<String> keyOrder() {
        return Comparator.<String>comparingInt(k -> SECTIONS.indexOf(section(k)))
                .thenComparingInt(k -> k.startsWith("@") ? 1 : 0)
                .thenComparing((x, y) -> {
                    Account a = accounts.get(x);
                    Account b = accounts.get(y);
                    if (a == null || b == null) {
                        return x.compareTo(y);
                    }
                    return compareNumbers(a.number(), b.number());
                });
    }

    /** Urut nomor akun alami: "1.2" &lt; "1.10". */
    static int compareNumbers(String a, String b) {
        String[] pa = a.split("\\.");
        String[] pb = b.split("\\.");
        for (int i = 0; i < Math.min(pa.length, pb.length); i++) {
            int c;
            if (pa[i].matches("\\d{1,9}") && pb[i].matches("\\d{1,9}")) {
                c = Integer.compare(Integer.parseInt(pa[i]), Integer.parseInt(pb[i]));
            } else {
                c = pa[i].compareTo(pb[i]);
            }
            if (c != 0) {
                return c;
            }
        }
        return Integer.compare(pa.length, pb.length);
    }

    private Map<String, Object> label(String key) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        Account a = key.startsWith("@") ? null : accounts.get(key);
        m.put("accountId", a == null ? null : a.id());
        m.put("accountNumber", a == null ? null : a.number());
        m.put("name", a == null ? SPECIAL_NAMES.getOrDefault(key, key) : a.name());
        return m;
    }

    private List<Map<String, Object>> rows(Map<String, Map<String, BigDecimal>> columns, Map<String, BigDecimal> elimination,
                                           Map<String, BigDecimal> adjustment, Map<String, BigDecimal> consolidated) {
        Set<String> keys = new LinkedHashSet<>();
        columns.values().forEach(c -> keys.addAll(c.keySet()));
        keys.addAll(elimination.keySet());
        keys.addAll(adjustment.keySet());
        keys.addAll(consolidated.keySet());
        List<String> sorted = new ArrayList<>(keys);
        sorted.sort(keyOrder());
        List<Map<String, Object>> out = new ArrayList<>();
        for (String k : sorted) {
            Map<String, Object> row = label(k);
            row.put("section", section(k));
            row.put("special", k.startsWith("@"));
            Map<String, Object> amounts = new LinkedHashMap<>();
            for (Entity e : entities) {
                Map<String, BigDecimal> c = columns.get(e.id());
                BigDecimal v = c == null ? null : c.get(k);
                if (v != null) {
                    amounts.put(e.id(), r2(natural(k, v)));
                }
            }
            row.put("amounts", amounts);
            row.put("elimination", r2(natural(k, elimination.getOrDefault(k, BigDecimal.ZERO))));
            row.put("adjustment", r2(natural(k, adjustment.getOrDefault(k, BigDecimal.ZERO))));
            row.put("consolidated", r2(natural(k, consolidated.getOrDefault(k, BigDecimal.ZERO))));
            out.add(row);
        }
        return out;
    }

    private Map<String, Object> totals(Map<String, Map<String, BigDecimal>> columns, Map<String, BigDecimal> elimination,
                                       Map<String, BigDecimal> adjustment, Map<String, BigDecimal> consolidated) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String s : SECTIONS) {
            Map<String, Object> t = new LinkedHashMap<>();
            for (Entity e : entities) {
                Map<String, BigDecimal> c = columns.get(e.id());
                if (c != null) {
                    t.put(e.id(), r2(sectionTotal(c, s)));
                }
            }
            t.put("elimination", r2(sectionTotal(elimination, s)));
            t.put("adjustment", r2(sectionTotal(adjustment, s)));
            t.put("consolidated", r2(sectionTotal(consolidated, s)));
            out.put(s, t);
        }
        return out;
    }

    private BigDecimal sectionTotal(Map<String, BigDecimal> col, String s) {
        BigDecimal t = BigDecimal.ZERO;
        for (Map.Entry<String, BigDecimal> l : col.entrySet()) {
            if (s.equals(section(l.getKey()))) {
                t = t.add(natural(l.getKey(), l.getValue()));
            }
        }
        return t;
    }

    private Map<String, Object> statements(List<Map<String, Object>> rows) {
        Map<String, List<Map<String, Object>>> bySection = new LinkedHashMap<>();
        Map<String, BigDecimal> totals = new LinkedHashMap<>();
        for (String s : SECTIONS) {
            bySection.put(s, new ArrayList<>());
            totals.put(s, BigDecimal.ZERO);
        }
        for (Map<String, Object> row : rows) {
            BigDecimal v = (BigDecimal) row.get("consolidated");
            if (v.signum() == 0) {
                continue;
            }
            String s = (String) row.get("section");
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("key", row.get("key"));
            line.put("accountNumber", row.get("accountNumber"));
            line.put("name", row.get("name"));
            line.put("amount", v);
            bySection.get(s).add(line);
            totals.put(s, totals.get(s).add(v));
        }
        BigDecimal revenue = totals.get("REVENUE");
        BigDecimal expense = totals.get("EXPENSE");
        BigDecimal netProfit = revenue.subtract(expense);
        BigDecimal nciProfit = totals.get("ATTRIBUTION");
        BigDecimal ownersProfit = netProfit.subtract(nciProfit);

        Map<String, Object> pl = new LinkedHashMap<>();
        pl.put("revenue", bySection.get("REVENUE"));
        pl.put("expense", bySection.get("EXPENSE"));
        pl.put("totalRevenue", r2(revenue));
        pl.put("totalExpense", r2(expense));
        pl.put("netProfit", r2(netProfit));
        pl.put("nciProfit", r2(nciProfit));
        pl.put("ownersProfit", r2(ownersProfit));

        List<Map<String, Object>> equity = new ArrayList<>(bySection.get("EQUITY"));
        if (ownersProfit.signum() != 0) {
            Map<String, Object> line = label(PROFIT);
            line.remove("accountId");
            line.put("amount", r2(ownersProfit));
            equity.add(line);
        }
        BigDecimal totalEquity = totals.get("EQUITY").add(ownersProfit);
        Map<String, Object> bs = new LinkedHashMap<>();
        bs.put("assets", bySection.get("ASSET"));
        bs.put("liabilities", bySection.get("LIABILITY"));
        bs.put("equity", equity);
        bs.put("totalAssets", r2(totals.get("ASSET")));
        bs.put("totalLiabilities", r2(totals.get("LIABILITY")));
        bs.put("totalEquity", r2(totalEquity));
        bs.put("nci", r2(bySection.get("EQUITY").stream().filter(l -> NCI.equals(l.get("key")))
                .map(l -> (BigDecimal) l.get("amount")).findFirst().orElse(BigDecimal.ZERO)));
        bs.put("difference", r2(totals.get("ASSET").subtract(totals.get("LIABILITY")).subtract(totalEquity)));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("profitLoss", pl);
        out.put("balanceSheet", bs);
        return out;
    }

    private List<Map<String, Object>> lineMaps(Map<String, BigDecimal> net) {
        List<String> keys = new ArrayList<>(net.keySet());
        keys.sort(keyOrder());
        List<Map<String, Object>> lines = new ArrayList<>();
        for (String k : keys) {
            BigDecimal v = net.get(k);
            Map<String, Object> l = label(k);
            l.put("debit", v.signum() > 0 ? r2(v) : BigDecimal.ZERO.setScale(2));
            l.put("credit", v.signum() < 0 ? r2(v.negate()) : BigDecimal.ZERO.setScale(2));
            lines.add(l);
        }
        return lines;
    }

    private Map<String, Object> entryMap(Entry en) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", en.id());
        m.put("kind", en.kind());
        m.put("title", en.title());
        m.put("entityIds", en.entityIds());
        m.put("lines", lineMaps(en.net()));
        m.putAll(en.extra());
        return m;
    }

    private Map<String, Object> adjustmentMap(Adjustment a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.id());
        m.put("number", a.number());
        m.put("kind", a.kind());
        m.put("description", a.description());
        m.put("entityId", a.entityId());
        m.put("entityCode", a.entityCode());
        List<Map<String, Object>> lines = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (AdjLine l : a.lines()) {
            Map<String, Object> lm = label(l.key());
            lm.put("description", l.description());
            lm.put("debit", r2(l.debit()));
            lm.put("credit", r2(l.credit()));
            lines.add(lm);
            total = total.add(l.debit());
        }
        m.put("lines", lines);
        m.put("total", r2(total));
        return m;
    }
}
