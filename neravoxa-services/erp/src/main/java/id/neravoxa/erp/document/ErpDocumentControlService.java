package id.neravoxa.erp.document;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.core.notification.ErpNotificationService;
import id.neravoxa.erp.core.notification.ErpNotificationService.Notice;
import id.neravoxa.erp.core.security.ErpPermissionService;
import id.neravoxa.erp.core.storage.ErpFileStorage;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Dokumen terkendali & revisinya (31_document_control.sql).
 *
 * <pre>
 *   Dokumen   : nomor (otomatis DOK-YYYYMM-NNNN atau kode sendiri), jenis, pemilik, bagian, skema revisi (huruf/angka),
 *               interval tinjauan berkala. Dibuat bersama revisi pertama (Draft).
 *   Revisi    : Draft (berkas & ringkasan perubahan bisa diubah) → ajukan ke pemeriksa (≥1, bukan pengaju) → InReview →
 *               semua setuju → Approved → rilis (kapabilitas document.release) → Released; rilis sebelumnya Superseded.
 *               Satu penolakan (catatan wajib) mengembalikan Draft; pengaju/pemilik bisa menarik review.
 *               Hanya satu revisi terbuka per dokumen; revisi baru dibuat dari dokumen yang sudah punya rilis.
 *   Usang     : kapabilitas; alasan wajib; revisi rilis → Obsolete. Ditolak bila masih ada revisi terbuka.
 *   Tinjauan  : jatuh tempo = tanggal berlaku rilis + interval; "tinjau tanpa perubahan" memajukan jatuh tempo.
 * </pre>
 */
@Service
public class ErpDocumentControlService {

    public static final String RELEASE_CAP = "document.release";
    static final List<String> CLASSES = List.of("SOP", "WorkInstruction", "Drawing", "Specification", "Form", "Policy", "Other");
    static final List<String> FILTERS = List.of("Released", "Unreleased", "Draft", "InReview", "Approved", "ReviewDue", "Obsolete", "AwaitingMe");
    static final long MAX_FILE_BYTES = 20L * 1024 * 1024;
    private static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";

    /** Jenis objek yang bisa ditautkan: tabel, kolom kode, kolom nama. */
    static final Map<String, String[]> LINK_TYPES = Map.of(
            "InventoryItem", new String[]{"inventory_items", "code", "name"},
            "GaAsset", new String[]{"ga_assets", "code", "name"},
            "Project", new String[]{"projects", "project_number", "name"},
            "PurchaseContract", new String[]{"purchase_contracts", "contract_number", "title"},
            "Party", new String[]{"parties", "NULL", "name"});

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final ErpFileStorage storage;
    private final ErpNotificationService notifications;
    private final ErpPermissionService permissions;

    public ErpDocumentControlService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers,
                                     ErpFileStorage storage, ErpNotificationService notifications, ErpPermissionService permissions) {
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.storage = storage;
        this.notifications = notifications;
        this.permissions = permissions;
    }

    // ───────────────────────────── helper ─────────────────────────────

    private static Map<String, Object> p(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static String day(String c) {
        return "to_char(" + c + ", 'YYYY-MM-DD')";
    }

    private static String iso(String c) {
        return "to_char(" + c + ", 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"')";
    }

    private static String text(JsonNode n, String field, int max, String label) {
        JsonNode v = n == null ? null : n.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        if (!v.isTextual()) {
            throw ErpException.business(label + " harus berupa teks.");
        }
        String s = v.asText().trim();
        if (s.isEmpty()) {
            return null;
        }
        if (s.length() > max) {
            throw ErpException.business(label + " maksimal " + max + " karakter.");
        }
        return s;
    }

    private static LocalDate date(JsonNode n, String field, String label) {
        String raw = text(n, field, 40, label);
        if (raw == null) {
            return null;
        }
        try {
            return LocalDate.parse(raw.substring(0, Math.min(10, raw.length())));
        } catch (DateTimeParseException e) {
            throw ErpException.business(label + ": format tanggal harus YYYY-MM-DD.");
        }
    }

    private static LocalDate today() {
        return ErpDates.businessToday();
    }

    /** Label revisi ke-{@code seq} (mulai 1): huruf A, B, … Z, AA, AB…; angka 0, 1, 2… */
    static String revisionLabel(String scheme, int seq) {
        if ("Number".equals(scheme)) {
            return String.valueOf(seq - 1);
        }
        StringBuilder sb = new StringBuilder();
        int n = seq;
        while (n > 0) {
            n--;
            sb.insert(0, (char) ('A' + n % 26));
            n /= 26;
        }
        return sb.toString();
    }

    private String userName(Object id) {
        if (id == null) {
            return null;
        }
        List<String> r = jdbc.queryForList("SELECT coalesce(full_name, username) FROM users WHERE id = :id", p("id", id), String.class);
        return r.isEmpty() ? null : r.get(0);
    }

    private Map<String, Object> lockDoc(String id) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT id, doc_number, title, status, owner_user_id, revision_scheme, review_interval_months, "
                + "released_revision_id FROM controlled_documents WHERE id = :id FOR UPDATE", p("id", id));
        if (r.isEmpty()) {
            throw ErpException.notFound("Dokumen tidak ditemukan.");
        }
        return r.get(0);
    }

    private Map<String, Object> lockRevision(String docId, String revId) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT id, seq, revision, status, change_summary, review_round, submitted_by_id, created_by_id, "
                + day("effective_date") + " AS effective_date FROM document_revisions WHERE id = :id AND document_id = :d FOR UPDATE",
                p("id", revId, "d", docId));
        if (r.isEmpty()) {
            throw ErpException.notFound("Revisi tidak ditemukan.");
        }
        return r.get(0);
    }

    /** Metadata notifikasi (tautan boleh null bila alamat aplikasi tidak diatur). */
    private Map<String, Object> meta(String docId, String revId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("documentId", docId);
        m.put("revisionId", revId);
        m.put("link", notifications.appLink("/documents?document=" + docId));
        return m;
    }

    private static void assertActive(Map<String, Object> doc) {
        if ("Obsolete".equals(doc.get("status"))) {
            throw ErpException.business("Dokumen sudah usang dan tidak bisa diubah.");
        }
    }

    private static void assertDraft(Map<String, Object> rev) {
        if (!"Draft".equals(rev.get("status"))) {
            throw ErpException.business("Hanya revisi Draft yang bisa diubah.");
        }
    }

    // ───────────────────────────── daftar & detail ─────────────────────────────

    private static final String ROW = "SELECT d.id, d.doc_number, d.title, d.doc_class, d.department, d.status, d.owner_user_id, "
            + "coalesce(o.full_name, o.username) AS owner_name, " + day("d.next_review_date") + " AS next_review_date, "
            + "rr.revision AS released_revision, " + day("rr.effective_date") + " AS released_effective, " + iso("rr.released_at") + " AS released_at, "
            + "orv.id AS open_revision_id, orv.revision AS open_revision, orv.status AS open_status, "
            + "(SELECT count(*) FROM document_links l WHERE l.document_id = d.id) AS link_count, "
            + "EXISTS (SELECT 1 FROM document_revision_reviews rv WHERE rv.revision_id = orv.id AND rv.round = orv.review_round "
            + "AND rv.reviewer_user_id = :me AND rv.decision = 'Pending' AND orv.status = 'InReview') AS awaiting_me "
            + "FROM controlled_documents d LEFT JOIN users o ON o.id = d.owner_user_id "
            + "LEFT JOIN document_revisions rr ON rr.id = d.released_revision_id "
            + "LEFT JOIN document_revisions orv ON orv.document_id = d.id AND orv.status IN ('Draft', 'InReview', 'Approved')";

    private static Map<String, Object> row(Map<String, Object> r, LocalDate today) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("docNumber", r.get("doc_number"));
        m.put("title", r.get("title"));
        m.put("docClass", r.get("doc_class"));
        m.put("department", r.get("department"));
        m.put("status", r.get("status"));
        m.put("ownerUserId", r.get("owner_user_id"));
        m.put("ownerName", r.get("owner_name"));
        m.put("releasedRevision", r.get("released_revision"));
        m.put("releasedEffectiveDate", r.get("released_effective"));
        m.put("releasedAt", r.get("released_at"));
        m.put("openRevisionId", r.get("open_revision_id"));
        m.put("openRevision", r.get("open_revision"));
        m.put("openStatus", r.get("open_status"));
        m.put("nextReviewDate", r.get("next_review_date"));
        m.put("reviewDue", "Active".equals(r.get("status")) && r.get("next_review_date") != null
                && !LocalDate.parse((String) r.get("next_review_date")).isAfter(today));
        m.put("linkCount", ((Number) r.get("link_count")).intValue());
        m.put("awaitingMe", Boolean.TRUE.equals(r.get("awaiting_me")));
        return m;
    }

    /**
     * GET /documents — status (Released|Unreleased|Draft|InReview|Approved|ReviewDue|Obsolete|AwaitingMe), docClass,
     * ownerUserId, search, page, limit → {@code { data, total, page, limit, summary }}.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query, String me) {
        LocalDate today = today();
        ListQuery.Paging paging = ListQuery.paging(query, 25, 200);
        List<String> where = new ArrayList<>();
        Map<String, Object> params = new HashMap<>(p("me", me, "today", today.toString()));
        String status = ListQuery.str(query, "status");
        if (status != null) {
            if (!FILTERS.contains(status)) {
                throw ErpException.business("Status dokumen tidak dikenal.");
            }
            where.add(switch (status) {
                case "Released" -> "d.status = 'Active' AND d.released_revision_id IS NOT NULL";
                case "Unreleased" -> "d.status = 'Active' AND d.released_revision_id IS NULL";
                case "Draft", "InReview", "Approved" -> "orv.status = '" + status + "'";
                case "ReviewDue" -> "d.status = 'Active' AND d.next_review_date <= CAST(:today AS date)";
                case "Obsolete" -> "d.status = 'Obsolete'";
                default -> "EXISTS (SELECT 1 FROM document_revision_reviews rv WHERE rv.revision_id = orv.id AND rv.round = orv.review_round "
                        + "AND rv.reviewer_user_id = :me AND rv.decision = 'Pending' AND orv.status = 'InReview')";
            });
        }
        String cls = ListQuery.str(query, "docClass");
        if (cls != null) {
            if (!CLASSES.contains(cls)) {
                throw ErpException.business("Jenis dokumen tidak dikenal.");
            }
            where.add("d.doc_class = :cls");
            params.put("cls", cls);
        }
        String owner = ListQuery.str(query, "ownerUserId");
        if (owner != null) {
            where.add("d.owner_user_id = :owner");
            params.put("owner", owner);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.add("(lower(d.doc_number) LIKE :q OR lower(d.title) LIKE :q OR lower(coalesce(d.department, '')) LIKE :q)");
            params.put("q", "%" + search.toLowerCase(Locale.ROOT) + "%");
        }
        String filtered = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
        String base = ROW + filtered;
        long total = jdbc.queryForObject("SELECT count(*) FROM (" + base + ") x", params, Long.class);
        params.put("limit", paging.limit());
        params.put("offset", paging.skip());
        List<Map<String, Object>> data = jdbc.queryForList(base + " ORDER BY CASE WHEN d.status = 'Obsolete' THEN 1 ELSE 0 END, d.doc_number "
                + "LIMIT :limit OFFSET :offset", params).stream().map(r -> row(r, today)).toList();
        Map<String, Object> s = jdbc.queryForMap("SELECT "
                + "count(*) FILTER (WHERE d.status = 'Active' AND d.released_revision_id IS NOT NULL) AS released, "
                + "count(*) FILTER (WHERE orv.status = 'Draft') AS draft, "
                + "count(*) FILTER (WHERE orv.status = 'InReview') AS in_review, "
                + "count(*) FILTER (WHERE orv.status = 'Approved') AS approved, "
                + "count(*) FILTER (WHERE d.status = 'Active' AND d.next_review_date <= CAST(:today AS date)) AS review_due, "
                + "count(*) FILTER (WHERE EXISTS (SELECT 1 FROM document_revision_reviews rv WHERE rv.revision_id = orv.id AND rv.round = orv.review_round "
                + "AND rv.reviewer_user_id = :me AND rv.decision = 'Pending' AND orv.status = 'InReview')) AS awaiting_me "
                + "FROM controlled_documents d LEFT JOIN document_revisions orv ON orv.document_id = d.id AND orv.status IN ('Draft', 'InReview', 'Approved')",
                p("me", me, "today", today.toString()));
        Map<String, Object> summary = new LinkedHashMap<>();
        for (String[] k : new String[][]{{"released", "released"}, {"draft", "draft"}, {"inReview", "in_review"}, {"approved", "approved"},
                {"reviewDue", "review_due"}, {"awaitingMe", "awaiting_me"}}) {
            summary.put(k[0], ((Number) s.get(k[1])).intValue());
        }
        Map<String, Object> out = new LinkedHashMap<>(ListQuery.result(data, total, paging));
        out.put("summary", summary);
        return out;
    }

    /** GET /documents/{id} — header, revisi (terbaru dulu) dengan berkas & pemeriksa, objek terkait. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id, String me) {
        LocalDate today = today();
        List<Map<String, Object>> rows = jdbc.queryForList(ROW + " WHERE d.id = :id", p("id", id, "me", me, "today", today.toString()));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Dokumen tidak ditemukan.");
        }
        Map<String, Object> out = row(rows.get(0), today);
        Map<String, Object> h = jdbc.queryForMap("SELECT description, revision_scheme, review_interval_months, obsolete_reason, created_by_id, "
                + "obsoleted_by_id, last_reviewed_by_id, " + iso("obsoleted_at") + " AS obsoleted_at, " + iso("created_at") + " AS created_at, "
                + iso("last_reviewed_at") + " AS last_reviewed_at FROM controlled_documents WHERE id = :id", p("id", id));
        out.put("description", h.get("description"));
        out.put("revisionScheme", h.get("revision_scheme"));
        out.put("reviewIntervalMonths", h.get("review_interval_months"));
        out.put("createdByName", userName(h.get("created_by_id")));
        out.put("createdAt", h.get("created_at"));
        out.put("obsoletedAt", h.get("obsoleted_at"));
        out.put("obsoletedByName", userName(h.get("obsoleted_by_id")));
        out.put("obsoleteReason", h.get("obsolete_reason"));
        out.put("lastReviewedAt", h.get("last_reviewed_at"));
        out.put("lastReviewedByName", userName(h.get("last_reviewed_by_id")));

        List<Map<String, Object>> revisions = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT r.id, r.seq, r.revision, r.status, r.change_summary, r.review_round, "
                + day("r.effective_date") + " AS effective_date, " + iso("r.submitted_at") + " AS submitted_at, r.submitted_by_id, "
                + iso("r.approved_at") + " AS approved_at, " + iso("r.released_at") + " AS released_at, r.released_by_id, "
                + iso("r.superseded_at") + " AS superseded_at, r.created_by_id, " + iso("r.created_at") + " AS created_at "
                + "FROM document_revisions r WHERE r.document_id = :id ORDER BY r.seq DESC", p("id", id))) {
            Map<String, Object> m = new LinkedHashMap<>();
            String rid = (String) r.get("id");
            m.put("id", rid);
            m.put("seq", r.get("seq"));
            m.put("revision", r.get("revision"));
            m.put("status", r.get("status"));
            m.put("changeSummary", r.get("change_summary"));
            m.put("reviewRound", r.get("review_round"));
            m.put("effectiveDate", r.get("effective_date"));
            m.put("submittedAt", r.get("submitted_at"));
            m.put("submittedById", r.get("submitted_by_id"));
            m.put("submittedByName", userName(r.get("submitted_by_id")));
            m.put("approvedAt", r.get("approved_at"));
            m.put("releasedAt", r.get("released_at"));
            m.put("releasedByName", userName(r.get("released_by_id")));
            m.put("supersededAt", r.get("superseded_at"));
            m.put("createdById", r.get("created_by_id"));
            m.put("createdByName", userName(r.get("created_by_id")));
            m.put("createdAt", r.get("created_at"));
            m.put("files", jdbc.queryForList("SELECT f.id, f.file_name AS \"fileName\", f.file_size AS \"fileSize\", f.mime_type AS \"mimeType\", "
                    + iso("f.uploaded_at") + " AS \"uploadedAt\", coalesce(u.full_name, u.username) AS \"uploadedByName\" FROM document_revision_files f "
                    + "LEFT JOIN users u ON u.id = f.uploaded_by_id WHERE f.revision_id = :r ORDER BY f.uploaded_at", p("r", rid)));
            m.put("reviews", jdbc.queryForList("SELECT v.id, v.round, v.reviewer_user_id AS \"reviewerUserId\", coalesce(u.full_name, u.username) AS "
                    + "\"reviewerName\", v.decision, v.note, " + iso("v.decided_at") + " AS \"decidedAt\" FROM document_revision_reviews v "
                    + "JOIN users u ON u.id = v.reviewer_user_id WHERE v.revision_id = :r ORDER BY v.round DESC, \"reviewerName\"", p("r", rid)));
            revisions.add(m);
        }
        out.put("revisions", revisions);
        out.put("links", links(id));
        return out;
    }

    private List<Map<String, Object>> links(String docId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> l : jdbc.queryForList("SELECT id, object_type, object_id, notes FROM document_links WHERE document_id = :d "
                + "ORDER BY object_type, created_at", p("d", docId))) {
            String[] t = LINK_TYPES.get((String) l.get("object_type"));
            List<Map<String, Object>> obj = jdbc.queryForList("SELECT " + t[1] + " AS code, " + t[2] + " AS name FROM " + t[0] + " WHERE id = :id",
                    p("id", l.get("object_id")));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", l.get("id"));
            m.put("objectType", l.get("object_type"));
            m.put("objectId", l.get("object_id"));
            m.put("objectCode", obj.isEmpty() ? null : obj.get(0).get("code"));
            m.put("objectName", obj.isEmpty() ? null : obj.get(0).get("name"));
            m.put("notes", l.get("notes"));
            out.add(m);
        }
        return out;
    }

    // ───────────────────────────── dokumen ─────────────────────────────

    private record Header(String title, String docClass, String ownerUserId, String department, String description, Integer reviewIntervalMonths) {
    }

    private Header header(JsonNode b) {
        if (b == null || !b.isObject()) {
            throw ErpException.business("Data dokumen tidak valid.");
        }
        String title = text(b, "title", 200, "Judul");
        if (title == null) {
            throw ErpException.business("Judul dokumen wajib diisi.");
        }
        String cls = text(b, "docClass", 30, "Jenis dokumen");
        if (cls == null) {
            cls = "Other";
        }
        if (!CLASSES.contains(cls)) {
            throw ErpException.business("Jenis dokumen tidak dikenal.");
        }
        String owner = text(b, "ownerUserId", 64, "Pemilik");
        if (owner != null) {
            Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM users WHERE id = :id", p("id", owner), Integer.class);
            if (n == null || n == 0) {
                throw ErpException.business("Pemilik dokumen tidak ditemukan.");
            }
        }
        Integer interval = null;
        JsonNode iv = b.get("reviewIntervalMonths");
        if (iv != null && !iv.isNull() && !(iv.isTextual() && iv.asText().isBlank())) {
            if (!iv.canConvertToInt() && !(iv.isTextual() && iv.asText().trim().matches("\\d+"))) {
                throw ErpException.business("Interval tinjauan harus bilangan bulat bulan.");
            }
            interval = iv.isTextual() ? Integer.parseInt(iv.asText().trim()) : iv.asInt();
            if (interval < 1 || interval > 120) {
                throw ErpException.business("Interval tinjauan harus 1 sampai 120 bulan.");
            }
        }
        return new Header(title, cls, owner, text(b, "department", 100, "Bagian"), text(b, "description", 2000, "Keterangan"), interval);
    }

    /** POST /documents — dokumen + revisi pertama (Draft). */
    @ErpTx
    public Map<String, Object> create(JsonNode body, String userId) {
        Header h = header(body);
        String scheme = text(body, "revisionScheme", 10, "Skema revisi");
        if (scheme == null) {
            scheme = "Letter";
        }
        if (!List.of("Letter", "Number").contains(scheme)) {
            throw ErpException.business("Skema revisi harus huruf atau angka.");
        }
        String number = text(body, "docNumber", 60, "Nomor dokumen");
        if (number != null) {
            Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM controlled_documents WHERE lower(doc_number) = lower(:n)",
                    p("n", number), Integer.class);
            if (dup != null && dup > 0) {
                throw ErpException.business("Nomor dokumen " + number + " sudah dipakai.");
            }
        } else {
            number = numbers.generateFor("DOK", Instant.now(), "controlled_documents", "doc_number");
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO controlled_documents (id, doc_number, title, doc_class, owner_user_id, department, description, revision_scheme, "
                + "review_interval_months, status, created_by_id, created_at, updated_at) VALUES (:id, :no, :title, :cls, :owner, :dept, :desc, :scheme, "
                + ":iv, 'Active', :u, " + NOW_UTC + ", " + NOW_UTC + ")", p("id", id, "no", number, "title", h.title(), "cls", h.docClass(),
                "owner", h.ownerUserId() != null ? h.ownerUserId() : userId, "dept", h.department(), "desc", h.description(), "scheme", scheme,
                "iv", h.reviewIntervalMonths(), "u", userId));
        newRevision(id, scheme, 1, userId);
        return get(id, userId);
    }

    private String newRevision(String docId, String scheme, int seq, String userId) {
        String rid = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO document_revisions (id, document_id, seq, revision, status, created_by_id, created_at, updated_at) VALUES (:id, :d, "
                + ":seq, :rev, 'Draft', :u, " + NOW_UTC + ", " + NOW_UTC + ")", p("id", rid, "d", docId, "seq", seq, "rev", revisionLabel(scheme, seq),
                "u", userId));
        return rid;
    }

    /** PUT /documents/{id} — ubah header (dokumen aktif). */
    @ErpTx
    public Map<String, Object> update(String id, JsonNode body, String userId) {
        Map<String, Object> doc = lockDoc(id);
        assertActive(doc);
        Header h = header(body);
        jdbc.update("UPDATE controlled_documents SET title = :title, doc_class = :cls, owner_user_id = COALESCE(:owner, owner_user_id), department = :dept, "
                + "description = :desc, review_interval_months = :iv, updated_at = " + NOW_UTC + " WHERE id = :id", p("title", h.title(), "cls", h.docClass(),
                "owner", h.ownerUserId(), "dept", h.department(), "desc", h.description(), "iv", h.reviewIntervalMonths(), "id", id));
        // Interval berubah: jatuh tempo dihitung ulang dari tanggal berlaku rilis / tinjauan terakhir.
        recalcNextReview(id);
        return get(id, userId);
    }

    private void recalcNextReview(String docId) {
        jdbc.update("UPDATE controlled_documents d SET next_review_date = CASE WHEN d.review_interval_months IS NULL OR d.released_revision_id IS NULL "
                + "THEN NULL ELSE (GREATEST(COALESCE((SELECT r.effective_date FROM document_revisions r WHERE r.id = d.released_revision_id), "
                + "CAST(d.created_at AS date)), COALESCE(CAST(d.last_reviewed_at AS date), DATE '1900-01-01')) + make_interval(months => "
                + "d.review_interval_months))::date END WHERE d.id = :id", p("id", docId));
    }

    /** DELETE /documents/{id} — hanya dokumen yang belum pernah dirilis dan revisinya belum pernah diajukan. */
    @ErpTx
    public void delete(String id) {
        Map<String, Object> doc = lockDoc(id);
        if (doc.get("released_revision_id") != null) {
            throw ErpException.business("Dokumen yang sudah pernah dirilis tidak bisa dihapus; nyatakan usang.");
        }
        Boolean reviewed = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM document_revisions WHERE document_id = :d AND (review_round > 0 "
                + "OR status <> 'Draft'))", p("d", id), Boolean.class);
        if (Boolean.TRUE.equals(reviewed)) {
            throw ErpException.business("Dokumen yang revisinya sudah pernah diajukan tidak bisa dihapus.");
        }
        List<String> paths = jdbc.queryForList("SELECT f.file_path FROM document_revision_files f JOIN document_revisions r ON r.id = f.revision_id "
                + "WHERE r.document_id = :d", p("d", id), String.class);
        jdbc.update("DELETE FROM controlled_documents WHERE id = :id", p("id", id));
        paths.forEach(this::deleteIfUnused);
    }

    private void deleteIfUnused(String path) {
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM document_revision_files WHERE file_path = :p", p("p", path), Integer.class);
        if (n == null || n == 0) {
            storage.delete(path);
        }
    }

    /** POST /documents/{id}/obsolete — body {@code { reason }} (kapabilitas): revisi rilis → Obsolete. */
    @ErpTx
    public Map<String, Object> obsolete(String id, JsonNode body, String userId) {
        Map<String, Object> doc = lockDoc(id);
        assertActive(doc);
        String reason = text(body, "reason", 500, "Alasan");
        if (reason == null) {
            throw ErpException.business("Alasan dokumen usang wajib diisi.");
        }
        Boolean open = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM document_revisions WHERE document_id = :d AND status IN ('Draft', 'InReview', "
                + "'Approved'))", p("d", id), Boolean.class);
        if (Boolean.TRUE.equals(open)) {
            throw ErpException.business("Masih ada revisi yang sedang dikerjakan; selesaikan atau hapus revisinya dulu.");
        }
        if (doc.get("released_revision_id") == null) {
            throw ErpException.business("Dokumen belum pernah dirilis; hapus saja dokumennya.");
        }
        jdbc.update("UPDATE document_revisions SET status = 'Obsolete', updated_at = " + NOW_UTC + " WHERE id = :r", p("r", doc.get("released_revision_id")));
        jdbc.update("UPDATE controlled_documents SET status = 'Obsolete', obsoleted_at = " + NOW_UTC + ", obsoleted_by_id = :u, obsolete_reason = :r, "
                + "next_review_date = NULL, updated_at = " + NOW_UTC + " WHERE id = :id", p("u", userId, "r", reason, "id", id));
        return get(id, userId);
    }

    /** POST /documents/{id}/periodic-review — tinjauan berkala tanpa perubahan: jatuh tempo berikutnya dari hari ini. */
    @ErpTx
    public Map<String, Object> confirmReview(String id, String userId) {
        Map<String, Object> doc = lockDoc(id);
        assertActive(doc);
        if (doc.get("released_revision_id") == null) {
            throw ErpException.business("Dokumen belum punya revisi yang dirilis.");
        }
        if (doc.get("review_interval_months") == null) {
            throw ErpException.business("Isi interval tinjauan dokumen dulu.");
        }
        jdbc.update("UPDATE controlled_documents SET last_reviewed_at = " + NOW_UTC + ", last_reviewed_by_id = :u, next_review_date = "
                + "(CAST(:today AS date) + make_interval(months => review_interval_months))::date, updated_at = " + NOW_UTC + " WHERE id = :id",
                p("u", userId, "today", today().toString(), "id", id));
        return get(id, userId);
    }

    // ───────────────────────────── revisi ─────────────────────────────

    /** POST /documents/{id}/revisions — body {@code { copyFiles? }}: revisi baru (Draft) dari dokumen yang sudah dirilis. */
    @ErpTx
    public Map<String, Object> createRevision(String id, JsonNode body, String userId) {
        Map<String, Object> doc = lockDoc(id);
        assertActive(doc);
        if (doc.get("released_revision_id") == null) {
            throw ErpException.business("Rilis revisi pertama dulu sebelum membuat revisi baru.");
        }
        Boolean open = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM document_revisions WHERE document_id = :d AND status IN ('Draft', 'InReview', "
                + "'Approved'))", p("d", id), Boolean.class);
        if (Boolean.TRUE.equals(open)) {
            throw ErpException.business("Masih ada revisi yang sedang dikerjakan untuk dokumen ini.");
        }
        Integer seq = jdbc.queryForObject("SELECT COALESCE(MAX(seq), 0) + 1 FROM document_revisions WHERE document_id = :d", p("d", id), Integer.class);
        String rid = newRevision(id, (String) doc.get("revision_scheme"), seq, userId);
        if (body != null && body.path("copyFiles").asBoolean(false)) {
            jdbc.update("INSERT INTO document_revision_files (id, revision_id, file_name, file_path, file_size, mime_type, uploaded_by_id, uploaded_at) "
                    + "SELECT gen_random_uuid()::text, :r, f.file_name, f.file_path, f.file_size, f.mime_type, :u, " + NOW_UTC
                    + " FROM document_revision_files f WHERE f.revision_id = :src", p("r", rid, "u", userId, "src", doc.get("released_revision_id")));
        }
        return get(id, userId);
    }

    /** PUT /documents/{id}/revisions/{rid} — body {@code { changeSummary, effectiveDate? }} (Draft). */
    @ErpTx
    public Map<String, Object> updateRevision(String id, String rid, JsonNode body, String userId) {
        assertActive(lockDoc(id));
        assertDraft(lockRevision(id, rid));
        LocalDate eff = date(body, "effectiveDate", "Tanggal berlaku");
        jdbc.update("UPDATE document_revisions SET change_summary = :s, effective_date = CAST(:e AS date), updated_at = " + NOW_UTC + " WHERE id = :id",
                p("s", text(body, "changeSummary", 2000, "Ringkasan perubahan"), "e", eff == null ? null : eff.toString(), "id", rid));
        return get(id, userId);
    }

    /** DELETE /documents/{id}/revisions/{rid} — buang revisi Draft (bukan revisi pertama). */
    @ErpTx
    public Map<String, Object> deleteRevision(String id, String rid, String userId) {
        assertActive(lockDoc(id));
        Map<String, Object> rev = lockRevision(id, rid);
        assertDraft(rev);
        if (((Number) rev.get("seq")).intValue() == 1) {
            throw ErpException.business("Revisi pertama tidak bisa dihapus; hapus dokumennya bila tidak dipakai.");
        }
        List<String> paths = jdbc.queryForList("SELECT file_path FROM document_revision_files WHERE revision_id = :r", p("r", rid), String.class);
        jdbc.update("DELETE FROM document_revisions WHERE id = :id", p("id", rid));
        paths.forEach(this::deleteIfUnused);
        return get(id, userId);
    }

    /** POST /documents/{id}/revisions/{rid}/files — unggah berkas PDF/gambar ke revisi Draft. */
    @ErpTx
    public Map<String, Object> addFile(String id, String rid, byte[] bytes, String originalName, String userId) {
        assertActive(lockDoc(id));
        assertDraft(lockRevision(id, rid));
        if (bytes == null || bytes.length == 0) {
            throw ErpException.business("Pilih berkas yang akan diunggah.");
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw ErpException.business("Ukuran berkas maksimal 20 MB.");
        }
        String mime = ErpFileStorage.detectMimeFromMagicBytes(bytes);
        if (mime == null) {
            throw ErpException.business("Berkas harus PDF atau gambar (JPG, PNG, WebP).");
        }
        Integer count = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM document_revision_files WHERE revision_id = :r", p("r", rid), Integer.class);
        if (count != null && count >= 20) {
            throw ErpException.business("Maksimal 20 berkas per revisi.");
        }
        String name = originalName == null || originalName.isBlank() ? "dokumen" : originalName.trim();
        if (name.length() > 200) {
            name = name.substring(name.length() - 200);
        }
        ErpFileStorage.SaveResult saved = storage.save(bytes, name, mime, "documents");
        jdbc.update("INSERT INTO document_revision_files (id, revision_id, file_name, file_path, file_size, mime_type, uploaded_by_id, uploaded_at) "
                + "VALUES (:id, :r, :n, :p, :s, :m, :u, " + NOW_UTC + ")", p("id", UUID.randomUUID().toString(), "r", rid, "n", name,
                "p", saved.filePath(), "s", saved.fileSize(), "m", mime, "u", userId));
        return get(id, userId);
    }

    @ErpTx
    public Map<String, Object> deleteFile(String id, String rid, String fid, String userId) {
        assertActive(lockDoc(id));
        assertDraft(lockRevision(id, rid));
        List<String> path = jdbc.queryForList("SELECT file_path FROM document_revision_files WHERE id = :f AND revision_id = :r", p("f", fid, "r", rid),
                String.class);
        if (path.isEmpty()) {
            throw ErpException.notFound("Berkas tidak ditemukan.");
        }
        jdbc.update("DELETE FROM document_revision_files WHERE id = :f", p("f", fid));
        deleteIfUnused(path.get(0));
        return get(id, userId);
    }

    public record Download(Path path, String fileName, String mimeType) {
    }

    @ErpTx(readOnly = true)
    public Download file(String id, String rid, String fid) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT f.file_path, f.file_name, f.mime_type FROM document_revision_files f "
                + "JOIN document_revisions v ON v.id = f.revision_id WHERE f.id = :f AND v.id = :r AND v.document_id = :d", p("f", fid, "r", rid, "d", id));
        if (r.isEmpty()) {
            throw ErpException.notFound("Berkas tidak ditemukan.");
        }
        Path path = storage.resolve((String) r.get(0).get("file_path"));
        if (!Files.isRegularFile(path)) {
            throw ErpException.notFound("Berkas tidak ditemukan di penyimpanan.");
        }
        return new Download(path, (String) r.get(0).get("file_name"), (String) r.get(0).get("mime_type"));
    }

    /** Pengguna aktif yang bisa melihat dokumen terkendali (calon pemeriksa). */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> reviewerOptions() {
        List<String> ids = notifications.activeUserIdsWithRoles(permissions.roleKeysWithPerm("document_control", "view"));
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.queryForList("SELECT id, coalesce(full_name, username) AS name, username FROM users WHERE id IN (:ids) ORDER BY 2", p("ids", ids));
    }

    /** POST /documents/{id}/revisions/{rid}/submit — body {@code { reviewerIds }}: Draft → InReview. */
    @ErpTx
    public Map<String, Object> submit(String id, String rid, JsonNode body, String userId) {
        Map<String, Object> doc = lockDoc(id);
        assertActive(doc);
        Map<String, Object> rev = lockRevision(id, rid);
        assertDraft(rev);
        Integer files = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM document_revision_files WHERE revision_id = :r", p("r", rid), Integer.class);
        if (files == null || files == 0) {
            throw ErpException.business("Unggah minimal satu berkas sebelum mengajukan revisi.");
        }
        if (((Number) rev.get("seq")).intValue() > 1 && (rev.get("change_summary") == null || ((String) rev.get("change_summary")).isBlank())) {
            throw ErpException.business("Isi ringkasan perubahan revisi " + rev.get("revision") + " dulu.");
        }
        JsonNode arr = body == null ? null : body.get("reviewerIds");
        Set<String> reviewers = new LinkedHashSet<>();
        if (arr != null && arr.isArray()) {
            arr.forEach(x -> {
                if (x.isTextual() && !x.asText().isBlank()) {
                    reviewers.add(x.asText().trim());
                }
            });
        }
        if (reviewers.isEmpty()) {
            throw ErpException.business("Pilih minimal satu pemeriksa.");
        }
        if (reviewers.contains(userId)) {
            throw ErpException.business("Pengaju tidak boleh memeriksa revisinya sendiri.");
        }
        Set<String> allowed = new LinkedHashSet<>(notifications.activeUserIdsWithRoles(permissions.roleKeysWithPerm("document_control", "view")));
        for (String r : reviewers) {
            if (!allowed.contains(r)) {
                throw ErpException.business("Pemeriksa harus pengguna aktif yang punya akses Dokumen Terkendali.");
            }
        }
        int round = ((Number) rev.get("review_round")).intValue() + 1;
        for (String r : reviewers) {
            jdbc.update("INSERT INTO document_revision_reviews (id, revision_id, round, reviewer_user_id, decision) VALUES (:id, :rv, :round, :u, 'Pending')",
                    p("id", UUID.randomUUID().toString(), "rv", rid, "round", round, "u", r));
        }
        jdbc.update("UPDATE document_revisions SET status = 'InReview', review_round = :round, submitted_at = " + NOW_UTC + ", submitted_by_id = :u, "
                + "updated_at = " + NOW_UTC + " WHERE id = :id", p("round", round, "u", userId, "id", rid));
        notifications.notifyUsers(reviewers, new Notice("document_review", "Dokumen Perlu Diperiksa",
                doc.get("doc_number") + " rev " + rev.get("revision") + " — " + doc.get("title") + " diajukan oleh "
                        + java.util.Objects.requireNonNullElse(userName(userId), "seseorang") + " untuk diperiksa.",
                meta(id, rid)));
        return get(id, userId);
    }

    /** POST /documents/{id}/revisions/{rid}/withdraw — tarik review (pengaju atau pemilik): InReview → Draft. */
    @ErpTx
    public Map<String, Object> withdraw(String id, String rid, String userId) {
        Map<String, Object> doc = lockDoc(id);
        Map<String, Object> rev = lockRevision(id, rid);
        if (!"InReview".equals(rev.get("status")) && !"Approved".equals(rev.get("status"))) {
            throw ErpException.business("Hanya revisi yang sedang diperiksa atau sudah disetujui yang bisa ditarik.");
        }
        if (!userId.equals(rev.get("submitted_by_id")) && !userId.equals(doc.get("owner_user_id"))) {
            throw ErpException.forbidden();
        }
        jdbc.update("DELETE FROM document_revision_reviews WHERE revision_id = :r AND round = :round AND decision = 'Pending'",
                p("r", rid, "round", rev.get("review_round")));
        jdbc.update("UPDATE document_revisions SET status = 'Draft', approved_at = NULL, updated_at = " + NOW_UTC + " WHERE id = :id", p("id", rid));
        return get(id, userId);
    }

    /**
     * POST /documents/reviews/{rid} — body {@code { decision: Approved|Rejected, note }}: keputusan pemeriksa yang
     * ditugaskan pada putaran berjalan (tanpa butuh hak ubah modul).
     */
    @ErpTx
    public Map<String, Object> decide(String rid, JsonNode body, String userId) {
        List<String> docIds = jdbc.queryForList("SELECT document_id FROM document_revisions WHERE id = :r", p("r", rid), String.class);
        if (docIds.isEmpty()) {
            throw ErpException.notFound("Revisi tidak ditemukan.");
        }
        String id = docIds.get(0);
        Map<String, Object> doc = lockDoc(id);
        Map<String, Object> rev = lockRevision(id, rid);
        if (!"InReview".equals(rev.get("status"))) {
            throw ErpException.business("Revisi ini tidak sedang diperiksa.");
        }
        List<Map<String, Object>> mine = jdbc.queryForList("SELECT id, decision FROM document_revision_reviews WHERE revision_id = :r AND round = :round "
                + "AND reviewer_user_id = :u", p("r", rid, "round", rev.get("review_round"), "u", userId));
        if (mine.isEmpty()) {
            throw ErpException.forbidden();
        }
        if (!"Pending".equals(mine.get(0).get("decision"))) {
            throw ErpException.business("Anda sudah memberi keputusan untuk revisi ini.");
        }
        String decision = text(body, "decision", 10, "Keputusan");
        if (!List.of("Approved", "Rejected").contains(decision == null ? "" : decision)) {
            throw ErpException.business("Keputusan harus setuju atau tolak.");
        }
        String note = text(body, "note", 1000, "Catatan");
        if ("Rejected".equals(decision) && note == null) {
            throw ErpException.business("Catatan wajib diisi saat menolak revisi.");
        }
        jdbc.update("UPDATE document_revision_reviews SET decision = :d, note = :n, decided_at = " + NOW_UTC + " WHERE id = :id",
                p("d", decision, "n", note, "id", mine.get(0).get("id")));
        String label = doc.get("doc_number") + " rev " + rev.get("revision");
        Set<String> notify = new LinkedHashSet<>();
        if (rev.get("submitted_by_id") != null) {
            notify.add((String) rev.get("submitted_by_id"));
        }
        if (doc.get("owner_user_id") != null) {
            notify.add((String) doc.get("owner_user_id"));
        }
        notify.remove(userId);
        Map<String, Object> meta = meta(id, rid);
        if ("Rejected".equals(decision)) {
            jdbc.update("DELETE FROM document_revision_reviews WHERE revision_id = :r AND round = :round AND decision = 'Pending'",
                    p("r", rid, "round", rev.get("review_round")));
            jdbc.update("UPDATE document_revisions SET status = 'Draft', updated_at = " + NOW_UTC + " WHERE id = :id", p("id", rid));
            notifications.notifyUsers(notify, new Notice("document_rejected", "Revisi Dokumen Ditolak",
                    label + " ditolak oleh " + java.util.Objects.requireNonNullElse(userName(userId), "pemeriksa") + ": " + note, meta));
        } else {
            Integer pending = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM document_revision_reviews WHERE revision_id = :r AND round = :round "
                    + "AND decision <> 'Approved'", p("r", rid, "round", rev.get("review_round")), Integer.class);
            if (pending != null && pending == 0) {
                jdbc.update("UPDATE document_revisions SET status = 'Approved', approved_at = " + NOW_UTC + ", updated_at = " + NOW_UTC + " WHERE id = :id",
                        p("id", rid));
                notifications.notifyUsers(notify, new Notice("document_approved", "Revisi Dokumen Disetujui",
                        label + " disetujui semua pemeriksa dan siap dirilis.", meta));
            }
        }
        return get(id, userId);
    }

    /**
     * POST /documents/{id}/revisions/{rid}/release — body {@code { effectiveDate? }} (kapabilitas): Approved → Released;
     * rilis sebelumnya Superseded; jatuh tempo tinjauan dihitung dari tanggal berlaku.
     */
    @ErpTx
    public Map<String, Object> release(String id, String rid, JsonNode body, String userId) {
        Map<String, Object> doc = lockDoc(id);
        assertActive(doc);
        Map<String, Object> rev = lockRevision(id, rid);
        if (!"Approved".equals(rev.get("status"))) {
            throw ErpException.business("Hanya revisi yang sudah disetujui yang bisa dirilis.");
        }
        LocalDate eff = date(body, "effectiveDate", "Tanggal berlaku");
        if (eff == null) {
            eff = rev.get("effective_date") != null ? LocalDate.parse((String) rev.get("effective_date")) : today();
        }
        if (doc.get("released_revision_id") != null) {
            jdbc.update("UPDATE document_revisions SET status = 'Superseded', superseded_at = " + NOW_UTC + ", updated_at = " + NOW_UTC + " WHERE id = :r",
                    p("r", doc.get("released_revision_id")));
        }
        jdbc.update("UPDATE document_revisions SET status = 'Released', effective_date = CAST(:e AS date), released_at = " + NOW_UTC + ", released_by_id = :u, "
                + "updated_at = " + NOW_UTC + " WHERE id = :id", p("e", eff.toString(), "u", userId, "id", rid));
        jdbc.update("UPDATE controlled_documents SET released_revision_id = :r, last_reviewed_at = NULL, last_reviewed_by_id = NULL, updated_at = "
                + NOW_UTC + " WHERE id = :id", p("r", rid, "id", id));
        recalcNextReview(id);
        Set<String> notify = new LinkedHashSet<>();
        if (doc.get("owner_user_id") != null) {
            notify.add((String) doc.get("owner_user_id"));
        }
        if (rev.get("submitted_by_id") != null) {
            notify.add((String) rev.get("submitted_by_id"));
        }
        notify.remove(userId);
        notifications.notifyUsers(notify, new Notice("document_released", "Revisi Dokumen Dirilis",
                doc.get("doc_number") + " rev " + rev.get("revision") + " — " + doc.get("title") + " berlaku mulai " + eff + ".",
                meta(id, rid)));
        return get(id, userId);
    }

    // ───────────────────────────── objek terkait ─────────────────────────────

    /** GET /documents/link-options?objectType&search — objek yang bisa ditautkan (maks. 20). */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> linkOptions(String objectType, String search) {
        String[] t = LINK_TYPES.get(objectType);
        if (t == null) {
            throw ErpException.business("Jenis objek tidak dikenal.");
        }
        String like = "%" + (search == null ? "" : search.trim().toLowerCase(Locale.ROOT)) + "%";
        String codeExpr = "NULL".equals(t[1]) ? "NULL" : t[1];
        return jdbc.queryForList("SELECT id, " + codeExpr + " AS code, " + t[2] + " AS name FROM " + t[0] + " WHERE lower(coalesce("
                + ("NULL".equals(t[1]) ? "''" : t[1]) + ", '') || ' ' || coalesce(" + t[2] + ", '')) LIKE :q ORDER BY 3 LIMIT 20", p("q", like));
    }

    /** POST /documents/{id}/links — body {@code { objectType, objectId, notes? }}. */
    @ErpTx
    public Map<String, Object> addLink(String id, JsonNode body, String userId) {
        assertActive(lockDoc(id));
        String type = text(body, "objectType", 30, "Jenis objek");
        String[] t = type == null ? null : LINK_TYPES.get(type);
        if (t == null) {
            throw ErpException.business("Jenis objek tidak dikenal.");
        }
        String objectId = text(body, "objectId", 64, "Objek");
        Integer exists = objectId == null ? 0 : jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM " + t[0] + " WHERE id = :id", p("id", objectId),
                Integer.class);
        if (exists == null || exists == 0) {
            throw ErpException.business("Objek yang ditautkan tidak ditemukan.");
        }
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM document_links WHERE document_id = :d AND object_type = :t AND object_id = :o",
                p("d", id, "t", type, "o", objectId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Objek ini sudah ditautkan ke dokumen.");
        }
        jdbc.update("INSERT INTO document_links (id, document_id, object_type, object_id, notes, created_by_id, created_at) VALUES (:id, :d, :t, :o, :n, :u, "
                + NOW_UTC + ")", p("id", UUID.randomUUID().toString(), "d", id, "t", type, "o", objectId, "n", text(body, "notes", 300, "Catatan"),
                "u", userId));
        return get(id, userId);
    }

    @ErpTx
    public Map<String, Object> deleteLink(String id, String linkId, String userId) {
        assertActive(lockDoc(id));
        int n = jdbc.update("DELETE FROM document_links WHERE id = :l AND document_id = :d", p("l", linkId, "d", id));
        if (n == 0) {
            throw ErpException.notFound("Tautan tidak ditemukan.");
        }
        return get(id, userId);
    }

    /** GET /documents/for-object?objectType&objectId — dokumen yang ditautkan ke satu objek (dengan revisi berlaku). */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> forObject(String objectType, String objectId) {
        if (!LINK_TYPES.containsKey(objectType == null ? "" : objectType)) {
            throw ErpException.business("Jenis objek tidak dikenal.");
        }
        return jdbc.queryForList("SELECT d.id, d.doc_number AS \"docNumber\", d.title, d.doc_class AS \"docClass\", d.status, rr.revision AS "
                + "\"releasedRevision\", " + day("rr.effective_date") + " AS \"releasedEffectiveDate\" FROM document_links l JOIN controlled_documents d "
                + "ON d.id = l.document_id LEFT JOIN document_revisions rr ON rr.id = d.released_revision_id WHERE l.object_type = :t AND l.object_id = :o "
                + "ORDER BY d.doc_number", p("t", objectType, "o", objectId));
    }
}
