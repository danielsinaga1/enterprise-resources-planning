package id.neravoxa.erp.serial;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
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
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Nomor seri per unit barang.
 *
 * <pre>
 *   Barang   : dilacak mulai tanggal tertentu (item_serial_settings); gerakan stok bertanggal ≥ tanggal itu perlu nomor seri
 *              sejumlah kuantitasnya (dibulatkan). Stok sebelum tanggal mulai didaftarkan lewat saldo awal per gudang.
 *   Event    : masuk = daftarkan nomor (baru, atau nomor lama yang sedang tidak di stok mana pun — mis. retur pelanggan);
 *              keluar = pilih nomor yang ada di gudang gerakan itu. Event milik gerakan yang dibatalkan otomatis tidak dihitung.
 *   Posisi   : gudang dengan saldo event aktif 1; status lain dari event keluar terakhir (surat jalan → Terkirim, transfer
 *              keluar → Dalam perjalanan, selain itu → Keluar). Garansi = tanggal surat jalan terakhir + masa garansi barang.
 *   Transfer : nomor seri yang dipilih untuk transfer keluar otomatis ikut ke transfer masuk pasangannya.
 * </pre>
 */
@Slf4j
@Service
public class ErpSerialService {

    static final String IN_TYPES = "('In', 'AdjustmentIn', 'TransferIn')";
    static final int MAX_PER_REQUEST = 500;
    static final int MAX_LENGTH = 60;
    private static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpSerialService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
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

    /** Parameter + selisih zona bisnis (:off, detik) untuk {@link #bizDate}. */
    static Map<String, Object> params(Object... kv) {
        Map<String, Object> m = map(kv);
        m.put("off", ErpDates.businessZone().getRules().getOffset(Instant.now()).getTotalSeconds());
        return m;
    }

    static String iso(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"')";
    }

    static String day(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD')";
    }

    /** Tanggal kalender (zona bisnis) dari kolom timestamp UTC; butuh parameter :off. */
    static String bizDate(String column) {
        return "CAST(" + column + " + :off * interval '1 second' AS date)";
    }

    static BigDecimal qty(Object v) {
        BigDecimal q = Money.round(v == null ? BigDecimal.ZERO : Money.of(v), 3).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
    }

    static int intOf(Object v) {
        return v == null ? 0 : ((Number) v).intValue();
    }

    static LocalDate date(String raw, String label) {
        if (!has(raw)) {
            throw ErpException.business(label + " wajib diisi.");
        }
        String s = raw.trim();
        try {
            return LocalDate.parse(s.substring(0, Math.min(10, s.length())));
        } catch (DateTimeParseException e) {
            throw ErpException.business(label + ": format tanggal harus YYYY-MM-DD.");
        }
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

    /** Nomor seri dirapikan (spasi ganda dihapus); kosong dibuang; duplikat (abaikan huruf besar/kecil) ditolak. */
    static List<String> normalize(List<String> raw) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String s : raw == null ? List.<String>of() : raw) {
            if (!has(s)) {
                continue;
            }
            String sn = s.trim().replaceAll("\\s+", " ");
            if (sn.length() > MAX_LENGTH) {
                throw ErpException.business("Nomor seri " + sn.substring(0, 20) + "… terlalu panjang (maksimal " + MAX_LENGTH + " karakter).");
            }
            if (sn.chars().anyMatch(Character::isISOControl)) {
                throw ErpException.business("Nomor seri " + sn + " mengandung karakter yang tidak valid.");
            }
            if (!seen.add(sn.toUpperCase(Locale.ROOT))) {
                throw ErpException.business("Nomor seri " + sn + " tertulis dua kali.");
            }
            out.add(sn);
        }
        if (out.size() > MAX_PER_REQUEST) {
            throw ErpException.business("Maksimal " + MAX_PER_REQUEST + " nomor seri sekali simpan.");
        }
        return out;
    }

    private void lockItem(String itemId) {
        jdbc.queryForList("SELECT id FROM inventory_items WHERE id = :id FOR UPDATE", map("id", itemId));
    }

    // ───────────────────────────── fragmen SQL ─────────────────────────────

    static final String SIGNED = "CASE WHEN a.direction = 'In' THEN 1 ELSE -1 END";
    static final String NEEDED = "CAST(ROUND(m.quantity) AS int)";
    static final String ASSIGNED = "(SELECT CAST(count(*) AS int) FROM serial_events e WHERE e.stock_movement_id = m.id AND e.is_cancelled = FALSE)";
    static final String DIRECTION = "CASE WHEN m.movement_type IN " + IN_TYPES + " THEN 'In' ELSE 'Out' END";

    /** Mitra dokumen sumber gerakan (STT → pemasok, surat jalan & retur → pelanggan). */
    static String partyOf(String a) {
        return "CASE " + a + ".reference_type WHEN 'GoodsReceipt' THEN (SELECT pp.name FROM goods_receipts g JOIN parties pp ON pp.id = g.party_id WHERE g.id = "
                + a + ".reference_id) WHEN 'DeliveryOrder' THEN (SELECT pp.name FROM delivery_orders d JOIN parties pp ON pp.id = d.party_id WHERE d.id = "
                + a + ".reference_id) WHEN 'SalesReturn' THEN (SELECT pp.name FROM sales_returns r JOIN parties pp ON pp.id = r.party_id WHERE r.id = "
                + a + ".reference_id) ELSE NULL END";
    }

    /** Gerakan {@code m} yang masih kurang nomor seri; alias {@code ss} = item_serial_settings barangnya. */
    static final String PENDING = " m.is_cancelled = FALSE AND m.warehouse_id IS NOT NULL AND ss.tracked_since IS NOT NULL AND "
            + bizDate("m.date") + " >= ss.tracked_since AND " + NEEDED + " > " + ASSIGNED + " ";

    private static final String MOVEMENT_COLUMNS = "m.id, m.movement_number AS \"movementNumber\", " + iso("m.date") + " AS \"date\", "
            + "m.movement_type AS \"movementType\", " + DIRECTION + " AS \"direction\", m.item_id AS \"itemId\", i.code AS \"itemCode\", "
            + "i.name AS \"itemName\", i.unit, m.warehouse_id AS \"warehouseId\", w.name AS \"warehouseName\", m.quantity, " + NEEDED + " AS \"needed\", "
            + ASSIGNED + " AS \"assigned\", m.reference_type AS \"referenceType\", m.reference_id AS \"referenceId\", "
            + "m.reference_number AS \"referenceNumber\", " + partyOf("m") + " AS \"partyName\"";
    private static final String MOVEMENT_FROM = " FROM stock_movements m JOIN inventory_items i ON i.id = m.item_id "
            + "LEFT JOIN warehouses w ON w.id = m.warehouse_id LEFT JOIN item_serial_settings ss ON ss.item_id = m.item_id";

    private static void shapeMovement(Map<String, Object> r) {
        int needed = intOf(r.get("needed"));
        int assigned = intOf(r.get("assigned"));
        r.put("quantity", qty(r.get("quantity")));
        r.put("remaining", Math.max(0, needed - assigned));
    }

    /** Status & posisi nomor seri {@code s}: gudang saat ini, event keluar terakhir, tanggal masuk pertama, garansi. */
    private static final String STATE_SELECT = "SELECT s.id, s.serial_no AS \"serialNo\", s.item_id AS \"itemId\", i.code AS \"itemCode\", "
            + "i.name AS \"itemName\", i.unit, s.notes, pos.warehouse_id AS \"warehouseId\", pw.name AS \"warehouseName\", "
            + "CASE WHEN pos.warehouse_id IS NOT NULL THEN 'InStock' WHEN lo.id IS NULL THEN 'Registered' "
            + "WHEN lom.reference_type = 'DeliveryOrder' THEN 'Delivered' WHEN lom.movement_type = 'TransferOut' THEN 'InTransit' ELSE 'Out' END AS status, "
            + "CASE WHEN pos.warehouse_id IS NULL THEN " + partyOf("lom") + " END AS \"partyName\", "
            + "CASE WHEN pos.warehouse_id IS NULL THEN lom.movement_number END AS \"outMovementNumber\", "
            + "CASE WHEN pos.warehouse_id IS NULL THEN lom.movement_type END AS \"outMovementType\", "
            + "CASE WHEN pos.warehouse_id IS NULL THEN lom.reference_type END AS \"outReferenceType\", "
            + "CASE WHEN pos.warehouse_id IS NULL THEN lom.reference_id END AS \"outReferenceId\", "
            + "CASE WHEN pos.warehouse_id IS NULL THEN lom.reference_number END AS \"outReferenceNumber\", "
            + "CASE WHEN pos.warehouse_id IS NULL THEN " + iso("lo.date") + " END AS \"outDate\", "
            + iso("fi.date") + " AS \"receivedAt\", " + iso("le.date") + " AS \"lastActivity\", "
            + day("dl.date + :off * interval '1 second'") + " AS \"deliveredOn\", ss.warranty_months AS \"warrantyMonths\", "
            + "CASE WHEN dl.date IS NOT NULL AND ss.warranty_months IS NOT NULL THEN "
            + day(bizDate("dl.date") + " + make_interval(months => ss.warranty_months)") + " END AS \"warrantyUntil\" "
            + "FROM serial_numbers s JOIN inventory_items i ON i.id = s.item_id LEFT JOIN item_serial_settings ss ON ss.item_id = s.item_id "
            + "LEFT JOIN LATERAL (SELECT a.warehouse_id FROM serial_event_active a WHERE a.serial_id = s.id GROUP BY a.warehouse_id "
            + "HAVING SUM(" + SIGNED + ") > 0 LIMIT 1) pos ON TRUE LEFT JOIN warehouses pw ON pw.id = pos.warehouse_id "
            + "LEFT JOIN LATERAL (SELECT a.id, a.date, a.stock_movement_id FROM serial_event_active a WHERE a.serial_id = s.id AND a.direction = 'Out' "
            + "ORDER BY a.date DESC, a.created_at DESC LIMIT 1) lo ON TRUE LEFT JOIN stock_movements lom ON lom.id = lo.stock_movement_id "
            + "LEFT JOIN LATERAL (SELECT MIN(a.date) AS date FROM serial_event_active a WHERE a.serial_id = s.id AND a.direction = 'In') fi ON TRUE "
            + "LEFT JOIN LATERAL (SELECT MAX(a.date) AS date FROM serial_event_active a WHERE a.serial_id = s.id) le ON TRUE "
            + "LEFT JOIN LATERAL (SELECT a.date FROM serial_event_active a JOIN stock_movements dm ON dm.id = a.stock_movement_id WHERE a.serial_id = s.id "
            + "AND a.direction = 'Out' AND dm.reference_type = 'DeliveryOrder' ORDER BY a.date DESC LIMIT 1) dl ON TRUE";

    private static void shapeState(Map<String, Object> r) {
        Object until = r.get("warrantyUntil");
        r.put("warrantyActive", until == null ? null : !LocalDate.parse((String) until).isBefore(ErpDates.businessToday()));
    }

    /** Nama gudang tempat nomor seri berada (null bila tidak di stok). */
    private String positionOf(String serialId) {
        List<String> w = jdbc.queryForList("SELECT w.name FROM (SELECT a.warehouse_id FROM serial_event_active a WHERE a.serial_id = :s "
                + "GROUP BY a.warehouse_id HAVING SUM(" + SIGNED + ") > 0) x JOIN warehouses w ON w.id = x.warehouse_id LIMIT 1", map("s", serialId), String.class);
        return w.isEmpty() ? null : w.get(0);
    }

    private void assertPosition(String serialId) {
        String problem = jdbc.queryForObject("SELECT serial_position_problem(:s)", map("s", serialId), String.class);
        if (problem == null) {
            return;
        }
        String sn = jdbc.queryForObject("SELECT serial_no FROM serial_numbers WHERE id = :s", map("s", serialId), String.class);
        throw ErpException.business("out".equals(problem)
                ? "Nomor seri " + sn + " sudah keluar lewat gerakan lain. Lepas dulu nomor seri itu dari gerakan keluarnya."
                : "Nomor seri " + sn + " sudah tercatat masuk lewat gerakan lain. Lepas dulu nomor seri itu dari gerakan masuknya.");
    }

    // ───────────────────────────── barang ─────────────────────────────

    private static final String ITEM_SELECT = "SELECT i.id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, "
            + "ss.track_serial AS \"trackSerial\", " + day("ss.tracked_since") + " AS \"trackedSince\", ss.warranty_months AS \"warrantyMonths\", "
            + "ss.serial_prefix AS \"serialPrefix\", COALESCE((SELECT SUM(st.current_stock) FROM inventory_stocks st WHERE st.item_id = i.id), 0) AS stock, "
            + "(SELECT CAST(count(*) AS int) FROM (SELECT a.serial_id FROM serial_event_active a WHERE a.item_id = i.id GROUP BY a.serial_id, a.warehouse_id "
            + "HAVING SUM(" + SIGNED + ") > 0) x) AS \"inStock\", "
            + "(SELECT CAST(count(*) AS int) FROM serial_numbers sn WHERE sn.item_id = i.id) AS \"serialCount\", "
            + "(SELECT CAST(count(*) AS int) FROM stock_movements m WHERE m.item_id = i.id AND m.movement_type IN " + IN_TYPES + " AND" + PENDING + ") AS \"pendingIn\", "
            + "(SELECT CAST(count(*) AS int) FROM stock_movements m WHERE m.item_id = i.id AND m.movement_type NOT IN " + IN_TYPES + " AND" + PENDING + ") AS \"pendingOut\" "
            + "FROM item_serial_settings ss JOIN inventory_items i ON i.id = ss.item_id";

    private static void shapeItem(Map<String, Object> r) {
        r.put("stock", qty(r.get("stock")));
    }

    /** GET /serial-numbers/items (?search) — barang yang pernah diatur pelacakan nomor serinya. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> items(String search) {
        em.flush();
        Map<String, Object> p = params();
        String where = "";
        if (has(search)) {
            where = " WHERE (i.name ILIKE :like OR i.code ILIKE :like)";
            p.put("like", "%" + search.trim() + "%");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(ITEM_SELECT + where + " ORDER BY ss.track_serial DESC, i.name", p);
        rows.forEach(ErpSerialService::shapeItem);
        return rows;
    }

    private Map<String, Object> item(String itemId) {
        List<Map<String, Object>> rows = jdbc.queryForList(ITEM_SELECT + " WHERE i.id = :id", params("id", itemId));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Barang tidak ditemukan.");
        }
        shapeItem(rows.get(0));
        return rows.get(0);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ItemInput(Boolean trackSerial, String trackedSince, Integer warrantyMonths, String serialPrefix) {
    }

    /** PUT /serial-numbers/items/:itemId — aktif/nonaktif, tanggal mulai, masa garansi, awalan nomor. */
    @ErpTx
    public Map<String, Object> saveItem(String itemId, JsonNode raw, String userId) {
        ItemInput b = bind(raw, ItemInput.class);
        List<String> name = jdbc.queryForList("SELECT name FROM inventory_items WHERE id = :id", map("id", itemId), String.class);
        if (name.isEmpty()) {
            throw ErpException.notFound("Barang tidak ditemukan.");
        }
        lockItem(itemId);
        boolean track = b.trackSerial() == null || b.trackSerial();
        LocalDate since = has(b.trackedSince()) ? date(b.trackedSince(), "Tanggal mulai") : ErpDates.businessToday();
        Integer warranty = b.warrantyMonths();
        if (warranty != null && (warranty < 0 || warranty > 600)) {
            throw ErpException.business("Masa garansi harus 0–600 bulan.");
        }
        String prefix = has(b.serialPrefix()) ? b.serialPrefix().trim() : null;
        if (prefix != null && prefix.length() > 20) {
            throw ErpException.business("Awalan nomor seri maksimal 20 karakter.");
        }
        List<LocalDate> old = jdbc.queryForList("SELECT tracked_since FROM item_serial_settings WHERE item_id = :i", map("i", itemId), LocalDate.class);
        LocalDate previous = old.isEmpty() ? null : old.get(0);
        if (previous != null && !previous.equals(since)) {
            Integer opening = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM serial_events WHERE item_id = :i AND source_type = 'Opening' "
                    + "AND is_cancelled = FALSE", map("i", itemId), Integer.class);
            if (opening != null && opening > 0) {
                throw ErpException.business("Tanggal mulai tidak bisa diubah karena saldo awal nomor seri sudah didaftarkan. Hapus dulu saldo awalnya.");
            }
        }
        List<String> earlier = jdbc.queryForList("SELECT m.movement_number FROM serial_events e JOIN stock_movements m ON m.id = e.stock_movement_id "
                + "WHERE e.item_id = :i AND e.is_cancelled = FALSE AND m.is_cancelled = FALSE AND " + bizDate("m.date") + " < CAST(:d AS date) "
                + "ORDER BY m.date LIMIT 1", params("i", itemId, "d", since.toString()), String.class);
        if (!earlier.isEmpty()) {
            throw ErpException.business("Gerakan " + earlier.get(0) + " sebelum " + since + " sudah diberi nomor seri. Pilih tanggal mulai yang tidak lebih lambat.");
        }
        jdbc.update("INSERT INTO item_serial_settings (item_id, track_serial, tracked_since, warranty_months, serial_prefix, updated_by_id, updated_at) "
                + "VALUES (:i, :t, CAST(:d AS date), :w, :p, :u, " + NOW_UTC + ") ON CONFLICT (item_id) DO UPDATE SET track_serial = EXCLUDED.track_serial, "
                + "tracked_since = EXCLUDED.tracked_since, warranty_months = EXCLUDED.warranty_months, serial_prefix = EXCLUDED.serial_prefix, "
                + "updated_by_id = EXCLUDED.updated_by_id, updated_at = EXCLUDED.updated_at",
                map("i", itemId, "t", track, "d", since.toString(), "w", warranty, "p", prefix, "u", userId));
        return item(itemId);
    }

    // ───────────────────────────── perlu nomor seri ─────────────────────────────

    /** GET /serial-numbers/pending?direction=In|Out (&warehouseId, itemId, search) — gerakan yang nomor serinya belum lengkap. */
    @ErpTx(readOnly = true)
    public Map<String, Object> pending(Map<String, String> query) {
        em.flush();
        Map<String, Object> p = params();
        StringBuilder where = new StringBuilder(" WHERE ss.track_serial = TRUE AND" + PENDING);
        String warehouseId = ListQuery.str(query, "warehouseId");
        if (warehouseId != null) {
            where.append(" AND m.warehouse_id = :wh");
            p.put("wh", warehouseId);
        }
        String itemId = ListQuery.str(query, "itemId");
        if (itemId != null) {
            where.append(" AND m.item_id = :item");
            p.put("item", itemId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (m.movement_number ILIKE :like OR m.reference_number ILIKE :like OR i.name ILIKE :like OR i.code ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Map<String, Object> counts = jdbc.queryForMap("SELECT CAST(count(*) FILTER (WHERE m.movement_type IN " + IN_TYPES + ") AS int) AS \"in\", "
                + "CAST(count(*) FILTER (WHERE m.movement_type NOT IN " + IN_TYPES + ") AS int) AS \"out\"" + MOVEMENT_FROM + where, p);
        String direction = ListQuery.str(query, "direction");
        if ("In".equals(direction)) {
            where.append(" AND m.movement_type IN ").append(IN_TYPES);
        } else if ("Out".equals(direction)) {
            where.append(" AND m.movement_type NOT IN ").append(IN_TYPES);
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + MOVEMENT_COLUMNS + MOVEMENT_FROM + where + " ORDER BY m.date, m.movement_number LIMIT 500", p);
        rows.forEach(ErpSerialService::shapeMovement);
        return map("data", rows, "total", rows.size(), "counts", counts);
    }

    private Map<String, Object> movementRow(String id, boolean lock) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + MOVEMENT_COLUMNS + ", m.is_cancelled AS \"isCancelled\", "
                + "COALESCE(ss.track_serial, FALSE) AS \"trackSerial\", " + day("ss.tracked_since") + " AS \"trackedSince\", ss.serial_prefix AS \"serialPrefix\", "
                + "(ss.tracked_since IS NOT NULL AND " + bizDate("m.date") + " < ss.tracked_since) AS \"beforeStart\"" + MOVEMENT_FROM
                + " WHERE m.id = :id" + (lock ? " FOR UPDATE OF m" : ""), params("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Gerakan stok tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        shapeMovement(r);
        return r;
    }

    private List<Map<String, Object>> assignedOf(String movementId) {
        return jdbc.queryForList("SELECT e.id AS \"eventId\", s.id AS \"serialId\", s.serial_no AS \"serialNo\" FROM serial_events e "
                + "JOIN serial_numbers s ON s.id = e.serial_id WHERE e.stock_movement_id = :id AND e.is_cancelled = FALSE ORDER BY e.created_at, s.serial_no",
                map("id", movementId));
    }

    /** Nomor seri yang ada di stok gudang, urut masuk paling lama (FIFO). */
    private List<Map<String, Object>> inStock(String itemId, String warehouseId) {
        return jdbc.queryForList("SELECT s.id AS \"serialId\", s.serial_no AS \"serialNo\", " + iso("MAX(a.date) FILTER (WHERE a.direction = 'In')")
                + " AS \"receivedAt\" FROM serial_event_active a JOIN serial_numbers s ON s.id = a.serial_id WHERE a.item_id = :i AND a.warehouse_id = :w "
                + "GROUP BY s.id, s.serial_no HAVING SUM(" + SIGNED + ") > 0 ORDER BY MAX(a.date) FILTER (WHERE a.direction = 'In'), s.serial_no LIMIT 2000",
                map("i", itemId, "w", warehouseId));
    }

    private static final String NOT_IN_STOCK = " NOT EXISTS (SELECT 1 FROM serial_event_active b WHERE b.serial_id = s.id GROUP BY b.warehouse_id "
            + "HAVING SUM(CASE WHEN b.direction = 'In' THEN 1 ELSE -1 END) > 0) ";

    /** Saran nomor untuk gerakan masuk: dari transfer keluar pasangannya, atau yang pernah dikirim ke pelanggan retur. */
    private List<Map<String, Object>> suggestions(Map<String, Object> m) {
        String ref = (String) m.get("referenceId");
        if (ref == null) {
            return List.of();
        }
        Map<String, Object> p = map("i", m.get("itemId"), "ref", ref, "mid", m.get("id"));
        String notHere = " AND NOT EXISTS (SELECT 1 FROM serial_events x WHERE x.stock_movement_id = :mid AND x.serial_id = s.id AND x.is_cancelled = FALSE)";
        if ("TransferIn".equals(m.get("movementType")) && "StockTransfer".equals(m.get("referenceType"))) {
            return jdbc.queryForList("SELECT DISTINCT s.id AS \"serialId\", s.serial_no AS \"serialNo\" FROM serial_event_active a "
                    + "JOIN stock_movements sm ON sm.id = a.stock_movement_id JOIN serial_numbers s ON s.id = a.serial_id WHERE sm.reference_type = 'StockTransfer' "
                    + "AND sm.reference_id = :ref AND sm.item_id = :i AND sm.movement_type = 'TransferOut' AND a.direction = 'Out' AND" + NOT_IN_STOCK + notHere
                    + " ORDER BY s.serial_no LIMIT 500", p);
        }
        if ("SalesReturn".equals(m.get("referenceType")) && "In".equals(m.get("direction"))) {
            return jdbc.queryForList("SELECT DISTINCT s.id AS \"serialId\", s.serial_no AS \"serialNo\" FROM serial_event_active a "
                    + "JOIN stock_movements sm ON sm.id = a.stock_movement_id JOIN delivery_orders d ON d.id = sm.reference_id "
                    + "JOIN serial_numbers s ON s.id = a.serial_id WHERE sm.reference_type = 'DeliveryOrder' AND a.direction = 'Out' AND a.item_id = :i "
                    + "AND d.party_id = (SELECT r.party_id FROM sales_returns r WHERE r.id = :ref) AND" + NOT_IN_STOCK + notHere
                    + " ORDER BY s.serial_no LIMIT 500", p);
        }
        return List.of();
    }

    /** Urutan berikutnya untuk awalan barang: angka terbesar di belakang awalan + 1 (lebar digit dipertahankan). */
    private Map<String, Object> sequence(String itemId, String prefix) {
        if (!has(prefix)) {
            return null;
        }
        List<String> last = jdbc.queryForList("SELECT substring(serial_no from char_length(:p) + 1) FROM serial_numbers WHERE item_id = :i "
                + "AND upper(left(serial_no, char_length(:p))) = upper(:p) AND substring(serial_no from char_length(:p) + 1) ~ '^[0-9]{1,15}$' "
                + "ORDER BY CAST(substring(serial_no from char_length(:p) + 1) AS bigint) DESC, char_length(serial_no) DESC LIMIT 1",
                map("i", itemId, "p", prefix), String.class);
        if (last.isEmpty()) {
            return map("prefix", prefix, "next", 1, "width", 4);
        }
        String digits = last.get(0);
        return map("prefix", prefix, "next", Long.parseLong(digits) + 1, "width", digits.length());
    }

    /** GET /serial-numbers/movements/:id — gerakan, nomor seri terpasang, stok nomor seri (keluar) atau saran (masuk). */
    @ErpTx(readOnly = true)
    public Map<String, Object> movement(String id) {
        Map<String, Object> m = movementRow(id, false);
        m.put("serials", assignedOf(id));
        boolean out = "Out".equals(m.get("direction"));
        String warehouseId = (String) m.get("warehouseId");
        m.put("available", out && warehouseId != null ? inStock((String) m.get("itemId"), warehouseId) : List.of());
        m.put("suggestions", out ? List.of() : suggestions(m));
        m.put("sequence", out ? null : sequence((String) m.get("itemId"), (String) m.get("serialPrefix")));
        return m;
    }

    private void assertAssignable(Map<String, Object> m) {
        String number = (String) m.get("movementNumber");
        if (Boolean.TRUE.equals(m.get("isCancelled"))) {
            throw ErpException.business("Gerakan stok " + number + " sudah dibatalkan.");
        }
        if (!Boolean.TRUE.equals(m.get("trackSerial"))) {
            throw ErpException.business("Barang " + m.get("itemName") + " tidak dilacak per nomor seri.");
        }
        if (m.get("warehouseId") == null) {
            throw ErpException.business("Gerakan tanpa gudang tidak bisa diberi nomor seri.");
        }
        if (Boolean.TRUE.equals(m.get("beforeStart"))) {
            throw ErpException.business("Gerakan " + number + " bertanggal sebelum pelacakan nomor seri dimulai (" + m.get("trackedSince")
                    + "). Stok sebelum tanggal itu didaftarkan lewat saldo awal.");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AssignInput(List<String> serials, List<String> serialIds) {
    }

    /** PUT /serial-numbers/movements/:id/serials — tambah nomor seri ke gerakan (masuk: teks nomor; keluar: id atau teks). */
    @ErpTx
    public Map<String, Object> assign(String movementId, JsonNode raw, String userId) {
        AssignInput b = bind(raw, AssignInput.class);
        Map<String, Object> m = movementRow(movementId, true);
        assertAssignable(m);
        String itemId = (String) m.get("itemId");
        lockItem(itemId);
        boolean in = "In".equals(m.get("direction"));
        if (in) {
            List<String> clean = normalize(b.serials());
            requireCapacity(m, clean.size());
            attach(m, resolveIncoming(itemId, clean, userId), userId);
        } else {
            attach(m, resolveOutgoing(m, b.serials(), b.serialIds()), userId);
        }
        return movement(movementId);
    }

    /** POST /serial-numbers/movements/:id/auto — gerakan keluar: ambil nomor seri yang paling lama masuk (FIFO) sebanyak sisa. */
    @ErpTx
    public Map<String, Object> autoPick(String movementId, String userId) {
        Map<String, Object> m = movementRow(movementId, true);
        assertAssignable(m);
        if (!"Out".equals(m.get("direction"))) {
            throw ErpException.business("Pilih otomatis hanya untuk gerakan keluar.");
        }
        lockItem((String) m.get("itemId"));
        int remaining = intOf(m.get("remaining"));
        if (remaining == 0) {
            throw ErpException.business("Nomor seri gerakan " + m.get("movementNumber") + " sudah lengkap.");
        }
        List<String> ids = new ArrayList<>();
        for (Map<String, Object> r : inStock((String) m.get("itemId"), (String) m.get("warehouseId"))) {
            if (ids.size() >= remaining) {
                break;
            }
            ids.add((String) r.get("serialId"));
        }
        if (ids.isEmpty()) {
            throw ErpException.business("Tidak ada nomor seri " + m.get("itemName") + " di stok " + m.get("warehouseName")
                    + ". Daftarkan dulu saldo awal atau nomor seri barang masuknya.");
        }
        attach(m, ids, userId);
        return movement(movementId);
    }

    private void requireCapacity(Map<String, Object> m, int count) {
        int remaining = intOf(m.get("remaining"));
        if (count == 0) {
            throw ErpException.business("Isi minimal satu nomor seri.");
        }
        if (remaining == 0) {
            throw ErpException.business("Nomor seri gerakan " + m.get("movementNumber") + " sudah lengkap.");
        }
        if (count > remaining) {
            throw ErpException.business("Gerakan " + m.get("movementNumber") + " hanya butuh " + remaining + " nomor seri lagi.");
        }
    }

    /** Nomor masuk: nomor lama dipakai lagi bila sedang tidak di stok mana pun; nomor baru didaftarkan. */
    private List<String> resolveIncoming(String itemId, List<String> serials, String userId) {
        List<String> ids = new ArrayList<>();
        for (String sn : serials) {
            List<Map<String, Object>> ex = jdbc.queryForList("SELECT id, serial_no FROM serial_numbers WHERE item_id = :i AND upper(serial_no) = upper(:s)",
                    map("i", itemId, "s", sn));
            if (!ex.isEmpty()) {
                String id = (String) ex.get(0).get("id");
                String where = positionOf(id);
                if (where != null) {
                    throw ErpException.business("Nomor seri " + ex.get(0).get("serial_no") + " masih tercatat di stok " + where + ".");
                }
                ids.add(id);
            } else {
                String id = UUID.randomUUID().toString();
                jdbc.update("INSERT INTO serial_numbers (id, item_id, serial_no, created_by_id, created_at) VALUES (:id, :i, :s, :u, " + NOW_UTC + ")",
                        map("id", id, "i", itemId, "s", sn, "u", userId));
                ids.add(id);
            }
        }
        return ids;
    }

    /** Nomor keluar: harus ada di stok gudang gerakan. */
    private List<String> resolveOutgoing(Map<String, Object> m, List<String> serials, List<String> serialIds) {
        String itemId = (String) m.get("itemId");
        Set<String> ids = new LinkedHashSet<>();
        if (serialIds != null) {
            serialIds.stream().filter(ErpSerialService::has).forEach(ids::add);
        }
        for (String sn : normalize(serials)) {
            List<String> found = jdbc.queryForList("SELECT id FROM serial_numbers WHERE item_id = :i AND upper(serial_no) = upper(:s)",
                    map("i", itemId, "s", sn), String.class);
            if (found.isEmpty()) {
                throw ErpException.business("Nomor seri " + sn + " tidak terdaftar untuk " + m.get("itemName") + ".");
            }
            ids.add(found.get(0));
        }
        requireCapacity(m, ids.size());
        Set<String> here = new LinkedHashSet<>();
        inStock(itemId, (String) m.get("warehouseId")).forEach(r -> here.add((String) r.get("serialId")));
        for (String id : ids) {
            if (!here.contains(id)) {
                List<String> sn = jdbc.queryForList("SELECT serial_no FROM serial_numbers WHERE id = :id AND item_id = :i", map("id", id, "i", itemId), String.class);
                if (sn.isEmpty()) {
                    throw ErpException.business("Nomor seri tidak ditemukan untuk " + m.get("itemName") + ".");
                }
                throw ErpException.business("Nomor seri " + sn.get(0) + " tidak ada di stok " + m.get("warehouseName") + ".");
            }
        }
        return new ArrayList<>(ids);
    }

    private void attach(Map<String, Object> m, List<String> serialIds, String userId) {
        requireCapacity(m, serialIds.size());
        String movementId = (String) m.get("id");
        Set<String> already = new LinkedHashSet<>();
        assignedOf(movementId).forEach(r -> already.add((String) r.get("serialId")));
        for (String id : serialIds) {
            if (already.contains(id)) {
                String sn = jdbc.queryForObject("SELECT serial_no FROM serial_numbers WHERE id = :id", map("id", id), String.class);
                throw ErpException.business("Nomor seri " + sn + " sudah ada di gerakan ini.");
            }
        }
        insertEvents(serialIds, (String) m.get("itemId"), movementId, (String) m.get("warehouseId"), (String) m.get("direction"), userId);
        serialIds.forEach(this::assertPosition);
        if ("TransferOut".equals(m.get("movementType")) && "StockTransfer".equals(m.get("referenceType"))) {
            mirrorTransfer(m, serialIds, userId);
        }
    }

    private void insertEvents(List<String> serialIds, String itemId, String movementId, String warehouseId, String direction, String userId) {
        for (String id : serialIds) {
            jdbc.update("INSERT INTO serial_events (id, serial_id, item_id, source_type, stock_movement_id, warehouse_id, direction, date, created_by_id, created_at) "
                    + "SELECT :id, :s, :i, 'Movement', m.id, :w, :d, m.date, :u, " + NOW_UTC + " FROM stock_movements m WHERE m.id = :m",
                    map("id", UUID.randomUUID().toString(), "s", id, "i", itemId, "w", warehouseId, "d", direction, "u", userId, "m", movementId));
        }
    }

    /** Transfer: nomor yang keluar dari gudang asal langsung dipasang ke transfer masuk pasangannya (selama masih kurang). */
    private void mirrorTransfer(Map<String, Object> out, List<String> serialIds, String userId) {
        List<Map<String, Object>> ins = jdbc.queryForList("SELECT " + MOVEMENT_COLUMNS + MOVEMENT_FROM + " WHERE m.reference_type = 'StockTransfer' "
                + "AND m.reference_id = :ref AND m.item_id = :i AND m.movement_type = 'TransferIn' AND m.is_cancelled = FALSE AND m.warehouse_id IS NOT NULL "
                + "ORDER BY m.movement_number FOR UPDATE OF m", params("ref", out.get("referenceId"), "i", out.get("itemId")));
        List<String> left = new ArrayList<>(serialIds);
        for (Map<String, Object> in : ins) {
            shapeMovement(in);
            int capacity = intOf(in.get("remaining"));
            if (capacity == 0 || left.isEmpty()) {
                continue;
            }
            List<String> take = new ArrayList<>(left.subList(0, Math.min(capacity, left.size())));
            left.removeAll(take);
            insertEvents(take, (String) in.get("itemId"), (String) in.get("id"), (String) in.get("warehouseId"), "In", userId);
            take.forEach(this::assertPosition);
            log.info("Nomor seri transfer {} → {}: {} unit", out.get("movementNumber"), in.get("movementNumber"), take.size());
        }
    }

    /** DELETE /serial-numbers/events/:id — lepas nomor seri dari gerakan / saldo awal. Nomor tanpa riwayat lain ikut dihapus. */
    @ErpTx
    public void unassign(String eventId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT e.serial_id, e.item_id, m.movement_type, m.reference_type, m.reference_id "
                + "FROM serial_events e LEFT JOIN stock_movements m ON m.id = e.stock_movement_id WHERE e.id = :id AND e.is_cancelled = FALSE", map("id", eventId));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Nomor seri pada gerakan ini tidak ditemukan.");
        }
        Map<String, Object> ev = rows.get(0);
        String serialId = (String) ev.get("serial_id");
        lockItem((String) ev.get("item_id"));
        jdbc.update("UPDATE serial_events SET is_cancelled = TRUE WHERE id = :id", map("id", eventId));
        if ("TransferOut".equals(ev.get("movement_type")) && "StockTransfer".equals(ev.get("reference_type"))) {
            // Pasangan transfer masuk ikut dilepas; bila nomor itu sudah bergerak lagi dari gudang tujuan, cek posisi di bawah menolaknya.
            jdbc.update("UPDATE serial_events e SET is_cancelled = TRUE FROM stock_movements m WHERE m.id = e.stock_movement_id AND e.serial_id = :s "
                    + "AND e.is_cancelled = FALSE AND m.reference_type = 'StockTransfer' AND m.reference_id = :ref AND m.movement_type = 'TransferIn'",
                    map("s", serialId, "ref", ev.get("reference_id")));
        }
        assertPosition(serialId);
        jdbc.update("DELETE FROM serial_numbers s WHERE s.id = :s AND NOT EXISTS (SELECT 1 FROM serial_events e WHERE e.serial_id = s.id AND e.is_cancelled = FALSE)",
                map("s", serialId));
    }

    // ───────────────────────────── saldo awal ─────────────────────────────

    private Map<String, Object> trackedItem(String itemId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT i.name, i.unit, COALESCE(ss.track_serial, FALSE) AS track, ss.tracked_since "
                + "FROM inventory_items i LEFT JOIN item_serial_settings ss ON ss.item_id = i.id WHERE i.id = :id", map("id", itemId));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Barang tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        if (!Boolean.TRUE.equals(r.get("track")) || r.get("tracked_since") == null) {
            throw ErpException.business("Barang " + r.get("name") + " belum dilacak per nomor seri. Aktifkan dulu di tab Barang.");
        }
        return r;
    }

    private static LocalDate since(Map<String, Object> item) {
        Object v = item.get("tracked_since");
        return v instanceof java.sql.Date d ? d.toLocalDate() : LocalDate.parse(String.valueOf(v));
    }

    /** Stok gudang per tanggal mulai (stok sekarang − gerakan sejak tanggal mulai) − saldo awal nomor seri yang sudah ada. */
    private Map<String, Object> openingInfo(String itemId, String warehouseId, LocalDate since) {
        BigDecimal now = Money.of(jdbc.queryForObject("SELECT COALESCE(SUM(current_stock), 0) FROM inventory_stocks WHERE item_id = :i AND warehouse_id = :w",
                map("i", itemId, "w", warehouseId), BigDecimal.class));
        BigDecimal after = Money.of(jdbc.queryForObject("SELECT COALESCE(SUM(CASE WHEN m.movement_type IN " + IN_TYPES + " THEN m.quantity ELSE -m.quantity END), 0) "
                + "FROM stock_movements m WHERE m.item_id = :i AND m.warehouse_id = :w AND m.is_cancelled = FALSE AND " + bizDate("m.date") + " >= CAST(:d AS date)",
                params("i", itemId, "w", warehouseId, "d", since.toString()), BigDecimal.class));
        BigDecimal atStart = now.subtract(after);
        Integer opened = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM serial_events WHERE item_id = :i AND warehouse_id = :w AND source_type = 'Opening' "
                + "AND is_cancelled = FALSE", map("i", itemId, "w", warehouseId), Integer.class);
        int used = opened == null ? 0 : opened;
        int available = Math.max(0, atStart.setScale(0, RoundingMode.FLOOR).intValue() - used);
        return map("stockAtStart", qty(atStart), "opened", used, "available", available);
    }

    /** GET /serial-numbers/opening?itemId&warehouseId — batas & daftar saldo awal nomor seri. */
    @ErpTx(readOnly = true)
    public Map<String, Object> opening(String itemId, String warehouseId) {
        if (!has(itemId) || !has(warehouseId)) {
            throw ErpException.business("Pilih barang dan gudang.");
        }
        em.flush();
        Map<String, Object> item = trackedItem(itemId);
        LocalDate since = since(item);
        Map<String, Object> info = openingInfo(itemId, warehouseId, since);
        info.put("trackedSince", since.toString());
        info.put("itemName", item.get("name"));
        info.put("unit", item.get("unit"));
        info.put("rows", jdbc.queryForList("SELECT e.id AS \"eventId\", s.id AS \"serialId\", s.serial_no AS \"serialNo\", "
                + "EXISTS (SELECT 1 FROM serial_event_active a WHERE a.serial_id = s.id AND a.warehouse_id = e.warehouse_id GROUP BY a.warehouse_id "
                + "HAVING SUM(" + SIGNED + ") > 0) AS \"inStock\" FROM serial_events e JOIN serial_numbers s ON s.id = e.serial_id WHERE e.item_id = :i "
                + "AND e.warehouse_id = :w AND e.source_type = 'Opening' AND e.is_cancelled = FALSE ORDER BY s.serial_no", map("i", itemId, "w", warehouseId)));
        return info;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OpeningInput(String itemId, String warehouseId, List<String> serials) {
    }

    /** POST /serial-numbers/opening — daftarkan nomor seri stok yang sudah ada sebelum tanggal mulai. */
    @ErpTx
    public Map<String, Object> saveOpening(JsonNode raw, String userId) {
        OpeningInput b = bind(raw, OpeningInput.class);
        if (!has(b.itemId()) || !has(b.warehouseId())) {
            throw ErpException.business("Pilih barang dan gudang.");
        }
        Map<String, Object> item = trackedItem(b.itemId());
        Integer wh = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM warehouses WHERE id = :id", map("id", b.warehouseId()), Integer.class);
        if (wh == null || wh == 0) {
            throw ErpException.business("Gudang tidak ditemukan.");
        }
        lockItem(b.itemId());
        LocalDate since = since(item);
        List<String> clean = normalize(b.serials());
        if (clean.isEmpty()) {
            throw ErpException.business("Isi minimal satu nomor seri.");
        }
        Map<String, Object> info = openingInfo(b.itemId(), b.warehouseId(), since);
        int available = intOf(info.get("available"));
        if (clean.size() > available) {
            throw ErpException.business("Saldo awal nomor seri di gudang ini tinggal " + available + " unit (stok per " + since + ": "
                    + ((BigDecimal) info.get("stockAtStart")).toPlainString() + " " + item.get("unit") + ", sudah terdaftar " + info.get("opened") + ").");
        }
        List<String> ids = resolveIncoming(b.itemId(), clean, userId);
        String at = ErpDates.businessStartOfDay(since.toString()).minusMillis(1).toString();
        for (String id : ids) {
            jdbc.update("INSERT INTO serial_events (id, serial_id, item_id, source_type, stock_movement_id, warehouse_id, direction, date, notes, created_by_id, created_at) "
                    + "VALUES (:id, :s, :i, 'Opening', NULL, :w, 'In', (CAST(:d AS timestamptz) AT TIME ZONE 'UTC'), 'Saldo awal', :u, " + NOW_UTC + ")",
                    map("id", UUID.randomUUID().toString(), "s", id, "i", b.itemId(), "w", b.warehouseId(), "d", at, "u", userId));
        }
        ids.forEach(this::assertPosition);
        return opening(b.itemId(), b.warehouseId());
    }

    // ───────────────────────────── daftar & pelacakan ─────────────────────────────

    public static final List<String> STATUSES = List.of("InStock", "Delivered", "InTransit", "Out", "Registered");

    /** GET /serial-numbers (?status, itemId, warehouseId, search, page, limit) — katalog nomor seri beserta posisinya. */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        em.flush();
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = params();
        StringBuilder inner = new StringBuilder(STATE_SELECT).append(" WHERE 1 = 1");
        String itemId = ListQuery.str(query, "itemId");
        if (itemId != null) {
            inner.append(" AND s.item_id = :item");
            p.put("item", itemId);
        }
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String status = ListQuery.str(query, "status");
        if (status != null) {
            if (!STATUSES.contains(status)) {
                throw ErpException.business("Status tidak dikenal.");
            }
            where.append(" AND x.status = :st");
            p.put("st", status);
        }
        String warehouseId = ListQuery.str(query, "warehouseId");
        if (warehouseId != null) {
            where.append(" AND x.\"warehouseId\" = :wh");
            p.put("wh", warehouseId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (x.\"serialNo\" ILIKE :like OR x.\"itemName\" ILIKE :like OR x.\"itemCode\" ILIKE :like OR x.\"partyName\" ILIKE :like "
                    + "OR x.\"outReferenceNumber\" ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        String from = " FROM (" + inner + ") x";
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + from + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT x.*" + from + where + " ORDER BY x.\"itemName\", x.\"serialNo\" LIMIT :limit OFFSET :offset", p);
        rows.forEach(ErpSerialService::shapeState);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** GET /serial-numbers/:id — posisi, garansi, dan riwayat lengkap satu nomor seri. */
    @ErpTx(readOnly = true)
    public Map<String, Object> detail(String id) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList(STATE_SELECT + " WHERE s.id = :id", params("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Nomor seri tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        shapeState(r);
        r.put("events", jdbc.queryForList("SELECT e.id, e.source_type AS \"sourceType\", e.direction, " + iso("e.date") + " AS \"date\", "
                + "e.warehouse_id AS \"warehouseId\", w.name AS \"warehouseName\", m.id AS \"movementId\", m.movement_number AS \"movementNumber\", "
                + "m.movement_type AS \"movementType\", m.reference_type AS \"referenceType\", m.reference_id AS \"referenceId\", "
                + "m.reference_number AS \"referenceNumber\", " + partyOf("m") + " AS \"partyName\", u.full_name AS \"createdByName\" "
                + "FROM serial_event_active e LEFT JOIN stock_movements m ON m.id = e.stock_movement_id LEFT JOIN warehouses w ON w.id = e.warehouse_id "
                + "LEFT JOIN users u ON u.id = e.created_by_id WHERE e.serial_id = :id ORDER BY e.date, e.created_at", map("id", id)));
        return r;
    }
}
