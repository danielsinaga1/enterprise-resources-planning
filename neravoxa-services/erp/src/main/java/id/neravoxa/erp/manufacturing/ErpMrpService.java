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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static id.neravoxa.erp.manufacturing.MfgSql.EPS;
import static id.neravoxa.erp.manufacturing.MfgSql.map;
import static id.neravoxa.erp.manufacturing.MfgSql.num;
import static id.neravoxa.erp.manufacturing.MfgSql.qty;

/**
 * MRP (Material Requirements Planning) bertingkat, tanpa pembagian waktu.
 *
 * <pre>
 *   Permintaan  : sisa SO terbuka (opsional) + sisa kebutuhan bahan SPK terbuka + permintaan turunan dari rencana
 *                 produksi item induk + stok minimum (opsional).
 *   Pasokan     : stok sendiri (semua gudang) + sisa hasil SPK terbuka + sisa PO terbuka + sisa SPP terbuka yang
 *                 belum dipesan.
 *   Bersih      : permintaan − pasokan. Item ber-BOM default aktif → saran produksi (SPK); bahan BOM-nya menjadi
 *                 permintaan turunan level berikutnya (× (1 + susut%)). Item tanpa BOM → saran beli (SPP).
 *   Urutan      : low-level code (induk sebelum komponen) dari graf BOM default; item dalam siklus BOM dilaporkan
 *                 dan tidak direncanakan.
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

    private Map<String, BigDecimal> sumBy(String sql) {
        Map<String, BigDecimal> out = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(sql, map())) {
            BigDecimal v = num(r.get("qty"));
            if (v.compareTo(EPS) > 0) {
                out.merge((String) r.get("item_id"), v, BigDecimal::add);
            }
        }
        return out;
    }

    /** Sisa SO terbuka (barang, bukan jasa). */
    private Map<String, BigDecimal> salesDemand() {
        return sumBy("SELECT i.inventory_item_id AS item_id, SUM(GREATEST(i.quantity - i.delivered_qty, 0)) AS qty FROM sales_order_items i "
                + "JOIN sales_orders so ON so.id = i.sales_order_id WHERE so.status IN ('Submitted', 'PartiallyDelivered') "
                + "AND i.inventory_item_id IS NOT NULL AND COALESCE(i.item_type, 'product') = 'product' GROUP BY i.inventory_item_id");
    }

    /** Sisa kebutuhan bahan SPK terbuka (Draft/Released/InProgress). */
    private Map<String, BigDecimal> orderDemand() {
        return sumBy("SELECT l.item_id, SUM(GREATEST(l.required_qty - (SELECT COALESCE(SUM(ri.quantity), 0) FROM production_run_items ri "
                + "JOIN production_runs r ON r.id = ri.production_run_id WHERE r.production_order_id = o.id AND r.is_cancelled = FALSE "
                + "AND ri.item_id = l.item_id AND ri.line_type = 'Input'), 0)) AS qty FROM production_order_lines l "
                + "JOIN production_orders o ON o.id = l.production_order_id WHERE o.status IN ('Draft', 'Released', 'InProgress') "
                + "AND l.line_type = 'Input' GROUP BY l.item_id");
    }

    /** Sisa hasil SPK terbuka. */
    private Map<String, BigDecimal> orderSupply() {
        return sumBy("SELECT o.item_id, SUM(GREATEST(o.planned_qty - " + ErpProductionOrderService.PRODUCED + ", 0)) AS qty "
                + "FROM production_orders o WHERE o.status IN ('Draft', 'Released', 'InProgress') GROUP BY o.item_id");
    }

    /** Sisa PO terbuka (Draft/Submitted, belum ditutup). */
    private Map<String, BigDecimal> purchaseSupply() {
        return sumBy("SELECT i.inventory_item_id AS item_id, SUM(GREATEST(i.quantity - i.qty_received, 0)) AS qty FROM purchase_order_items i "
                + "JOIN purchase_orders po ON po.id = i.purchase_order_id WHERE po.status IN ('Draft', 'Submitted') AND po.closed_at IS NULL "
                + "AND i.inventory_item_id IS NOT NULL GROUP BY i.inventory_item_id");
    }

    /** Sisa SPP terbuka yang belum dipesan (Draft/PendingApproval/Approved). */
    private Map<String, BigDecimal> requisitionSupply() {
        return sumBy("SELECT i.inventory_item_id AS item_id, SUM(GREATEST(i.quantity - (SELECT COALESCE(SUM(k.quantity), 0) FROM pr_po_links k "
                + "JOIN purchase_orders po ON po.id = k.purchase_order_id WHERE k.requisition_item_id = i.id AND po.status <> 'Cancelled'), 0)) AS qty "
                + "FROM purchase_requisition_items i JOIN purchase_requisitions r ON r.id = i.requisition_id "
                + "WHERE r.status IN ('Draft', 'PendingApproval', 'Approved') AND i.inventory_item_id IS NOT NULL GROUP BY i.inventory_item_id");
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

    /** GET /mrp (?includeSales=false, includeSafety=false) — hasil perhitungan, tidak disimpan. */
    @ErpTx(readOnly = true)
    public Map<String, Object> run(boolean includeSales, boolean includeSafety) {
        em.flush();
        Map<String, Item> items = items();
        Map<String, Bom> boms = defaultBoms();
        Map<String, BigDecimal> sales = includeSales ? salesDemand() : Map.of();
        Map<String, BigDecimal> orderDemand = orderDemand();
        Map<String, BigDecimal> orderSupply = orderSupply();
        Map<String, BigDecimal> purchase = purchaseSupply();
        Map<String, BigDecimal> requested = requisitionSupply();
        Ordering ordering = ordering(items, boms);

        Map<String, BigDecimal> dependent = new HashMap<>();
        Map<String, Set<String>> parents = new HashMap<>();
        List<Map<String, Object>> rows = new ArrayList<>();
        int produce = 0;
        int buy = 0;
        BigDecimal buyValue = BigDecimal.ZERO;
        for (String id : ordering.order()) {
            Item it = items.get(id);
            BigDecimal so = sales.getOrDefault(id, BigDecimal.ZERO);
            BigDecimal spk = orderDemand.getOrDefault(id, BigDecimal.ZERO);
            BigDecimal dep = dependent.getOrDefault(id, BigDecimal.ZERO);
            BigDecimal safety = includeSafety ? it.minStock().max(BigDecimal.ZERO) : BigDecimal.ZERO;
            BigDecimal gross = so.add(spk).add(dep);
            BigDecimal supOrders = orderSupply.getOrDefault(id, BigDecimal.ZERO);
            BigDecimal supPurchase = purchase.getOrDefault(id, BigDecimal.ZERO);
            BigDecimal supRequested = requested.getOrDefault(id, BigDecimal.ZERO);
            BigDecimal supply = it.onHand().max(BigDecimal.ZERO).add(supOrders).add(supPurchase).add(supRequested);
            BigDecimal net = gross.add(safety).subtract(supply);
            Bom bom = boms.get(id);
            String action = "None";
            BigDecimal suggested = BigDecimal.ZERO;
            if (net.compareTo(EPS) > 0) {
                suggested = net.setScale(3, RoundingMode.UP);
                if (bom != null) {
                    action = "Produce";
                    produce++;
                    for (Component c : bom.components()) {
                        dependent.merge(c.itemId(), c.perOutput().multiply(suggested, MC), BigDecimal::add);
                        parents.computeIfAbsent(c.itemId(), k -> new LinkedHashSet<>()).add(it.name());
                    }
                } else {
                    action = "Buy";
                    buy++;
                    buyValue = buyValue.add(suggested.multiply(it.avgCost(), MC));
                }
            }
            boolean relevant = gross.signum() > 0 || safety.signum() > 0 || supOrders.signum() > 0 || supPurchase.signum() > 0
                    || supRequested.signum() > 0;
            if (!relevant) {
                continue;
            }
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
                    "averageCost", it.avgCost().setScale(2, RoundingMode.HALF_UP),
                    "suggestedValue", suggested.multiply(it.avgCost(), MC).setScale(2, RoundingMode.HALF_UP)));
        }
        rows.sort((a, b) -> {
            int c = Integer.compare(rank((String) a.get("action")), rank((String) b.get("action")));
            if (c != 0) {
                return c;
            }
            c = Integer.compare((Integer) a.get("level"), (Integer) b.get("level"));
            return c != 0 ? c : ((String) a.get("itemName")).compareToIgnoreCase((String) b.get("itemName"));
        });
        List<String> warnings = new ArrayList<>();
        if (!ordering.cyclic().isEmpty()) {
            List<String> names = ordering.cyclic().stream().map(id -> items.get(id).name()).limit(10).toList();
            warnings.add("BOM melingkar (item memakai dirinya sendiri lewat komponen): " + String.join(", ", names)
                    + ". Item ini tidak direncanakan; perbaiki BOM-nya.");
        }
        log.info("MRP run items={} rows={} produce={} buy={}", items.size(), rows.size(), produce, buy);
        return map("rows", rows, "warnings", warnings, "generatedAt", Instant.now().toString(),
                "includeSales", includeSales, "includeSafety", includeSafety,
                "summary", map("produce", produce, "buy", buy, "buyValue", buyValue.setScale(2, RoundingMode.HALF_UP)));
    }

    private static int rank(String action) {
        return switch (action) {
            case "Produce" -> 0;
            case "Buy" -> 1;
            default -> 2;
        };
    }

    // ───────────────────────────── tindak lanjut ─────────────────────────────

    /** POST /mrp/orders — SPK Draft per baris saran produksi (BOM default bila tidak disebut). */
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
            Map<String, Object> o = orders.create(new MfgRequests.OrderInput(today, l.itemId(), l.bomId(), l.quantity(), warehouseId, plannedStart,
                    plannedEnd, null, "Dari perencanaan MRP"), userId);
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
