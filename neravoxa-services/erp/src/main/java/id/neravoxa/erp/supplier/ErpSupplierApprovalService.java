package id.neravoxa.erp.supplier;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Daftar Pemasok yang Disetujui (ASL).
 *
 * <pre>
 *   Dikendalikan : barang yang punya minimal satu baris ASL. Barang lain bebas pemasok.
 *   Disetujui    : baris Approved/Conditional untuk pemasok itu yang berlaku pada tanggal PO.
 *   Pemeriksaan  : saat PO diajukan. Off = tidak diperiksa; Warn = PO tetap diajukan, respons membawa peringatan;
 *                  Block = PO ditolak bila ada barang dari pemasok yang belum disetujui / kedaluwarsa / diblokir.
 *                  Conditional selalu menjadi peringatan (tidak menolak).
 * </pre>
 */
@Service
public class ErpSupplierApprovalService {

    public static final List<String> MODES = List.of("Off", "Warn", "Block");
    public static final List<String> STATUSES = List.of("Approved", "Conditional", "Blocked");
    public static final String BLOCK_CODE = "SUPPLIER_NOT_APPROVED";

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpSupplierApprovalService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static boolean has(String s) {
        return s != null && !s.isBlank();
    }

    static LocalDate optionalDate(String raw, String label) {
        if (!has(raw)) {
            return null;
        }
        String s = raw.trim();
        try {
            return LocalDate.parse(s.substring(0, Math.min(10, s.length())));
        } catch (DateTimeParseException e) {
            throw ErpException.business(label + ": format tanggal harus YYYY-MM-DD.");
        }
    }

    // ───────────────────────────── pengaturan ─────────────────────────────

    String mode() {
        List<String> rows = jdbc.queryForList("SELECT mode FROM supplier_approval_settings WHERE id = 'default'", map(), String.class);
        return rows.isEmpty() ? "Off" : rows.get(0);
    }

    @ErpTx(readOnly = true)
    public Map<String, Object> settings() {
        return map("mode", mode(),
                "controlledItems", jdbc.queryForObject("SELECT CAST(count(DISTINCT item_id) AS int) FROM approved_suppliers", map(), Integer.class),
                "entries", jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM approved_suppliers", map(), Integer.class));
    }

    @ErpTx
    public Map<String, Object> updateSettings(JsonNode body, String userId) {
        String mode = body == null ? null : body.path("mode").asText(null);
        if (!MODES.contains(mode)) {
            throw ErpException.business("Cara pemeriksaan harus nonaktif, peringatan, atau tolak.");
        }
        jdbc.update("UPDATE supplier_approval_settings SET mode = :m, updated_by_id = :uid, updated_at = (now() AT TIME ZONE 'UTC') WHERE id = 'default'",
                map("m", mode, "uid", userId));
        return settings();
    }

    // ───────────────────────────── daftar & ubah ─────────────────────────────

    private static final String COLUMNS = "a.id, a.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", a.party_id AS \"partyId\", "
            + "p.name AS \"partyName\", a.status, to_char(a.valid_from, 'YYYY-MM-DD') AS \"validFrom\", to_char(a.valid_to, 'YYYY-MM-DD') AS \"validTo\", "
            + "a.supplier_item_code AS \"supplierItemCode\", a.lead_time_days AS \"leadTimeDays\", a.notes, u.full_name AS \"approvedByName\", "
            + "to_char(a.updated_at, 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"') AS \"updatedAt\", "
            + "CASE WHEN a.status = 'Blocked' THEN 'Blocked' WHEN a.valid_from IS NOT NULL AND a.valid_from > CAST(:today AS date) THEN 'Scheduled' "
            + "WHEN a.valid_to IS NOT NULL AND a.valid_to < CAST(:today AS date) THEN 'Expired' ELSE a.status END AS \"effectiveStatus\"";
    private static final String FROM = " FROM approved_suppliers a JOIN inventory_items i ON i.id = a.item_id JOIN parties p ON p.id = a.party_id "
            + "LEFT JOIN users u ON u.id = a.approved_by_id";

    /** GET /approved-suppliers (?search, status, itemId, partyId). */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("today", ErpDates.businessToday().toString());
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String status = ListQuery.str(query, "status");
        if (status != null) {
            where.append(" AND a.status = :status");
            p.put("status", status);
        }
        for (String[] f : new String[][]{{"itemId", "a.item_id"}, {"partyId", "a.party_id"}}) {
            String v = ListQuery.str(query, f[0]);
            if (v != null) {
                where.append(" AND ").append(f[1]).append(" = :").append(f[0]);
                p.put(f[0], v);
            }
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (i.code ILIKE :like OR i.name ILIKE :like OR p.name ILIKE :like OR a.supplier_item_code ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where + " ORDER BY i.name, p.name LIMIT :limit OFFSET :offset", p);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    private Map<String, Object> get(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE a.id = :id",
                map("id", id, "today", ErpDates.businessToday().toString()));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Data pemasok disetujui tidak ditemukan.");
        }
        return rows.get(0);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EntryInput(String itemId, String partyId, String status, String validFrom, String validTo, String supplierItemCode,
                             Integer leadTimeDays, String notes) {
        public static EntryInput parse(JsonNode raw) {
            if (raw == null || !raw.isObject()) {
                throw ErpException.business("Body request tidak valid.");
            }
            EntryInput b;
            try {
                b = ErpJson.convert(raw, EntryInput.class);
            } catch (IllegalArgumentException e) {
                throw ErpException.business("Format data tidak valid: periksa angka dan tanggal.");
            }
            if (!has(b.itemId())) {
                throw ErpException.business("Barang wajib dipilih.");
            }
            if (!has(b.partyId())) {
                throw ErpException.business("Pemasok wajib dipilih.");
            }
            if (!STATUSES.contains(b.status())) {
                throw ErpException.business("Status harus disetujui, bersyarat, atau diblokir.");
            }
            LocalDate from = optionalDate(b.validFrom(), "Berlaku mulai");
            LocalDate to = optionalDate(b.validTo(), "Berlaku sampai");
            if (from != null && to != null && to.isBefore(from)) {
                throw ErpException.business("Tanggal berlaku sampai lebih awal dari tanggal berlaku mulai.");
            }
            if (b.leadTimeDays() != null && (b.leadTimeDays() < 0 || b.leadTimeDays() > 3650)) {
                throw ErpException.business("Lead time harus antara 0 dan 3650 hari.");
            }
            if ("Blocked".equals(b.status()) && !has(b.notes())) {
                throw ErpException.business("Alasan pemblokiran wajib diisi di catatan.");
            }
            return b;
        }
    }

    private Map<String, Object> params(EntryInput b, String userId) {
        LocalDate from = optionalDate(b.validFrom(), "Berlaku mulai");
        LocalDate to = optionalDate(b.validTo(), "Berlaku sampai");
        return map("item", b.itemId(), "party", b.partyId(), "status", b.status(), "from", from == null ? null : from.toString(),
                "to", to == null ? null : to.toString(), "code", has(b.supplierItemCode()) ? b.supplierItemCode().trim() : null,
                "lead", b.leadTimeDays(), "notes", has(b.notes()) ? b.notes().trim() : null, "uid", userId);
    }

    private void assertRefs(EntryInput b) {
        Integer item = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_items WHERE id = :id", map("id", b.itemId()), Integer.class);
        if (item == null || item == 0) {
            throw ErpException.business("Barang tidak ditemukan.");
        }
        List<String> type = jdbc.queryForList("SELECT party_type FROM parties WHERE id = :id", map("id", b.partyId()), String.class);
        if (type.isEmpty()) {
            throw ErpException.business("Pemasok tidak ditemukan.");
        }
        if ("Customer".equals(type.get(0))) {
            throw ErpException.business("Pihak yang dipilih bukan pemasok.");
        }
    }

    /** POST /approved-suppliers. */
    @ErpTx
    public Map<String, Object> create(EntryInput b, String userId) {
        assertRefs(b);
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM approved_suppliers WHERE item_id = :i AND party_id = :p",
                map("i", b.itemId(), "p", b.partyId()), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Pemasok ini sudah ada di daftar untuk barang tersebut; ubah data yang ada.");
        }
        String id = UUID.randomUUID().toString();
        Map<String, Object> p = params(b, userId);
        p.put("id", id);
        jdbc.update("INSERT INTO approved_suppliers (id, item_id, party_id, status, valid_from, valid_to, supplier_item_code, lead_time_days, notes, "
                + "approved_by_id, created_at, updated_at) VALUES (:id, :item, :party, :status, CAST(:from AS date), CAST(:to AS date), :code, :lead, :notes, "
                + ":uid, (now() AT TIME ZONE 'UTC'), (now() AT TIME ZONE 'UTC'))", p);
        return get(id);
    }

    /** PUT /approved-suppliers/:id — barang & pemasok tetap; status, masa berlaku, dan detail lain bisa diubah. */
    @ErpTx
    public Map<String, Object> update(String id, EntryInput b, String userId) {
        Map<String, Object> cur = get(id);
        if (!cur.get("itemId").equals(b.itemId()) || !cur.get("partyId").equals(b.partyId())) {
            throw ErpException.business("Barang dan pemasok tidak bisa diganti; hapus lalu buat baris baru.");
        }
        Map<String, Object> p = params(b, userId);
        p.put("id", id);
        jdbc.update("UPDATE approved_suppliers SET status = :status, valid_from = CAST(:from AS date), valid_to = CAST(:to AS date), supplier_item_code = :code, "
                + "lead_time_days = :lead, notes = :notes, approved_by_id = :uid, updated_at = (now() AT TIME ZONE 'UTC') WHERE id = :id", p);
        return get(id);
    }

    @ErpTx
    public void delete(String id) {
        get(id);
        jdbc.update("DELETE FROM approved_suppliers WHERE id = :id", map("id", id));
    }

    // ───────────────────────────── pemeriksaan ─────────────────────────────

    /** Status satu barang untuk pemasok pada tanggal tertentu. */
    public record ItemCheck(String itemId, String itemName, String state, String message) {
        boolean blocking() {
            return "NotApproved".equals(state) || "Expired".equals(state) || "Blocked".equals(state);
        }

        boolean warning() {
            return blocking() || "Conditional".equals(state);
        }
    }

    /** Periksa barang-barang terhadap ASL pemasok pada tanggal (tanpa melihat mode). */
    public List<ItemCheck> evaluate(String partyId, Collection<String> itemIds, LocalDate date) {
        List<ItemCheck> out = new ArrayList<>();
        if (!has(partyId) || itemIds.isEmpty()) {
            return out;
        }
        String party = jdbc.queryForList("SELECT name FROM parties WHERE id = :id", map("id", partyId), String.class).stream().findFirst().orElse("Pemasok");
        for (String itemId : new java.util.LinkedHashSet<>(itemIds)) {
            List<Map<String, Object>> item = jdbc.queryForList("SELECT name, (SELECT CAST(count(*) AS int) FROM approved_suppliers x WHERE x.item_id = i.id) AS n "
                    + "FROM inventory_items i WHERE i.id = :id", map("id", itemId));
            if (item.isEmpty()) {
                continue;
            }
            String name = (String) item.get(0).get("name");
            if (((Number) item.get(0).get("n")).intValue() == 0) {
                out.add(new ItemCheck(itemId, name, "Uncontrolled", null));
                continue;
            }
            List<Map<String, Object>> row = jdbc.queryForList("SELECT status, valid_from, valid_to, notes FROM approved_suppliers WHERE item_id = :i AND party_id = :p",
                    map("i", itemId, "p", partyId));
            if (row.isEmpty()) {
                out.add(new ItemCheck(itemId, name, "NotApproved", party + " belum disetujui sebagai pemasok " + name + "."));
                continue;
            }
            Map<String, Object> r = row.get(0);
            String status = (String) r.get("status");
            LocalDate from = r.get("valid_from") == null ? null : ((java.sql.Date) r.get("valid_from")).toLocalDate();
            LocalDate to = r.get("valid_to") == null ? null : ((java.sql.Date) r.get("valid_to")).toLocalDate();
            String notes = (String) r.get("notes");
            if ("Blocked".equals(status)) {
                out.add(new ItemCheck(itemId, name, "Blocked", party + " diblokir sebagai pemasok " + name + (has(notes) ? ": " + notes : "") + "."));
            } else if ((from != null && date.isBefore(from)) || (to != null && date.isAfter(to))) {
                out.add(new ItemCheck(itemId, name, "Expired", "Persetujuan " + party + " untuk " + name + " tidak berlaku pada " + date + "."));
            } else if ("Conditional".equals(status)) {
                out.add(new ItemCheck(itemId, name, "Conditional", party + " disetujui bersyarat untuk " + name + (has(notes) ? ": " + notes : "") + "."));
            } else {
                out.add(new ItemCheck(itemId, name, "Approved", null));
            }
        }
        return out;
    }

    /** GET /approved-suppliers/check?partyId&itemIds=a,b&date — untuk form PO. */
    @ErpTx(readOnly = true)
    public Map<String, Object> check(String partyId, List<String> itemIds, String date) {
        LocalDate d = optionalDate(date, "Tanggal");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (ItemCheck c : evaluate(partyId, itemIds, d == null ? ErpDates.businessToday() : d)) {
            rows.add(map("itemId", c.itemId(), "itemName", c.itemName(), "state", c.state(), "message", c.message()));
        }
        return map("mode", mode(), "items", rows);
    }

    /**
     * Pemeriksaan saat PO diajukan. Melempar 400 ({@link #BLOCK_CODE}) pada mode Block bila ada barang dari pemasok yang tidak
     * disetujui; selain itu mengembalikan kalimat peringatan (kosong bila aman / mode Off).
     */
    public List<String> checkPurchaseOrder(String purchaseOrderId) {
        String mode = mode();
        if ("Off".equals(mode)) {
            return List.of();
        }
        em.flush();
        List<Map<String, Object>> po = jdbc.queryForList("SELECT party_id, date FROM purchase_orders WHERE id = :id", map("id", purchaseOrderId));
        if (po.isEmpty() || po.get(0).get("party_id") == null) {
            return List.of();
        }
        List<String> items = jdbc.queryForList("SELECT inventory_item_id FROM purchase_order_items WHERE purchase_order_id = :id AND inventory_item_id IS NOT NULL",
                map("id", purchaseOrderId), String.class);
        Object rawDate = po.get(0).get("date");
        LocalDate date = rawDate instanceof java.sql.Timestamp ts ? ErpDates.businessDate(ts.toInstant())
                : rawDate instanceof Instant in ? ErpDates.businessDate(in) : ErpDates.businessToday();
        List<ItemCheck> checks = evaluate((String) po.get(0).get("party_id"), items, date);
        List<String> blocking = checks.stream().filter(ItemCheck::blocking).map(ItemCheck::message).toList();
        if ("Block".equals(mode) && !blocking.isEmpty()) {
            throw ErpException.business("PO tidak bisa diajukan: " + String.join(" ", blocking)
                    + " Tambahkan pemasok ini di menu Pemasok Disetujui, atau pilih pemasok lain.", BLOCK_CODE);
        }
        return checks.stream().filter(ItemCheck::warning).map(ItemCheck::message).toList();
    }
}
