package id.neravoxa.erp.manufacturing;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.requisition.ErpRequisitionService;
import id.neravoxa.erp.requisition.PrRequests;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static id.neravoxa.erp.manufacturing.MfgSql.EPS;
import static id.neravoxa.erp.manufacturing.MfgSql.iso;
import static id.neravoxa.erp.manufacturing.MfgSql.map;
import static id.neravoxa.erp.manufacturing.MfgSql.num;
import static id.neravoxa.erp.manufacturing.MfgSql.qty;

/**
 * MRP (Material Requirements Planning) bertingkat berbasis waktu (per hari).
 *
 * <pre>
 *   Permintaan  : sisa SO terbuka (opsional, tanggal kirim SO) + sisa kebutuhan bahan SPK terbuka (rencana mulai SPK) +
 *                 permintaan turunan dari rencana produksi item induk (tanggal mulai rencana induk) + stok minimum
 *                 (opsional, dijaga sejak hari ini).
 *   Pasokan     : stok sendiri (hari ini) + sisa hasil SPK (rencana selesai) + sisa PO (tanggal kirim PO, atau tanggal
 *                 PO + lead time beli) + sisa SPP yang belum dipesan (tanggal dibutuhkan, atau tanggal SPP + lead time).
 *                 Tanggal yang sudah lewat dianggap hari ini.
 *   Netting     : per item, saldo proyeksi dihitung kronologis (pasokan sebelum permintaan di hari yang sama). Saat
 *                 saldo di bawah nol, pasokan terjadwal berikutnya (SPK/PO/SPP) lebih dulu disarankan dimajukan; bila tidak
 *                 ada lagi, dibuat rencana pesanan jatuh tempo hari itu: kuantitas = kekurangan, dinaikkan ke
 *                 pesanan minimum dan dibulatkan ke kelipatan; tanggal rilis = jatuh tempo − lead time (produksi untuk
 *                 item ber-BOM, beli untuk lainnya); rilis sebelum hari ini = terlambat.
 *   Pesan       : "majukan" untuk pasokan terjadwal yang datang setelah dibutuhkan; "berlebih" untuk pembelian
 *                 terjadwal (PO/SPP) yang tanpanya saldo proyeksi tetap cukup (bisa ditunda/dibatalkan).
 *   Turunan     : rencana produksi item ber-BOM default menurunkan kebutuhan bahan (× (1 + susut%)) pada tanggal
 *                 rilisnya ke level berikutnya. Urutan low-level dari graf BOM default; item dalam siklus dilaporkan dan
 *                 tidak direncanakan.
 * </pre>
 */
@Slf4j
@Service
public class ErpMrpService {

    private static final MathContext MC = new MathContext(20, RoundingMode.HALF_UP);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final int MAX_DEPTH = 20;

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpProductionOrderService orders;
    private final ErpRequisitionService requisitions;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpMrpService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpProductionOrderService orders,
                         ErpRequisitionService requisitions) {
        this.jdbc = jdbc;
        this.orders = orders;
        this.requisitions = requisitions;
    }

    // ───────────────────────────── data ─────────────────────────────

    private record Item(String id, String code, String name, String unit, BigDecimal onHand, BigDecimal minStock, BigDecimal avgCost) {
    }

    private record Component(String itemId, BigDecimal perOutput) {
    }

    /** BOM default aktif: per satuan hasil, bahan × (1 + susut%) ÷ kuantitas dasar. */
    private record Bom(String id, String bomNumber, String version, List<Component> components) {
    }

    /** Parameter perencanaan item (default: tanpa lead time & tanpa aturan ukuran pesan). */
    record Planning(int purchaseLeadDays, int productionLeadDays, BigDecimal minOrderQty, BigDecimal orderMultiple) {
        static final Planning NONE = new Planning(0, 0, null, null);
    }

    private enum Kind { SALES, ORDERS, DEPENDENT, ON_HAND, PRODUCTION, PURCHASE, REQUISITION }

    /** Permintaan / pasokan bertanggal; pasokan terjadwal membawa dokumen sumbernya (SPK / PO / SPP). */
    private record Event(String itemId, LocalDate date, BigDecimal qty, Kind kind, String refId, String refNumber) {
        Event(String itemId, LocalDate date, BigDecimal qty, Kind kind) {
            this(itemId, date, qty, kind, null, null);
        }

        boolean supply() {
            return kind == Kind.ON_HAND || kind == Kind.PRODUCTION || kind == Kind.PURCHASE || kind == Kind.REQUISITION;
        }
    }

    private Map<String, Item> items() {
        Map<String, Item> out = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT id, code, name, unit, current_stock, minimum_stock, average_cost FROM inventory_items "
                + "WHERE is_active = TRUE AND is_dummy = FALSE ORDER BY name", map())) {
            out.put((String) r.get("id"), new Item((String) r.get("id"), (String) r.get("code"), (String) r.get("name"), (String) r.get("unit"),
                    num(r.get("current_stock")), num(r.get("minimum_stock")), num(r.get("average_cost"))));
        }
        return out;
    }

    private Map<String, Bom> defaultBoms() {
        Map<String, Bom> out = new HashMap<>();
        Map<String, BigDecimal> outputQty = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT id, item_id, bom_number, version, output_qty FROM boms WHERE is_default = TRUE "
                + "AND is_active = TRUE", map())) {
            out.put((String) r.get("item_id"), new Bom((String) r.get("id"), (String) r.get("bom_number"), (String) r.get("version"), new ArrayList<>()));
            outputQty.put((String) r.get("id"), num(r.get("output_qty")));
        }
        Map<String, Bom> byBomId = new HashMap<>();
        out.values().forEach(b -> byBomId.put(b.id(), b));
        for (Map<String, Object> r : jdbc.queryForList("SELECT l.bom_id, l.item_id, l.quantity, l.scrap_pct FROM bom_lines l JOIN boms b ON b.id = l.bom_id "
                + "WHERE b.is_default = TRUE AND b.is_active = TRUE AND l.line_type = 'Input'", map())) {
            Bom b = byBomId.get((String) r.get("bom_id"));
            BigDecimal base = outputQty.get(b.id());
            BigDecimal per = num(r.get("quantity")).multiply(BigDecimal.ONE.add(num(r.get("scrap_pct")).divide(HUNDRED, MC)), MC).divide(base, MC);
            b.components().add(new Component((String) r.get("item_id"), per));
        }
        return out;
    }

    private Map<String, Planning> planning() {
        Map<String, Planning> out = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT item_id, purchase_lead_days, production_lead_days, min_order_qty, order_multiple "
                + "FROM item_planning", map())) {
            out.put((String) r.get("item_id"), new Planning(((Number) r.get("purchase_lead_days")).intValue(),
                    ((Number) r.get("production_lead_days")).intValue(),
                    r.get("min_order_qty") == null ? null : num(r.get("min_order_qty")),
                    r.get("order_multiple") == null ? null : num(r.get("order_multiple"))));
        }
        return out;
    }

    /** Tanggal bisnis dari kolom tanggal (YYYY-MM-DD) atau instant ISO. */
    private static LocalDate parse(Object raw) {
        String s = raw.toString();
        return s.length() > 10 ? ErpDates.businessDate(ErpDates.toInstant(s)) : LocalDate.parse(s);
    }

    /** Tanggal yang sudah lewat dianggap hari ini. */
    private static LocalDate clamp(LocalDate d, LocalDate today) {
        return d.isBefore(today) ? today : d;
    }

    private void collect(List<Event> out, String sql, Kind kind, LocalDate today, Map<String, Planning> plans, boolean addPurchaseLead) {
        for (Map<String, Object> r : jdbc.queryForList(sql, map())) {
            BigDecimal q = num(r.get("qty"));
            if (q.compareTo(EPS) <= 0) {
                continue;
            }
            String itemId = (String) r.get("item_id");
            LocalDate date;
            if (r.get("due") != null) {
                date = clamp(parse(r.get("due")), today);
            } else {
                // Tanpa tanggal kirim: tanggal dokumen + lead time beli (paling cepat hari ini).
                LocalDate base = r.get("base") == null ? today : parse(r.get("base"));
                int lead = addPurchaseLead ? plans.getOrDefault(itemId, Planning.NONE).purchaseLeadDays() : 0;
                date = clamp(base.plusDays(lead), today);
            }
            out.add(new Event(itemId, date, q, kind, (String) r.get("ref_id"), (String) r.get("ref_number")));
        }
    }

    /** Semua permintaan & pasokan bertanggal (selain turunan dan stok). */
    private List<Event> events(boolean includeSales, LocalDate today, Map<String, Planning> plans) {
        List<Event> out = new ArrayList<>();
        if (includeSales) {
            collect(out, "SELECT i.inventory_item_id AS item_id, GREATEST(i.quantity - i.delivered_qty, 0) AS qty, "
                    + iso("COALESCE(so.expected_delivery, so.date)") + " AS due FROM sales_order_items i JOIN sales_orders so ON so.id = i.sales_order_id "
                    + "WHERE so.status IN ('Submitted', 'PartiallyDelivered') AND i.inventory_item_id IS NOT NULL "
                    + "AND COALESCE(i.item_type, 'product') = 'product'", Kind.SALES, today, plans, false);
        }
        collect(out, "SELECT l.item_id, GREATEST(l.required_qty - (SELECT COALESCE(SUM(ri.quantity), 0) FROM production_run_items ri "
                + "JOIN production_runs r ON r.id = ri.production_run_id WHERE r.production_order_id = o.id AND r.is_cancelled = FALSE "
                + "AND ri.item_id = l.item_id AND ri.line_type = 'Input'), 0) AS qty, to_char(COALESCE(o.planned_start, o.date), 'YYYY-MM-DD') AS due "
                + "FROM production_order_lines l JOIN production_orders o ON o.id = l.production_order_id "
                + "WHERE o.status IN ('Draft', 'Released', 'InProgress') AND l.line_type = 'Input'", Kind.ORDERS, today, plans, false);
        collect(out, "SELECT o.item_id, GREATEST(o.planned_qty - " + ErpProductionOrderService.PRODUCED + ", 0) AS qty, "
                + "to_char(COALESCE(o.planned_end, o.planned_start, o.date), 'YYYY-MM-DD') AS due, o.id AS ref_id, o.order_number AS ref_number "
                + "FROM production_orders o "
                + "WHERE o.status IN ('Draft', 'Released', 'InProgress')", Kind.PRODUCTION, today, plans, false);
        collect(out, "SELECT i.inventory_item_id AS item_id, GREATEST(i.quantity - i.qty_received, 0) AS qty, "
                + iso("po.expected_delivery_date") + " AS due, " + iso("po.date") + " AS base, po.id AS ref_id, po.po_number AS ref_number "
                + "FROM purchase_order_items i "
                + "JOIN purchase_orders po ON po.id = i.purchase_order_id WHERE po.status IN ('Draft', 'Submitted') AND po.closed_at IS NULL "
                + "AND i.inventory_item_id IS NOT NULL", Kind.PURCHASE, today, plans, true);
        collect(out, "SELECT i.inventory_item_id AS item_id, GREATEST(i.quantity - (SELECT COALESCE(SUM(k.quantity), 0) FROM pr_po_links k "
                + "JOIN purchase_orders po ON po.id = k.purchase_order_id WHERE k.requisition_item_id = i.id AND po.status <> 'Cancelled'), 0) AS qty, "
                + "to_char(r.needed_by, 'YYYY-MM-DD') AS due, to_char(r.date, 'YYYY-MM-DD') AS base, r.id AS ref_id, r.pr_number AS ref_number "
                + "FROM purchase_requisition_items i "
                + "JOIN purchase_requisitions r ON r.id = i.requisition_id WHERE r.status IN ('Draft', 'PendingApproval', 'Approved') "
                + "AND i.inventory_item_id IS NOT NULL", Kind.REQUISITION, today, plans, true);
        return out;
    }

    // ───────────────────────────── perhitungan ─────────────────────────────

    /**
     * Urutan low-level: induk sebelum komponen (Kahn pada graf induk → komponen BOM default). Item yang tersisa
     * berada dalam siklus.
     */
    private record Ordering(List<String> order, Map<String, Integer> level, Set<String> cyclic) {
    }

    private static Ordering ordering(Map<String, Item> items, Map<String, Bom> boms) {
        Map<String, Integer> indegree = new HashMap<>();
        items.keySet().forEach(id -> indegree.put(id, 0));
        for (Map.Entry<String, Bom> e : boms.entrySet()) {
            if (!items.containsKey(e.getKey())) {
                continue;
            }
            for (Component c : new LinkedHashSet<>(e.getValue().components())) {
                if (items.containsKey(c.itemId())) {
                    indegree.merge(c.itemId(), 1, Integer::sum);
                }
            }
        }
        Deque<String> queue = new ArrayDeque<>();
        Map<String, Integer> level = new HashMap<>();
        indegree.forEach((id, d) -> {
            if (d == 0) {
                queue.add(id);
                level.put(id, 0);
            }
        });
        List<String> order = new ArrayList<>();
        Set<String> seenEdges = new HashSet<>();
        while (!queue.isEmpty()) {
            String id = queue.poll();
            order.add(id);
            Bom b = boms.get(id);
            if (b == null) {
                continue;
            }
            for (Component c : b.components()) {
                if (!items.containsKey(c.itemId()) || !seenEdges.add(id + ">" + c.itemId())) {
                    continue;
                }
                level.merge(c.itemId(), level.get(id) + 1, Math::max);
                int d = indegree.merge(c.itemId(), -1, Integer::sum);
                if (d == 0) {
                    queue.add(c.itemId());
                }
            }
        }
        Set<String> cyclic = new LinkedHashSet<>(items.keySet());
        cyclic.removeAll(order);
        return new Ordering(order, level, cyclic);
    }

    /** Kekurangan → kuantitas pesanan: minimal pesanan minimum, dibulatkan ke atas ke kelipatan. */
    static BigDecimal lotSize(BigDecimal shortage, Planning p) {
        BigDecimal q = shortage;
        if (p.minOrderQty() != null && q.compareTo(p.minOrderQty()) < 0) {
            q = p.minOrderQty();
        }
        if (p.orderMultiple() != null && p.orderMultiple().signum() > 0) {
            q = q.divide(p.orderMultiple(), 0, RoundingMode.CEILING).multiply(p.orderMultiple());
        }
        return q.setScale(3, RoundingMode.UP);
    }

    private record PlannedOrder(LocalDate releaseDate, LocalDate dueDate, BigDecimal quantity, boolean late) {
        Map<String, Object> json() {
            return map("releaseDate", releaseDate.toString(), "dueDate", dueDate.toString(), "quantity", qty(quantity), "late", late);
        }
    }

    /** GET /mrp (?includeSales=false, includeSafety=false) — hasil perhitungan, tidak disimpan. */
    @ErpTx(readOnly = true)
    public Map<String, Object> run(boolean includeSales, boolean includeSafety) {
        em.flush();
        LocalDate today = ErpDates.businessToday();
        Map<String, Item> items = items();
        Map<String, Bom> boms = defaultBoms();
        Map<String, Planning> plans = planning();
        Ordering ordering = ordering(items, boms);
        Map<String, List<Event>> byItem = new HashMap<>();
        for (Event e : events(includeSales, today, plans)) {
            byItem.computeIfAbsent(e.itemId(), k -> new ArrayList<>()).add(e);
        }

        Map<String, Set<String>> parents = new HashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        int produce = 0;
        int buy = 0;
        int late = 0;
        int messageCount = 0;
        BigDecimal buyValue = BigDecimal.ZERO;
        for (String id : ordering.order()) {
            Item it = items.get(id);
            Bom bom = boms.get(id);
            Planning plan = plans.getOrDefault(id, Planning.NONE);
            int lead = bom != null ? plan.productionLeadDays() : plan.purchaseLeadDays();
            List<Event> events = byItem.getOrDefault(id, List.of());
            Map<Kind, BigDecimal> totals = new HashMap<>();
            events.forEach(e -> totals.merge(e.kind(), e.qty(), BigDecimal::add));
            BigDecimal safety = includeSafety ? it.minStock().max(BigDecimal.ZERO) : BigDecimal.ZERO;
            BigDecimal onHand = it.onHand().max(BigDecimal.ZERO);

            // Netting kronologis per tanggal (hari ini selalu diperiksa untuk stok minimum). Pasokan terjadwal (SPK/PO/SPP)
            // dipakai pada tanggalnya; bila saldo kurang sebelum pasokan terjadwal berikutnya tiba, pasokan itu disarankan
            // dimajukan (pesan tindakan) — baru bila tidak ada lagi dibuat rencana pesanan baru.
            TreeSet<LocalDate> dates = new TreeSet<>();
            dates.add(today);
            events.forEach(e -> dates.add(e.date()));
            List<Event> receipts = new ArrayList<>(events.stream().filter(e -> e.supply() && e.kind() != Kind.ON_HAND)
                    .sorted(Comparator.comparing(Event::date)).toList());
            Set<Event> used = Collections.newSetFromMap(new IdentityHashMap<>());
            Map<Event, LocalDate> effective = new IdentityHashMap<>();
            List<Map<String, Object>> messages = new ArrayList<>();
            TreeMap<LocalDate, BigDecimal> projected = new TreeMap<>();
            BigDecimal balance = onHand.subtract(safety);
            List<PlannedOrder> planned = new ArrayList<>();
            for (LocalDate d : dates) {
                for (Event r : receipts) {
                    if (r.date().equals(d) && used.add(r)) {
                        balance = balance.add(r.qty());
                        effective.put(r, d);
                    }
                }
                for (Event e : events) {
                    if (!e.supply() && e.date().equals(d)) {
                        balance = balance.subtract(e.qty());
                    }
                }
                while (balance.compareTo(EPS.negate()) < 0) {
                    Event next = receipts.stream().filter(r -> !used.contains(r) && r.date().isAfter(d)).findFirst().orElse(null);
                    if (next == null) {
                        break;
                    }
                    used.add(next);
                    effective.put(next, d);
                    balance = balance.add(next.qty());
                    messages.add(map("type", "RescheduleIn", "source", next.kind().name(), "refId", next.refId(), "refNumber", next.refNumber(),
                            "fromDate", next.date().toString(), "toDate", d.toString(), "quantity", qty(next.qty())));
                }
                if (balance.compareTo(EPS.negate()) < 0) {
                    BigDecimal q = lotSize(balance.negate(), plan);
                    LocalDate release = d.minusDays(lead);
                    planned.add(new PlannedOrder(release, d, q, release.isBefore(today)));
                    balance = balance.add(q);
                }
                projected.put(d, balance);
            }
            // Pembelian terjadwal (PO/SPP) yang tidak dibutuhkan: dari yang paling akhir, bila saldo proyeksi sejak tanggal
            // efektifnya tetap ≥ kuantitasnya, pembelian itu bisa ditunda/dibatalkan tanpa membuat kekurangan.
            // Hanya PO/SPP: SPK tanpa permintaan biasanya produksi untuk stok yang disengaja.
            List<Event> latestFirst = new ArrayList<>(receipts.stream().filter(r -> r.kind() == Kind.PURCHASE || r.kind() == Kind.REQUISITION).toList());
            latestFirst.sort(Comparator.comparing((Event r) -> effective.getOrDefault(r, r.date())).reversed());
            for (Event r : latestFirst) {
                LocalDate eff = effective.getOrDefault(r, r.date());
                var after = projected.tailMap(eff, true);
                BigDecimal minAfter = after.values().stream().min(BigDecimal::compareTo).orElse(BigDecimal.ZERO);
                if (minAfter.compareTo(r.qty().subtract(EPS)) >= 0) {
                    messages.add(map("type", "Excess", "source", r.kind().name(), "refId", r.refId(), "refNumber", r.refNumber(),
                            "fromDate", r.date().toString(), "toDate", null, "quantity", qty(r.qty())));
                    after.replaceAll((k, v) -> v.subtract(r.qty()));
                }
            }
            messageCount += messages.size();

            String action = "None";
            BigDecimal suggested = planned.stream().map(PlannedOrder::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (!planned.isEmpty()) {
                if (bom != null) {
                    action = "Produce";
                    produce++;
                    // Bahan dibutuhkan pada tanggal mulai (rilis) rencana produksi.
                    for (PlannedOrder p : planned) {
                        LocalDate need = p.releaseDate().isBefore(today) ? today : p.releaseDate();
                        for (Component c : bom.components()) {
                            byItem.computeIfAbsent(c.itemId(), k -> new ArrayList<>())
                                    .add(new Event(c.itemId(), need, c.perOutput().multiply(p.quantity(), MC), Kind.DEPENDENT));
                            parents.computeIfAbsent(c.itemId(), k -> new LinkedHashSet<>()).add(it.name());
                        }
                    }
                } else {
                    action = "Buy";
                    buy++;
                    buyValue = buyValue.add(suggested.multiply(it.avgCost(), MC));
                }
                if (planned.stream().anyMatch(PlannedOrder::late)) {
                    late++;
                }
            }

            BigDecimal so = totals.getOrDefault(Kind.SALES, BigDecimal.ZERO);
            BigDecimal spk = totals.getOrDefault(Kind.ORDERS, BigDecimal.ZERO);
            BigDecimal dep = totals.getOrDefault(Kind.DEPENDENT, BigDecimal.ZERO);
            BigDecimal supOrders = totals.getOrDefault(Kind.PRODUCTION, BigDecimal.ZERO);
            BigDecimal supPurchase = totals.getOrDefault(Kind.PURCHASE, BigDecimal.ZERO);
            BigDecimal supRequested = totals.getOrDefault(Kind.REQUISITION, BigDecimal.ZERO);
            BigDecimal gross = so.add(spk).add(dep);
            BigDecimal net = gross.add(safety).subtract(onHand).subtract(supOrders).subtract(supPurchase).subtract(supRequested);
            boolean relevant = gross.signum() > 0 || safety.signum() > 0 || supOrders.signum() > 0 || supPurchase.signum() > 0
                    || supRequested.signum() > 0;
            if (!relevant) {
                continue;
            }
            PlannedOrder first = planned.isEmpty() ? null : planned.get(0);
            rows.add(map(
                    "itemId", id, "itemCode", it.code(), "itemName", it.name(), "unit", it.unit(),
                    "level", ordering.level().getOrDefault(id, 0),
                    "action", action,
                    "bomId", bom == null ? null : bom.id(),
                    "bomLabel", bom == null ? null : bom.bomNumber() + " v" + bom.version(),
                    "salesDemand", qty(so), "orderDemand", qty(spk), "dependentDemand", qty(dep),
                    "dependentFrom", parents.getOrDefault(id, Set.of()),
                    "safetyStock", qty(safety), "grossDemand", qty(gross),
                    "onHand", qty(it.onHand()), "orderSupply", qty(supOrders), "purchaseSupply", qty(supPurchase), "requisitionSupply", qty(supRequested),
                    "net", qty(net), "suggestedQty", qty(suggested),
                    "plannedOrders", planned.stream().map(PlannedOrder::json).toList(),
                    "messages", messages,
                    "releaseDate", first == null ? null : first.releaseDate().toString(),
                    "dueDate", first == null ? null : first.dueDate().toString(),
                    "late", planned.stream().anyMatch(PlannedOrder::late),
                    "leadDays", lead, "minOrderQty", plan.minOrderQty() == null ? null : qty(plan.minOrderQty()),
                    "orderMultiple", plan.orderMultiple() == null ? null : qty(plan.orderMultiple()),
                    "averageCost", it.avgCost().setScale(2, RoundingMode.HALF_UP),
                    "suggestedValue", suggested.multiply(it.avgCost(), MC).setScale(2, RoundingMode.HALF_UP)));
        }
        rows.sort(Comparator.<Map<String, Object>>comparingInt(r -> rank((String) r.get("action")))
                .thenComparing(r -> r.get("releaseDate") == null ? "9999" : (String) r.get("releaseDate"))
                .thenComparingInt(r -> (Integer) r.get("level"))
                .thenComparing(r -> ((String) r.get("itemName")).toLowerCase()));
        List<String> warnings = new ArrayList<>();
        if (!ordering.cyclic().isEmpty()) {
            List<String> names = ordering.cyclic().stream().map(cid -> items.get(cid).name()).limit(10).toList();
            warnings.add("BOM melingkar (item memakai dirinya sendiri lewat komponen): " + String.join(", ", names)
                    + ". Item ini tidak direncanakan; perbaiki BOM-nya.");
        }
        log.info("MRP run items={} rows={} produce={} buy={} late={}", items.size(), rows.size(), produce, buy, late);
        return map("rows", rows, "warnings", warnings, "generatedAt", Instant.now().toString(), "today", today.toString(),
                "includeSales", includeSales, "includeSafety", includeSafety,
                "summary", map("produce", produce, "buy", buy, "late", late, "messages", messageCount,
                        "buyValue", buyValue.setScale(2, RoundingMode.HALF_UP)));
    }

    private static int rank(String action) {
        return switch (action) {
            case "Produce" -> 0;
            case "Buy" -> 1;
            default -> 2;
        };
    }

    // ───────────────────────────── parameter perencanaan ─────────────────────────────

    /** GET /mrp/items/:itemId. */
    @ErpTx(readOnly = true)
    public Map<String, Object> itemPlanning(String itemId) {
        List<Map<String, Object>> item = jdbc.queryForList("SELECT name, unit FROM inventory_items WHERE id = :id", map("id", itemId));
        if (item.isEmpty()) {
            throw ErpException.notFound("Item tidak ditemukan.");
        }
        Planning p = planning().getOrDefault(itemId, Planning.NONE);
        return map("itemId", itemId, "itemName", item.get(0).get("name"), "unit", item.get(0).get("unit"),
                "purchaseLeadDays", p.purchaseLeadDays(), "productionLeadDays", p.productionLeadDays(),
                "minOrderQty", p.minOrderQty() == null ? null : qty(p.minOrderQty()), "orderMultiple", p.orderMultiple() == null ? null : qty(p.orderMultiple()));
    }

    /** PUT /mrp/items/:itemId. */
    @ErpTx
    public Map<String, Object> updateItemPlanning(String itemId, MfgRequests.PlanningInput b) {
        itemPlanning(itemId);
        jdbc.update("INSERT INTO item_planning (item_id, purchase_lead_days, production_lead_days, min_order_qty, order_multiple, updated_at) "
                + "VALUES (:id, :pl, :ml, :moq, :mult, " + MfgSql.NOW_UTC + ") ON CONFLICT (item_id) DO UPDATE SET purchase_lead_days = EXCLUDED.purchase_lead_days, "
                + "production_lead_days = EXCLUDED.production_lead_days, min_order_qty = EXCLUDED.min_order_qty, order_multiple = EXCLUDED.order_multiple, "
                + "updated_at = EXCLUDED.updated_at",
                map("id", itemId, "pl", b.purchaseLeadDays() == null ? 0 : b.purchaseLeadDays(), "ml", b.productionLeadDays() == null ? 0 : b.productionLeadDays(),
                        "moq", b.minOrderQty(), "mult", b.orderMultiple()));
        return itemPlanning(itemId);
    }

    // ───────────────────────────── tindak lanjut ─────────────────────────────

    /** POST /mrp/orders — SPK Draft per baris saran produksi (BOM default bila tidak disebut), dengan jadwal per baris. */
    @ErpTx
    public Map<String, Object> createOrders(List<MfgRequests.MrpLine> lines, String warehouseId, String plannedStart, String plannedEnd, String userId) {
        if (lines == null || lines.isEmpty()) {
            throw ErpException.business("Pilih minimal satu saran produksi.");
        }
        List<Map<String, Object>> created = new ArrayList<>();
        String today = ErpDates.businessToday().toString();
        for (MfgRequests.MrpLine l : lines) {
            if (l.quantity() == null || l.quantity().signum() <= 0) {
                throw ErpException.business("Kuantitas SPK harus lebih dari 0.");
            }
            String start = MfgSql.has(l.plannedStart()) ? l.plannedStart() : plannedStart;
            String end = MfgSql.has(l.plannedEnd()) ? l.plannedEnd() : plannedEnd;
            LocalDate s = MfgSql.optionalDate(start, "Rencana mulai");
            LocalDate e = MfgSql.optionalDate(end, "Rencana selesai");
            if (s != null && e != null && e.isBefore(s)) {
                throw ErpException.business("Rencana selesai tidak boleh sebelum rencana mulai.");
            }
            Map<String, Object> o = orders.create(new MfgRequests.OrderInput(today, l.itemId(), l.bomId(), l.quantity(), warehouseId, MfgSql.text(s),
                    MfgSql.text(e), null, "Dari perencanaan MRP"), userId);
            created.add(map("id", o.get("id"), "orderNumber", o.get("orderNumber"), "itemName", o.get("itemName"),
                    "plannedQty", o.get("plannedQty"), "unit", o.get("unit")));
        }
        return map("orders", created);
    }

    /** POST /mrp/requisition — satu SPP Draft berisi saran beli. */
    @ErpTx
    public Map<String, Object> createRequisition(List<MfgRequests.MrpLine> lines, String warehouseId, String neededBy, String userId, boolean superAdmin) {
        if (lines == null || lines.isEmpty()) {
            throw ErpException.business("Pilih minimal satu saran beli.");
        }
        List<PrRequests.ItemInput> items = new ArrayList<>();
        for (MfgRequests.MrpLine l : lines) {
            if (l.quantity() == null || l.quantity().signum() <= 0) {
                throw ErpException.business("Kuantitas SPP harus lebih dari 0.");
            }
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT name, unit, average_cost FROM inventory_items WHERE id = :id",
                    map("id", l.itemId()));
            if (rows.isEmpty()) {
                throw ErpException.business("Item tidak ditemukan.");
            }
            Map<String, Object> r = rows.get(0);
            items.add(new PrRequests.ItemInput(l.itemId(), (String) r.get("name"), l.quantity().setScale(3, RoundingMode.HALF_UP), (String) r.get("unit"),
                    num(r.get("average_cost")).setScale(2, RoundingMode.HALF_UP), null, "Saran MRP"));
        }
        String today = ErpDates.businessToday().toString();
        String need = MfgSql.has(neededBy) && MfgSql.date(neededBy, "Tanggal dibutuhkan").toString().compareTo(today) >= 0
                ? MfgSql.date(neededBy, "Tanggal dibutuhkan").toString() : null;
        return requisitions.create(new PrRequests.RequisitionInput(today, "Produksi", need, MfgSql.blankToNull(warehouseId),
                "Kebutuhan bahan dari perencanaan MRP", null, items), userId, false, superAdmin);
    }

    // ───────────────────────────── struktur BOM bertingkat ─────────────────────────────

    /**
     * GET /boms/:id/explode?qty= — struktur bertingkat untuk {@code qty} hasil: komponen yang punya BOM default aktif
     * ikut dipecah sampai bahan dasar. Biaya bahan dasar dari harga rata-rata.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> explode(String bomId, BigDecimal quantity) {
        List<Map<String, Object>> head = jdbc.queryForList("SELECT b.id, b.item_id, b.output_qty, b.bom_number, b.version, i.name, i.unit "
                + "FROM boms b JOIN inventory_items i ON i.id = b.item_id WHERE b.id = :id", map("id", bomId));
        if (head.isEmpty()) {
            throw ErpException.notFound("BOM tidak ditemukan.");
        }
        Map<String, Object> h = head.get(0);
        BigDecimal q = quantity == null || quantity.signum() <= 0 ? num(h.get("output_qty")) : quantity;
        Map<String, Item> items = items();
        Map<String, Bom> boms = defaultBoms();
        List<Map<String, Object>> rows = new ArrayList<>();
        Map<String, BigDecimal> raw = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        // Akar memakai BOM yang diminta (belum tentu default).
        List<Component> rootComponents = new ArrayList<>();
        BigDecimal base = num(h.get("output_qty"));
        for (Map<String, Object> r : jdbc.queryForList("SELECT item_id, quantity, scrap_pct FROM bom_lines WHERE bom_id = :id AND line_type = 'Input' "
                + "ORDER BY line_no", map("id", bomId))) {
            rootComponents.add(new Component((String) r.get("item_id"), num(r.get("quantity"))
                    .multiply(BigDecimal.ONE.add(num(r.get("scrap_pct")).divide(HUNDRED, MC)), MC).divide(base, MC)));
        }
        Set<String> path = new LinkedHashSet<>();
        path.add((String) h.get("item_id"));
        walk(rootComponents, q, 1, path, items, boms, rows, raw, warnings);
        BigDecimal cost = BigDecimal.ZERO;
        List<Map<String, Object>> materials = new ArrayList<>();
        for (Map.Entry<String, BigDecimal> e : raw.entrySet()) {
            Item it = items.get(e.getKey());
            BigDecimal value = it == null ? BigDecimal.ZERO : e.getValue().multiply(it.avgCost(), MC);
            cost = cost.add(value);
            materials.add(map("itemId", e.getKey(), "itemCode", it == null ? null : it.code(), "itemName", it == null ? e.getKey() : it.name(),
                    "unit", it == null ? null : it.unit(), "quantity", qty(e.getValue()), "onHand", it == null ? null : qty(it.onHand()),
                    "value", value.setScale(2, RoundingMode.HALF_UP)));
        }
        return map("bomId", bomId, "bomLabel", h.get("bom_number") + " v" + h.get("version"), "itemName", h.get("name"), "unit", h.get("unit"),
                "quantity", qty(q), "rows", rows, "materials", materials, "materialCost", cost.setScale(2, RoundingMode.HALF_UP),
                "unitCost", q.signum() > 0 ? cost.divide(q, 2, RoundingMode.HALF_UP) : BigDecimal.ZERO, "warnings", warnings);
    }

    private void walk(List<Component> components, BigDecimal quantity, int level, Set<String> path, Map<String, Item> items, Map<String, Bom> boms,
                      List<Map<String, Object>> rows, Map<String, BigDecimal> raw, List<String> warnings) {
        for (Component c : components) {
            BigDecimal need = c.perOutput().multiply(quantity, MC);
            Item it = items.get(c.itemId());
            Bom sub = boms.get(c.itemId());
            boolean cyclic = path.contains(c.itemId());
            boolean expand = sub != null && !cyclic && level < MAX_DEPTH;
            rows.add(map("level", level, "itemId", c.itemId(), "itemCode", it == null ? null : it.code(), "itemName", it == null ? c.itemId() : it.name(),
                    "unit", it == null ? null : it.unit(), "quantity", qty(need), "onHand", it == null ? null : qty(it.onHand()),
                    "manufactured", sub != null, "bomLabel", sub == null ? null : sub.bomNumber() + " v" + sub.version()));
            if (cyclic) {
                warnings.add("BOM melingkar pada " + (it == null ? c.itemId() : it.name()) + "; struktur di bawahnya tidak dipecah.");
            }
            if (expand) {
                path.add(c.itemId());
                walk(sub.components(), need, level + 1, path, items, boms, rows, raw, warnings);
                path.remove(c.itemId());
            } else {
                raw.merge(c.itemId(), need, BigDecimal::add);
            }
        }
    }
}
