package id.neravoxa.erp.quality;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.quality.QcSql.blankToNull;
import static id.neravoxa.erp.quality.QcSql.day;
import static id.neravoxa.erp.quality.QcSql.has;
import static id.neravoxa.erp.quality.QcSql.iso;
import static id.neravoxa.erp.quality.QcSql.map;
import static id.neravoxa.erp.quality.QcSql.num;
import static id.neravoxa.erp.quality.QcSql.qty;

/**
 * Laporan ketidaksesuaian (NCR) &amp; Material Review Board.
 *
 * <pre>
 *   Sumber    : pemeriksaan QC gagal/bersyarat (barang, gudang, jumlah ditolak, pemasok terisi otomatis), keluhan pelanggan,
 *               atau temuan internal.
 *   Alur      : Open → Review (rekomendasi anggota MRB, satu per orang) → Dispositioned (keputusan disposisi; NCR dari
 *               pemeriksaan menulis disposisi pemeriksaan itu sehingga tahanan QC lepas) → Closed (akar masalah + tindakan
 *               perbaikan wajib). Open/Review bisa dibatalkan dengan alasan.
 * </pre>
 */
@Slf4j
@Service
public class ErpNcrService {

    public static final List<String> DISPOSITIONS = List.of("UseAsIs", "Rework", "ReturnToSupplier", "Scrap");
    static final List<String> SEVERITIES = List.of("Minor", "Major", "Critical");
    static final List<String> STATUSES = List.of("Open", "Review", "Dispositioned", "Closed", "Cancelled");

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final ErpQcService qc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpNcrService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers, ErpQcService qc) {
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.qc = qc;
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

    private static final String SELECT = "SELECT n.id, n.ncr_number AS \"ncrNumber\", " + day("n.date") + " AS \"date\", n.source, "
            + "n.inspection_id AS \"inspectionId\", q.inspection_number AS \"inspectionNumber\", n.item_id AS \"itemId\", i.code AS \"itemCode\", "
            + "i.name AS \"itemName\", i.unit, n.warehouse_id AS \"warehouseId\", w.name AS \"warehouseName\", n.party_id AS \"partyId\", "
            + "p.name AS \"partyName\", n.quantity, n.defect, n.description, n.severity, n.status, n.disposition, n.disposition_note AS \"dispositionNote\", "
            + "du.full_name AS \"decidedByName\", " + iso("n.decided_at") + " AS \"decidedAt\", n.root_cause AS \"rootCause\", "
            + "n.corrective_action AS \"correctiveAction\", n.preventive_action AS \"preventiveAction\", n.action_owner AS \"actionOwner\", "
            + day("n.action_due") + " AS \"actionDue\", cu.full_name AS \"closedByName\", " + iso("n.closed_at") + " AS \"closedAt\", "
            + "n.cancel_reason AS \"cancelReason\", cr.full_name AS \"createdByName\", " + iso("n.created_at") + " AS \"createdAt\", "
            + "(SELECT CAST(count(*) AS int) FROM ncr_reviews r WHERE r.ncr_id = n.id) AS \"reviewCount\" "
            + "FROM ncr_reports n JOIN inventory_items i ON i.id = n.item_id LEFT JOIN warehouses w ON w.id = n.warehouse_id "
            + "LEFT JOIN parties p ON p.id = n.party_id LEFT JOIN qc_inspections q ON q.id = n.inspection_id LEFT JOIN users du ON du.id = n.decided_by_id "
            + "LEFT JOIN users cu ON cu.id = n.closed_by_id LEFT JOIN users cr ON cr.id = n.created_by_id";

    private static void shape(Map<String, Object> r) {
        r.put("quantity", qty(num(r.get("quantity"))));
        Object due = r.get("actionDue");
        String st = (String) r.get("status");
        r.put("isOverdue", due != null && !"Closed".equals(st) && !"Cancelled".equals(st)
                && LocalDate.parse((String) due).isBefore(ErpDates.businessToday()));
    }

    /** GET /quality-improvement/ncr (?status=open|..., severity, search, page, limit) + ringkasan. */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        em.flush();
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String status = ListQuery.str(query, "status");
        if ("open".equals(status)) {
            where.append(" AND n.status IN ('Open', 'Review', 'Dispositioned')");
        } else if (status != null) {
            where.append(" AND n.status = :st");
            p.put("st", status);
        }
        String severity = ListQuery.str(query, "severity");
        if (severity != null) {
            where.append(" AND n.severity = :sev");
            p.put("sev", severity);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (n.ncr_number ILIKE :like OR i.name ILIKE :like OR i.code ILIKE :like OR n.defect ILIKE :like OR p.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM ncr_reports n JOIN inventory_items i ON i.id = n.item_id "
                + "LEFT JOIN parties p ON p.id = n.party_id" + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList(SELECT + where + " ORDER BY n.date DESC, n.ncr_number DESC LIMIT :limit OFFSET :offset", p);
        rows.forEach(ErpNcrService::shape);
        Map<String, Object> result = ListQuery.result(rows, total == null ? 0 : total, paging);
        result.put("stats", jdbc.queryForMap("SELECT CAST(count(*) FILTER (WHERE status = 'Open') AS int) AS \"open\", "
                + "CAST(count(*) FILTER (WHERE status = 'Review') AS int) AS review, CAST(count(*) FILTER (WHERE status = 'Dispositioned') AS int) AS dispositioned, "
                + "CAST(count(*) FILTER (WHERE status IN ('Open', 'Review', 'Dispositioned') AND severity = 'Critical') AS int) AS critical, "
                + "CAST(count(*) FILTER (WHERE status IN ('Open', 'Review', 'Dispositioned') AND action_due < CAST(:today AS date)) AS int) AS overdue "
                + "FROM ncr_reports", map("today", ErpDates.businessToday().toString())));
        return result;
    }

    /** GET /quality-improvement/ncr/:id — NCR + rekomendasi MRB + rekap rekomendasi. */
    @ErpTx(readOnly = true)
    public Map<String, Object> detail(String id) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList(SELECT + " WHERE n.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("NCR tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        shape(r);
        List<Map<String, Object>> reviews = jdbc.queryForList("SELECT r.id, r.reviewer_id AS \"reviewerId\", u.full_name AS \"reviewerName\", r.recommendation, "
                + "r.comment, " + iso("r.created_at") + " AS \"createdAt\" FROM ncr_reviews r LEFT JOIN users u ON u.id = r.reviewer_id WHERE r.ncr_id = :id "
                + "ORDER BY r.created_at", map("id", id));
        Map<String, Integer> tally = new LinkedHashMap<>();
        DISPOSITIONS.forEach(d -> tally.put(d, 0));
        reviews.forEach(v -> tally.merge((String) v.get("recommendation"), 1, Integer::sum));
        r.put("reviews", reviews);
        r.put("tally", tally);
        return r;
    }

    /** GET /quality-improvement/ncr/candidates — pemeriksaan gagal/bersyarat dengan jumlah ditolak yang belum ditindaklanjuti. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> candidates() {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT q.id, q.inspection_number AS \"inspectionNumber\", q.stage, q.result, "
                + iso("q.inspected_at") + " AS \"inspectedAt\", i.name AS \"itemName\", i.unit, w.name AS \"warehouseName\", q.rejected_qty AS \"rejectedQty\", "
                + "q.notes FROM qc_inspections q JOIN inventory_items i ON i.id = q.item_id LEFT JOIN warehouses w ON w.id = q.warehouse_id "
                + "WHERE q.is_cancelled = FALSE AND q.result <> 'Passed' AND q.rejected_qty > 0 AND q.disposition IS NULL AND NOT EXISTS "
                + "(SELECT 1 FROM ncr_reports n WHERE n.inspection_id = q.id AND n.status <> 'Cancelled') ORDER BY q.inspected_at DESC LIMIT 200", map());
        rows.forEach(r -> r.put("rejectedQty", qty(num(r.get("rejectedQty")))));
        return rows;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record NcrInput(String date, String source, String inspectionId, String itemId, String warehouseId, String partyId, BigDecimal quantity,
                           String defect, String description, String severity) {
    }

    private void validateCommon(NcrInput b) {
        if (!has(b.defect())) {
            throw ErpException.business("Jenis cacat / ketidaksesuaian wajib diisi.");
        }
        String sev = has(b.severity()) ? b.severity() : "Major";
        if (!SEVERITIES.contains(sev)) {
            throw ErpException.business("Tingkat keparahan harus Minor, Major, atau Critical.");
        }
    }

    /** POST /quality-improvement/ncr — dari pemeriksaan (data terisi otomatis) atau manual (pelanggan/internal). */
    @ErpTx
    public Map<String, Object> create(JsonNode raw, String userId) {
        NcrInput b = bind(raw, NcrInput.class);
        validateCommon(b);
        LocalDate date = has(b.date()) ? QcSql.date(b.date(), "Tanggal") : ErpDates.businessToday();
        String source;
        String itemId;
        String warehouseId;
        String partyId;
        BigDecimal quantity = b.quantity();
        String inspectionId = blankToNull(b.inspectionId());
        if (inspectionId != null) {
            List<Map<String, Object>> q = jdbc.queryForList("SELECT q.item_id, q.warehouse_id, q.rejected_qty, q.result, q.is_cancelled, q.disposition, "
                    + "q.inspection_number, (SELECT g.party_id FROM stock_movements m JOIN goods_receipts g ON g.id = m.reference_id "
                    + "WHERE m.id = q.stock_movement_id AND m.reference_type = 'GoodsReceipt') AS party_id FROM qc_inspections q WHERE q.id = :id",
                    map("id", inspectionId));
            if (q.isEmpty()) {
                throw ErpException.notFound("Pemeriksaan QC tidak ditemukan.");
            }
            Map<String, Object> ins = q.get(0);
            if (Boolean.TRUE.equals(ins.get("is_cancelled")) || "Passed".equals(ins.get("result"))) {
                throw ErpException.business("NCR dari pemeriksaan hanya untuk hasil gagal/bersyarat yang tidak dibatalkan.");
            }
            if (ins.get("disposition") != null) {
                throw ErpException.business("Pemeriksaan " + ins.get("inspection_number") + " sudah punya tindak lanjut.");
            }
            List<String> dup = jdbc.queryForList("SELECT ncr_number FROM ncr_reports WHERE inspection_id = :id AND status <> 'Cancelled'",
                    map("id", inspectionId), String.class);
            if (!dup.isEmpty()) {
                throw ErpException.business("Pemeriksaan " + ins.get("inspection_number") + " sudah punya NCR " + dup.get(0) + ".");
            }
            source = "Inspection";
            itemId = (String) ins.get("item_id");
            warehouseId = (String) ins.get("warehouse_id");
            partyId = has(b.partyId()) ? b.partyId() : (String) ins.get("party_id");
            if (quantity == null) {
                quantity = num(ins.get("rejected_qty"));
            }
        } else {
            source = has(b.source()) ? b.source() : "Internal";
            if (!"Customer".equals(source) && !"Internal".equals(source)) {
                throw ErpException.business("Sumber NCR manual harus Keluhan pelanggan atau Temuan internal.");
            }
            itemId = b.itemId();
            if (!has(itemId)) {
                throw ErpException.business("Pilih barang.");
            }
            Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_items WHERE id = :id", map("id", itemId), Integer.class);
            if (n == null || n == 0) {
                throw ErpException.business("Barang tidak ditemukan.");
            }
            warehouseId = blankToNull(b.warehouseId());
            partyId = blankToNull(b.partyId());
        }
        if (quantity == null || quantity.signum() <= 0) {
            throw ErpException.business("Jumlah tidak sesuai harus lebih dari 0.");
        }
        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("NCR", ErpDates.utcStartOfDay(date), "ncr_reports", "ncr_number");
        jdbc.update("INSERT INTO ncr_reports (id, ncr_number, date, source, inspection_id, item_id, warehouse_id, party_id, quantity, defect, description, "
                + "severity, status, created_by_id, created_at, updated_at) VALUES (:id, :no, CAST(:d AS date), :src, :ins, :item, :wh, :party, :q, :defect, "
                + ":desc, :sev, 'Open', :u, " + QcSql.NOW_UTC + ", " + QcSql.NOW_UTC + ")",
                map("id", id, "no", number, "d", date.toString(), "src", source, "ins", inspectionId, "item", itemId, "wh", warehouseId, "party", partyId,
                        "q", quantity, "defect", b.defect().trim(), "desc", blankToNull(b.description()), "sev", has(b.severity()) ? b.severity() : "Major",
                        "u", userId));
        log.info("NCR {} dibuat sumber={} item={}", number, source, itemId);
        return detail(id);
    }

    private Map<String, Object> lock(String id, String action, String... allowed) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, ncr_number, status, source, inspection_id, root_cause, corrective_action "
                + "FROM ncr_reports WHERE id = :id FOR UPDATE", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("NCR tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        if (!List.of(allowed).contains(r.get("status"))) {
            throw ErpException.business("NCR " + r.get("ncr_number") + " berstatus " + r.get("status") + "; tidak bisa " + action + ".");
        }
        return r;
    }

    /** PUT /quality-improvement/ncr/:id — ubah uraian selama belum diputuskan. */
    @ErpTx
    public Map<String, Object> update(String id, JsonNode raw) {
        NcrInput b = bind(raw, NcrInput.class);
        validateCommon(b);
        lock(id, "diubah", "Open", "Review");
        if (b.quantity() == null || b.quantity().signum() <= 0) {
            throw ErpException.business("Jumlah tidak sesuai harus lebih dari 0.");
        }
        jdbc.update("UPDATE ncr_reports SET defect = :defect, description = :desc, severity = :sev, quantity = :q, party_id = COALESCE(:party, party_id), "
                + "updated_at = " + QcSql.NOW_UTC + " WHERE id = :id", map("id", id, "defect", b.defect().trim(), "desc", blankToNull(b.description()),
                "sev", has(b.severity()) ? b.severity() : "Major", "q", b.quantity(), "party", blankToNull(b.partyId())));
        return detail(id);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ReviewInput(String recommendation, String comment) {
    }

    /** POST /quality-improvement/ncr/:id/reviews — rekomendasi anggota MRB (mengganti rekomendasinya sendiri bila ada). */
    @ErpTx
    public Map<String, Object> review(String id, JsonNode raw, String userId) {
        ReviewInput b = bind(raw, ReviewInput.class);
        if (!DISPOSITIONS.contains(b.recommendation())) {
            throw ErpException.business("Pilih rekomendasi disposisi.");
        }
        lock(id, "ditinjau", "Open", "Review");
        jdbc.update("INSERT INTO ncr_reviews (id, ncr_id, reviewer_id, recommendation, comment, created_at) VALUES (:rid, :id, :u, :rec, :c, " + QcSql.NOW_UTC
                + ") ON CONFLICT (ncr_id, reviewer_id) DO UPDATE SET recommendation = EXCLUDED.recommendation, comment = EXCLUDED.comment, "
                + "created_at = EXCLUDED.created_at", map("rid", UUID.randomUUID().toString(), "id", id, "u", userId, "rec", b.recommendation(),
                "c", blankToNull(b.comment())));
        jdbc.update("UPDATE ncr_reports SET status = 'Review', updated_at = " + QcSql.NOW_UTC + " WHERE id = :id", map("id", id));
        return detail(id);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DecideInput(String disposition, String note) {
    }

    /** POST /quality-improvement/ncr/:id/decide — keputusan disposisi MRB; NCR dari pemeriksaan ikut menulis disposisi pemeriksaannya. */
    @ErpTx
    public Map<String, Object> decide(String id, JsonNode raw, String userId) {
        DecideInput b = bind(raw, DecideInput.class);
        if (!DISPOSITIONS.contains(b.disposition())) {
            throw ErpException.business("Pilih disposisi: pakai apa adanya, perbaiki, retur ke pemasok, atau buang.");
        }
        Map<String, Object> n = lock(id, "diputuskan", "Open", "Review");
        if ("UseAsIs".equals(b.disposition()) && !has(b.note())) {
            throw ErpException.business("Pakai apa adanya wajib disertai alasan/persetujuan penyimpangan.");
        }
        String inspectionId = (String) n.get("inspection_id");
        if (inspectionId != null) {
            String current = jdbc.queryForObject("SELECT disposition FROM qc_inspections WHERE id = :id", map("id", inspectionId), String.class);
            if (current == null) {
                qc.disposition(inspectionId, b.disposition(), "MRB " + n.get("ncr_number") + (has(b.note()) ? ": " + b.note().trim() : ""));
            } else if (!current.equals(b.disposition())) {
                throw ErpException.business("Pemeriksaan terkait sudah ditindaklanjuti dengan disposisi lain (" + current + ").");
            }
        }
        jdbc.update("UPDATE ncr_reports SET status = 'Dispositioned', disposition = :d, disposition_note = :n, decided_by_id = :u, decided_at = "
                + QcSql.NOW_UTC + ", updated_at = " + QcSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "d", b.disposition(), "n", blankToNull(b.note()), "u", userId));
        return detail(id);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ActionInput(String rootCause, String correctiveAction, String preventiveAction, String actionOwner, String actionDue) {
    }

    /** PUT /quality-improvement/ncr/:id/actions — akar masalah & tindakan perbaikan/pencegahan (CAPA). */
    @ErpTx
    public Map<String, Object> actions(String id, JsonNode raw) {
        ActionInput b = bind(raw, ActionInput.class);
        lock(id, "diubah tindakannya", "Open", "Review", "Dispositioned");
        jdbc.update("UPDATE ncr_reports SET root_cause = :rc, corrective_action = :ca, preventive_action = :pa, action_owner = :o, "
                + "action_due = CAST(:due AS date), updated_at = " + QcSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "rc", blankToNull(b.rootCause()), "ca", blankToNull(b.correctiveAction()), "pa", blankToNull(b.preventiveAction()),
                        "o", blankToNull(b.actionOwner()), "due", has(b.actionDue()) ? QcSql.date(b.actionDue(), "Batas tindakan").toString() : null));
        return detail(id);
    }

    /** POST /quality-improvement/ncr/:id/close — tutup setelah disposisi; akar masalah & tindakan perbaikan wajib. */
    @ErpTx
    public Map<String, Object> close(String id, String userId) {
        Map<String, Object> n = lock(id, "ditutup", "Dispositioned");
        if (!has((String) n.get("root_cause")) || !has((String) n.get("corrective_action"))) {
            throw ErpException.business("Isi akar masalah dan tindakan perbaikan sebelum menutup NCR.");
        }
        jdbc.update("UPDATE ncr_reports SET status = 'Closed', closed_by_id = :u, closed_at = " + QcSql.NOW_UTC + ", updated_at = " + QcSql.NOW_UTC
                + " WHERE id = :id", map("id", id, "u", userId));
        return detail(id);
    }

    /** POST /quality-improvement/ncr/:id/cancel {reason} — hanya sebelum diputuskan. */
    @ErpTx
    public Map<String, Object> cancel(String id, String reason) {
        if (!has(reason)) {
            throw ErpException.business("Alasan pembatalan wajib diisi.");
        }
        lock(id, "dibatalkan", "Open", "Review");
        jdbc.update("UPDATE ncr_reports SET status = 'Cancelled', cancel_reason = :r, updated_at = " + QcSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "r", reason.trim()));
        return detail(id);
    }
}
