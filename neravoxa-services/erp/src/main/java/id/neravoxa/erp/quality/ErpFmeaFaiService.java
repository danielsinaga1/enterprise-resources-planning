package id.neravoxa.erp.quality;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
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
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.quality.ErpNcrService.bind;
import static id.neravoxa.erp.quality.QcSql.blankToNull;
import static id.neravoxa.erp.quality.QcSql.day;
import static id.neravoxa.erp.quality.QcSql.has;
import static id.neravoxa.erp.quality.QcSql.iso;
import static id.neravoxa.erp.quality.QcSql.map;

/**
 * FMEA dan inspeksi artikel pertama (FAI).
 *
 * <pre>
 *   FMEA : baris = langkah/fungsi × mode kegagalan; RPN = keparahan × kejadian × deteksi (masing-masing 1–10). Baris dengan
 *          RPN ≥ ambang dokumen (atau keparahan ≥ 9) wajib punya tindakan; setelah tindakan dinilai ulang → RPN baru.
 *   FAI  : per barang (× pemasok) dengan alasan (barang baru, pemasok baru, perubahan desain/proses, kualifikasi ulang);
 *          karakteristik dengan batas min/maks dinilai otomatis dari hasil ukur, yang atribut diisi Lolos/Gagal manual.
 *          Disetujui hanya bila semua karakteristik Lolos; Ditolak wajib catatan; bisa dibuka lagi untuk uji ulang.
 * </pre>
 */
@Slf4j
@Service
public class ErpFmeaFaiService {

    static final List<String> FAI_REASONS = List.of("NewPart", "NewSupplier", "DesignChange", "ProcessChange", "Requalification");

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpFmeaFaiService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers) {
        this.jdbc = jdbc;
        this.numbers = numbers;
    }

    private static int intOf(Object v) {
        return v == null ? 0 : ((Number) v).intValue();
    }

    // ───────────────────────────── FMEA ─────────────────────────────

    private static final String RPN = "(r.severity * r.occurrence * r.detection)";
    private static final String NEW_RPN = "(r.new_severity * r.new_occurrence * r.new_detection)";
    private static final String FMEA_SELECT = "SELECT f.id, f.fmea_number AS \"fmeaNumber\", f.title, f.fmea_type AS \"fmeaType\", f.item_id AS \"itemId\", "
            + "i.name AS \"itemName\", f.process_name AS \"processName\", f.team, f.status, f.action_threshold AS \"actionThreshold\", "
            + iso("f.updated_at") + " AS \"updatedAt\", (SELECT CAST(count(*) AS int) FROM fmea_rows r WHERE r.fmea_id = f.id) AS \"rowCount\", "
            + "(SELECT MAX(COALESCE(" + NEW_RPN + ", " + RPN + ")) FROM fmea_rows r WHERE r.fmea_id = f.id) AS \"maxRpn\", "
            + "(SELECT CAST(count(*) AS int) FROM fmea_rows r WHERE r.fmea_id = f.id AND (COALESCE(" + NEW_RPN + ", " + RPN + ") >= f.action_threshold "
            + "OR COALESCE(r.new_severity, r.severity) >= 9)) AS \"highCount\", (SELECT CAST(count(*) AS int) FROM fmea_rows r WHERE r.fmea_id = f.id "
            + "AND r.action IS NOT NULL AND r.action_taken IS NULL) AS \"openActions\" FROM fmea_documents f LEFT JOIN inventory_items i ON i.id = f.item_id";

    /** GET /quality-improvement/fmea (?status, search) */
    @ErpTx(readOnly = true)
    public Map<String, Object> fmeaList(Map<String, String> query) {
        em.flush();
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String status = ListQuery.str(query, "status");
        if (status != null) {
            where.append(" AND f.status = :st");
            p.put("st", status);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (f.fmea_number ILIKE :like OR f.title ILIKE :like OR i.name ILIKE :like OR f.process_name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(FMEA_SELECT + where + " ORDER BY f.status = 'Archived', f.updated_at DESC LIMIT 500", p);
        return map("data", rows, "total", rows.size());
    }

    /** GET /quality-improvement/fmea/:id — dokumen + baris diurutkan RPN tertinggi. */
    @ErpTx(readOnly = true)
    public Map<String, Object> fmea(String id) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList(FMEA_SELECT + " WHERE f.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("FMEA tidak ditemukan.");
        }
        Map<String, Object> f = rows.get(0);
        int threshold = intOf(f.get("actionThreshold"));
        List<Map<String, Object>> lines = jdbc.queryForList("SELECT r.id, r.line_no AS \"lineNo\", r.step, r.failure_mode AS \"failureMode\", r.effect, r.cause, "
                + "r.controls, r.severity, r.occurrence, r.detection, " + RPN + " AS rpn, r.action, r.action_owner AS \"actionOwner\", "
                + day("r.action_due") + " AS \"actionDue\", r.action_taken AS \"actionTaken\", r.new_severity AS \"newSeverity\", "
                + "r.new_occurrence AS \"newOccurrence\", r.new_detection AS \"newDetection\", " + NEW_RPN + " AS \"newRpn\" FROM fmea_rows r "
                + "WHERE r.fmea_id = :id ORDER BY r.line_no", map("id", id));
        for (Map<String, Object> l : lines) {
            int current = l.get("newRpn") != null ? intOf(l.get("newRpn")) : intOf(l.get("rpn"));
            int sev = l.get("newSeverity") != null ? intOf(l.get("newSeverity")) : intOf(l.get("severity"));
            boolean high = current >= threshold || sev >= 9;
            l.put("isHigh", high);
            l.put("needsAction", high && l.get("action") == null);
        }
        f.put("rows", lines);
        return f;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FmeaRowInput(String step, String failureMode, String effect, String cause, String controls, Integer severity, Integer occurrence,
                               Integer detection, String action, String actionOwner, String actionDue, String actionTaken, Integer newSeverity,
                               Integer newOccurrence, Integer newDetection) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FmeaInput(String title, String fmeaType, String itemId, String processName, String team, String status, Integer actionThreshold,
                            List<FmeaRowInput> rows) {
    }

    private static void sod(Integer v, String label, int line) {
        if (v == null || v < 1 || v > 10) {
            throw ErpException.business("Baris " + line + ": " + label + " harus 1–10.");
        }
    }

    /** POST /quality-improvement/fmea, PUT /quality-improvement/fmea/:id — kepala dokumen + seluruh baris (diganti). */
    @ErpTx
    public Map<String, Object> saveFmea(String id, JsonNode raw, String userId) {
        FmeaInput b = bind(raw, FmeaInput.class);
        if (!has(b.title())) {
            throw ErpException.business("Judul FMEA wajib diisi.");
        }
        String type = has(b.fmeaType()) ? b.fmeaType() : "Process";
        if (!List.of("Process", "Design").contains(type)) {
            throw ErpException.business("Jenis FMEA harus Proses atau Desain.");
        }
        String status = has(b.status()) ? b.status() : "Draft";
        if (!List.of("Draft", "Active", "Archived").contains(status)) {
            throw ErpException.business("Status FMEA tidak dikenal.");
        }
        int threshold = b.actionThreshold() == null ? 100 : b.actionThreshold();
        if (threshold < 1 || threshold > 1000) {
            throw ErpException.business("Ambang RPN harus 1–1000.");
        }
        List<FmeaRowInput> rows = b.rows() == null ? List.of() : b.rows();
        if (rows.size() > 300) {
            throw ErpException.business("FMEA maksimal 300 baris.");
        }
        int n = 0;
        for (FmeaRowInput r : rows) {
            n++;
            if (!has(r.step()) || !has(r.failureMode())) {
                throw ErpException.business("Baris " + n + ": langkah/fungsi dan mode kegagalan wajib diisi.");
            }
            sod(r.severity(), "keparahan", n);
            sod(r.occurrence(), "kejadian", n);
            sod(r.detection(), "deteksi", n);
            boolean anyNew = r.newSeverity() != null || r.newOccurrence() != null || r.newDetection() != null;
            if (anyNew) {
                sod(r.newSeverity(), "keparahan setelah tindakan", n);
                sod(r.newOccurrence(), "kejadian setelah tindakan", n);
                sod(r.newDetection(), "deteksi setelah tindakan", n);
                if (!has(r.actionTaken())) {
                    throw ErpException.business("Baris " + n + ": isi tindakan yang dilakukan sebelum menilai ulang.");
                }
            }
            if ("Active".equals(status)) {
                int rpn = r.severity() * r.occurrence() * r.detection();
                if ((rpn >= threshold || r.severity() >= 9) && !has(r.action())) {
                    throw ErpException.business("Baris " + n + " (RPN " + rpn + ") wajib punya tindakan yang direkomendasikan sebelum FMEA diaktifkan.");
                }
            }
        }
        Map<String, Object> p = map("id", id, "title", b.title().trim(), "type", type, "item", blankToNull(b.itemId()), "proc", blankToNull(b.processName()),
                "team", blankToNull(b.team()), "st", status, "th", threshold, "u", userId);
        if (id == null) {
            id = UUID.randomUUID().toString();
            p.put("id", id);
            p.put("no", numbers.generateFor("FMEA", Instant.now(), "fmea_documents", "fmea_number"));
            jdbc.update("INSERT INTO fmea_documents (id, fmea_number, title, fmea_type, item_id, process_name, team, status, action_threshold, created_by_id, "
                    + "created_at, updated_at) VALUES (:id, :no, :title, :type, :item, :proc, :team, :st, :th, :u, " + QcSql.NOW_UTC + ", " + QcSql.NOW_UTC + ")", p);
        } else if (jdbc.update("UPDATE fmea_documents SET title = :title, fmea_type = :type, item_id = :item, process_name = :proc, team = :team, status = :st, "
                + "action_threshold = :th, updated_at = " + QcSql.NOW_UTC + " WHERE id = :id", p) == 0) {
            throw ErpException.notFound("FMEA tidak ditemukan.");
        }
        jdbc.update("DELETE FROM fmea_rows WHERE fmea_id = :id", map("id", id));
        n = 0;
        for (FmeaRowInput r : rows) {
            n++;
            jdbc.update("INSERT INTO fmea_rows (id, fmea_id, line_no, step, failure_mode, effect, cause, controls, severity, occurrence, detection, action, "
                    + "action_owner, action_due, action_taken, new_severity, new_occurrence, new_detection) VALUES (:rid, :id, :n, :step, :fm, :eff, :cause, "
                    + ":ctl, :s, :o, :d, :act, :own, CAST(:due AS date), :taken, :ns, :no2, :nd)",
                    map("rid", UUID.randomUUID().toString(), "id", id, "n", n, "step", r.step().trim(), "fm", r.failureMode().trim(), "eff", blankToNull(r.effect()),
                            "cause", blankToNull(r.cause()), "ctl", blankToNull(r.controls()), "s", r.severity(), "o", r.occurrence(), "d", r.detection(),
                            "act", blankToNull(r.action()), "own", blankToNull(r.actionOwner()),
                            "due", has(r.actionDue()) ? QcSql.date(r.actionDue(), "Baris " + n + ": batas tindakan").toString() : null,
                            "taken", blankToNull(r.actionTaken()), "ns", r.newSeverity(), "no2", r.newOccurrence(), "nd", r.newDetection()));
        }
        return fmea(id);
    }

    /** DELETE /quality-improvement/fmea/:id — hanya Draft. */
    @ErpTx
    public void deleteFmea(String id) {
        List<String> st = jdbc.queryForList("SELECT status FROM fmea_documents WHERE id = :id", map("id", id), String.class);
        if (st.isEmpty()) {
            throw ErpException.notFound("FMEA tidak ditemukan.");
        }
        if (!"Draft".equals(st.get(0))) {
            throw ErpException.business("Hanya FMEA Draft yang bisa dihapus; arsipkan saja.");
        }
        jdbc.update("DELETE FROM fmea_documents WHERE id = :id", map("id", id));
    }

    // ───────────────────────────── FAI ─────────────────────────────

    private static final String FAI_SELECT = "SELECT a.id, a.fai_number AS \"faiNumber\", " + day("a.date") + " AS \"date\", a.item_id AS \"itemId\", "
            + "i.code AS \"itemCode\", i.name AS \"itemName\", i.unit, a.party_id AS \"partyId\", p.name AS \"partyName\", a.reason, a.reference, a.status, "
            + "du.full_name AS \"decidedByName\", " + iso("a.decided_at") + " AS \"decidedAt\", a.decision_note AS \"decisionNote\", a.notes, "
            + "(SELECT CAST(count(*) AS int) FROM fai_characteristics c WHERE c.fai_id = a.id) AS \"charCount\", "
            + "(SELECT CAST(count(*) AS int) FROM fai_characteristics c WHERE c.fai_id = a.id AND c.result = 'Pass') AS \"passCount\", "
            + "(SELECT CAST(count(*) AS int) FROM fai_characteristics c WHERE c.fai_id = a.id AND c.result = 'Fail') AS \"failCount\" "
            + "FROM fai_reports a JOIN inventory_items i ON i.id = a.item_id LEFT JOIN parties p ON p.id = a.party_id LEFT JOIN users du ON du.id = a.decided_by_id";

    /** GET /quality-improvement/fai (?status, itemId, search) */
    @ErpTx(readOnly = true)
    public Map<String, Object> faiList(Map<String, String> query) {
        em.flush();
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String status = ListQuery.str(query, "status");
        if (status != null) {
            where.append(" AND a.status = :st");
            p.put("st", status);
        }
        String itemId = ListQuery.str(query, "itemId");
        if (itemId != null) {
            where.append(" AND a.item_id = :item");
            p.put("item", itemId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (a.fai_number ILIKE :like OR i.name ILIKE :like OR i.code ILIKE :like OR p.name ILIKE :like OR a.reference ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(FAI_SELECT + where + " ORDER BY a.date DESC, a.fai_number DESC LIMIT 500", p);
        return map("data", rows, "total", rows.size());
    }

    /** GET /quality-improvement/fai/:id */
    @ErpTx(readOnly = true)
    public Map<String, Object> fai(String id) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList(FAI_SELECT + " WHERE a.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("FAI tidak ditemukan.");
        }
        Map<String, Object> a = rows.get(0);
        a.put("characteristics", jdbc.queryForList("SELECT c.id, c.line_no AS \"lineNo\", c.characteristic, c.specification, c.min_value AS \"minValue\", "
                + "c.max_value AS \"maxValue\", c.unit, c.measured_value AS \"measuredValue\", c.measured_text AS \"measuredText\", c.result, c.notes "
                + "FROM fai_characteristics c WHERE c.fai_id = :id ORDER BY c.line_no", map("id", id)));
        return a;
    }

    /** GET /quality-improvement/fai/status?itemId&partyId — FAI terakhir untuk barang (× pemasok). */
    @ErpTx(readOnly = true)
    public Map<String, Object> faiStatus(String itemId, String partyId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT a.id, a.fai_number AS \"faiNumber\", a.status, " + iso("a.decided_at") + " AS \"decidedAt\" "
                + "FROM fai_reports a WHERE a.item_id = :i AND a.party_id IS NOT DISTINCT FROM :p ORDER BY a.date DESC, a.created_at DESC LIMIT 1",
                map("i", itemId, "p", blankToNull(partyId)));
        return rows.isEmpty() ? map("status", "None") : rows.get(0);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CharInput(String characteristic, String specification, BigDecimal minValue, BigDecimal maxValue, String unit, BigDecimal measuredValue,
                            String measuredText, String result, String notes) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FaiInput(String date, String itemId, String partyId, String reason, String reference, String notes, List<CharInput> characteristics) {
    }

    /** POST /quality-improvement/fai, PUT /quality-improvement/fai/:id — hanya Draft; hasil karakteristik ukur dinilai dari batasnya. */
    @ErpTx
    public Map<String, Object> saveFai(String id, JsonNode raw, String userId) {
        FaiInput b = bind(raw, FaiInput.class);
        if (id != null) {
            List<String> st = jdbc.queryForList("SELECT status FROM fai_reports WHERE id = :id FOR UPDATE", map("id", id), String.class);
            if (st.isEmpty()) {
                throw ErpException.notFound("FAI tidak ditemukan.");
            }
            if (!"Draft".equals(st.get(0))) {
                throw ErpException.business("FAI yang sudah diputuskan tidak bisa diubah; buka kembali dulu.");
            }
        }
        if (!has(b.itemId())) {
            throw ErpException.business("Pilih barang.");
        }
        Integer item = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM inventory_items WHERE id = :id", map("id", b.itemId()), Integer.class);
        if (item == null || item == 0) {
            throw ErpException.business("Barang tidak ditemukan.");
        }
        if (!FAI_REASONS.contains(b.reason())) {
            throw ErpException.business("Pilih alasan FAI.");
        }
        LocalDate date = has(b.date()) ? QcSql.date(b.date(), "Tanggal") : ErpDates.businessToday();
        List<CharInput> chars = b.characteristics() == null ? List.of() : b.characteristics();
        if (chars.size() > 200) {
            throw ErpException.business("FAI maksimal 200 karakteristik.");
        }
        int n = 0;
        for (CharInput c : chars) {
            n++;
            if (!has(c.characteristic())) {
                throw ErpException.business("Baris " + n + ": nama karakteristik wajib diisi.");
            }
            if (c.minValue() != null && c.maxValue() != null && c.minValue().compareTo(c.maxValue()) > 0) {
                throw ErpException.business("Baris " + n + ": batas minimum melebihi maksimum.");
            }
            if (has(c.result()) && !List.of("Pass", "Fail").contains(c.result())) {
                throw ErpException.business("Baris " + n + ": hasil harus Lolos atau Gagal.");
            }
        }
        Map<String, Object> p = map("id", id, "d", date.toString(), "item", b.itemId(), "party", blankToNull(b.partyId()), "reason", b.reason(),
                "ref", blankToNull(b.reference()), "notes", blankToNull(b.notes()), "u", userId);
        if (id == null) {
            id = UUID.randomUUID().toString();
            p.put("id", id);
            p.put("no", numbers.generateFor("FAI", ErpDates.utcStartOfDay(date), "fai_reports", "fai_number"));
            jdbc.update("INSERT INTO fai_reports (id, fai_number, date, item_id, party_id, reason, reference, notes, status, created_by_id, created_at, updated_at) "
                    + "VALUES (:id, :no, CAST(:d AS date), :item, :party, :reason, :ref, :notes, 'Draft', :u, " + QcSql.NOW_UTC + ", " + QcSql.NOW_UTC + ")", p);
        } else {
            jdbc.update("UPDATE fai_reports SET date = CAST(:d AS date), item_id = :item, party_id = :party, reason = :reason, reference = :ref, notes = :notes, "
                    + "updated_at = " + QcSql.NOW_UTC + " WHERE id = :id", p);
        }
        jdbc.update("DELETE FROM fai_characteristics WHERE fai_id = :id", map("id", id));
        n = 0;
        for (CharInput c : chars) {
            n++;
            String result = has(c.result()) ? c.result() : null;
            if (c.measuredValue() != null && (c.minValue() != null || c.maxValue() != null)) {
                boolean ok = (c.minValue() == null || c.measuredValue().compareTo(c.minValue()) >= 0)
                        && (c.maxValue() == null || c.measuredValue().compareTo(c.maxValue()) <= 0);
                result = ok ? "Pass" : "Fail";
            }
            jdbc.update("INSERT INTO fai_characteristics (id, fai_id, line_no, characteristic, specification, min_value, max_value, unit, measured_value, "
                    + "measured_text, result, notes) VALUES (:cid, :id, :n, :ch, :spec, :min, :max, :unit, :mv, :mt, :res, :notes)",
                    map("cid", UUID.randomUUID().toString(), "id", id, "n", n, "ch", c.characteristic().trim(), "spec", blankToNull(c.specification()),
                            "min", c.minValue(), "max", c.maxValue(), "unit", blankToNull(c.unit()), "mv", c.measuredValue(), "mt", blankToNull(c.measuredText()),
                            "res", result, "notes", blankToNull(c.notes())));
        }
        return fai(id);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FaiDecision(String decision, String note) {
    }

    /** POST /quality-improvement/fai/:id/decide {decision: Approved|Rejected, note} */
    @ErpTx
    public Map<String, Object> decideFai(String id, JsonNode raw, String userId) {
        FaiDecision b = bind(raw, FaiDecision.class);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT fai_number, status FROM fai_reports WHERE id = :id FOR UPDATE", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("FAI tidak ditemukan.");
        }
        if (!"Draft".equals(rows.get(0).get("status"))) {
            throw ErpException.business("FAI " + rows.get(0).get("fai_number") + " sudah diputuskan.");
        }
        Map<String, Object> f = fai(id);
        if ("Approved".equals(b.decision())) {
            if (intOf(f.get("charCount")) == 0) {
                throw ErpException.business("Tambahkan minimal satu karakteristik sebelum menyetujui FAI.");
            }
            if (intOf(f.get("passCount")) != intOf(f.get("charCount"))) {
                throw ErpException.business("Semua karakteristik harus Lolos untuk menyetujui FAI (" + f.get("failCount") + " gagal, "
                        + (intOf(f.get("charCount")) - intOf(f.get("passCount")) - intOf(f.get("failCount"))) + " belum diukur).");
            }
        } else if ("Rejected".equals(b.decision())) {
            if (!has(b.note())) {
                throw ErpException.business("Alasan penolakan wajib diisi.");
            }
        } else {
            throw ErpException.business("Keputusan harus Disetujui atau Ditolak.");
        }
        jdbc.update("UPDATE fai_reports SET status = :st, decided_by_id = :u, decided_at = " + QcSql.NOW_UTC + ", decision_note = :n, updated_at = "
                + QcSql.NOW_UTC + " WHERE id = :id", map("id", id, "st", b.decision(), "u", userId, "n", blankToNull(b.note())));
        return fai(id);
    }

    /** POST /quality-improvement/fai/:id/reopen — kembali Draft untuk uji ulang. */
    @ErpTx
    public Map<String, Object> reopenFai(String id) {
        if (jdbc.update("UPDATE fai_reports SET status = 'Draft', decided_by_id = NULL, decided_at = NULL, updated_at = " + QcSql.NOW_UTC
                + " WHERE id = :id AND status <> 'Draft'", map("id", id)) == 0) {
            throw ErpException.business("FAI tidak ditemukan atau masih Draft.");
        }
        return fai(id);
    }
}
