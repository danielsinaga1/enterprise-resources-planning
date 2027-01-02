package id.neravoxa.erp.manufacturing;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.routing.ErpRoutingService;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.manufacturing.MfgRequests.BomInput;
import id.neravoxa.erp.manufacturing.MfgRequests.BomLineInput;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static id.neravoxa.erp.manufacturing.MfgSql.blankToNull;
import static id.neravoxa.erp.manufacturing.MfgSql.iso;
import static id.neravoxa.erp.manufacturing.MfgSql.map;
import static id.neravoxa.erp.manufacturing.MfgSql.num;
import static id.neravoxa.erp.manufacturing.MfgSql.qty;

/**
 * BOM (Bill of Materials): resep produk per versi — bahan (dengan toleransi susut) dan produk samping per kuantitas dasar
 * hasil, plus urutan proses. Satu BOM aktif per produk menjadi default untuk SPK baru. Estimasi biaya bahan per satuan
 * memakai harga rata-rata persediaan saat ini dikurangi nilai produk samping.
 */
@Slf4j
@Service
public class ErpBomService {

    private static final MathContext MC = new MathContext(20, RoundingMode.HALF_UP);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final ErpRoutingService routing;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpBomService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers, ErpRoutingService routing) {
        this.routing = routing;
        this.jdbc = jdbc;
        this.numbers = numbers;
    }

    /** Estimasi biaya bahan bersih per satuan hasil (SQL; alias BOM {@code b}). */
    private static final String UNIT_COST = "(SELECT COALESCE(SUM(CASE WHEN bl.line_type = 'Input' "
            + "THEN bl.quantity * (1 + bl.scrap_pct / 100) * ci.average_cost ELSE -bl.quantity * COALESCE(bl.unit_value, 0) END), 0) "
            + "FROM bom_lines bl JOIN inventory_items ci ON ci.id = bl.item_id WHERE bl.bom_id = b.id) / b.output_qty";

    private static final String COLUMNS = "b.id, b.bom_number AS \"bomNumber\", b.item_id AS \"itemId\", i.code AS \"itemCode\", "
            + "i.name AS \"itemName\", i.unit, b.version, b.name, b.output_qty AS \"outputQty\", b.is_active AS \"isActive\", "
            + "b.is_default AS \"isDefault\", b.notes, " + iso("b.updated_at") + " AS \"updatedAt\", "
            + "(SELECT CAST(count(*) AS int) FROM bom_lines bl WHERE bl.bom_id = b.id AND bl.line_type = 'Input') AS \"inputCount\", "
            + "(SELECT CAST(count(*) AS int) FROM bom_lines bl WHERE bl.bom_id = b.id AND bl.line_type = 'ByProduct') AS \"byProductCount\", "
            + "(SELECT CAST(count(*) AS int) FROM production_orders po WHERE po.bom_id = b.id) AS \"orderCount\", "
            + UNIT_COST + " AS \"unitCost\"";
    private static final String FROM = " FROM boms b JOIN inventory_items i ON i.id = b.item_id";

    private static void shape(Map<String, Object> r) {
        r.put("outputQty", qty(num(r.get("outputQty"))));
        r.put("unitCost", num(r.get("unitCost")).setScale(2, RoundingMode.HALF_UP));
    }

    /** GET /boms (?search, itemId, active=true). */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        em.flush();
        ListQuery.Paging paging = ListQuery.paging(query, 25, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String itemId = ListQuery.str(query, "itemId");
        if (itemId != null) {
            where.append(" AND b.item_id = :item");
            p.put("item", itemId);
        }
        if (ListQuery.bool(query, "active")) {
            where.append(" AND b.is_active = TRUE");
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (b.bom_number ILIKE :like OR b.version ILIKE :like OR b.name ILIKE :like OR i.code ILIKE :like OR i.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where
                + " ORDER BY i.name, b.is_default DESC, b.is_active DESC, b.version LIMIT :limit OFFSET :offset", p);
        rows.forEach(ErpBomService::shape);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** GET /boms/options?itemId= — BOM aktif sebuah produk (default dulu) untuk form SPK. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> options(String itemId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE b.item_id = :item AND b.is_active = TRUE "
                + "ORDER BY b.is_default DESC, b.version", map("item", itemId));
        rows.forEach(ErpBomService::shape);
        return rows;
    }

    /** Header BOM (lempar 404 bila tidak ada). */
    Map<String, Object> header(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE b.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("BOM tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        shape(r);
        return r;
    }

    /** GET /boms/:id — header, baris (dengan harga rata-rata & nilai baris), proses, dan ringkasan biaya. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        em.flush();
        Map<String, Object> b = header(id);
        List<Map<String, Object>> lines = jdbc.queryForList("SELECT l.id, l.line_no AS \"lineNo\", l.line_type AS \"lineType\", l.item_id AS \"itemId\", "
                + "i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, l.quantity, l.scrap_pct AS \"scrapPct\", l.unit_value AS \"unitValue\", "
                + "l.notes, i.average_cost AS \"averageCost\", i.is_active AS \"itemActive\" FROM bom_lines l JOIN inventory_items i ON i.id = l.item_id "
                + "WHERE l.bom_id = :id ORDER BY CASE l.line_type WHEN 'Input' THEN 0 ELSE 1 END, l.line_no", map("id", id));
        BigDecimal material = BigDecimal.ZERO;
        BigDecimal byProducts = BigDecimal.ZERO;
        for (Map<String, Object> l : lines) {
            BigDecimal q = num(l.get("quantity"));
            BigDecimal scrap = num(l.get("scrapPct"));
            BigDecimal value;
            if ("Input".equals(l.get("lineType"))) {
                BigDecimal gross = q.multiply(BigDecimal.ONE.add(scrap.divide(HUNDRED, MC)), MC);
                value = gross.multiply(num(l.get("averageCost")), MC);
                material = material.add(value);
                l.put("grossQty", qty(gross));
            } else {
                value = q.multiply(num(l.get("unitValue")), MC);
                byProducts = byProducts.add(value);
            }
            l.put("quantity", qty(q));
            l.put("scrapPct", scrap.stripTrailingZeros().scale() < 0 ? scrap.setScale(0) : scrap.stripTrailingZeros());
            l.put("lineValue", value.setScale(2, RoundingMode.HALF_UP));
        }
        BigDecimal output = num(b.get("outputQty"));
        BigDecimal net = material.subtract(byProducts);
        b.put("lines", lines);
        b.put("processes", jdbc.queryForList("SELECT p.id, p.name FROM bom_processes bp JOIN production_processes p ON p.id = bp.process_id "
                + "WHERE bp.bom_id = :id ORDER BY bp.sort_order, p.name", map("id", id)));
        b.put("cost", map("materialCost", material.setScale(2, RoundingMode.HALF_UP), "byProductValue", byProducts.setScale(2, RoundingMode.HALF_UP),
                "netCost", net.setScale(2, RoundingMode.HALF_UP),
                "unitCost", output.signum() > 0 ? net.divide(output, MC).setScale(2, RoundingMode.HALF_UP) : BigDecimal.ZERO));
        return b;
    }

    // ───────────────────────────── tulis ─────────────────────────────

    private void assertItem(String itemId, String label) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT name, is_active FROM inventory_items WHERE id = :id", map("id", itemId));
        if (rows.isEmpty()) {
            throw ErpException.business(label + " tidak ditemukan.");
        }
        if (!Boolean.TRUE.equals(rows.get(0).get("is_active"))) {
            throw ErpException.business(label + " '" + rows.get(0).get("name") + "' tidak aktif.");
        }
    }

    private List<String> processIds(BomInput b) {
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(b.processIds() == null ? List.of() : b.processIds()));
        for (String pid : ids) {
            Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM production_processes WHERE id = :id", map("id", pid), Integer.class);
            if (n == null || n == 0) {
                throw ErpException.business("Proses produksi tidak ditemukan.");
            }
        }
        return ids;
    }

    private void assertUniqueVersion(String itemId, String version, String selfId) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM boms WHERE item_id = :item AND upper(version) = upper(:v) AND id <> :self",
                map("item", itemId, "v", version, "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Versi " + version + " sudah ada untuk produk ini.");
        }
    }

    /**
     * BOM tidak boleh melingkar: tidak ada bahan yang — lewat BOM default aktif komponennya, berapa pun tingkatnya —
     * memakai produk ini lagi.
     */
    private void assertNoCycle(String productId, List<String> componentIds) {
        Map<String, List<String>> children = new java.util.HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT b.item_id, l.item_id AS child FROM bom_lines l JOIN boms b ON b.id = l.bom_id "
                + "WHERE b.is_default = TRUE AND b.is_active = TRUE AND l.line_type = 'Input' AND b.item_id <> :p", map("p", productId))) {
            children.computeIfAbsent((String) r.get("item_id"), k -> new ArrayList<>()).add((String) r.get("child"));
        }
        for (String start : componentIds) {
            java.util.Deque<String> stack = new java.util.ArrayDeque<>(List.of(start));
            Set<String> seen = new LinkedHashSet<>();
            while (!stack.isEmpty()) {
                String id = stack.pop();
                if (id.equals(productId)) {
                    String name = jdbc.queryForObject("SELECT name FROM inventory_items WHERE id = :id", map("id", start), String.class);
                    throw ErpException.business("BOM melingkar: " + name + " (lewat BOM-nya) memakai produk ini lagi. Periksa BOM komponennya.");
                }
                if (seen.add(id)) {
                    stack.addAll(children.getOrDefault(id, List.of()));
                }
            }
        }
    }

    private static List<String> inputIds(BomInput b) {
        return b.lines().stream().filter(l -> "Input".equals(l.lineType())).map(BomLineInput::itemId).toList();
    }

    private void writeLines(String bomId, BomInput b, List<String> processIds) {
        jdbc.update("DELETE FROM bom_lines WHERE bom_id = :id", map("id", bomId));
        jdbc.update("DELETE FROM bom_processes WHERE bom_id = :id", map("id", bomId));
        int n = 1;
        for (BomLineInput l : b.lines()) {
            assertItem(l.itemId(), "Item baris " + n);
            boolean input = "Input".equals(l.lineType());
            jdbc.update("INSERT INTO bom_lines (id, bom_id, line_no, line_type, item_id, quantity, scrap_pct, unit_value, notes) "
                    + "VALUES (:id, :bom, :no, :type, :item, :q, :scrap, :value, :notes)",
                    map("id", UUID.randomUUID().toString(), "bom", bomId, "no", n, "type", l.lineType(), "item", l.itemId(),
                            "q", l.quantity().setScale(4, RoundingMode.HALF_UP), "scrap", input && l.scrapPct() != null ? l.scrapPct() : BigDecimal.ZERO,
                            "value", input ? null : (l.unitValue() == null ? BigDecimal.ZERO : l.unitValue()), "notes", blankToNull(l.notes())));
            n++;
        }
        int sort = 0;
        for (String pid : processIds) {
            jdbc.update("INSERT INTO bom_processes (bom_id, process_id, sort_order) VALUES (:bom, :p, :s)", map("bom", bomId, "p", pid, "s", sort++));
        }
    }

    /**
     * Default BOM per produk: BOM nonaktif tidak pernah default; BOM aktif menjadi default bila diminta atau bila produk
     * belum punya default. Produk yang punya BOM aktif selalu punya tepat satu default.
     */
    private void applyDefault(String bomId, String itemId, boolean requested, boolean active) {
        if (!active) {
            jdbc.update("UPDATE boms SET is_default = FALSE WHERE id = :id", map("id", bomId));
            promoteIfNoDefault(itemId);
            return;
        }
        Integer others = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM boms WHERE item_id = :item AND is_default = TRUE AND id <> :id",
                map("item", itemId, "id", bomId), Integer.class);
        if (requested || others == null || others == 0) {
            jdbc.update("UPDATE boms SET is_default = FALSE WHERE item_id = :item AND id <> :id AND is_default = TRUE", map("item", itemId, "id", bomId));
            jdbc.update("UPDATE boms SET is_default = TRUE WHERE id = :id", map("id", bomId));
        }
    }

    /** Bila produk tidak lagi punya default, BOM aktif yang terakhir diubah menjadi default. */
    private void promoteIfNoDefault(String itemId) {
        jdbc.update("UPDATE boms SET is_default = TRUE WHERE id = (SELECT id FROM boms WHERE item_id = :item AND is_active = TRUE "
                + "ORDER BY updated_at DESC, version DESC LIMIT 1) AND NOT EXISTS (SELECT 1 FROM boms WHERE item_id = :item AND is_default = TRUE)",
                map("item", itemId));
    }

    /** POST /boms. */
    @ErpTx
    public Map<String, Object> create(BomInput b, String userId) {
        assertItem(b.itemId(), "Produk");
        String version = b.version().trim();
        assertUniqueVersion(b.itemId(), version, null);
        if (b.isActive() == null || b.isActive()) {
            assertNoCycle(b.itemId(), inputIds(b));
        }
        List<String> processIds = processIds(b);
        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("BOM", Instant.now(), "boms", "bom_number");
        boolean active = b.isActive() == null || b.isActive();
        jdbc.update("INSERT INTO boms (id, bom_number, item_id, version, name, output_qty, is_active, is_default, notes, created_by_id, updated_by_id, "
                + "created_at, updated_at) VALUES (:id, :no, :item, :v, :name, :out, :active, FALSE, :notes, :uid, :uid, " + MfgSql.NOW_UTC + ", "
                + MfgSql.NOW_UTC + ")",
                map("id", id, "no", number, "item", b.itemId(), "v", version, "name", blankToNull(b.name()), "out", b.outputQty().setScale(3, RoundingMode.HALF_UP),
                        "active", active, "notes", blankToNull(b.notes()), "uid", userId));
        writeLines(id, b, processIds);
        applyDefault(id, b.itemId(), Boolean.TRUE.equals(b.isDefault()), active);
        log.info("BOM {} created item={} version={}", number, b.itemId(), version);
        return get(id);
    }

    /** PUT /boms/:id — SPK yang sudah dibuat memakai salinan kebutuhannya sendiri, jadi perubahan BOM tidak memengaruhinya. */
    @ErpTx
    public Map<String, Object> update(String id, BomInput b, String userId) {
        Map<String, Object> current = header(id);
        if (!b.itemId().equals(current.get("itemId")) && ((Number) current.get("orderCount")).intValue() > 0) {
            throw ErpException.business("Produk BOM yang sudah dipakai SPK tidak bisa diganti. Buat BOM baru untuk produk lain.");
        }
        assertItem(b.itemId(), "Produk");
        String version = b.version().trim();
        assertUniqueVersion(b.itemId(), version, id);
        List<String> processIds = processIds(b);
        boolean active = b.isActive() == null || b.isActive();
        if (active) {
            assertNoCycle(b.itemId(), inputIds(b));
        }
        jdbc.update("UPDATE boms SET item_id = :item, version = :v, name = :name, output_qty = :out, is_active = :active, notes = :notes, "
                + "updated_by_id = :uid, updated_at = " + MfgSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "item", b.itemId(), "v", version, "name", blankToNull(b.name()), "out", b.outputQty().setScale(3, RoundingMode.HALF_UP),
                        "active", active, "notes", blankToNull(b.notes()), "uid", userId));
        writeLines(id, b, processIds);
        applyDefault(id, b.itemId(), Boolean.TRUE.equals(b.isDefault()), active);
        if (!b.itemId().equals(current.get("itemId"))) {
            promoteIfNoDefault((String) current.get("itemId"));
        }
        return get(id);
    }

    /** POST /boms/:id/copy — versi baru (bukan default) dengan baris & proses yang sama. */
    @ErpTx
    public Map<String, Object> copy(String id, String version, String userId) {
        Map<String, Object> src = get(id);
        String itemId = (String) src.get("itemId");
        assertUniqueVersion(itemId, version.trim(), null);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = (List<Map<String, Object>>) src.get("lines");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> processes = (List<Map<String, Object>>) src.get("processes");
        List<BomLineInput> copied = new ArrayList<>();
        for (Map<String, Object> l : lines) {
            copied.add(new BomLineInput((String) l.get("lineType"), (String) l.get("itemId"), num(l.get("quantity")), num(l.get("scrapPct")),
                    l.get("unitValue") == null ? null : num(l.get("unitValue")), (String) l.get("notes")));
        }
        BomInput in = new BomInput(itemId, version.trim(), (String) src.get("name"), num(src.get("outputQty")), true, false, (String) src.get("notes"),
                copied, processes.stream().map(p -> (String) p.get("id")).toList());
        Map<String, Object> created = create(in, userId);
        routing.copyRouting(id, (String) created.get("id"));
        return created;
    }

    /** POST /boms/:id/default. */
    @ErpTx
    public Map<String, Object> makeDefault(String id) {
        Map<String, Object> b = header(id);
        if (!Boolean.TRUE.equals(b.get("isActive"))) {
            throw ErpException.business("BOM nonaktif tidak bisa dijadikan default.");
        }
        applyDefault(id, (String) b.get("itemId"), true, true);
        return get(id);
    }

    /** DELETE /boms/:id — hanya bila belum dipakai SPK. */
    @ErpTx
    public void delete(String id) {
        Map<String, Object> b = header(id);
        if (((Number) b.get("orderCount")).intValue() > 0) {
            throw ErpException.business("BOM " + b.get("bomNumber") + " sudah dipakai SPK. Nonaktifkan saja bila tidak dipakai lagi.");
        }
        jdbc.update("DELETE FROM boms WHERE id = :id", map("id", id));
        promoteIfNoDefault((String) b.get("itemId"));
    }

    // ───────────────────────────── explosion ─────────────────────────────

    /** Baris kebutuhan SPK. */
    public record Requirement(String lineType, String itemId, BigDecimal requiredQty, BigDecimal scrapPct, BigDecimal unitValue, String notes) {
    }

    /** BOM aktif untuk produk (default bila {@code bomId} kosong); lempar bila tidak ada / tidak cocok. */
    Map<String, Object> resolve(String itemId, String bomId) {
        if (MfgSql.has(bomId)) {
            Map<String, Object> b = header(bomId);
            if (!itemId.equals(b.get("itemId"))) {
                throw ErpException.business("BOM " + b.get("bomNumber") + " bukan BOM produk ini.");
            }
            if (!Boolean.TRUE.equals(b.get("isActive"))) {
                throw ErpException.business("BOM " + b.get("bomNumber") + " tidak aktif.");
            }
            return b;
        }
        List<String> ids = jdbc.queryForList("SELECT id FROM boms WHERE item_id = :item AND is_active = TRUE ORDER BY is_default DESC, updated_at DESC LIMIT 1",
                map("item", itemId), String.class);
        if (ids.isEmpty()) {
            throw ErpException.business("Produk ini belum punya BOM aktif. Buat BOM dulu di tab BOM.");
        }
        return header(ids.get(0));
    }

    /**
     * Kebutuhan untuk {@code plannedQty}: bahan = qty BOM × rencana ÷ kuantitas dasar × (1 + susut%), produk samping =
     * qty BOM × rencana ÷ kuantitas dasar. Dibulatkan 3 desimal.
     */
    List<Requirement> explode(String bomId, BigDecimal plannedQty) {
        Map<String, Object> b = header(bomId);
        BigDecimal factor = plannedQty.divide(num(b.get("outputQty")), MC);
        List<Requirement> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Map<String, Object> l : jdbc.queryForList("SELECT line_type, item_id, quantity, scrap_pct, unit_value, notes FROM bom_lines "
                + "WHERE bom_id = :id ORDER BY CASE line_type WHEN 'Input' THEN 0 ELSE 1 END, line_no", map("id", bomId))) {
            String type = (String) l.get("line_type");
            BigDecimal scrap = num(l.get("scrap_pct"));
            BigDecimal q = num(l.get("quantity")).multiply(factor, MC);
            if ("Input".equals(type)) {
                q = q.multiply(BigDecimal.ONE.add(scrap.divide(HUNDRED, MC)), MC);
            }
            if (seen.add(type + "|" + l.get("item_id"))) {
                out.add(new Requirement(type, (String) l.get("item_id"), q.setScale(3, RoundingMode.HALF_UP), scrap,
                        l.get("unit_value") == null ? null : num(l.get("unit_value")), (String) l.get("notes")));
            }
        }
        return out;
    }

    /** Proses BOM berurutan (disalin ke draft data produksi). */
    List<String> processIdsOf(String bomId) {
        return jdbc.queryForList("SELECT process_id FROM bom_processes WHERE bom_id = :id ORDER BY sort_order", map("id", bomId), String.class);
    }

    static String businessToday() {
        return ErpDates.businessToday().toString();
    }
}
