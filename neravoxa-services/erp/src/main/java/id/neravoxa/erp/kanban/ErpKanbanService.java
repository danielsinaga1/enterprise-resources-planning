package id.neravoxa.erp.kanban;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.core.security.ErpAccess;
import id.neravoxa.erp.inventory.ErpStockTransferService;
import id.neravoxa.erp.inventory.StockTransferRequest;
import id.neravoxa.erp.manufacturing.ErpProductionOrderService;
import id.neravoxa.erp.manufacturing.MfgRequests.OrderInput;
import id.neravoxa.erp.requisition.ErpRequisitionService;
import id.neravoxa.erp.requisition.PrRequests.ItemInput;
import id.neravoxa.erp.requisition.PrRequests.RequisitionInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Kanban: pengisian ulang tarik dengan kartu.
 *
 * <pre>
 *   Sirkuit : barang × gudang pakai, sumber pengisian (Production → SPK Draft, Purchase → SPP Draft, Transfer → transfer stok
 *             dari gudang sumber, langsung terisi), isi per kartu, jumlah kartu, lead time.
 *   Kartu   : Full → (dipakai habis) Empty → (buat pengisian) InProcess → (terima) Full. Transfer: Empty → Full langsung.
 *   Ukuran  : saran jumlah kartu = ⌈pemakaian harian (90 hari) × (lead time + 1) / isi kartu⌉ + 1, minimal 2.
 *   Siklus  : waktu dari kartu dikosongkan sampai terisi lagi dicatat per kartu (rata-rata 90 hari ditampilkan).
 * </pre>
 */
@Slf4j
@Service
public class ErpKanbanService {

    public static final List<String> SUPPLY = List.of("Production", "Purchase", "Transfer");
    static final int MAX_CARDS = 100;
    private static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final ErpProductionOrderService orders;
    private final ErpRequisitionService requisitions;
    private final ErpStockTransferService transfers;
    private final ErpAccess access;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpKanbanService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers,
                            ErpProductionOrderService orders, ErpRequisitionService requisitions, ErpStockTransferService transfers, ErpAccess access) {
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.orders = orders;
        this.requisitions = requisitions;
        this.transfers = transfers;
        this.access = access;
    }

    // ───────────────────────────── helper ─────────────────────────────

    static boolean has(String s) {
        return s != null && !s.isBlank();
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static BigDecimal num(Object v) {
        return v == null ? BigDecimal.ZERO : Money.of(v);
    }

    static BigDecimal qty(Object v) {
        BigDecimal q = Money.round(num(v), 3).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
    }

    static String iso(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"')";
    }

    static <T> T bind(JsonNode raw, Class<T> type) {
        if (raw == null || raw.isNull() || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        try {
            return ErpJson.convert(raw, type);
        } catch (IllegalArgumentException e) {
            throw ErpException.business("Format data tidak valid: periksa angka dan tanggal.");
        }
    }

    static String cardCode(String circuitCode, int cardNo) {
        return circuitCode + "-" + (cardNo < 10 ? "0" + cardNo : String.valueOf(cardNo));
    }

    // ───────────────────────────── sirkuit ─────────────────────────────

    private static final String CIRCUIT_SELECT = "SELECT c.id, c.code, c.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, "
            + "c.warehouse_id AS \"warehouseId\", w.name AS \"warehouseName\", c.supply_type AS \"supplyType\", c.source_warehouse_id AS \"sourceWarehouseId\", "
            + "sw.name AS \"sourceWarehouseName\", c.supplier_id AS \"supplierId\", sp.name AS \"supplierName\", c.bom_id AS \"bomId\", "
            + "b.bom_number AS \"bomNumber\", b.version AS \"bomVersion\", c.container_qty AS \"containerQty\", c.lead_time_days AS \"leadTimeDays\", "
            + "c.is_active AS \"isActive\", c.notes, (SELECT COALESCE(SUM(st.current_stock), 0) FROM inventory_stocks st WHERE st.item_id = c.item_id "
            + "AND st.warehouse_id = c.warehouse_id) AS stock, (SELECT CAST(count(*) AS int) FROM kanban_replenishments r WHERE r.circuit_id = c.id "
            + "AND r.status = 'Open') AS \"openReplenishments\", (SELECT ROUND(AVG(e.cycle_minutes) / 1440.0, 1) FROM kanban_events e WHERE e.circuit_id = c.id "
            + "AND e.event = 'Filled' AND e.created_at >= " + NOW_UTC + " - interval '90 days') AS \"avgCycleDays\" "
            + "FROM kanban_circuits c JOIN inventory_items i ON i.id = c.item_id JOIN warehouses w ON w.id = c.warehouse_id "
            + "LEFT JOIN warehouses sw ON sw.id = c.source_warehouse_id LEFT JOIN parties sp ON sp.id = c.supplier_id LEFT JOIN boms b ON b.id = c.bom_id";

    private Map<String, List<Map<String, Object>>> cardsOf(List<String> circuitIds) {
        Map<String, List<Map<String, Object>>> out = new HashMap<>();
        if (circuitIds.isEmpty()) {
            return out;
        }
        for (Map<String, Object> k : jdbc.queryForList("SELECT k.id, k.circuit_id, c.code AS circuit_code, k.card_no AS \"cardNo\", k.status, "
                + iso("k.emptied_at") + " AS \"emptiedAt\", " + iso("k.filled_at") + " AS \"filledAt\", k.replenishment_id AS \"replenishmentId\", "
                + "r.number AS \"replenishmentNumber\", r.document_number AS \"documentNumber\" FROM kanban_cards k JOIN kanban_circuits c ON c.id = k.circuit_id "
                + "LEFT JOIN kanban_replenishments r ON r.id = k.replenishment_id WHERE k.circuit_id IN (:ids) AND k.is_active = TRUE ORDER BY k.card_no",
                map("ids", circuitIds))) {
            String circuitId = (String) k.remove("circuit_id");
            k.put("code", cardCode((String) k.remove("circuit_code"), ((Number) k.get("cardNo")).intValue()));
            out.computeIfAbsent(circuitId, x -> new ArrayList<>()).add(k);
        }
        return out;
    }

    private static void shapeCircuit(Map<String, Object> r, List<Map<String, Object>> cards) {
        int full = 0;
        int empty = 0;
        int inProcess = 0;
        for (Map<String, Object> k : cards) {
            switch ((String) k.get("status")) {
                case "Full" -> full++;
                case "Empty" -> empty++;
                default -> inProcess++;
            }
        }
        BigDecimal container = num(r.get("containerQty"));
        r.put("containerQty", qty(container));
        r.put("stock", qty(r.get("stock")));
        r.put("cards", cards);
        r.put("cardCount", cards.size());
        r.put("full", full);
        r.put("empty", empty);
        r.put("inProcess", inProcess);
        r.put("coverage", qty(container.multiply(BigDecimal.valueOf(full))));
        r.put("alert", cards.isEmpty() ? "Ok" : empty + inProcess == cards.size() ? "Critical" : empty > 0 ? "Replenish" : "Ok");
    }

    /** GET /kanban/circuits (?warehouseId, search, alert, includeInactive) — papan kanban. */
    @ErpTx(readOnly = true)
    public Map<String, Object> board(Map<String, String> query) {
        em.flush();
        Map<String, Object> p = map();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (!ListQuery.bool(query, "includeInactive")) {
            where.append(" AND c.is_active = TRUE");
        }
        String warehouseId = ListQuery.str(query, "warehouseId");
        if (warehouseId != null) {
            where.append(" AND c.warehouse_id = :wh");
            p.put("wh", warehouseId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (c.code ILIKE :like OR i.name ILIKE :like OR i.code ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(CIRCUIT_SELECT + where + " ORDER BY w.name, i.name LIMIT 500", p);
        Map<String, List<Map<String, Object>>> cards = cardsOf(rows.stream().map(r -> (String) r.get("id")).toList());
        rows.forEach(r -> shapeCircuit(r, cards.getOrDefault((String) r.get("id"), List.of())));
        String alert = ListQuery.str(query, "alert");
        if ("Replenish".equals(alert)) {
            rows = rows.stream().filter(r -> !"Ok".equals(r.get("alert"))).toList();
        } else if ("Critical".equals(alert)) {
            rows = rows.stream().filter(r -> "Critical".equals(r.get("alert"))).toList();
        }
        int emptyCards = rows.stream().mapToInt(r -> (int) r.get("empty")).sum();
        int inProcess = rows.stream().mapToInt(r -> (int) r.get("inProcess")).sum();
        long critical = rows.stream().filter(r -> "Critical".equals(r.get("alert"))).count();
        return map("data", rows, "total", rows.size(), "summary", map("circuits", rows.size(), "emptyCards", emptyCards, "inProcessCards", inProcess,
                "critical", critical));
    }

    /** GET /kanban/circuits/:id — sirkuit, kartu, pengisian terakhir, riwayat kartu, saran jumlah kartu. */
    @ErpTx(readOnly = true)
    public Map<String, Object> circuit(String id) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList(CIRCUIT_SELECT + " WHERE c.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Sirkuit kanban tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        shapeCircuit(r, cardsOf(List.of(id)).getOrDefault(id, List.of()));
        r.put("replenishments", replenishmentRows(" WHERE r.circuit_id = :cid", map("cid", id), 20));
        r.put("events", jdbc.queryForList("SELECT e.id, e.event, k.card_no AS \"cardNo\", " + iso("e.created_at") + " AS \"at\", e.cycle_minutes AS \"cycleMinutes\", "
                + "r.number AS \"replenishmentNumber\", u.full_name AS \"byName\" FROM kanban_events e JOIN kanban_cards k ON k.id = e.card_id "
                + "LEFT JOIN kanban_replenishments r ON r.id = e.replenishment_id LEFT JOIN users u ON u.id = e.created_by_id WHERE e.circuit_id = :id "
                + "ORDER BY e.created_at DESC LIMIT 30", map("id", id)));
        r.put("suggestion", suggestion((String) r.get("itemId"), (String) r.get("warehouseId"), num(r.get("containerQty")),
                ((Number) r.get("leadTimeDays")).intValue()));
        return r;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CircuitInput(String itemId, String warehouseId, String supplyType, String sourceWarehouseId, String supplierId, String bomId,
                               BigDecimal containerQty, Integer cardCount, Integer leadTimeDays, Boolean isActive, String notes) {
    }

    private void requireWarehouse(String id, String label) {
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM warehouses WHERE id = :id AND is_active = TRUE", map("id", id), Integer.class);
        if (n == null || n == 0) {
            throw ErpException.business(label + " tidak ditemukan atau tidak aktif.");
        }
    }

    /** POST /kanban/circuits, PUT /kanban/circuits/:id */
    @ErpTx
    public Map<String, Object> saveCircuit(String id, JsonNode raw, String userId) {
        CircuitInput b = bind(raw, CircuitInput.class);
        Map<String, Object> old = null;
        if (id != null) {
            List<Map<String, Object>> o = jdbc.queryForList("SELECT item_id, warehouse_id FROM kanban_circuits WHERE id = :id FOR UPDATE", map("id", id));
            if (o.isEmpty()) {
                throw ErpException.notFound("Sirkuit kanban tidak ditemukan.");
            }
            old = o.get(0);
            if ((has(b.itemId()) && !b.itemId().equals(old.get("item_id"))) || (has(b.warehouseId()) && !b.warehouseId().equals(old.get("warehouse_id")))) {
                throw ErpException.business("Barang dan gudang sirkuit tidak bisa diubah; buat sirkuit baru.");
            }
        }
        String itemId = old != null ? (String) old.get("item_id") : b.itemId();
        String warehouseId = old != null ? (String) old.get("warehouse_id") : b.warehouseId();
        if (!has(itemId)) {
            throw ErpException.business("Pilih barang.");
        }
        List<Map<String, Object>> item = jdbc.queryForList("SELECT name, is_active FROM inventory_items WHERE id = :id", map("id", itemId));
        if (item.isEmpty() || !Boolean.TRUE.equals(item.get(0).get("is_active"))) {
            throw ErpException.business("Barang tidak ditemukan atau tidak aktif.");
        }
        if (!has(warehouseId)) {
            throw ErpException.business("Pilih gudang pakai.");
        }
        requireWarehouse(warehouseId, "Gudang pakai");
        String supply = b.supplyType();
        if (!SUPPLY.contains(supply)) {
            throw ErpException.business("Sumber pengisian harus Produksi, Pembelian, atau Transfer.");
        }
        String source = null;
        String supplier = null;
        String bom = null;
        if ("Transfer".equals(supply)) {
            source = b.sourceWarehouseId();
            if (!has(source)) {
                throw ErpException.business("Pilih gudang sumber transfer.");
            }
            if (source.equals(warehouseId)) {
                throw ErpException.business("Gudang sumber harus berbeda dari gudang pakai.");
            }
            requireWarehouse(source, "Gudang sumber");
        } else if ("Purchase".equals(supply)) {
            supplier = has(b.supplierId()) ? b.supplierId() : null;
            if (supplier != null) {
                Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM parties WHERE id = :id", map("id", supplier), Integer.class);
                if (n == null || n == 0) {
                    throw ErpException.business("Pemasok tidak ditemukan.");
                }
            }
        } else {
            bom = has(b.bomId()) ? b.bomId() : null;
            if (bom != null) {
                Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM boms WHERE id = :id AND item_id = :i AND is_active = TRUE",
                        map("id", bom, "i", itemId), Integer.class);
                if (n == null || n == 0) {
                    throw ErpException.business("BOM tidak ditemukan, tidak aktif, atau bukan untuk barang ini.");
                }
            } else {
                Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM boms WHERE item_id = :i AND is_active = TRUE", map("i", itemId), Integer.class);
                if (n == null || n == 0) {
                    throw ErpException.business("Barang ini belum punya BOM aktif; buat BOM dulu atau pilih sumber pengisian lain.");
                }
            }
        }
        BigDecimal container = b.containerQty();
        if (container == null || container.signum() <= 0) {
            throw ErpException.business("Isi per kartu harus lebih dari 0.");
        }
        int lead = b.leadTimeDays() == null ? 0 : b.leadTimeDays();
        if (lead < 0 || lead > 365) {
            throw ErpException.business("Lead time harus 0–365 hari.");
        }
        int cardCount = b.cardCount() == null ? 2 : b.cardCount();
        if (cardCount < 1 || cardCount > MAX_CARDS) {
            throw ErpException.business("Jumlah kartu harus 1–" + MAX_CARDS + ".");
        }
        List<String> dup = jdbc.queryForList("SELECT code FROM kanban_circuits WHERE item_id = :i AND warehouse_id = :w AND id <> :id",
                map("i", itemId, "w", warehouseId, "id", id == null ? "" : id), String.class);
        if (!dup.isEmpty()) {
            throw ErpException.business("Barang ini sudah punya sirkuit kanban " + dup.get(0) + " di gudang itu.");
        }
        Map<String, Object> p = map("id", id, "item", itemId, "wh", warehouseId, "supply", supply, "src", source, "sup", supplier, "bom", bom,
                "qty", container.setScale(3, RoundingMode.HALF_UP), "lead", lead, "active", b.isActive() == null || b.isActive(),
                "notes", has(b.notes()) ? b.notes().trim() : null, "uid", userId);
        if (id == null) {
            id = UUID.randomUUID().toString();
            p.put("id", id);
            p.put("code", numbers.generateFor("KB", Instant.now(), "kanban_circuits", "code"));
            jdbc.update("INSERT INTO kanban_circuits (id, code, item_id, warehouse_id, supply_type, source_warehouse_id, supplier_id, bom_id, container_qty, "
                    + "lead_time_days, is_active, notes, created_by_id, created_at, updated_at) VALUES (:id, :code, :item, :wh, :supply, :src, :sup, :bom, :qty, "
                    + ":lead, :active, :notes, :uid, " + NOW_UTC + ", " + NOW_UTC + ")", p);
        } else {
            jdbc.update("UPDATE kanban_circuits SET supply_type = :supply, source_warehouse_id = :src, supplier_id = :sup, bom_id = :bom, container_qty = :qty, "
                    + "lead_time_days = :lead, is_active = :active, notes = :notes, updated_at = " + NOW_UTC + " WHERE id = :id", p);
        }
        resizeCards(id, cardCount);
        return circuit(id);
    }

    /** Jumlah kartu aktif = {@code target}: kartu baru/aktif kembali terisi; kartu nomor terbesar dinonaktifkan bila terisi. */
    private void resizeCards(String circuitId, int target) {
        Map<Integer, Map<String, Object>> existing = new HashMap<>();
        for (Map<String, Object> k : jdbc.queryForList("SELECT id, card_no, status, is_active FROM kanban_cards WHERE circuit_id = :c FOR UPDATE",
                map("c", circuitId))) {
            existing.put(((Number) k.get("card_no")).intValue(), k);
        }
        for (Map.Entry<Integer, Map<String, Object>> e : existing.entrySet()) {
            Map<String, Object> k = e.getValue();
            if (e.getKey() > target && Boolean.TRUE.equals(k.get("is_active"))) {
                if (!"Full".equals(k.get("status"))) {
                    throw ErpException.business("Kartu nomor " + e.getKey() + " sedang kosong atau dalam pengisian; isi dulu sebelum mengurangi jumlah kartu.");
                }
                jdbc.update("UPDATE kanban_cards SET is_active = FALSE, updated_at = " + NOW_UTC + " WHERE id = :id", map("id", k.get("id")));
            }
        }
        for (int n = 1; n <= target; n++) {
            Map<String, Object> k = existing.get(n);
            if (k == null) {
                jdbc.update("INSERT INTO kanban_cards (id, circuit_id, card_no, status, is_active, filled_at, updated_at) VALUES (:id, :c, :n, 'Full', TRUE, "
                        + NOW_UTC + ", " + NOW_UTC + ")", map("id", UUID.randomUUID().toString(), "c", circuitId, "n", n));
            } else if (!Boolean.TRUE.equals(k.get("is_active"))) {
                jdbc.update("UPDATE kanban_cards SET is_active = TRUE, status = 'Full', replenishment_id = NULL, emptied_at = NULL, updated_at = " + NOW_UTC
                        + " WHERE id = :id", map("id", k.get("id")));
            }
        }
    }

    /** DELETE /kanban/circuits/:id — hanya sirkuit tanpa riwayat pengisian. */
    @ErpTx
    public void deleteCircuit(String id) {
        Integer used = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM kanban_replenishments WHERE circuit_id = :id", map("id", id), Integer.class);
        if (used != null && used > 0) {
            throw ErpException.business("Sirkuit sudah punya riwayat pengisian; nonaktifkan saja.");
        }
        if (jdbc.update("DELETE FROM kanban_circuits WHERE id = :id", map("id", id)) == 0) {
            throw ErpException.notFound("Sirkuit kanban tidak ditemukan.");
        }
    }

    // ───────────────────────────── saran ukuran ─────────────────────────────

    private Map<String, Object> suggestion(String itemId, String warehouseId, BigDecimal containerQty, int leadDays) {
        BigDecimal usage = num(jdbc.queryForObject("SELECT COALESCE(SUM(m.quantity), 0) FROM stock_movements m WHERE m.item_id = :i AND m.warehouse_id = :w "
                + "AND m.is_cancelled = FALSE AND m.movement_type IN ('Out', 'TransferOut') AND COALESCE(m.reference_type, '') <> 'StockOpname' "
                + "AND m.date >= " + NOW_UTC + " - interval '90 days'", map("i", itemId, "w", warehouseId), BigDecimal.class));
        BigDecimal daily = usage.divide(BigDecimal.valueOf(90), 3, RoundingMode.HALF_UP);
        Integer cards = null;
        if (containerQty != null && containerQty.signum() > 0) {
            int need = daily.multiply(BigDecimal.valueOf(leadDays + 1L)).divide(containerQty, 0, RoundingMode.CEILING).intValue() + 1;
            cards = Math.min(MAX_CARDS, Math.max(2, need));
        }
        return map("basisDays", 90, "usage", qty(usage), "dailyUsage", qty(daily), "suggestedCards", cards);
    }

    /** GET /kanban/suggest?itemId&warehouseId&containerQty&leadTimeDays */
    @ErpTx(readOnly = true)
    public Map<String, Object> suggest(String itemId, String warehouseId, BigDecimal containerQty, Integer leadTimeDays) {
        if (!has(itemId) || !has(warehouseId)) {
            throw ErpException.business("Pilih barang dan gudang.");
        }
        return suggestion(itemId, warehouseId, containerQty, leadTimeDays == null ? 0 : Math.max(0, leadTimeDays));
    }

    // ───────────────────────────── kartu ─────────────────────────────

    private Map<String, Object> lockCard(String cardId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT k.id, k.circuit_id, k.card_no, k.status, k.is_active, k.replenishment_id, "
                + "EXTRACT(EPOCH FROM (" + NOW_UTC + " - k.emptied_at)) / 60 AS minutes, c.code, c.is_active AS circuit_active, r.number AS rep_number "
                + "FROM kanban_cards k JOIN kanban_circuits c ON c.id = k.circuit_id LEFT JOIN kanban_replenishments r ON r.id = k.replenishment_id "
                + "WHERE k.id = :id FOR UPDATE OF k", map("id", cardId));
        if (rows.isEmpty() || !Boolean.TRUE.equals(rows.get(0).get("is_active"))) {
            throw ErpException.notFound("Kartu kanban tidak ditemukan.");
        }
        return rows.get(0);
    }

    private void event(String cardId, String circuitId, String event, String replenishmentId, Integer cycleMinutes, String userId) {
        jdbc.update("INSERT INTO kanban_events (id, card_id, circuit_id, event, replenishment_id, cycle_minutes, created_by_id, created_at) VALUES (:id, :k, :c, "
                + ":e, :r, :m, :u, " + NOW_UTC + ")", map("id", UUID.randomUUID().toString(), "k", cardId, "c", circuitId, "e", event, "r", replenishmentId,
                "m", cycleMinutes, "u", userId));
    }

    /** POST /kanban/cards/:id/empty — kontainer habis dipakai: kartu jadi sinyal isi ulang. */
    @ErpTx
    public Map<String, Object> emptyCard(String cardId, String userId) {
        Map<String, Object> k = lockCard(cardId);
        String code = cardCode((String) k.get("code"), ((Number) k.get("card_no")).intValue());
        if (!Boolean.TRUE.equals(k.get("circuit_active"))) {
            throw ErpException.business("Sirkuit kartu " + code + " tidak aktif.");
        }
        if ("Empty".equals(k.get("status"))) {
            throw ErpException.business("Kartu " + code + " sudah kosong.");
        }
        if ("InProcess".equals(k.get("status"))) {
            throw ErpException.business("Kartu " + code + " sedang dalam pengisian (" + k.get("rep_number") + ").");
        }
        jdbc.update("UPDATE kanban_cards SET status = 'Empty', emptied_at = " + NOW_UTC + ", filled_at = NULL, updated_at = " + NOW_UTC + " WHERE id = :id",
                map("id", cardId));
        event(cardId, (String) k.get("circuit_id"), "Emptied", null, null, userId);
        return circuit((String) k.get("circuit_id"));
    }

    /** Kartu terisi kembali; pengisian yang semua kartunya sudah terisi ditutup. */
    private void fill(Map<String, Object> k, String userId) {
        String cardId = (String) k.get("id");
        String rep = (String) k.get("replenishment_id");
        Integer minutes = k.get("minutes") == null ? null : num(k.get("minutes")).setScale(0, RoundingMode.HALF_UP).intValue();
        jdbc.update("UPDATE kanban_cards SET status = 'Full', filled_at = " + NOW_UTC + ", replenishment_id = NULL, updated_at = " + NOW_UTC + " WHERE id = :id",
                map("id", cardId));
        event(cardId, (String) k.get("circuit_id"), "Filled", rep, minutes, userId);
        if (rep != null) {
            jdbc.update("UPDATE kanban_replenishments r SET status = 'Received', received_at = " + NOW_UTC + " WHERE r.id = :r AND r.status = 'Open' "
                    + "AND NOT EXISTS (SELECT 1 FROM kanban_cards k WHERE k.replenishment_id = r.id AND k.status = 'InProcess')", map("r", rep));
        }
    }

    /** POST /kanban/cards/:id/fill — kontainer terisi kembali (diterima dari pengisian). */
    @ErpTx
    public Map<String, Object> fillCard(String cardId, String userId) {
        Map<String, Object> k = lockCard(cardId);
        if ("Full".equals(k.get("status"))) {
            throw ErpException.business("Kartu " + cardCode((String) k.get("code"), ((Number) k.get("card_no")).intValue()) + " sudah terisi.");
        }
        fill(k, userId);
        return circuit((String) k.get("circuit_id"));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ScanInput(String code, String action) {
    }

    /** POST /kanban/scan {code, action: empty|fill} — pindai kode kartu (mis. KB-202611-0001-03). */
    @ErpTx
    public Map<String, Object> scan(JsonNode raw, String userId) {
        ScanInput b = bind(raw, ScanInput.class);
        String code = has(b.code()) ? b.code().trim().toUpperCase() : "";
        int dash = code.lastIndexOf('-');
        int cardNo;
        try {
            cardNo = dash > 0 ? Integer.parseInt(code.substring(dash + 1)) : -1;
        } catch (NumberFormatException e) {
            cardNo = -1;
        }
        List<String> ids = cardNo < 0 ? List.of() : jdbc.queryForList("SELECT k.id FROM kanban_cards k JOIN kanban_circuits c ON c.id = k.circuit_id "
                + "WHERE upper(c.code) = :c AND k.card_no = :n AND k.is_active = TRUE", map("c", code.substring(0, dash), "n", cardNo), String.class);
        if (ids.isEmpty()) {
            throw ErpException.business("Kartu kanban " + (code.isEmpty() ? "" : code + " ") + "tidak ditemukan.");
        }
        Map<String, Object> circuit = "fill".equals(b.action()) ? fillCard(ids.get(0), userId) : emptyCard(ids.get(0), userId);
        return map("code", code, "action", "fill".equals(b.action()) ? "fill" : "empty", "circuit", circuit);
    }

    // ───────────────────────────── pengisian ─────────────────────────────

    /** POST /kanban/circuits/:id/replenish — semua kartu kosong jadi satu dokumen pengisian (SPK Draft / SPP Draft / transfer). */
    @ErpTx(timeout = 30)
    public Map<String, Object> replenish(String circuitId, String userId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT c.*, i.name AS item_name, i.unit FROM kanban_circuits c JOIN inventory_items i ON i.id = c.item_id "
                + "WHERE c.id = :id FOR UPDATE OF c", map("id", circuitId));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Sirkuit kanban tidak ditemukan.");
        }
        Map<String, Object> c = rows.get(0);
        String code = (String) c.get("code");
        if (!Boolean.TRUE.equals(c.get("is_active"))) {
            throw ErpException.business("Sirkuit " + code + " tidak aktif.");
        }
        List<Map<String, Object>> empties = jdbc.queryForList("SELECT id, card_no, EXTRACT(EPOCH FROM (" + NOW_UTC + " - emptied_at)) / 60 AS minutes, "
                + "circuit_id FROM kanban_cards WHERE circuit_id = :id AND is_active = TRUE AND status = 'Empty' ORDER BY card_no FOR UPDATE", map("id", circuitId));
        if (empties.isEmpty()) {
            throw ErpException.business("Tidak ada kartu kosong di sirkuit " + code + ".");
        }
        String supply = (String) c.get("supply_type");
        BigDecimal quantity = num(c.get("container_qty")).multiply(BigDecimal.valueOf(empties.size()));
        LocalDate today = ErpDates.businessToday();
        int lead = ((Number) c.get("lead_time_days")).intValue();
        String note = "Kanban " + code + " · " + empties.size() + " kartu";
        String docType;
        String docId;
        String docNumber;
        switch (supply) {
            case "Production" -> {
                access.requireCan("production", "edit");
                Map<String, Object> o = orders.create(new OrderInput(today.toString(), (String) c.get("item_id"), (String) c.get("bom_id"), quantity,
                        (String) c.get("warehouse_id"), today.toString(), today.plusDays(lead).toString(), null, note), userId);
                docType = "ProductionOrder";
                docId = (String) o.get("id");
                docNumber = (String) o.get("orderNumber");
            }
            case "Purchase" -> {
                access.requireCan("purchase_requisition", "edit");
                Map<String, Object> r = requisitions.create(new RequisitionInput(today.toString(), null, today.plusDays(lead).toString(), (String) c.get("warehouse_id"),
                        "Pengisian kanban " + code, note, List.of(new ItemInput((String) c.get("item_id"), (String) c.get("item_name"), quantity,
                        (String) c.get("unit"), null, (String) c.get("supplier_id"), note))), userId, false, access.isSuperAdmin());
                docType = "PurchaseRequisition";
                docId = (String) r.get("id");
                docNumber = (String) r.get("prNumber");
            }
            default -> {
                access.requireCan("stock_transfer", "edit");
                Map<String, Object> t = transfers.submit(new StockTransferRequest(today.toString(), (String) c.get("source_warehouse_id"),
                        (String) c.get("warehouse_id"), "Pengisian " + note, null, null, null,
                        List.of(new StockTransferRequest.Item((String) c.get("item_id"), quantity, note, null))), userId);
                docType = "StockTransfer";
                docId = String.valueOf(t.get("id"));
                docNumber = String.valueOf(t.get("transferNumber"));
            }
        }
        boolean instant = "StockTransfer".equals(docType);
        String repId = UUID.randomUUID().toString();
        String number = numbers.generateFor("KBR", Instant.now(), "kanban_replenishments", "number");
        jdbc.update("INSERT INTO kanban_replenishments (id, number, circuit_id, date, supply_type, card_count, quantity, document_type, document_id, document_number, "
                + "status, received_at, created_by_id, created_at) VALUES (:id, :no, :c, CAST(:d AS date), :s, :n, :q, :dt, :di, :dn, :st, "
                + (instant ? NOW_UTC : "NULL") + ", :u, " + NOW_UTC + ")",
                map("id", repId, "no", number, "c", circuitId, "d", today.toString(), "s", supply, "n", empties.size(), "q", quantity, "dt", docType,
                        "di", docId, "dn", docNumber, "st", instant ? "Received" : "Open", "u", userId));
        for (Map<String, Object> k : empties) {
            event((String) k.get("id"), circuitId, "Ordered", repId, null, userId);
            if (instant) {
                k.put("replenishment_id", null);
                fill(k, userId);
            } else {
                jdbc.update("UPDATE kanban_cards SET status = 'InProcess', replenishment_id = :r, updated_at = " + NOW_UTC + " WHERE id = :id",
                        map("r", repId, "id", k.get("id")));
            }
        }
        log.info("Kanban {} replenishment {} → {} {} qty={}", code, number, docType, docNumber, quantity);
        return map("replenishment", map("id", repId, "number", number, "documentType", docType, "documentId", docId, "documentNumber", docNumber,
                "quantity", qty(quantity), "cardCount", empties.size(), "status", instant ? "Received" : "Open"), "circuit", circuit(circuitId));
    }

    private static final String REP_SELECT = "SELECT r.id, r.number, r.circuit_id AS \"circuitId\", c.code AS \"circuitCode\", i.name AS \"itemName\", i.unit, "
            + "w.name AS \"warehouseName\", to_char(r.date, 'YYYY-MM-DD') AS \"date\", r.supply_type AS \"supplyType\", r.card_count AS \"cardCount\", r.quantity, "
            + "r.document_type AS \"documentType\", r.document_id AS \"documentId\", r.document_number AS \"documentNumber\", r.status, "
            + iso("r.received_at") + " AS \"receivedAt\", u.full_name AS \"createdByName\", CASE r.document_type "
            + "WHEN 'ProductionOrder' THEN (SELECT po.status FROM production_orders po WHERE po.id = r.document_id) "
            + "WHEN 'PurchaseRequisition' THEN (SELECT pr.status FROM purchase_requisitions pr WHERE pr.id = r.document_id) "
            + "WHEN 'StockTransfer' THEN (SELECT st.status FROM stock_transfers st WHERE st.id = r.document_id) END AS \"documentStatus\" "
            + "FROM kanban_replenishments r JOIN kanban_circuits c ON c.id = r.circuit_id JOIN inventory_items i ON i.id = c.item_id "
            + "JOIN warehouses w ON w.id = c.warehouse_id LEFT JOIN users u ON u.id = r.created_by_id";

    private List<Map<String, Object>> replenishmentRows(String where, Map<String, Object> p, int limit) {
        List<Map<String, Object>> rows = jdbc.queryForList(REP_SELECT + where + " ORDER BY r.created_at DESC LIMIT " + limit, p);
        rows.forEach(r -> r.put("quantity", qty(r.get("quantity"))));
        return rows;
    }

    /** GET /kanban/replenishments (?status, search) */
    @ErpTx(readOnly = true)
    public Map<String, Object> replenishments(Map<String, String> query) {
        em.flush();
        Map<String, Object> p = map();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String status = ListQuery.str(query, "status");
        if (status != null) {
            where.append(" AND r.status = :st");
            p.put("st", status);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (r.number ILIKE :like OR r.document_number ILIKE :like OR c.code ILIKE :like OR i.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        List<Map<String, Object>> rows = replenishmentRows(where.toString(), p, 500);
        return map("data", rows, "total", rows.size());
    }

    private Map<String, Object> lockReplenishment(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, number, circuit_id, status FROM kanban_replenishments WHERE id = :id FOR UPDATE",
                map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Pengisian kanban tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        if (!"Open".equals(r.get("status"))) {
            throw ErpException.business("Pengisian " + r.get("number") + " sudah " + ("Received".equals(r.get("status")) ? "diterima" : "dibatalkan") + ".");
        }
        return r;
    }

    /** POST /kanban/replenishments/:id/receive — semua kartunya terisi kembali. */
    @ErpTx
    public Map<String, Object> receive(String id, String userId) {
        Map<String, Object> r = lockReplenishment(id);
        for (String cardId : jdbc.queryForList("SELECT id FROM kanban_cards WHERE replenishment_id = :r AND status = 'InProcess' ORDER BY card_no",
                map("r", id), String.class)) {
            fill(lockCard(cardId), userId);
        }
        jdbc.update("UPDATE kanban_replenishments SET status = 'Received', received_at = COALESCE(received_at, " + NOW_UTC + ") WHERE id = :id AND status = 'Open'",
                map("id", id));
        return circuit((String) r.get("circuit_id"));
    }

    /** POST /kanban/replenishments/:id/cancel — kartunya kembali kosong (dokumen SPK/SPP dibatalkan terpisah). */
    @ErpTx
    public Map<String, Object> cancelReplenishment(String id, String userId) {
        Map<String, Object> r = lockReplenishment(id);
        for (String cardId : jdbc.queryForList("SELECT id FROM kanban_cards WHERE replenishment_id = :r AND status = 'InProcess' FOR UPDATE",
                map("r", id), String.class)) {
            jdbc.update("UPDATE kanban_cards SET status = 'Empty', replenishment_id = NULL, updated_at = " + NOW_UTC + " WHERE id = :id", map("id", cardId));
            event(cardId, (String) r.get("circuit_id"), "Reset", id, null, userId);
        }
        jdbc.update("UPDATE kanban_replenishments SET status = 'Cancelled' WHERE id = :id", map("id", id));
        return circuit((String) r.get("circuit_id"));
    }
}
