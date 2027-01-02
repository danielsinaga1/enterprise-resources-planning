package id.neravoxa.erp.bonded;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.bonded.ErpKbMasterService.DocType;
import id.neravoxa.erp.bonded.ErpKbMasterService.Scope;
import id.neravoxa.erp.bonded.KbRequests.DocumentInput;
import id.neravoxa.erp.bonded.KbRequests.SourceRef;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static id.neravoxa.erp.bonded.KbSql.blankToNull;
import static id.neravoxa.erp.bonded.KbSql.day;
import static id.neravoxa.erp.bonded.KbSql.has;
import static id.neravoxa.erp.bonded.KbSql.iso;
import static id.neravoxa.erp.bonded.KbSql.map;
import static id.neravoxa.erp.bonded.KbSql.num;
import static id.neravoxa.erp.bonded.KbSql.utc;

/**
 * Dokumen pabean Kawasan Berikat (BC 2.3, BC 2.5, BC 2.7, BC 3.0, BC 4.0/4.1, BC 2.6.1/2.6.2, BA Pemusnahan).
 *
 * <pre>
 *   Tautan : satu dokumen pabean menaungi satu/lebih dokumen barang searah — STT (pemasukan), Surat Jalan
 *            (pengeluaran), atau gerakan stok manual In/Out. Satu dokumen barang hanya boleh di satu dokumen pabean aktif.
 *   Baris  : dihitung langsung dari gerakan stok dokumen tertaut (edit surat jalan otomatis tercermin; gerakan batal
 *            tidak ikut). Dokumen barang yang tertaut tidak bisa dibatalkan (ErpKbGuard).
 *   Nilai  : bila nilai pabean diisi, dibagi ke baris proporsional nilai persediaan (atau kuantitas bila nilai nol)
 *            dalam valuta dokumen; tanpa nilai pabean dipakai nilai persediaan (IDR).
 * </pre>
 */
@Slf4j
@Service
public class ErpKbDocumentService {

    static final String HEADER_COLUMNS = "d.id, d.direction, d.doc_type_id AS \"docTypeId\", t.code AS \"docTypeCode\", t.name AS \"docTypeName\", "
            + "d.aju_number AS \"ajuNumber\", d.registration_number AS \"registrationNumber\", " + day("d.registration_date")
            + " AS \"registrationDate\", d.party_id AS \"partyId\", COALESCE(p.name, d.party_name) AS \"partyName\", "
            + "d.party_name AS \"partyNameText\", d.country_code AS \"countryCode\", d.currency, d.exchange_rate AS \"exchangeRate\", "
            + "d.customs_value AS \"customsValue\", d.status, d.notes, d.cancel_reason AS \"cancelReason\", "
            + iso("d.cancelled_at") + " AS \"cancelledAt\", " + iso("d.created_at") + " AS \"createdAt\"";

    static final String HEADER_FROM = " FROM kb_documents d JOIN kb_document_types t ON t.id = d.doc_type_id "
            + "LEFT JOIN parties p ON p.id = d.party_id";

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpKbMasterService master;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpKbDocumentService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpKbMasterService master) {
        this.jdbc = jdbc;
        this.master = master;
    }

    // ───────────────────────────── daftar & detail ─────────────────────────────

    /** GET /bonded/documents → { data, total, page, limit }. */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String direction = ListQuery.str(query, "direction");
        if (direction != null) {
            KbRequests.requireDirection(direction);
            where.append(" AND d.direction = :dir");
            p.put("dir", direction);
        }
        String status = ListQuery.str(query, "status");
        if (status != null) {
            if (!KbSql.ACTIVE.equals(status) && !KbSql.CANCELLED.equals(status)) {
                throw ErpException.business("Status dokumen pabean tidak dikenal.");
            }
            where.append(" AND d.status = :status");
            p.put("status", status);
        }
        String docTypeId = ListQuery.str(query, "docTypeId");
        if (docTypeId != null) {
            where.append(" AND d.doc_type_id = :type");
            p.put("type", docTypeId);
        }
        String start = ListQuery.dateParam(query, "startDate", "Format tanggal harus YYYY-MM-DD.");
        if (start != null) {
            where.append(" AND d.registration_date >= CAST(:start AS date)");
            p.put("start", start);
        }
        String end = ListQuery.dateParam(query, "endDate", "Format tanggal harus YYYY-MM-DD.");
        if (end != null) {
            where.append(" AND d.registration_date <= CAST(:end AS date)");
            p.put("end", end);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (d.registration_number ILIKE :like OR d.aju_number ILIKE :like OR COALESCE(p.name, d.party_name) ILIKE :like "
                    + "OR EXISTS (SELECT 1 FROM kb_document_links l WHERE l.kb_document_id = d.id AND l.source_number ILIKE :like))");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + HEADER_FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + HEADER_COLUMNS + ", "
                + "(SELECT string_agg(l.source_number, ', ' ORDER BY l.source_number) FROM kb_document_links l WHERE l.kb_document_id = d.id) "
                + "AS \"sourceNumbers\"" + HEADER_FROM + where
                + " ORDER BY d.registration_date DESC, d.registration_number DESC LIMIT :limit OFFSET :offset", p);
        attachLines(rows);
        for (Map<String, Object> r : rows) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> lines = (List<Map<String, Object>>) r.remove("lines");
            r.put("lineCount", lines.size());
            r.put("valueIdr", Money.round2(lines.stream().map(l -> (BigDecimal) l.get("valueIdr")).reduce(BigDecimal.ZERO, BigDecimal::add)));
        }
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    private Map<String, Object> header(String id, boolean lock) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + HEADER_COLUMNS + HEADER_FROM + " WHERE d.id = :id"
                + (lock ? " FOR UPDATE OF d" : ""), map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Dokumen pabean tidak ditemukan.");
        }
        return rows.get(0);
    }

    /** GET /bonded/documents/:id — header, dokumen barang tertaut, dan baris barang. */
    @ErpTx(readOnly = true)
    public Map<String, Object> detail(String id) {
        Map<String, Object> d = header(id, false);
        d.put("sources", jdbc.queryForList("SELECT l.source_type AS \"sourceType\", l.source_id AS \"sourceId\", l.source_number AS \"sourceNumber\", "
                + "CASE l.source_type WHEN 'GoodsReceipt' THEN (SELECT g.status FROM goods_receipts g WHERE g.id = l.source_id) "
                + "WHEN 'DeliveryOrder' THEN (SELECT o.status FROM delivery_orders o WHERE o.id = l.source_id) "
                + "WHEN 'KbScrap' THEN (SELECT CASE WHEN e.status = 'Posted' THEN 'Submitted' ELSE e.status END FROM kb_scrap_entries e "
                + "WHERE e.id = l.source_id) "
                + "ELSE (SELECT CASE WHEN m.is_cancelled THEN 'Cancelled' ELSE 'Submitted' END FROM stock_movements m WHERE m.id = l.source_id) END "
                + "AS \"sourceStatus\" FROM kb_document_links l WHERE l.kb_document_id = :id ORDER BY l.source_number", map("id", id)));
        List<Map<String, Object>> one = new ArrayList<>(List.of(d));
        attachLines(one);
        return d;
    }

    /**
     * Tambah {@code lines} ke setiap header (butuh kolom id, currency, exchangeRate, customsValue). Nilai pabean dibagi
     * proporsional nilai persediaan baris (kuantitas bila semua nilainya nol); sisa pembulatan ke baris terakhir.
     */
    void attachLines(List<Map<String, Object>> headers) {
        if (headers.isEmpty()) {
            return;
        }
        Map<String, List<Map<String, Object>>> byDoc = new LinkedHashMap<>();
        for (Map<String, Object> h : headers) {
            byDoc.put((String) h.get("id"), new ArrayList<>());
        }
        for (Map<String, Object> r : jdbc.queryForList("SELECT x.kb_document_id AS \"docId\", x.source_type AS \"sourceType\", "
                + "x.source_id AS \"sourceId\", x.source_number AS \"sourceNumber\", x.movement_id AS \"movementId\", " + iso("x.date")
                + " AS \"date\", x.movement_type AS \"movementType\", x.item_id AS \"itemId\", i.code AS \"itemCode\", i.name AS \"itemName\", "
                + "i.unit, k.category AS \"kbCategory\", k.hs_code AS \"hsCode\", x.warehouse_id AS \"warehouseId\", w.name AS \"warehouseName\", "
                + "x.quantity, x.total_value AS \"inventoryValue\" FROM " + KbSql.LINES + " x JOIN inventory_items i ON i.id = x.item_id "
                + "LEFT JOIN kb_item_profiles k ON k.item_id = x.item_id LEFT JOIN warehouses w ON w.id = x.warehouse_id "
                + "WHERE x.kb_document_id IN (:ids) ORDER BY x.kb_document_id, x.date, x.source_number, i.code", map("ids", byDoc.keySet()))) {
            byDoc.get((String) r.remove("docId")).add(r);
        }
        for (Map<String, Object> h : headers) {
            List<Map<String, Object>> lines = byDoc.get((String) h.get("id"));
            allocate(lines, h.get("customsValue") == null ? null : num(h.get("customsValue")), (String) h.get("currency"),
                    num(h.get("exchangeRate")));
            h.put("lines", lines);
        }
    }

    static void allocate(List<Map<String, Object>> lines, BigDecimal customsValue, String currency, BigDecimal rate) {
        if (lines.isEmpty()) {
            return;
        }
        boolean customs = customsValue != null && customsValue.signum() > 0;
        BigDecimal sumValue = BigDecimal.ZERO;
        BigDecimal sumQty = BigDecimal.ZERO;
        for (Map<String, Object> l : lines) {
            sumValue = sumValue.add(num(l.get("inventoryValue")));
            sumQty = sumQty.add(num(l.get("quantity")));
        }
        boolean byValue = sumValue.signum() > 0;
        BigDecimal sumWeight = byValue ? sumValue : sumQty;
        BigDecimal allocated = BigDecimal.ZERO;
        for (int i = 0; i < lines.size(); i++) {
            Map<String, Object> l = lines.get(i);
            BigDecimal value;
            String cur;
            if (customs) {
                cur = has(currency) ? currency : "IDR";
                if (i == lines.size() - 1) {
                    value = customsValue.subtract(allocated);
                } else {
                    BigDecimal weight = byValue ? num(l.get("inventoryValue")) : num(l.get("quantity"));
                    value = sumWeight.signum() == 0 ? BigDecimal.ZERO
                            : Money.round2(customsValue.multiply(weight).divide(sumWeight, MathContext.DECIMAL64));
                    allocated = allocated.add(value);
                }
            } else {
                cur = "IDR";
                value = Money.round2(num(l.get("inventoryValue")));
            }
            l.put("currency", cur);
            l.put("value", Money.round2(value));
            l.put("valueIdr", "IDR".equals(cur) ? Money.round2(value) : Money.round2(value.multiply(rate)));
        }
    }

    // ───────────────────────────── kandidat ─────────────────────────────

    private static final String LINKED_ELSEWHERE = "EXISTS (SELECT 1 FROM kb_document_links l JOIN kb_documents kd ON kd.id = l.kb_document_id "
            + "WHERE l.source_type = :st AND l.source_id = %s AND kd.status = 'Active')";

    /** Tanggal awal kandidat & pemeriksaan: parameter → tanggal mulai pencatatan KB → 120 hari terakhir. */
    LocalDate since(String raw) {
        if (has(raw)) {
            return KbSql.date(raw, "Tanggal mulai");
        }
        List<String> start = jdbc.queryForList("SELECT " + day("start_date") + " FROM kb_settings WHERE id = 'default' AND start_date IS NOT NULL",
                map(), String.class);
        return start.isEmpty() || start.get(0) == null ? ErpDates.businessToday().minusDays(120) : LocalDate.parse(start.get(0));
    }

    /**
     * GET /bonded/documents/candidates?direction= — dokumen barang searah yang belum tercatat di dokumen pabean aktif
     * (sejak tanggal mulai pencatatan). {@code kbOnly=true} (bawaan) hanya yang memuat barang ber-kelompok KB.
     */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> candidates(Map<String, String> query) {
        String direction = ListQuery.str(query, "direction");
        KbRequests.requireDirection(direction);
        boolean kbOnly = !"false".equals(query.get("kbOnly"));
        Scope scope = master.scope();
        Map<String, Object> p = map("since", ErpDates.businessStartOfDay(since(query.get("since")).toString()).toString());
        String search = ListQuery.str(query, "search");
        String having = kbOnly ? " HAVING count(m.id) FILTER (WHERE k.item_id IS NOT NULL) > 0" : "";
        String summary = "CAST(count(m.id) AS int) AS \"lineCount\", CAST(count(m.id) FILTER (WHERE k.item_id IS NOT NULL) AS int) AS \"kbLineCount\", "
                + "COALESCE(SUM(m.quantity), 0) AS \"totalQty\", string_agg(DISTINCT i.name, ', ') AS \"items\"";
        List<Map<String, Object>> out = new ArrayList<>();
        if (KbSql.IN.equals(direction)) {
            Map<String, Object> q = new LinkedHashMap<>(p);
            q.put("st", KbSql.SRC_RECEIPT);
            String like = searchClause(search, "g.stt_number", "pp.name", q);
            out.addAll(jdbc.queryForList("SELECT 'GoodsReceipt' AS \"sourceType\", g.id AS \"sourceId\", g.stt_number AS \"number\", "
                    + iso("g.date") + " AS \"date\", g.party_id AS \"partyId\", pp.name AS \"partyName\", " + summary
                    + " FROM goods_receipts g JOIN parties pp ON pp.id = g.party_id JOIN stock_movements m ON m.reference_type = 'GoodsReceipt' "
                    + "AND m.reference_id = g.id AND m.is_cancelled = FALSE JOIN inventory_items i ON i.id = m.item_id "
                    + "LEFT JOIN kb_item_profiles k ON k.item_id = m.item_id WHERE g.status <> 'Cancelled' AND g.date >= " + utc("since")
                    + " AND " + scope.warehouse("m.warehouse_id") + " AND NOT " + String.format(LINKED_ELSEWHERE, "g.id") + like
                    + " GROUP BY g.id, g.stt_number, g.date, g.party_id, pp.name" + having + " ORDER BY g.date DESC LIMIT 300", q));
        } else {
            Map<String, Object> q = new LinkedHashMap<>(p);
            q.put("st", KbSql.SRC_DELIVERY);
            String like = searchClause(search, "o.do_number", "pp.name", q);
            out.addAll(jdbc.queryForList("SELECT 'DeliveryOrder' AS \"sourceType\", o.id AS \"sourceId\", o.do_number AS \"number\", "
                    + iso("o.date") + " AS \"date\", o.party_id AS \"partyId\", pp.name AS \"partyName\", " + summary
                    + " FROM delivery_orders o JOIN parties pp ON pp.id = o.party_id JOIN stock_movements m ON m.reference_type = 'DeliveryOrder' "
                    + "AND m.reference_id = o.id AND m.is_cancelled = FALSE JOIN inventory_items i ON i.id = m.item_id "
                    + "LEFT JOIN kb_item_profiles k ON k.item_id = m.item_id WHERE o.status <> 'Cancelled' AND o.date >= " + utc("since")
                    + " AND " + scope.warehouse("m.warehouse_id") + " AND NOT " + String.format(LINKED_ELSEWHERE, "o.id") + like
                    + " GROUP BY o.id, o.do_number, o.date, o.party_id, pp.name" + having + " ORDER BY o.date DESC LIMIT 300", q));
            Map<String, Object> sq = new LinkedHashMap<>(p);
            sq.put("st", KbSql.SRC_SCRAP);
            String scrapLike = searchClause(search, "e.entry_number", "i.name", sq);
            out.addAll(jdbc.queryForList("SELECT 'KbScrap' AS \"sourceType\", e.id AS \"sourceId\", e.entry_number AS \"number\", "
                    + iso("CAST(e.date AS timestamp)") + " AS \"date\", NULL AS \"partyId\", e.notes AS \"partyName\", " + summary
                    + " FROM kb_scrap_entries e JOIN stock_movements m ON m.reference_type = 'KbScrap' AND m.reference_id = e.id "
                    + "AND m.is_cancelled = FALSE JOIN inventory_items i ON i.id = m.item_id LEFT JOIN kb_item_profiles k ON k.item_id = m.item_id "
                    + "WHERE e.kind = 'Dispose' AND e.status = 'Posted' AND CAST(e.date AS timestamp) >= " + utc("since") + " AND "
                    + scope.warehouse("m.warehouse_id") + " AND NOT " + String.format(LINKED_ELSEWHERE, "e.id") + scrapLike
                    + " GROUP BY e.id, e.entry_number, e.date, e.notes" + having + " ORDER BY e.date DESC LIMIT 300", sq));
        }
        Map<String, Object> q = new LinkedHashMap<>(p);
        q.put("st", KbSql.SRC_MOVEMENT);
        q.put("mt", KbSql.IN.equals(direction) ? "In" : "Out");
        String like = searchClause(search, "m.movement_number", "i.name", q);
        out.addAll(jdbc.queryForList("SELECT 'StockMovement' AS \"sourceType\", m.id AS \"sourceId\", m.movement_number AS \"number\", "
                + iso("m.date") + " AS \"date\", NULL AS \"partyId\", m.notes AS \"partyName\", " + summary
                + " FROM stock_movements m JOIN inventory_items i ON i.id = m.item_id LEFT JOIN kb_item_profiles k ON k.item_id = m.item_id "
                + "WHERE m.is_cancelled = FALSE AND (m.reference_type IS NULL OR m.reference_type = 'Manual') AND m.movement_type = :mt "
                + "AND m.date >= " + utc("since") + " AND " + scope.warehouse("m.warehouse_id") + " AND NOT "
                + String.format(LINKED_ELSEWHERE, "m.id") + like + " GROUP BY m.id, m.movement_number, m.date, m.notes" + having
                + " ORDER BY m.date DESC LIMIT 300", q));
        return out;
    }

    private static String searchClause(String search, String numberCol, String nameCol, Map<String, Object> q) {
        if (search == null) {
            return "";
        }
        q.put("like", "%" + search + "%");
        return " AND (" + numberCol + " ILIKE :like OR " + nameCol + " ILIKE :like)";
    }

    // ───────────────────────────── simpan ─────────────────────────────

    private record Source(String type, String id, String number, String partyId) {
    }

    /** Validasi dokumen sumber: ada, aktif, searah, punya gerakan stok, dan belum tercatat di dokumen pabean aktif lain. */
    private Source resolve(SourceRef ref, String direction, String selfId) {
        String type = ref.sourceType();
        String id = ref.sourceId();
        String number;
        String partyId = null;
        String sourceDirection;
        switch (type) {
            case KbSql.SRC_RECEIPT -> {
                List<Map<String, Object>> r = jdbc.queryForList("SELECT stt_number, status, is_customer_owned, party_id FROM goods_receipts "
                        + "WHERE id = :id FOR UPDATE", map("id", id));
                if (r.isEmpty()) {
                    throw ErpException.business("STT tidak ditemukan.");
                }
                number = (String) r.get(0).get("stt_number");
                if ("Cancelled".equals(r.get(0).get("status"))) {
                    throw ErpException.business("STT " + number + " sudah dibatalkan.");
                }
                if (Boolean.TRUE.equals(r.get(0).get("is_customer_owned"))) {
                    throw ErpException.business("STT " + number + " adalah barang titipan pelanggan (tidak masuk persediaan perusahaan).");
                }
                partyId = (String) r.get(0).get("party_id");
                sourceDirection = KbSql.IN;
            }
            case KbSql.SRC_DELIVERY -> {
                List<Map<String, Object>> r = jdbc.queryForList("SELECT do_number, status, party_id FROM delivery_orders WHERE id = :id FOR UPDATE",
                        map("id", id));
                if (r.isEmpty()) {
                    throw ErpException.business("Surat jalan tidak ditemukan.");
                }
                number = (String) r.get(0).get("do_number");
                if ("Cancelled".equals(r.get(0).get("status"))) {
                    throw ErpException.business("Surat jalan " + number + " sudah dibatalkan.");
                }
                partyId = (String) r.get(0).get("party_id");
                sourceDirection = KbSql.OUT;
            }
            case KbSql.SRC_SCRAP -> {
                List<Map<String, Object>> r = jdbc.queryForList("SELECT entry_number, status, kind FROM kb_scrap_entries WHERE id = :id FOR UPDATE",
                        map("id", id));
                if (r.isEmpty()) {
                    throw ErpException.business("Dokumen scrap tidak ditemukan.");
                }
                number = (String) r.get(0).get("entry_number");
                if ("Cancelled".equals(r.get(0).get("status"))) {
                    throw ErpException.business("Dokumen scrap " + number + " sudah dibatalkan.");
                }
                if (!"Dispose".equals(r.get(0).get("kind"))) {
                    throw ErpException.business("Dokumen scrap " + number + " mencatat scrap yang timbul di dalam kawasan; yang dicatat di dokumen "
                            + "pabean adalah pemusnahan atau pengeluarannya.");
                }
                sourceDirection = KbSql.OUT;
            }
            default -> {
                List<Map<String, Object>> r = jdbc.queryForList("SELECT movement_number, movement_type, reference_type, is_cancelled "
                        + "FROM stock_movements WHERE id = :id FOR UPDATE", map("id", id));
                if (r.isEmpty()) {
                    throw ErpException.business("Gerakan stok tidak ditemukan.");
                }
                number = (String) r.get(0).get("movement_number");
                if (Boolean.TRUE.equals(r.get(0).get("is_cancelled"))) {
                    throw ErpException.business("Gerakan stok " + number + " sudah dibatalkan.");
                }
                String refType = (String) r.get(0).get("reference_type");
                if (refType != null && !"Manual".equals(refType)) {
                    throw ErpException.business("Gerakan stok " + number + " milik dokumen lain; tautkan dokumennya (STT/surat jalan) langsung.");
                }
                String mt = (String) r.get(0).get("movement_type");
                if (!"In".equals(mt) && !"Out".equals(mt)) {
                    throw ErpException.business("Gerakan stok " + number + " adalah penyesuaian; penyesuaian dilaporkan di kolom penyesuaian, "
                            + "bukan lewat dokumen pabean.");
                }
                sourceDirection = "In".equals(mt) ? KbSql.IN : KbSql.OUT;
            }
        }
        if (!direction.equals(sourceDirection)) {
            throw ErpException.business(KbSql.sourceLabel(type) + " " + number + " adalah "
                    + (KbSql.IN.equals(sourceDirection) ? "pemasukan" : "pengeluaran") + " barang; tidak cocok dengan arah dokumen pabean.");
        }
        if (!KbSql.SRC_MOVEMENT.equals(type)) {
            Integer moves = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM stock_movements WHERE reference_type = :t AND reference_id = :id "
                    + "AND is_cancelled = FALSE", map("t", type, "id", id), Integer.class);
            if (moves == null || moves == 0) {
                throw ErpException.business(KbSql.sourceLabel(type) + " " + number + " tidak memiliki gerakan stok.");
            }
        }
        List<Map<String, Object>> other = jdbc.queryForList("SELECT t.code, d.registration_number FROM kb_document_links l "
                + "JOIN kb_documents d ON d.id = l.kb_document_id JOIN kb_document_types t ON t.id = d.doc_type_id "
                + "WHERE l.source_type = :st AND l.source_id = :sid AND d.status = 'Active' AND d.id <> :self LIMIT 1",
                map("st", type, "sid", id, "self", selfId == null ? "" : selfId));
        if (!other.isEmpty()) {
            throw ErpException.business(KbSql.sourceLabel(type) + " " + number + " sudah tercatat di dokumen pabean "
                    + other.get(0).get("code") + " No. " + other.get(0).get("registration_number") + ".");
        }
        return new Source(type, id, number, partyId);
    }

    private Map<String, Object> params(DocumentInput b, String selfId, List<Source> out) {
        em.flush();
        DocType type = master.docType(b.docTypeId());
        if (!type.direction().equals(b.direction())) {
            throw ErpException.business("Jenis dokumen " + type.code() + " untuk "
                    + (KbSql.IN.equals(type.direction()) ? "pemasukan" : "pengeluaran") + " barang.");
        }
        if (!type.active() && selfId == null) {
            throw ErpException.business("Jenis dokumen " + type.code() + " nonaktif.");
        }
        Set<String> seen = new LinkedHashSet<>();
        for (SourceRef ref : b.sources()) {
            if (seen.add(ref.sourceType() + ":" + ref.sourceId())) {
                out.add(resolve(ref, b.direction(), selfId));
            }
        }
        String partyId = blankToNull(b.partyId());
        if (partyId != null) {
            Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM parties WHERE id = :id", map("id", partyId), Integer.class);
            if (n == null || n == 0) {
                throw ErpException.business("Mitra tidak ditemukan.");
            }
        } else if (!has(b.partyName())) {
            // Mitra otomatis dari dokumen barang bila semuanya satu mitra.
            Set<String> parties = new LinkedHashSet<>();
            out.forEach(s -> {
                if (s.partyId() != null) {
                    parties.add(s.partyId());
                }
            });
            partyId = parties.size() == 1 ? parties.iterator().next() : null;
        }
        LocalDate regDate = KbSql.date(b.registrationDate(), "Tanggal pendaftaran");
        String regNumber = b.registrationNumber().trim();
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM kb_documents WHERE doc_type_id = :t AND registration_number = :n "
                + "AND registration_date = CAST(:d AS date) AND status = 'Active' AND id <> :self",
                map("t", type.id(), "n", regNumber, "d", regDate.toString(), "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Dokumen " + type.code() + " No. " + regNumber + " tanggal " + regDate + " sudah dicatat.");
        }
        String currency = has(b.currency()) ? b.currency().trim().toUpperCase() : "IDR";
        BigDecimal rate = "IDR".equals(currency) ? BigDecimal.ONE : (b.exchangeRate() == null ? BigDecimal.ONE : b.exchangeRate());
        if (!"IDR".equals(currency) && b.exchangeRate() == null && b.customsValue() != null) {
            throw ErpException.business("Kurs (NDPBM) wajib diisi untuk valuta " + currency + ".");
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("dir", b.direction());
        p.put("type", type.id());
        p.put("aju", blankToNull(b.ajuNumber()));
        p.put("regNo", regNumber);
        p.put("regDate", regDate.toString());
        p.put("party", partyId);
        p.put("partyName", partyId == null ? blankToNull(b.partyName()) : null);
        p.put("country", has(b.countryCode()) ? b.countryCode().trim().toUpperCase() : null);
        p.put("currency", currency);
        p.put("rate", rate);
        p.put("value", b.customsValue() == null ? null : Money.round2(b.customsValue()));
        p.put("notes", blankToNull(b.notes()));
        return p;
    }

    private void writeLinks(String docId, List<Source> sources) {
        jdbc.update("DELETE FROM kb_document_links WHERE kb_document_id = :id", map("id", docId));
        for (Source s : sources) {
            jdbc.update("INSERT INTO kb_document_links (id, kb_document_id, source_type, source_id, source_number) VALUES (:id, :doc, :st, :sid, :num)",
                    map("id", UUID.randomUUID().toString(), "doc", docId, "st", s.type(), "sid", s.id(), "num", s.number()));
        }
    }

    /** POST /bonded/documents. */
    @ErpTx
    public Map<String, Object> create(DocumentInput b, String userId) {
        List<Source> sources = new ArrayList<>();
        Map<String, Object> p = params(b, null, sources);
        String id = UUID.randomUUID().toString();
        p.put("id", id);
        p.put("uid", userId);
        jdbc.update("INSERT INTO kb_documents (id, direction, doc_type_id, aju_number, registration_number, registration_date, party_id, "
                + "party_name, country_code, currency, exchange_rate, customs_value, status, notes, created_by_id, created_at, updated_at) "
                + "VALUES (:id, :dir, :type, :aju, :regNo, CAST(:regDate AS date), :party, :partyName, :country, :currency, :rate, :value, "
                + "'Active', :notes, :uid, " + KbSql.NOW_UTC + ", " + KbSql.NOW_UTC + ")", p);
        writeLinks(id, sources);
        log.info("Customs document recorded id={} dir={} regNo={} sources={}", id, b.direction(), p.get("regNo"), sources.size());
        return detail(id);
    }

    /** PUT /bonded/documents/:id — hanya dokumen aktif; tautan diganti seluruhnya. */
    @ErpTx
    public Map<String, Object> update(String id, DocumentInput b) {
        Map<String, Object> current = header(id, true);
        if (KbSql.CANCELLED.equals(current.get("status"))) {
            throw ErpException.business("Dokumen pabean sudah dibatalkan.");
        }
        if (!b.direction().equals(current.get("direction"))) {
            throw ErpException.business("Arah dokumen pabean tidak bisa diubah.");
        }
        List<Source> sources = new ArrayList<>();
        Map<String, Object> p = params(b, id, sources);
        p.put("id", id);
        jdbc.update("UPDATE kb_documents SET doc_type_id = :type, aju_number = :aju, registration_number = :regNo, "
                + "registration_date = CAST(:regDate AS date), party_id = :party, party_name = :partyName, country_code = :country, "
                + "currency = :currency, exchange_rate = :rate, customs_value = :value, notes = :notes, updated_at = " + KbSql.NOW_UTC
                + " WHERE id = :id", p);
        writeLinks(id, sources);
        return detail(id);
    }

    /** POST /bonded/documents/:id/cancel — tautan dilepas (dokumen barang boleh dibatalkan / ditautkan ulang). */
    @ErpTx
    public Map<String, Object> cancel(String id, String reason) {
        Map<String, Object> current = header(id, true);
        if (KbSql.CANCELLED.equals(current.get("status"))) {
            throw ErpException.business("Dokumen pabean sudah dibatalkan.");
        }
        jdbc.update("UPDATE kb_documents SET status = 'Cancelled', cancelled_at = " + KbSql.NOW_UTC + ", cancel_reason = :r, updated_at = "
                + KbSql.NOW_UTC + " WHERE id = :id", map("id", id, "r", blankToNull(reason)));
        log.info("Customs document cancelled id={} regNo={}", id, current.get("registrationNumber"));
        return detail(id);
    }
}
