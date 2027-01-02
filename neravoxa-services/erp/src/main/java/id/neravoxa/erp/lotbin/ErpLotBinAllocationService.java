package id.neravoxa.erp.lotbin;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.lotbin.ErpLotBinMasterService.ItemTracking;
import id.neravoxa.erp.lotbin.ErpLotBinMasterService.Settings;
import id.neravoxa.erp.lotbin.LbRequests.AllocLine;
import id.neravoxa.erp.lotbin.LbRequests.AllocationInput;
import id.neravoxa.erp.lotbin.LbRequests.BinTransferInput;
import id.neravoxa.erp.lotbin.LbRequests.OpeningInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static id.neravoxa.erp.lotbin.LbSql.EPS;
import static id.neravoxa.erp.lotbin.LbSql.day;
import static id.neravoxa.erp.lotbin.LbSql.has;
import static id.neravoxa.erp.lotbin.LbSql.iso;
import static id.neravoxa.erp.lotbin.LbSql.map;
import static id.neravoxa.erp.lotbin.LbSql.num;
import static id.neravoxa.erp.lotbin.LbSql.qty;
import static id.neravoxa.erp.lotbin.LbSql.utc;

/**
 * Alokasi kuantitas stok ke rak & lot.
 *
 * <pre>
 *   Gerakan  : setiap gerakan stok (tidak batal, tanggal ≥ tanggal mulai) item ber-lot atau di gudang ber-rak perlu
 *              dialokasikan: masuk → penyimpanan (rak + lot, lot baru boleh dibuat), keluar → pengambilan dari saldo
 *              rak/lot (otomatis FEFO: kedaluwarsa terdekat dulu). Σ alokasi ≤ kuantitas gerakan.
 *   Saldo    : Σ alokasi masuk − keluar per (item, gudang, rak, lot); tidak boleh negatif setelah perubahan.
 *              Alokasi gerakan yang kemudian dibatalkan otomatis tidak dihitung.
 *   Awal     : stok sebelum tanggal mulai dialokasikan lewat saldo awal (≤ stok per tanggal mulai − saldo awal yang ada).
 *   Pindah   : pindah rak dalam satu gudang = alokasi keluar dari rak asal + masuk ke rak tujuan (tanpa gerakan stok).
 * </pre>
 */
@Slf4j
@Service
public class ErpLotBinAllocationService {

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpLotBinMasterService master;
    private final ErpDocumentNumberService numbers;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpLotBinAllocationService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpLotBinMasterService master,
                                      ErpDocumentNumberService numbers) {
        this.jdbc = jdbc;
        this.master = master;
        this.numbers = numbers;
    }

    private Settings requireEnabled() {
        Settings s = master.settingsRef();
        if (!s.enabled() || s.startDate() == null) {
            throw ErpException.business("Pencatatan lot & rak belum diaktifkan. Atur tanggal mulai di menu Lot & Rak → Pengaturan.");
        }
        return s;
    }

    // ───────────────────────────── saldo ─────────────────────────────

    /** Saldo per kunci (rak|lot) untuk item × gudang. */
    Map<String, BigDecimal> balances(String itemId, String warehouseId) {
        Map<String, BigDecimal> out = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT a.bin_id, a.lot_id, SUM(" + LbSql.SIGNED + ") AS qty" + LbSql.ALLOC_FROM
                + "WHERE a.item_id = :i AND a.warehouse_id = :w AND" + LbSql.ALLOC_ACTIVE + "GROUP BY a.bin_id, a.lot_id",
                map("i", itemId, "w", warehouseId))) {
            out.put(LbSql.key((String) r.get("bin_id"), (String) r.get("lot_id")), num(r.get("qty")));
        }
        return out;
    }

    private void assertNonNegative(String itemId, String warehouseId, Set<String> keys) {
        em.flush();
        Map<String, BigDecimal> bal = balances(itemId, warehouseId);
        for (String k : keys) {
            BigDecimal v = bal.getOrDefault(k, BigDecimal.ZERO);
            if (v.compareTo(EPS.negate()) < 0) {
                String[] parts = k.split("\\|");
                throw ErpException.business("Saldo " + describe(parts[0], parts[1]) + " akan menjadi " + qty(v).toPlainString()
                        + ". Kuantitas di rak/lot itu tidak mencukupi.");
            }
        }
    }

    private String describe(String binId, String lotId) {
        String bin = "-".equals(binId) ? null : jdbc.queryForObject("SELECT code FROM warehouse_bins WHERE id = :id", map("id", binId), String.class);
        String lot = "-".equals(lotId) ? null : jdbc.queryForObject("SELECT lot_number FROM inventory_lots WHERE id = :id", map("id", lotId), String.class);
        return (bin != null ? "rak " + bin : "tanpa rak") + (lot != null ? " / lot " + lot : "");
    }

    private void lockItem(String itemId) {
        jdbc.queryForList("SELECT id FROM inventory_items WHERE id = :id FOR UPDATE", map("id", itemId));
    }

    private boolean warehouseHasBins(String warehouseId) {
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM warehouse_bins WHERE warehouse_id = :w AND is_active = TRUE",
                map("w", warehouseId), Integer.class);
        return n != null && n > 0;
    }

    // ───────────────────────────── perlu alokasi ─────────────────────────────

    private static final String MOVEMENT_COLUMNS = "m.id, m.movement_number AS \"movementNumber\", " + iso("m.date") + " AS \"date\", "
            + "m.movement_type AS \"movementType\", CASE WHEN m.movement_type IN " + LbSql.IN_TYPES + " THEN 'In' ELSE 'Out' END AS \"direction\", "
            + "m.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, m.warehouse_id AS \"warehouseId\", "
            + "w.name AS \"warehouseName\", m.quantity, " + LbSql.allocated("m.id") + " AS \"allocated\", m.reference_type AS \"referenceType\", "
            + "m.reference_id AS \"referenceId\", m.reference_number AS \"referenceNumber\", " + LbSql.partyOf("m") + " AS \"partyName\", "
            + "COALESCE(s.track_lots, FALSE) AS \"trackLots\", COALESCE(s.track_expiry, FALSE) AS \"trackExpiry\", "
            + "EXISTS (SELECT 1 FROM warehouse_bins wb WHERE wb.warehouse_id = m.warehouse_id AND wb.is_active = TRUE) AS \"hasBins\"";
    private static final String MOVEMENT_FROM = " FROM stock_movements m JOIN inventory_items i ON i.id = m.item_id "
            + "LEFT JOIN warehouses w ON w.id = m.warehouse_id LEFT JOIN item_lot_settings s ON s.item_id = m.item_id";

    private static void shape(Map<String, Object> r) {
        BigDecimal quantity = num(r.get("quantity"));
        BigDecimal allocated = num(r.get("allocated"));
        r.put("quantity", qty(quantity));
        r.put("allocated", qty(allocated));
        r.put("remaining", qty(quantity.subtract(allocated).max(BigDecimal.ZERO)));
    }

    /** GET /lot-bin/pending?direction=In|Out (&warehouseId, search) — gerakan yang belum teralokasi penuh. */
    @ErpTx(readOnly = true)
    public Map<String, Object> pending(Map<String, String> query) {
        Settings s = master.settingsRef();
        String direction = ListQuery.str(query, "direction");
        if (s.startInstant() == null) {
            return map("data", List.of(), "total", 0, "enabled", false);
        }
        em.flush();
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("start", s.startInstant());
        StringBuilder where = new StringBuilder(" WHERE m.is_cancelled = FALSE AND m.warehouse_id IS NOT NULL AND m.date >= " + utc("start")
                + " AND " + LbSql.tracked("m") + " AND m.quantity - " + LbSql.allocated("m.id") + " > 0.0005");
        String warehouseId = ListQuery.str(query, "warehouseId");
        if (warehouseId != null) {
            where.append(" AND m.warehouse_id = :wh");
            p.put("wh", warehouseId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (m.movement_number ILIKE :like OR m.reference_number ILIKE :like OR i.name ILIKE :like OR i.code ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        // Hitungan kedua arah dihitung sebelum filter arah, untuk lencana tab.
        Map<String, Object> counts = jdbc.queryForMap("SELECT CAST(count(*) FILTER (WHERE m.movement_type IN " + LbSql.IN_TYPES + ") AS int) AS \"in\", "
                + "CAST(count(*) FILTER (WHERE m.movement_type NOT IN " + LbSql.IN_TYPES + ") AS int) AS \"out\"" + MOVEMENT_FROM + where, p);
        if ("In".equals(direction)) {
            where.append(" AND m.movement_type IN ").append(LbSql.IN_TYPES);
        } else if ("Out".equals(direction)) {
            where.append(" AND m.movement_type NOT IN ").append(LbSql.IN_TYPES);
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + MOVEMENT_COLUMNS + MOVEMENT_FROM + where + " ORDER BY m.date, m.movement_number LIMIT 500", p);
        rows.forEach(ErpLotBinAllocationService::shape);
        return map("data", rows, "counts", counts, "enabled", true);
    }

    private Map<String, Object> movementRow(String id, boolean lock) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + MOVEMENT_COLUMNS + ", m.is_cancelled AS \"isCancelled\"" + MOVEMENT_FROM
                + " WHERE m.id = :id" + (lock ? " FOR UPDATE OF m" : ""), map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Gerakan stok tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        shape(r);
        return r;
    }

    /** Saldo tersedia (> 0) item × gudang, urutan FEFO: kedaluwarsa terdekat, lot lebih lama, lalu urutan rak. */
    public List<Map<String, Object>> available(String itemId, String warehouseId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT x.bin_id AS \"binId\", b.code AS \"binCode\", x.lot_id AS \"lotId\", "
                + "l.lot_number AS \"lotNumber\", " + day("l.expiry_date") + " AS \"expiryDate\", x.qty AS \"quantity\" FROM (SELECT a.bin_id, a.lot_id, "
                + "SUM(" + LbSql.SIGNED + ") AS qty" + LbSql.ALLOC_FROM + "WHERE a.item_id = :i AND a.warehouse_id = :w AND" + LbSql.ALLOC_ACTIVE
                + "GROUP BY a.bin_id, a.lot_id) x LEFT JOIN warehouse_bins b ON b.id = x.bin_id LEFT JOIN inventory_lots l ON l.id = x.lot_id "
                + "WHERE x.qty > 0.0005 ORDER BY l.expiry_date NULLS LAST, l.created_at NULLS LAST, l.lot_number, b.sort_order, b.code",
                map("i", itemId, "w", warehouseId));
        rows.forEach(r -> r.put("quantity", qty(num(r.get("quantity")))));
        return rows;
    }

    private List<Map<String, Object>> allocationsOf(String movementId) {
        return jdbc.queryForList("SELECT a.id, a.bin_id AS \"binId\", b.code AS \"binCode\", a.lot_id AS \"lotId\", l.lot_number AS \"lotNumber\", "
                + day("l.expiry_date") + " AS \"expiryDate\", a.quantity FROM stock_allocations a LEFT JOIN warehouse_bins b ON b.id = a.bin_id "
                + "LEFT JOIN inventory_lots l ON l.id = a.lot_id WHERE a.stock_movement_id = :id AND a.is_cancelled = FALSE ORDER BY a.created_at",
                map("id", movementId));
    }

    /** GET /lot-bin/movements/:id — gerakan, alokasinya, rak gudang, saldo tersedia (FEFO), dan saran lot dari pengiriman transfer. */
    @ErpTx(readOnly = true)
    public Map<String, Object> movement(String id) {
        Map<String, Object> m = movementRow(id, false);
        String itemId = (String) m.get("itemId");
        String warehouseId = (String) m.get("warehouseId");
        m.put("allocations", allocationsOf(id));
        m.put("bins", master.bins(warehouseId, true));
        m.put("available", available(itemId, warehouseId));
        m.put("lots", jdbc.queryForList("SELECT l.id, l.lot_number AS \"lotNumber\", " + day("l.expiry_date") + " AS \"expiryDate\" "
                + "FROM inventory_lots l WHERE l.item_id = :i ORDER BY l.expiry_date NULLS LAST, l.created_at DESC LIMIT 200", map("i", itemId)));
        if ("In".equals(m.get("direction")) && "StockTransfer".equals(m.get("referenceType"))) {
            m.put("suggestedLots", jdbc.queryForList("SELECT a.lot_id AS \"lotId\", l.lot_number AS \"lotNumber\", " + day("l.expiry_date")
                    + " AS \"expiryDate\", SUM(a.quantity) AS \"quantity\" FROM stock_allocations a JOIN stock_movements sm ON sm.id = a.stock_movement_id "
                    + "JOIN inventory_lots l ON l.id = a.lot_id WHERE sm.reference_type = 'StockTransfer' AND sm.reference_id = :ref AND sm.item_id = :i "
                    + "AND sm.movement_type = 'TransferOut' AND sm.is_cancelled = FALSE AND a.is_cancelled = FALSE AND a.direction = 'Out' "
                    + "GROUP BY a.lot_id, l.lot_number, l.expiry_date", map("ref", m.get("referenceId"), "i", itemId)));
        }
        Settings s = master.settingsRef();
        m.put("beforeStart", s.startDate() != null && ErpDates.businessDate(ErpDates.toInstant((String) m.get("date"))).isBefore(s.startDate()));
        return m;
    }

    /** Baris alokasi yang sudah divalidasi. */
    private record Line(String binId, String lotId, BigDecimal quantity) {
    }

    private List<Line> resolveLines(List<AllocLine> input, ItemTracking item, String warehouseId, String direction, String userId) {
        boolean bins = warehouseHasBins(warehouseId);
        List<Line> out = new ArrayList<>();
        for (AllocLine l : input) {
            String binId = LbSql.blankToNull(l.binId());
            if (bins && binId == null) {
                throw ErpException.business("Gudang ini memakai rak: pilih rak untuk setiap baris.");
            }
            if (!bins && binId != null) {
                throw ErpException.business("Gudang ini belum memakai rak.");
            }
            if (binId != null) {
                List<Map<String, Object>> b = jdbc.queryForList("SELECT warehouse_id, is_active, code FROM warehouse_bins WHERE id = :id", map("id", binId));
                if (b.isEmpty() || !warehouseId.equals(b.get(0).get("warehouse_id"))) {
                    throw ErpException.business("Rak tidak ditemukan di gudang ini.");
                }
                if (LbSql.IN.equals(direction) && !Boolean.TRUE.equals(b.get(0).get("is_active"))) {
                    throw ErpException.business("Rak " + b.get(0).get("code") + " tidak aktif.");
                }
            }
            String lotId = LbSql.blankToNull(l.lotId());
            if (item.trackLots()) {
                if (lotId == null && has(l.lotNumber())) {
                    if (!LbSql.IN.equals(direction)) {
                        throw ErpException.business("Pengambilan barang harus memilih lot yang ada.");
                    }
                    lotId = master.ensureLot(item, l.lotNumber(), LbSql.optionalDate(l.mfgDate(), "Tanggal produksi"),
                            LbSql.optionalDate(l.expiryDate(), "Tanggal kedaluwarsa"), null, userId);
                }
                if (lotId == null) {
                    throw ErpException.business(item.name() + " dilacak per lot: pilih atau isi nomor lot untuk setiap baris.");
                }
                Integer ok = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_lots WHERE id = :id AND item_id = :i",
                        map("id", lotId, "i", item.itemId()), Integer.class);
                if (ok == null || ok == 0) {
                    throw ErpException.business("Lot tidak ditemukan untuk item ini.");
                }
            } else if (lotId != null || has(l.lotNumber())) {
                throw ErpException.business(item.name() + " tidak dilacak per lot. Aktifkan pelacakan lot di pengaturan item dulu.");
            }
            out.add(new Line(binId, lotId, Money.round(l.quantity(), 3)));
        }
        return out;
    }

    private void insertAllocations(String sourceType, String movementId, String transferId, String itemId, String warehouseId, String direction,
                                   String dateIso, List<Line> lines, String notes, String userId) {
        for (Line l : lines) {
            jdbc.update("INSERT INTO stock_allocations (id, source_type, stock_movement_id, bin_transfer_id, item_id, warehouse_id, bin_id, lot_id, "
                    + "direction, quantity, date, notes, created_by_id) VALUES (:id, :st, :mv, :bt, :i, :w, :b, :l, :dir, :q, " + utc("d")
                    + ", :notes, :uid)",
                    map("id", UUID.randomUUID().toString(), "st", sourceType, "mv", movementId, "bt", transferId, "i", itemId, "w", warehouseId,
                            "b", l.binId(), "l", l.lotId(), "dir", direction, "q", l.quantity(), "d", dateIso, "notes", LbSql.blankToNull(notes),
                            "uid", userId));
        }
    }

    /** PUT /lot-bin/movements/:id/allocations — ganti seluruh alokasi sebuah gerakan. */
    @ErpTx
    public Map<String, Object> saveAllocations(String movementId, AllocationInput b, String userId) {
        return writeAllocations(movementId, b, userId, true);
    }

    /**
     * POST /lot-bin/movements/:id/allocations — tambah baris ke alokasi yang ada. Dipakai pemindaian: dua petugas boleh
     * menyimpan sebagian dari gerakan yang sama tanpa saling menimpa.
     */
    @ErpTx
    public Map<String, Object> addAllocations(String movementId, AllocationInput b, String userId) {
        if (b.lines().isEmpty()) {
            throw ErpException.business("Isi minimal satu baris alokasi.");
        }
        return writeAllocations(movementId, b, userId, false);
    }

    private Map<String, Object> writeAllocations(String movementId, AllocationInput b, String userId, boolean replace) {
        Settings s = requireEnabled();
        Map<String, Object> m = movementRow(movementId, true);
        if (Boolean.TRUE.equals(m.get("isCancelled"))) {
            throw ErpException.business("Gerakan stok sudah dibatalkan.");
        }
        if (m.get("warehouseId") == null) {
            throw ErpException.business("Gerakan stok tanpa gudang tidak bisa dialokasikan.");
        }
        if (ErpDates.businessDate(ErpDates.toInstant((String) m.get("date"))).isBefore(s.startDate())) {
            throw ErpException.business("Gerakan sebelum tanggal mulai pencatatan dialokasikan lewat saldo awal.");
        }
        String itemId = (String) m.get("itemId");
        String warehouseId = (String) m.get("warehouseId");
        String direction = (String) m.get("direction");
        lockItem(itemId);
        ItemTracking item = master.itemTracking(itemId);
        List<Line> lines = resolveLines(b.lines(), item, warehouseId, direction, userId);
        BigDecimal total = lines.stream().map(Line::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (!replace) {
            // Dibaca setelah gerakan & item terkunci, jadi alokasi petugas lain yang baru tersimpan ikut dihitung.
            total = total.add(allocationsOf(movementId).stream().map(a -> num(a.get("quantity"))).reduce(BigDecimal.ZERO, BigDecimal::add));
        }
        BigDecimal quantity = num(m.get("quantity"));
        if (total.compareTo(quantity.add(EPS)) > 0) {
            throw ErpException.business("Total alokasi " + qty(total).toPlainString() + " melebihi kuantitas gerakan " + qty(quantity).toPlainString() + ".");
        }
        Set<String> keys = new LinkedHashSet<>();
        allocationsOf(movementId).forEach(a -> keys.add(LbSql.key((String) a.get("binId"), (String) a.get("lotId"))));
        lines.forEach(l -> keys.add(LbSql.key(l.binId(), l.lotId())));
        if (replace) {
            jdbc.update("DELETE FROM stock_allocations WHERE stock_movement_id = :id", map("id", movementId));
        }
        insertAllocations("Movement", movementId, null, itemId, warehouseId, direction, (String) m.get("date"), lines, null, userId);
        assertNonNegative(itemId, warehouseId, keys);
        log.info("Stock allocations saved movement={} direction={} lines={} total={}", m.get("movementNumber"), direction, lines.size(), total);
        return movement(movementId);
    }

    /** POST /lot-bin/movements/:id/auto — pengambilan otomatis FEFO untuk sisa yang belum teralokasi (hanya barang keluar). */
    @ErpTx
    public Map<String, Object> autoPick(String movementId, String userId) {
        requireEnabled();
        Map<String, Object> m = movementRow(movementId, true);
        if (!LbSql.OUT.equals(m.get("direction"))) {
            throw ErpException.business("Alokasi otomatis hanya untuk barang keluar (pengambilan FEFO).");
        }
        BigDecimal picked = pickFefo(m, userId);
        if (picked.signum() == 0) {
            throw ErpException.business("Tidak ada saldo rak/lot yang bisa diambil untuk " + m.get("itemName") + ".");
        }
        return movement(movementId);
    }

    /** Ambil FEFO untuk sisa gerakan keluar; kembalikan kuantitas yang teralokasi. */
    private BigDecimal pickFefo(Map<String, Object> m, String userId) {
        if (Boolean.TRUE.equals(m.get("isCancelled")) || m.get("warehouseId") == null) {
            return BigDecimal.ZERO;
        }
        String itemId = (String) m.get("itemId");
        String warehouseId = (String) m.get("warehouseId");
        lockItem(itemId);
        ItemTracking item = master.itemTracking(itemId);
        boolean bins = warehouseHasBins(warehouseId);
        BigDecimal need = num(m.get("quantity")).subtract(num(jdbc.queryForObject("SELECT " + LbSql.allocated(":id"), map("id", m.get("id")), BigDecimal.class)));
        List<Line> lines = new ArrayList<>();
        for (Map<String, Object> a : available(itemId, warehouseId)) {
            if (need.compareTo(EPS) <= 0) {
                break;
            }
            String binId = (String) a.get("binId");
            String lotId = (String) a.get("lotId");
            if (bins != (binId != null) || item.trackLots() != (lotId != null)) {
                continue;
            }
            BigDecimal take = num(a.get("quantity")).min(need);
            lines.add(new Line(binId, lotId, Money.round(take, 3)));
            need = need.subtract(take);
        }
        if (lines.isEmpty()) {
            return BigDecimal.ZERO;
        }
        insertAllocations("Movement", (String) m.get("id"), null, itemId, warehouseId, LbSql.OUT, (String) m.get("date"), lines, "FEFO", userId);
        Set<String> keys = new LinkedHashSet<>();
        lines.forEach(l -> keys.add(LbSql.key(l.binId(), l.lotId())));
        assertNonNegative(itemId, warehouseId, keys);
        return lines.stream().map(Line::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** POST /lot-bin/auto-pick (?warehouseId) — FEFO untuk semua gerakan keluar yang belum teralokasi, terlama dulu. */
    @ErpTx
    public Map<String, Object> autoPickAll(String warehouseId, String userId) {
        requireEnabled();
        Map<String, String> q = new HashMap<>();
        q.put("direction", "Out");
        if (has(warehouseId)) {
            q.put("warehouseId", warehouseId);
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> pending = (List<Map<String, Object>>) pending(q).get("data");
        int full = 0;
        int partial = 0;
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> p : pending) {
            Map<String, Object> m = movementRow((String) p.get("id"), true);
            BigDecimal picked = pickFefo(m, userId);
            if (picked.signum() > 0) {
                total = total.add(picked);
                if (picked.compareTo(num(m.get("remaining")).subtract(EPS)) >= 0) {
                    full++;
                } else {
                    partial++;
                }
            }
        }
        log.info("FEFO auto-pick warehouse={} full={} partial={} qty={}", warehouseId, full, partial, total);
        return map("movements", pending.size(), "fullyPicked", full, "partiallyPicked", partial, "quantity", qty(total));
    }

    // ───────────────────────────── saldo awal ─────────────────────────────

    /** Stok item × gudang per tanggal mulai (dari ledger) − saldo awal yang sudah dialokasikan. */
    private Map<String, Object> openingInfo(String itemId, String warehouseId, Settings s) {
        BigDecimal atStart = num(jdbc.queryForObject("SELECT COALESCE(SUM(CASE WHEN m.movement_type IN " + LbSql.IN_TYPES
                + " THEN m.quantity ELSE -m.quantity END), 0) FROM stock_movements m WHERE m.item_id = :i AND m.warehouse_id = :w "
                + "AND m.is_cancelled = FALSE AND m.date < " + utc("start"), map("i", itemId, "w", warehouseId, "start", s.startInstant()), BigDecimal.class));
        BigDecimal opened = num(jdbc.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM stock_allocations WHERE item_id = :i AND warehouse_id = :w "
                + "AND source_type = 'Opening' AND is_cancelled = FALSE", map("i", itemId, "w", warehouseId), BigDecimal.class));
        return map("stockAtStart", qty(atStart), "allocated", qty(opened), "available", qty(atStart.subtract(opened).max(BigDecimal.ZERO)));
    }

    /** GET /lot-bin/opening?itemId&warehouseId — batas & daftar alokasi saldo awal. */
    @ErpTx(readOnly = true)
    public Map<String, Object> opening(String itemId, String warehouseId) {
        Settings s = requireEnabled();
        em.flush();
        Map<String, Object> info = openingInfo(itemId, warehouseId, s);
        ItemTracking item = master.itemTracking(itemId);
        info.put("startDate", s.startDate().toString());
        info.put("itemName", item.name());
        info.put("unit", item.unit());
        info.put("trackLots", item.trackLots());
        info.put("trackExpiry", item.trackExpiry());
        info.put("shelfLifeDays", item.shelfLifeDays());
        info.put("hasBins", warehouseHasBins(warehouseId));
        info.put("rows", jdbc.queryForList("SELECT a.id, b.code AS \"binCode\", l.lot_number AS \"lotNumber\", " + day("l.expiry_date")
                + " AS \"expiryDate\", a.quantity FROM stock_allocations a LEFT JOIN warehouse_bins b ON b.id = a.bin_id LEFT JOIN inventory_lots l "
                + "ON l.id = a.lot_id WHERE a.item_id = :i AND a.warehouse_id = :w AND a.source_type = 'Opening' AND a.is_cancelled = FALSE "
                + "ORDER BY a.created_at", map("i", itemId, "w", warehouseId)));
        return info;
    }

    /** POST /lot-bin/opening. */
    @ErpTx
    public Map<String, Object> saveOpening(OpeningInput b, String userId) {
        Settings s = requireEnabled();
        lockItem(b.itemId());
        ItemTracking item = master.itemTracking(b.itemId());
        Integer wh = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM warehouses WHERE id = :id", map("id", b.warehouseId()), Integer.class);
        if (wh == null || wh == 0) {
            throw ErpException.business("Gudang tidak ditemukan.");
        }
        List<Line> lines = resolveLines(b.lines(), item, b.warehouseId(), LbSql.IN, userId);
        BigDecimal total = lines.stream().map(Line::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal available = num(openingInfo(b.itemId(), b.warehouseId(), s).get("available"));
        if (total.compareTo(available.add(EPS)) > 0) {
            throw ErpException.business("Saldo awal yang bisa dialokasikan tinggal " + qty(available).toPlainString() + " " + item.unit() + ".");
        }
        String startIso = ErpDates.businessStartOfDay(s.startDate().toString()).minusMillis(1).toString();
        insertAllocations("Opening", null, null, b.itemId(), b.warehouseId(), LbSql.IN, startIso, lines, "Saldo awal", userId);
        return opening(b.itemId(), b.warehouseId());
    }

    /** POST /lot-bin/opening/:allocationId/cancel. */
    @ErpTx
    public Map<String, Object> cancelOpening(String allocationId) {
        requireEnabled();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT item_id, warehouse_id, bin_id, lot_id FROM stock_allocations WHERE id = :id "
                + "AND source_type = 'Opening' AND is_cancelled = FALSE", map("id", allocationId));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Alokasi saldo awal tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        lockItem((String) r.get("item_id"));
        jdbc.update("UPDATE stock_allocations SET is_cancelled = TRUE WHERE id = :id", map("id", allocationId));
        assertNonNegative((String) r.get("item_id"), (String) r.get("warehouse_id"),
                Set.of(LbSql.key((String) r.get("bin_id"), (String) r.get("lot_id"))));
        return opening((String) r.get("item_id"), (String) r.get("warehouse_id"));
    }

    // ───────────────────────────── pindah rak ─────────────────────────────

    /** POST /lot-bin/bin-transfers. */
    @ErpTx
    public Map<String, Object> createBinTransfer(BinTransferInput b, String userId) {
        requireEnabled();
        lockItem(b.itemId());
        ItemTracking item = master.itemTracking(b.itemId());
        List<Map<String, Object>> bins = jdbc.queryForList("SELECT id, warehouse_id, is_active, code FROM warehouse_bins WHERE id IN (:a, :b)",
                map("a", b.fromBinId(), "b", b.toBinId()));
        Map<String, Map<String, Object>> byId = new HashMap<>();
        bins.forEach(x -> byId.put((String) x.get("id"), x));
        Map<String, Object> from = byId.get(b.fromBinId());
        Map<String, Object> to = byId.get(b.toBinId());
        if (from == null || to == null || !b.warehouseId().equals(from.get("warehouse_id")) || !b.warehouseId().equals(to.get("warehouse_id"))) {
            throw ErpException.business("Rak asal dan tujuan harus berada di gudang yang sama.");
        }
        if (!Boolean.TRUE.equals(to.get("is_active"))) {
            throw ErpException.business("Rak tujuan " + to.get("code") + " tidak aktif.");
        }
        String lotId = LbSql.blankToNull(b.lotId());
        if (item.trackLots() && lotId == null) {
            throw ErpException.business(item.name() + " dilacak per lot: pilih lot yang dipindah.");
        }
        if (!item.trackLots()) {
            lotId = null;
        }
        LocalDate date = LbSql.date(b.date(), "Tanggal");
        String dateIso = ErpDates.businessStartOfDay(date.toString()).toString();
        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("PRK", ErpDates.utcStartOfDay(date), "bin_transfers", "transfer_number");
        BigDecimal q = Money.round(b.quantity(), 3);
        jdbc.update("INSERT INTO bin_transfers (id, transfer_number, date, item_id, warehouse_id, from_bin_id, to_bin_id, lot_id, quantity, notes, "
                + "created_by_id) VALUES (:id, :no, " + utc("d") + ", :i, :w, :f, :t, :l, :q, :notes, :uid)",
                map("id", id, "no", number, "d", dateIso, "i", b.itemId(), "w", b.warehouseId(), "f", b.fromBinId(), "t", b.toBinId(), "l", lotId,
                        "q", q, "notes", LbSql.blankToNull(b.notes()), "uid", userId));
        insertAllocations("BinTransfer", null, id, b.itemId(), b.warehouseId(), LbSql.OUT, dateIso, List.of(new Line(b.fromBinId(), lotId, q)),
                number, userId);
        insertAllocations("BinTransfer", null, id, b.itemId(), b.warehouseId(), LbSql.IN, dateIso, List.of(new Line(b.toBinId(), lotId, q)),
                number, userId);
        assertNonNegative(b.itemId(), b.warehouseId(), Set.of(LbSql.key(b.fromBinId(), lotId)));
        log.info("Bin transfer {} item={} {} → {} qty={}", number, b.itemId(), from.get("code"), to.get("code"), q);
        return binTransfer(id);
    }

    private Map<String, Object> binTransfer(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT t.id, t.transfer_number AS \"transferNumber\", " + iso("t.date") + " AS \"date\", "
                + "i.name AS \"itemName\", i.unit, w.name AS \"warehouseName\", fb.code AS \"fromBin\", tb.code AS \"toBin\", l.lot_number AS \"lotNumber\", "
                + "t.quantity, t.notes, t.is_cancelled AS \"isCancelled\" FROM bin_transfers t JOIN inventory_items i ON i.id = t.item_id "
                + "JOIN warehouses w ON w.id = t.warehouse_id JOIN warehouse_bins fb ON fb.id = t.from_bin_id JOIN warehouse_bins tb ON tb.id = t.to_bin_id "
                + "LEFT JOIN inventory_lots l ON l.id = t.lot_id WHERE t.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Pindah rak tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        r.put("quantity", qty(num(r.get("quantity"))));
        return r;
    }

    /** POST /lot-bin/bin-transfers/:id/cancel — ditolak bila isi rak tujuan sudah terpakai. */
    @ErpTx
    public Map<String, Object> cancelBinTransfer(String id) {
        requireEnabled();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT item_id, warehouse_id, to_bin_id, lot_id, is_cancelled FROM bin_transfers WHERE id = :id",
                map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Pindah rak tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        if (Boolean.TRUE.equals(r.get("is_cancelled"))) {
            throw ErpException.business("Pindah rak sudah dibatalkan.");
        }
        lockItem((String) r.get("item_id"));
        jdbc.update("UPDATE bin_transfers SET is_cancelled = TRUE WHERE id = :id", map("id", id));
        jdbc.update("UPDATE stock_allocations SET is_cancelled = TRUE WHERE bin_transfer_id = :id", map("id", id));
        assertNonNegative((String) r.get("item_id"), (String) r.get("warehouse_id"),
                Set.of(LbSql.key((String) r.get("to_bin_id"), (String) r.get("lot_id"))));
        return binTransfer(id);
    }

    /** GET /lot-bin/bin-transfers (?warehouseId). */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> binTransfers(String warehouseId) {
        List<String> ids = jdbc.queryForList("SELECT id FROM bin_transfers" + (has(warehouseId) ? " WHERE warehouse_id = :w" : "")
                + " ORDER BY date DESC, transfer_number DESC LIMIT 200", map("w", warehouseId), String.class);
        List<Map<String, Object>> out = new ArrayList<>();
        ids.forEach(i -> out.add(binTransfer(i)));
        return out;
    }
}
