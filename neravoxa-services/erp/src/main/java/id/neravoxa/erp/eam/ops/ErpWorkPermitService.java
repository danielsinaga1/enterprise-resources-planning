package id.neravoxa.erp.eam.ops;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.core.notification.ErpNotificationService;
import id.neravoxa.erp.core.notification.ErpNotificationService.Notice;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Izin kerja (permit to work) pemeliharaan dengan isolasi energi (LOTO) dan uji gas — tabel {@code 28_work_permit_condition.sql},
 * SQL native.
 *
 * <pre>
 *   Draft      : isi pekerjaan, jenis pekerjaan (langkah pengamanan bawaan ikut), titik isolasi, masa berlaku (maks. 7 hari).
 *                Periksa langkah pengamanan, pasang & verifikasi isolasi, uji gas (pekerjaan panas / ruang terbatas).
 *   Terbit     : kapabilitas maintenance.permit_issue; semua langkah wajib diperiksa, semua isolasi terpasang &
 *                terverifikasi, uji gas terakhir lulus ≤ 4 jam (bila wajib), masa berlaku belum lewat.
 *   Tangguh    : siapa pun yang berhak ubah (mis. kondisi berubah); uji gas gagal saat terbit → otomatis ditangguhkan.
 *                Lanjut = syarat terbit diperiksa ulang (kapabilitas).
 *   Serah kembali: pekerjaan selesai & area aman → isolasi boleh dilepas → Tutup (kapabilitas) bila semua isolasi dilepas.
 *   Work order : wajib izin (permit_required) atau punya izin → hanya bisa dimulai bila semua izinnya terbit & berlaku;
 *                tidak bisa ditutup/dibatalkan selama ada izin yang belum ditutup/dibatalkan.
 * </pre>
 */
@Service
public class ErpWorkPermitService {

    public static final String ISSUE_CAP = "maintenance.permit_issue";
    static final List<String> STATUSES = List.of("Draft", "Issued", "Suspended", "HandedBack", "Closed", "Cancelled");
    private static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";
    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("d MMM yyyy HH.mm", Locale.forLanguageTag("id-ID"));

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final ErpNotificationService notifications;

    public ErpWorkPermitService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers,
                                ErpNotificationService notifications) {
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.notifications = notifications;
    }

    // ───────────────────────────── helper ─────────────────────────────

    static String utc(String param) {
        return "(CAST(:" + param + " AS timestamptz) AT TIME ZONE 'UTC')";
    }

    static String iso(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"')";
    }

    static Instant inst(Object v) {
        return v == null ? null : Instant.parse(String.valueOf(v));
    }

    private static Map<String, Object> p(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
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

    private static String required(JsonNode n, String field, int max, String message) {
        String s = text(n, field, max, message.replace(" wajib diisi.", ""));
        if (s == null) {
            throw ErpException.business(message);
        }
        return s;
    }

    private static Instant instant(JsonNode n, String field, String label) {
        String raw = text(n, field, 40, label);
        if (raw == null) {
            return null;
        }
        Instant v = ErpDates.tryInstant(raw);
        if (v == null) {
            throw ErpException.business(label + " tidak valid.");
        }
        return v;
    }

    private static BigDecimal number(JsonNode n, String field, String label) {
        JsonNode v = n == null ? null : n.get(field);
        BigDecimal out = null;
        try {
            if (v != null && v.isNumber()) {
                out = v.decimalValue();
            } else if (v != null && v.isTextual() && !v.asText().isBlank()) {
                out = new BigDecimal(v.asText().trim().replace(',', '.'));
            }
        } catch (NumberFormatException e) {
            out = null;
        }
        if (out == null) {
            throw ErpException.business(label + " wajib diisi.");
        }
        if (out.signum() < 0) {
            throw ErpException.business(label + " tidak boleh negatif.");
        }
        return out;
    }

    private static String fmt(Instant at) {
        return at == null ? "-" : SHORT.format(at.atZone(ErpDates.businessZone()));
    }

    private void event(String permitId, String event, String notes, String userId) {
        jdbc.update("INSERT INTO ga_work_permit_events (id, permit_id, event, notes, actor_id, created_at) VALUES (:id, :p, :e, :n, :u, "
                + NOW_UTC + ")", p("id", UUID.randomUUID().toString(), "p", permitId, "e", event, "n", notes, "u", userId));
    }

    private void touch(String permitId) {
        jdbc.update("UPDATE ga_work_permits SET updated_at = " + NOW_UTC + " WHERE id = :id", p("id", permitId));
    }

    /** Header izin + kunci baris (FOR UPDATE). */
    private Map<String, Object> lock(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT w.id, w.permit_number, w.status, w.work_order_id, w.title, w.work_types, "
                + iso("w.valid_from") + " AS valid_from, " + iso("w.valid_to") + " AS valid_to, " + iso("w.handed_back_at") + " AS handed_back_at, "
                + "w.receiver_user_id, w.created_by_id FROM ga_work_permits w WHERE w.id = :id FOR UPDATE", p("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Izin kerja tidak ditemukan.");
        }
        return rows.get(0);
    }

    private static String status(Map<String, Object> h) {
        return (String) h.get("status");
    }

    private static void requireStatus(Map<String, Object> h, String message, String... allowed) {
        if (!List.of(allowed).contains(status(h))) {
            throw ErpException.business(message);
        }
    }

    // ───────────────────────────── baca ─────────────────────────────

    private static final String LIST_COLUMNS = "w.id, w.permit_number, w.status, w.title, w.location, w.work_types, w.work_order_id, "
            + "wo.code AS wo_code, wo.status AS wo_status, w.asset_id, a.code AS asset_code, a.name AS asset_name, "
            + iso("w.valid_from") + " AS valid_from, " + iso("w.valid_to") + " AS valid_to, w.receiver_name, w.contractor, "
            + "(w.status IN ('Issued', 'Suspended') AND w.valid_to < " + NOW_UTC + ") AS expired, "
            + "(SELECT count(*) FROM ga_work_permit_isolations i WHERE i.permit_id = w.id) AS isolation_count, "
            + "(SELECT count(*) FROM ga_work_permit_isolations i WHERE i.permit_id = w.id AND i.isolated_at IS NOT NULL AND i.removed_at IS NULL) AS in_place, "
            + iso("w.created_at") + " AS created_at";
    private static final String LIST_FROM = " FROM ga_work_permits w LEFT JOIN ga_work_orders wo ON wo.id = w.work_order_id "
            + "LEFT JOIN ga_assets a ON a.id = w.asset_id";

    private static Map<String, Object> row(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("permitNumber", r.get("permit_number"));
        m.put("status", r.get("status"));
        m.put("expired", Boolean.TRUE.equals(r.get("expired")));
        m.put("title", r.get("title"));
        m.put("location", r.get("location"));
        m.put("workTypes", PermitRules.parseTypes((String) r.get("work_types")));
        m.put("workOrderId", r.get("work_order_id"));
        m.put("workOrderCode", r.get("wo_code"));
        m.put("workOrderStatus", r.get("wo_status"));
        m.put("assetId", r.get("asset_id"));
        m.put("assetCode", r.get("asset_code"));
        m.put("assetName", r.get("asset_name"));
        m.put("validFrom", r.get("valid_from"));
        m.put("validTo", r.get("valid_to"));
        m.put("receiverName", r.get("receiver_name"));
        m.put("contractor", r.get("contractor"));
        m.put("isolationCount", ((Number) r.get("isolation_count")).intValue());
        m.put("isolationsInPlace", ((Number) r.get("in_place")).intValue());
        m.put("createdAt", r.get("created_at"));
        return m;
    }

    /**
     * GET /permits — query: status (Draft|Issued|Suspended|HandedBack|Closed|Cancelled|Expired|Open), search, assetId,
     * workOrderId, page, limit → {@code { data, total, page, limit, summary }}. Ringkasan tidak mengikuti filter status.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 25, 200);
        List<String> where = new ArrayList<>();
        Map<String, Object> params = new HashMap<>();
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.add("(lower(w.permit_number) LIKE :q OR lower(w.title) LIKE :q OR lower(coalesce(w.location, '')) LIKE :q "
                    + "OR lower(coalesce(a.name, '')) LIKE :q OR lower(coalesce(a.code, '')) LIKE :q OR lower(coalesce(wo.code, '')) LIKE :q "
                    + "OR lower(w.receiver_name) LIKE :q OR lower(coalesce(w.contractor, '')) LIKE :q)");
            params.put("q", "%" + search.toLowerCase(Locale.ROOT) + "%");
        }
        String assetId = ListQuery.str(query, "assetId");
        if (assetId != null) {
            where.add("w.asset_id = :asset");
            params.put("asset", assetId);
        }
        String woId = ListQuery.str(query, "workOrderId");
        if (woId != null) {
            where.add("w.work_order_id = :wo");
            params.put("wo", woId);
        }
        String base = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
        Map<String, Object> summary = new LinkedHashMap<>();
        Map<String, Object> s = jdbc.queryForMap("SELECT "
                + "count(*) FILTER (WHERE w.status = 'Draft') AS draft, "
                + "count(*) FILTER (WHERE w.status = 'Issued' AND w.valid_to >= " + NOW_UTC + ") AS active, "
                + "count(*) FILTER (WHERE w.status IN ('Issued', 'Suspended') AND w.valid_to < " + NOW_UTC + ") AS expired, "
                + "count(*) FILTER (WHERE w.status = 'Suspended') AS suspended, "
                + "count(*) FILTER (WHERE w.status = 'HandedBack') AS handed_back, "
                + "coalesce(sum((SELECT count(*) FROM ga_work_permit_isolations i WHERE i.permit_id = w.id AND i.isolated_at IS NOT NULL "
                + "AND i.removed_at IS NULL)), 0) AS in_place" + LIST_FROM + base, params);
        summary.put("draft", ((Number) s.get("draft")).intValue());
        summary.put("active", ((Number) s.get("active")).intValue());
        summary.put("expired", ((Number) s.get("expired")).intValue());
        summary.put("suspended", ((Number) s.get("suspended")).intValue());
        summary.put("handedBack", ((Number) s.get("handed_back")).intValue());
        summary.put("isolationsInPlace", ((Number) s.get("in_place")).intValue());

        String status = ListQuery.str(query, "status");
        if (status != null) {
            switch (status) {
                case "Expired" -> where.add("w.status IN ('Issued', 'Suspended') AND w.valid_to < " + NOW_UTC);
                case "Open" -> where.add("w.status IN ('Draft', 'Issued', 'Suspended', 'HandedBack')");
                default -> {
                    if (!STATUSES.contains(status)) {
                        throw ErpException.business("Status izin kerja tidak dikenal.");
                    }
                    where.add("w.status = :status");
                    params.put("status", status);
                }
            }
        }
        String filtered = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
        long total = ((Number) jdbc.queryForObject("SELECT count(*)" + LIST_FROM + filtered, params, Long.class)).longValue();
        params.put("limit", paging.limit());
        params.put("offset", paging.skip());
        List<Map<String, Object>> data = jdbc.queryForList("SELECT " + LIST_COLUMNS + LIST_FROM + filtered
                + " ORDER BY CASE w.status WHEN 'Issued' THEN 0 WHEN 'Suspended' THEN 1 WHEN 'HandedBack' THEN 2 WHEN 'Draft' THEN 3 ELSE 4 END, "
                + "w.valid_from DESC, w.permit_number DESC LIMIT :limit OFFSET :offset", params)
                .stream().map(ErpWorkPermitService::row).toList();
        Map<String, Object> out = new LinkedHashMap<>(ListQuery.result(data, total, paging));
        out.put("summary", summary);
        return out;
    }

    private String userName(Object id) {
        if (id == null) {
            return null;
        }
        List<String> r = jdbc.queryForList("SELECT coalesce(full_name, username) FROM users WHERE id = :id", p("id", id), String.class);
        return r.isEmpty() ? null : r.get(0);
    }

    private List<Map<String, Object>> checks(String id) {
        return jdbc.queryForList("SELECT c.id, c.seq, c.label, c.work_type, c.is_required, " + iso("c.confirmed_at") + " AS confirmed_at, "
                + "coalesce(u.full_name, u.username) AS confirmed_by FROM ga_work_permit_checks c LEFT JOIN users u ON u.id = c.confirmed_by_id "
                + "WHERE c.permit_id = :id ORDER BY c.seq, c.id", p("id", id));
    }

    private List<Map<String, Object>> isolations(String id) {
        return jdbc.queryForList("SELECT i.id, i.seq, i.point, i.energy_type, i.method, i.lock_number, "
                + iso("i.isolated_at") + " AS isolated_at, " + iso("i.verified_at") + " AS verified_at, " + iso("i.removed_at") + " AS removed_at, "
                + "coalesce(u1.full_name, u1.username) AS isolated_by, coalesce(u2.full_name, u2.username) AS verified_by, "
                + "coalesce(u3.full_name, u3.username) AS removed_by FROM ga_work_permit_isolations i "
                + "LEFT JOIN users u1 ON u1.id = i.isolated_by_id LEFT JOIN users u2 ON u2.id = i.verified_by_id "
                + "LEFT JOIN users u3 ON u3.id = i.removed_by_id WHERE i.permit_id = :id ORDER BY i.seq, i.id", p("id", id));
    }

    private List<Map<String, Object>> gasTests(String id) {
        return jdbc.queryForList("SELECT g.id, " + iso("g.tested_at") + " AS tested_at, g.o2_pct, g.lel_pct, g.h2s_ppm, g.co_ppm, g.passed, "
                + "g.notes, coalesce(u.full_name, u.username) AS tested_by FROM ga_work_permit_gas_tests g "
                + "LEFT JOIN users u ON u.id = g.tested_by_id WHERE g.permit_id = :id ORDER BY g.tested_at DESC, g.created_at DESC", p("id", id));
    }

    private static String isolationState(Map<String, Object> i) {
        if (i.get("isolated_at") == null) {
            return "Planned";
        }
        if (i.get("removed_at") != null) {
            return "Removed";
        }
        return i.get("verified_at") == null ? "Isolated" : "Verified";
    }

    /** Hal yang menahan izin terbit / dilanjutkan (kosong = siap). */
    private List<String> blockers(String id, Map<String, Object> h, Instant now) {
        List<String> out = new ArrayList<>();
        Instant validTo = inst(h.get("valid_to"));
        if (validTo != null && !validTo.isAfter(now)) {
            out.add("Masa berlaku izin sudah lewat; " + ("Draft".equals(status(h)) ? "ubah masa berlakunya." : "perpanjang dulu."));
        }
        long open = checks(id).stream().filter(c -> Boolean.TRUE.equals(c.get("is_required")) && c.get("confirmed_at") == null).count();
        if (open > 0) {
            out.add(open + " langkah pengamanan wajib belum diperiksa.");
        }
        for (Map<String, Object> i : isolations(id)) {
            switch (isolationState(i)) {
                case "Planned" -> out.add("Titik isolasi " + i.get("point") + " belum dipasang.");
                case "Isolated" -> out.add("Titik isolasi " + i.get("point") + " belum diverifikasi energi nol.");
                case "Removed" -> out.add("Titik isolasi " + i.get("point") + " sudah dilepas; pasang dan verifikasi ulang.");
                default -> {
                }
            }
        }
        if (PermitRules.gasRequired(PermitRules.parseTypes((String) h.get("work_types")))) {
            List<Map<String, Object>> tests = gasTests(id);
            if (tests.isEmpty()) {
                out.add("Uji gas belum dilakukan (wajib untuk pekerjaan panas dan ruang terbatas).");
            } else {
                Map<String, Object> last = tests.get(0);
                if (!Boolean.TRUE.equals(last.get("passed"))) {
                    out.add("Uji gas terakhir gagal; perbaiki kondisi lalu uji ulang.");
                } else if (Duration.between(inst(last.get("tested_at")), now).toMinutes() > PermitRules.GAS_VALID_HOURS * 60L) {
                    out.add("Uji gas terakhir lebih dari " + PermitRules.GAS_VALID_HOURS + " jam lalu; uji ulang.");
                }
            }
        }
        Object wo = h.get("work_order_id");
        if (wo != null) {
            List<Map<String, Object>> w = jdbc.queryForList("SELECT code, status FROM ga_work_orders WHERE id = :id", p("id", wo));
            if (!w.isEmpty() && List.of("CLOSED", "CANCELLED").contains(w.get(0).get("status"))) {
                out.add("Work order " + w.get(0).get("code") + " sudah ditutup atau dibatalkan.");
            }
        }
        return out;
    }

    /** GET /permits/{id} — header, langkah pengamanan, isolasi, uji gas, riwayat, dan syarat terbit/tutup. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + LIST_COLUMNS + ", w.hazards, w.notes, w.crew_count, w.receiver_user_id, "
                + "wo.title AS wo_title, w.issued_by_id, " + iso("w.issued_at") + " AS issued_at, " + iso("w.suspended_at") + " AS suspended_at, "
                + "w.suspend_reason, " + iso("w.handed_back_at") + " AS handed_back_at, w.handed_back_by_id, w.handback_notes, "
                + iso("w.closed_at") + " AS closed_at, w.closed_by_id, " + iso("w.cancelled_at") + " AS cancelled_at, w.cancelled_by_id, "
                + "w.cancel_reason, w.created_by_id" + LIST_FROM + " WHERE w.id = :id", p("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Izin kerja tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        Map<String, Object> out = row(r);
        out.put("workOrderTitle", r.get("wo_title"));
        out.put("hazards", r.get("hazards"));
        out.put("notes", r.get("notes"));
        out.put("crewCount", r.get("crew_count"));
        out.put("receiverUserId", r.get("receiver_user_id"));
        out.put("receiverUserName", userName(r.get("receiver_user_id")));
        out.put("issuedByName", userName(r.get("issued_by_id")));
        out.put("issuedAt", r.get("issued_at"));
        out.put("suspendedAt", r.get("suspended_at"));
        out.put("suspendReason", r.get("suspend_reason"));
        out.put("handedBackAt", r.get("handed_back_at"));
        out.put("handedBackByName", userName(r.get("handed_back_by_id")));
        out.put("handbackNotes", r.get("handback_notes"));
        out.put("closedAt", r.get("closed_at"));
        out.put("closedByName", userName(r.get("closed_by_id")));
        out.put("cancelledAt", r.get("cancelled_at"));
        out.put("cancelledByName", userName(r.get("cancelled_by_id")));
        out.put("cancelReason", r.get("cancel_reason"));
        out.put("createdByName", userName(r.get("created_by_id")));
        List<String> types = PermitRules.parseTypes((String) r.get("work_types"));
        out.put("gasRequired", PermitRules.gasRequired(types));
        out.put("gasValidHours", PermitRules.GAS_VALID_HOURS);
        out.put("maxValidDays", PermitRules.MAX_VALID_DAYS);

        List<Map<String, Object>> checkRows = new ArrayList<>();
        for (Map<String, Object> c : checks(id)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.get("id"));
            m.put("label", c.get("label"));
            m.put("workType", c.get("work_type"));
            m.put("required", c.get("is_required"));
            m.put("confirmed", c.get("confirmed_at") != null);
            m.put("confirmedAt", c.get("confirmed_at"));
            m.put("confirmedByName", c.get("confirmed_by"));
            checkRows.add(m);
        }
        out.put("checks", checkRows);
        List<Map<String, Object>> isoRows = new ArrayList<>();
        for (Map<String, Object> i : isolations(id)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", i.get("id"));
            m.put("point", i.get("point"));
            m.put("energyType", i.get("energy_type"));
            m.put("method", i.get("method"));
            m.put("lockNumber", i.get("lock_number"));
            m.put("state", isolationState(i));
            m.put("isolatedAt", i.get("isolated_at"));
            m.put("isolatedByName", i.get("isolated_by"));
            m.put("verifiedAt", i.get("verified_at"));
            m.put("verifiedByName", i.get("verified_by"));
            m.put("removedAt", i.get("removed_at"));
            m.put("removedByName", i.get("removed_by"));
            isoRows.add(m);
        }
        out.put("isolations", isoRows);
        List<Map<String, Object>> gas = new ArrayList<>();
        for (Map<String, Object> g : gasTests(id)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", g.get("id"));
            m.put("testedAt", g.get("tested_at"));
            m.put("o2Pct", g.get("o2_pct"));
            m.put("lelPct", g.get("lel_pct"));
            m.put("h2sPpm", g.get("h2s_ppm"));
            m.put("coPpm", g.get("co_ppm"));
            m.put("passed", g.get("passed"));
            m.put("notes", g.get("notes"));
            m.put("testedByName", g.get("tested_by"));
            gas.add(m);
        }
        out.put("gasTests", gas);
        out.put("events", jdbc.queryForList("SELECT e.id, e.event, e.notes, coalesce(u.full_name, u.username) AS actor, "
                        + iso("e.created_at") + " AS created_at FROM ga_work_permit_events e LEFT JOIN users u ON u.id = e.actor_id "
                        + "WHERE e.permit_id = :id ORDER BY e.created_at DESC, e.id", p("id", id)).stream()
                .map(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", e.get("id"));
                    m.put("event", e.get("event"));
                    m.put("notes", e.get("notes"));
                    m.put("actorName", e.get("actor"));
                    m.put("createdAt", e.get("created_at"));
                    return m;
                }).toList());
        String st = (String) r.get("status");
        out.put("issueBlockers", List.of("Draft", "Suspended").contains(st) ? blockers(id, r, Instant.now()) : List.of());
        out.put("closeBlockers", isoRows.stream().filter(i -> List.of("Isolated", "Verified").contains(i.get("state")))
                .map(i -> "Titik isolasi " + i.get("point") + " belum dilepas.").toList());
        return out;
    }

    /** GET /permits/work-orders/{woId} — wajib izin, daftar izin WO, dan apakah WO boleh dimulai. */
    @ErpTx(readOnly = true)
    public Map<String, Object> forWorkOrder(String woId) {
        List<Map<String, Object>> wo = jdbc.queryForList("SELECT id, code, status, permit_required FROM ga_work_orders WHERE id = :id", p("id", woId));
        if (wo.isEmpty()) {
            throw ErpException.notFound("Work order tidak ditemukan.");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("workOrderId", woId);
        out.put("required", Boolean.TRUE.equals(wo.get(0).get("permit_required")));
        out.put("permits", jdbc.queryForList("SELECT " + LIST_COLUMNS + LIST_FROM + " WHERE w.work_order_id = :id "
                + "ORDER BY w.created_at DESC", p("id", woId)).stream().map(ErpWorkPermitService::row).toList());
        String blocker = startBlocker(woId);
        out.put("startAllowed", blocker == null);
        out.put("startBlocker", blocker);
        return out;
    }

    // ───────────────────────────── penjaga work order ─────────────────────────────

    /** Keadaan izin untuk pesan penjaga WO: belum terbit / ditangguhkan / kedaluwarsa / baru berlaku mulai … / aktif. */
    private static String state(Map<String, Object> r, Instant now) {
        String st = (String) r.get("status");
        Instant from = inst(r.get("valid_from"));
        Instant to = inst(r.get("valid_to"));
        return switch (st) {
            case "Draft" -> "belum terbit";
            case "Suspended" -> "ditangguhkan";
            case "HandedBack" -> "sudah diserahkan kembali";
            default -> to != null && to.isBefore(now) ? "kedaluwarsa"
                    : from != null && from.isAfter(now) ? "baru berlaku mulai " + fmt(from) : "aktif";
        };
    }

    /** Alasan WO belum boleh dimulai karena izin kerja; null = boleh. */
    String startBlocker(String woId) {
        List<Map<String, Object>> wo = jdbc.queryForList("SELECT permit_required FROM ga_work_orders WHERE id = :id", p("id", woId));
        boolean required = !wo.isEmpty() && Boolean.TRUE.equals(wo.get(0).get("permit_required"));
        List<Map<String, Object>> permits = jdbc.queryForList("SELECT permit_number, status, " + iso("valid_from") + " AS valid_from, "
                + iso("valid_to") + " AS valid_to FROM ga_work_permits WHERE work_order_id = :id AND status IN ('Draft', 'Issued', 'Suspended') "
                + "ORDER BY permit_number", p("id", woId));
        if (permits.isEmpty()) {
            return required ? "Work order ini wajib izin kerja. Terbitkan izin kerja dulu sebelum mulai." : null;
        }
        Instant now = Instant.now();
        List<String> notReady = new ArrayList<>();
        for (Map<String, Object> r : permits) {
            Instant from = inst(r.get("valid_from"));
            Instant to = inst(r.get("valid_to"));
            boolean active = "Issued".equals(r.get("status")) && !from.isAfter(now) && !to.isBefore(now);
            if (!active) {
                notReady.add(r.get("permit_number") + " " + state(r, now));
            }
        }
        return notReady.isEmpty() ? null : "Work order belum bisa dimulai: izin kerja " + String.join(", ", notReady) + ".";
    }

    /** Dipanggil saat WO dimulai (ASSIGNED → IN_PROGRESS). */
    void assertWorkOrderCanStart(String woId) {
        String blocker = startBlocker(woId);
        if (blocker != null) {
            throw ErpException.business(blocker);
        }
    }

    /** Dipanggil saat WO ditutup atau dibatalkan: semua izinnya harus sudah ditutup/dibatalkan. */
    void assertWorkOrderCanFinish(String woId, String action) {
        List<Map<String, Object>> open = jdbc.queryForList("SELECT permit_number, status, " + iso("valid_from") + " AS valid_from, "
                + iso("valid_to") + " AS valid_to FROM ga_work_permits WHERE work_order_id = :id AND status IN ('Draft', 'Issued', 'Suspended', "
                + "'HandedBack') ORDER BY permit_number", p("id", woId));
        if (!open.isEmpty()) {
            Instant now = Instant.now();
            throw ErpException.business("Izin kerja " + String.join(", ", open.stream().map(r -> r.get("permit_number") + " (" + state(r, now) + ")").toList())
                    + " belum ditutup. Tutup atau batalkan izin kerjanya (lepas semua isolasi) sebelum work order " + action + ".");
        }
    }

    /** PUT /permits/work-orders/{woId}/requirement — body {@code { required }}. */
    @ErpTx
    public Map<String, Object> setRequired(String woId, JsonNode body) {
        List<Map<String, Object>> wo = jdbc.queryForList("SELECT status FROM ga_work_orders WHERE id = :id FOR UPDATE", p("id", woId));
        if (wo.isEmpty()) {
            throw ErpException.notFound("Work order tidak ditemukan.");
        }
        if (List.of("CLOSED", "CANCELLED").contains(wo.get(0).get("status"))) {
            throw ErpException.business("Work order sudah ditutup atau dibatalkan.");
        }
        boolean required = body != null && body.path("required").asBoolean(false);
        jdbc.update("UPDATE ga_work_orders SET permit_required = :r, updated_at = " + NOW_UTC + " WHERE id = :id", p("r", required, "id", woId));
        return forWorkOrder(woId);
    }

    // ───────────────────────────── buat & ubah ─────────────────────────────

    private record Header(String workOrderId, String assetId, String title, String location, List<String> types, String hazards,
                          Instant validFrom, Instant validTo, String receiverName, String receiverUserId, String contractor,
                          Integer crewCount, String notes) {
    }

    private Header header(JsonNode b) {
        if (b == null || !b.isObject()) {
            throw ErpException.business("Data izin kerja tidak valid.");
        }
        String woId = text(b, "workOrderId", 64, "Work order");
        String assetId = text(b, "assetId", 64, "Aset");
        if (woId != null) {
            List<Map<String, Object>> wo = jdbc.queryForList("SELECT status, asset_id FROM ga_work_orders WHERE id = :id", p("id", woId));
            if (wo.isEmpty()) {
                throw ErpException.business("Work order tidak ditemukan.");
            }
            if (List.of("CLOSED", "CANCELLED").contains(wo.get(0).get("status"))) {
                throw ErpException.business("Work order sudah ditutup atau dibatalkan.");
            }
            if (assetId == null) {
                assetId = (String) wo.get(0).get("asset_id");
            }
        }
        if (assetId != null && jdbc.queryForList("SELECT id FROM ga_assets WHERE id = :id", p("id", assetId)).isEmpty()) {
            throw ErpException.business("Aset tidak ditemukan.");
        }
        String title = required(b, "title", 200, "Uraian pekerjaan wajib diisi.");
        String location = text(b, "location", 200, "Lokasi");
        if (woId == null && assetId == null && location == null) {
            throw ErpException.business("Isi work order, aset, atau lokasi pekerjaan.");
        }
        List<String> rawTypes = new ArrayList<>();
        JsonNode t = b.get("workTypes");
        if (t != null && t.isArray()) {
            t.forEach(x -> rawTypes.add(x.asText()));
        }
        List<String> types = PermitRules.workTypes(rawTypes);
        Instant from = instant(b, "validFrom", "Awal masa berlaku");
        Instant to = instant(b, "validTo", "Akhir masa berlaku");
        if (from == null || to == null) {
            throw ErpException.business("Masa berlaku izin wajib diisi.");
        }
        validity(from, to);
        String receiver = required(b, "receiverName", 120, "Penanggung jawab pelaksana wajib diisi.");
        String receiverUserId = text(b, "receiverUserId", 64, "Pengguna pelaksana");
        if (receiverUserId != null && jdbc.queryForList("SELECT id FROM users WHERE id = :id", p("id", receiverUserId)).isEmpty()) {
            throw ErpException.business("Pengguna pelaksana tidak ditemukan.");
        }
        Integer crew = null;
        JsonNode c = b.get("crewCount");
        if (c != null && !c.isNull() && !(c.isTextual() && c.asText().isBlank())) {
            if (!c.canConvertToInt() && !(c.isTextual() && c.asText().trim().matches("\\d+"))) {
                throw ErpException.business("Jumlah pekerja harus bilangan bulat.");
            }
            crew = c.isTextual() ? Integer.parseInt(c.asText().trim()) : c.asInt();
            if (crew <= 0) {
                throw ErpException.business("Jumlah pekerja harus lebih dari 0.");
            }
        }
        return new Header(woId, assetId, title, location, types, text(b, "hazards", 1000, "Bahaya"), from, to, receiver, receiverUserId,
                text(b, "contractor", 120, "Kontraktor"), crew, text(b, "notes", 1000, "Catatan"));
    }

    private static void validity(Instant from, Instant to) {
        if (!to.isAfter(from)) {
            throw ErpException.business("Akhir masa berlaku harus setelah awal masa berlaku.");
        }
        if (Duration.between(from, to).compareTo(Duration.ofDays(PermitRules.MAX_VALID_DAYS)) > 0) {
            throw ErpException.business("Masa berlaku izin kerja maksimal " + PermitRules.MAX_VALID_DAYS + " hari.");
        }
    }

    private record CustomCheck(String id, String label, boolean required) {
    }

    private record IsolationInput(String id, String point, String energyType, String method) {
    }

    private static List<CustomCheck> customChecks(JsonNode b) {
        List<CustomCheck> out = new ArrayList<>();
        JsonNode arr = b.get("customChecks");
        if (arr == null || arr.isNull()) {
            return out;
        }
        if (!arr.isArray()) {
            throw ErpException.business("Langkah pengamanan tambahan harus berupa daftar.");
        }
        int k = 0;
        for (JsonNode c : arr) {
            k++;
            String label = text(c, "label", 300, "Langkah pengamanan tambahan " + k);
            if (label == null) {
                throw ErpException.business("Langkah pengamanan tambahan " + k + ": uraian wajib diisi.");
            }
            out.add(new CustomCheck(text(c, "id", 64, "Id"), label, !c.has("required") || c.path("required").asBoolean(true)));
        }
        return out;
    }

    private static List<IsolationInput> isolationInputs(JsonNode b) {
        List<IsolationInput> out = new ArrayList<>();
        JsonNode arr = b.get("isolations");
        if (arr == null || arr.isNull()) {
            return out;
        }
        if (!arr.isArray()) {
            throw ErpException.business("Titik isolasi harus berupa daftar.");
        }
        int k = 0;
        for (JsonNode i : arr) {
            k++;
            String point = text(i, "point", 200, "Titik isolasi " + k);
            if (point == null) {
                throw ErpException.business("Titik isolasi " + k + ": uraian titik wajib diisi.");
            }
            String energy = text(i, "energyType", 20, "Jenis energi");
            if (energy == null || !PermitRules.ENERGY_TYPES.contains(energy)) {
                throw ErpException.business("Titik isolasi " + k + ": jenis energi tidak dikenal.");
            }
            out.add(new IsolationInput(text(i, "id", 64, "Id"), point, energy, text(i, "method", 200, "Cara isolasi")));
        }
        return out;
    }

    private void insertCheck(String permitId, int seq, String label, String workType, boolean required) {
        jdbc.update("INSERT INTO ga_work_permit_checks (id, permit_id, seq, label, work_type, is_required) VALUES (:id, :p, :s, :l, :t, :r)",
                p("id", UUID.randomUUID().toString(), "p", permitId, "s", seq, "l", label, "t", workType, "r", required));
    }

    /**
     * Langkah bawaan mengikuti jenis pekerjaan (yang sudah ada dipertahankan beserta pemeriksaannya), langkah tambahan
     * mengikuti daftar dari form; urutan: bawaan lalu tambahan.
     */
    private void syncChecks(String permitId, List<String> types, List<CustomCheck> custom) {
        List<Map<String, Object>> existing = checks(permitId);
        Map<String, String> templateIds = new HashMap<>();
        Set<String> customIds = new HashSet<>();
        for (Map<String, Object> c : existing) {
            if (c.get("work_type") != null) {
                templateIds.put(c.get("work_type") + "|" + c.get("label"), (String) c.get("id"));
            } else {
                customIds.add((String) c.get("id"));
            }
        }
        int seq = 0;
        Set<String> keep = new HashSet<>();
        for (String[] d : PermitRules.defaultChecks(types)) {
            seq++;
            String id = templateIds.get(d[0] + "|" + d[1]);
            if (id != null) {
                keep.add(id);
                jdbc.update("UPDATE ga_work_permit_checks SET seq = :s WHERE id = :id", p("s", seq, "id", id));
            } else {
                insertCheck(permitId, seq, d[1], d[0], true);
            }
        }
        for (CustomCheck c : custom) {
            seq++;
            if (c.id() != null && customIds.contains(c.id())) {
                keep.add(c.id());
                // Uraian berubah → pemeriksaan sebelumnya tidak berlaku lagi.
                jdbc.update("UPDATE ga_work_permit_checks SET seq = :s, is_required = :r, "
                        + "confirmed_at = CASE WHEN label = :l THEN confirmed_at END, confirmed_by_id = CASE WHEN label = :l THEN confirmed_by_id END, "
                        + "label = :l WHERE id = :id", p("s", seq, "r", c.required(), "l", c.label(), "id", c.id()));
            } else {
                insertCheck(permitId, seq, c.label(), null, c.required());
            }
        }
        for (Map<String, Object> c : existing) {
            if (!keep.contains((String) c.get("id"))) {
                jdbc.update("DELETE FROM ga_work_permit_checks WHERE id = :id", p("id", c.get("id")));
            }
        }
    }

    /** Titik isolasi dari form: yang sudah terpasang tidak boleh diubah/dihapus sebelum dilepas. */
    private void syncIsolations(String permitId, List<IsolationInput> inputs) {
        Map<String, Map<String, Object>> existing = new LinkedHashMap<>();
        isolations(permitId).forEach(i -> existing.put((String) i.get("id"), i));
        Set<String> keep = new HashSet<>();
        int seq = 0;
        for (IsolationInput in : inputs) {
            seq++;
            Map<String, Object> old = in.id() == null ? null : existing.get(in.id());
            if (old == null) {
                jdbc.update("INSERT INTO ga_work_permit_isolations (id, permit_id, seq, point, energy_type, method) VALUES (:id, :p, :s, :pt, :e, :m)",
                        p("id", UUID.randomUUID().toString(), "p", permitId, "s", seq, "pt", in.point(), "e", in.energyType(), "m", in.method()));
                continue;
            }
            keep.add(in.id());
            boolean inPlace = List.of("Isolated", "Verified").contains(isolationState(old));
            boolean changed = !Objects.equals(old.get("point"), in.point()) || !Objects.equals(old.get("energy_type"), in.energyType())
                    || !Objects.equals(old.get("method"), in.method());
            if (inPlace && changed) {
                throw ErpException.business("Titik isolasi " + old.get("point") + " sudah terpasang; lepas dulu sebelum diubah.");
            }
            jdbc.update("UPDATE ga_work_permit_isolations SET seq = :s, point = :pt, energy_type = :e, method = :m WHERE id = :id",
                    p("s", seq, "pt", in.point(), "e", in.energyType(), "m", in.method(), "id", in.id()));
        }
        for (Map<String, Object> old : existing.values()) {
            if (!keep.contains((String) old.get("id"))) {
                if (List.of("Isolated", "Verified").contains(isolationState(old))) {
                    throw ErpException.business("Titik isolasi " + old.get("point") + " sudah terpasang; lepas dulu sebelum dihapus.");
                }
                jdbc.update("DELETE FROM ga_work_permit_isolations WHERE id = :id", p("id", old.get("id")));
            }
        }
    }

    private static Map<String, Object> headerParams(Header h) {
        return p("wo", h.workOrderId(), "asset", h.assetId(), "title", h.title(), "loc", h.location(), "types", String.join(",", h.types()),
                "haz", h.hazards(), "from", h.validFrom().toString(), "to", h.validTo().toString(), "rn", h.receiverName(),
                "ru", h.receiverUserId(), "con", h.contractor(), "crew", h.crewCount(), "notes", h.notes());
    }

    /** POST /permits — izin Draft (langkah bawaan per jenis pekerjaan ikut dibuat); WO-nya ditandai wajib izin. */
    @ErpTx
    public Map<String, Object> create(JsonNode body, String userId) {
        Header h = header(body);
        List<CustomCheck> custom = customChecks(body);
        List<IsolationInput> iso = isolationInputs(body);
        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("PTW", Instant.now(), "ga_work_permits", "permit_number");
        Map<String, Object> params = headerParams(h);
        params.put("id", id);
        params.put("no", number);
        params.put("u", userId);
        jdbc.update("INSERT INTO ga_work_permits (id, permit_number, work_order_id, asset_id, title, location, work_types, hazards, valid_from, "
                + "valid_to, receiver_name, receiver_user_id, contractor, crew_count, notes, status, created_by_id, created_at, updated_at) "
                + "VALUES (:id, :no, :wo, :asset, :title, :loc, :types, :haz, " + utc("from") + ", " + utc("to") + ", :rn, :ru, :con, :crew, :notes, "
                + "'Draft', :u, " + NOW_UTC + ", " + NOW_UTC + ")", params);
        syncChecks(id, h.types(), custom.stream().map(c -> new CustomCheck(null, c.label(), c.required())).toList());
        syncIsolations(id, iso.stream().map(i -> new IsolationInput(null, i.point(), i.energyType(), i.method())).toList());
        if (h.workOrderId() != null) {
            jdbc.update("UPDATE ga_work_orders SET permit_required = TRUE WHERE id = :id", p("id", h.workOrderId()));
        }
        event(id, "Created", null, userId);
        return get(id);
    }

    /** PUT /permits/{id} — hanya Draft; body sama dengan buat (customChecks & isolations membawa id yang sudah ada). */
    @ErpTx
    public Map<String, Object> update(String id, JsonNode body, String userId) {
        Map<String, Object> cur = lock(id);
        requireStatus(cur, "Hanya izin kerja Draft yang bisa diubah.", "Draft");
        Header h = header(body);
        Map<String, Object> params = headerParams(h);
        params.put("id", id);
        jdbc.update("UPDATE ga_work_permits SET work_order_id = :wo, asset_id = :asset, title = :title, location = :loc, work_types = :types, "
                + "hazards = :haz, valid_from = " + utc("from") + ", valid_to = " + utc("to") + ", receiver_name = :rn, receiver_user_id = :ru, "
                + "contractor = :con, crew_count = :crew, notes = :notes, updated_at = " + NOW_UTC + " WHERE id = :id", params);
        syncChecks(id, h.types(), customChecks(body));
        syncIsolations(id, isolationInputs(body));
        if (h.workOrderId() != null) {
            jdbc.update("UPDATE ga_work_orders SET permit_required = TRUE WHERE id = :id", p("id", h.workOrderId()));
        }
        return get(id);
    }

    // ───────────────────────────── pemeriksaan, isolasi, uji gas ─────────────────────────────

    /** POST /permits/{id}/checks/{checkId} — body {@code { confirmed }}; Draft atau Suspended. */
    @ErpTx
    public Map<String, Object> confirmCheck(String id, String checkId, JsonNode body, String userId) {
        Map<String, Object> h = lock(id);
        requireStatus(h, "Langkah pengamanan hanya bisa diperiksa saat izin Draft atau ditangguhkan.", "Draft", "Suspended");
        boolean confirmed = body == null || body.path("confirmed").asBoolean(true);
        int n = jdbc.update("UPDATE ga_work_permit_checks SET confirmed_at = CASE WHEN :c THEN " + NOW_UTC + " END, "
                + "confirmed_by_id = CASE WHEN :c THEN :u END WHERE id = :cid AND permit_id = :id", p("c", confirmed, "u", userId, "cid", checkId, "id", id));
        if (n == 0) {
            throw ErpException.notFound("Langkah pengamanan tidak ditemukan.");
        }
        touch(id);
        return get(id);
    }

    private Map<String, Object> isolation(String id, String isoId) {
        List<Map<String, Object>> rows = isolations(id).stream().filter(i -> isoId.equals(i.get("id"))).toList();
        if (rows.isEmpty()) {
            throw ErpException.notFound("Titik isolasi tidak ditemukan.");
        }
        return rows.get(0);
    }

    /** POST /permits/{id}/isolations/{isoId}/isolate — body {@code { lockNumber }}; Draft atau Suspended. */
    @ErpTx
    public Map<String, Object> isolate(String id, String isoId, JsonNode body, String userId) {
        Map<String, Object> h = lock(id);
        requireStatus(h, "Isolasi hanya bisa dipasang saat izin Draft atau ditangguhkan.", "Draft", "Suspended");
        Map<String, Object> i = isolation(id, isoId);
        if (List.of("Isolated", "Verified").contains(isolationState(i))) {
            throw ErpException.business("Titik isolasi " + i.get("point") + " sudah terpasang.");
        }
        String lockNo = required(body, "lockNumber", 60, "Nomor gembok/tag wajib diisi.");
        jdbc.update("UPDATE ga_work_permit_isolations SET lock_number = :l, isolated_by_id = :u, isolated_at = " + NOW_UTC + ", "
                + "verified_by_id = NULL, verified_at = NULL, removed_by_id = NULL, removed_at = NULL WHERE id = :iso",
                p("l", lockNo, "u", userId, "iso", isoId));
        event(id, "Isolated", i.get("point") + " · " + lockNo, userId);
        touch(id);
        return get(id);
    }

    /** POST /permits/{id}/isolations/{isoId}/verify — energi nol sudah diuji; Draft atau Suspended. */
    @ErpTx
    public Map<String, Object> verify(String id, String isoId, String userId) {
        Map<String, Object> h = lock(id);
        requireStatus(h, "Isolasi hanya bisa diverifikasi saat izin Draft atau ditangguhkan.", "Draft", "Suspended");
        Map<String, Object> i = isolation(id, isoId);
        if (!"Isolated".equals(isolationState(i))) {
            throw ErpException.business("Titik isolasi " + i.get("point")
                    + ("Verified".equals(isolationState(i)) ? " sudah diverifikasi." : " belum terpasang."));
        }
        jdbc.update("UPDATE ga_work_permit_isolations SET verified_by_id = :u, verified_at = " + NOW_UTC + " WHERE id = :iso",
                p("u", userId, "iso", isoId));
        event(id, "Verified", (String) i.get("point"), userId);
        touch(id);
        return get(id);
    }

    /** POST /permits/{id}/isolations/{isoId}/remove — Draft, atau setelah izin diserahkan kembali. */
    @ErpTx
    public Map<String, Object> removeIsolation(String id, String isoId, String userId) {
        Map<String, Object> h = lock(id);
        if (List.of("Issued", "Suspended").contains(status(h))) {
            throw ErpException.business("Isolasi tidak boleh dilepas selama pekerjaan berjalan. Serahkan kembali izin kerja dulu.");
        }
        requireStatus(h, "Isolasi izin ini tidak bisa diubah lagi.", "Draft", "HandedBack");
        Map<String, Object> i = isolation(id, isoId);
        if (!List.of("Isolated", "Verified").contains(isolationState(i))) {
            throw ErpException.business("Titik isolasi " + i.get("point") + " tidak sedang terpasang.");
        }
        jdbc.update("UPDATE ga_work_permit_isolations SET removed_by_id = :u, removed_at = " + NOW_UTC + " WHERE id = :iso",
                p("u", userId, "iso", isoId));
        event(id, "IsolationRemoved", i.get("point") + (i.get("lock_number") == null ? "" : " · " + i.get("lock_number")), userId);
        touch(id);
        return get(id);
    }

    /**
     * POST /permits/{id}/gas-tests — body {@code { o2Pct, lelPct, h2sPpm, coPpm, testedAt?, notes? }}; Draft, Issued, atau
     * Suspended. Gagal saat izin terbit → izin otomatis ditangguhkan.
     */
    @ErpTx
    public Map<String, Object> gasTest(String id, JsonNode body, String userId) {
        Map<String, Object> h = lock(id);
        requireStatus(h, "Uji gas hanya bisa dicatat selama izin belum diserahkan kembali.", "Draft", "Issued", "Suspended");
        BigDecimal o2 = number(body, "o2Pct", "Kadar O2");
        BigDecimal lel = number(body, "lelPct", "Kadar LEL");
        BigDecimal h2s = number(body, "h2sPpm", "Kadar H2S");
        BigDecimal co = number(body, "coPpm", "Kadar CO");
        if (o2.compareTo(BigDecimal.valueOf(100)) > 0 || lel.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw ErpException.business("Kadar O2 dan LEL dalam persen (0–100).");
        }
        Instant testedAt = instant(body, "testedAt", "Waktu uji");
        Instant now = Instant.now();
        if (testedAt == null) {
            testedAt = now;
        }
        if (testedAt.isAfter(now.plus(Duration.ofMinutes(5)))) {
            throw ErpException.business("Waktu uji gas tidak boleh di masa depan.");
        }
        List<String> failures = PermitRules.gasFailures(o2, lel, h2s, co);
        boolean passed = failures.isEmpty();
        jdbc.update("INSERT INTO ga_work_permit_gas_tests (id, permit_id, tested_at, o2_pct, lel_pct, h2s_ppm, co_ppm, passed, notes, tested_by_id, created_at) "
                + "VALUES (:id, :p, " + utc("at") + ", :o2, :lel, :h2s, :co, :ok, :n, :u, " + NOW_UTC + ")",
                p("id", UUID.randomUUID().toString(), "p", id, "at", testedAt.toString(), "o2", o2, "lel", lel, "h2s", h2s, "co", co, "ok", passed,
                        "n", text(body, "notes", 300, "Catatan"), "u", userId));
        event(id, passed ? "GasTestPassed" : "GasTestFailed", passed ? null : String.join("; ", failures), userId);
        if (!passed && "Issued".equals(status(h))) {
            String reason = "Uji gas gagal: " + String.join("; ", failures);
            jdbc.update("UPDATE ga_work_permits SET status = 'Suspended', suspended_at = " + NOW_UTC + ", suspend_reason = :r WHERE id = :id",
                    p("r", reason, "id", id));
            event(id, "Suspended", reason, userId);
        }
        touch(id);
        return get(id);
    }

    // ───────────────────────────── terbit, tangguh, tutup ─────────────────────────────

    private void assertReady(String id, Map<String, Object> h) {
        List<String> b = blockers(id, h, Instant.now());
        if (!b.isEmpty()) {
            throw ErpException.business("Izin kerja belum bisa " + ("Draft".equals(status(h)) ? "diterbitkan" : "dilanjutkan") + ": "
                    + String.join(" ", b));
        }
    }

    /** POST /permits/{id}/issue — Draft → Issued (kapabilitas). */
    @ErpTx
    public Map<String, Object> issue(String id, String userId) {
        Map<String, Object> h = lock(id);
        requireStatus(h, "Hanya izin kerja Draft yang bisa diterbitkan.", "Draft");
        assertReady(id, h);
        jdbc.update("UPDATE ga_work_permits SET status = 'Issued', issued_by_id = :u, issued_at = " + NOW_UTC + ", updated_at = " + NOW_UTC
                + " WHERE id = :id", p("u", userId, "id", id));
        event(id, "Issued", null, userId);
        notifyIssued(id, h, userId);
        return get(id);
    }

    private void notifyIssued(String id, Map<String, Object> h, String actorId) {
        Set<String> to = new LinkedHashSet<>();
        Object wo = h.get("work_order_id");
        if (wo != null) {
            jdbc.queryForList("SELECT assigned_to_id FROM ga_work_orders WHERE id = :id", p("id", wo), String.class).stream()
                    .filter(Objects::nonNull).forEach(to::add);
        }
        if (h.get("receiver_user_id") != null) {
            to.add((String) h.get("receiver_user_id"));
        }
        if (h.get("created_by_id") != null) {
            to.add((String) h.get("created_by_id"));
        }
        to.remove(actorId);
        if (to.isEmpty()) {
            return;
        }
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("permitId", id);
        meta.put("permitNumber", h.get("permit_number"));
        meta.put("woId", wo);
        notifications.notifyUsers(to, new Notice("permit_issued", "Izin Kerja Diterbitkan",
                h.get("permit_number") + " — " + h.get("title") + " diterbitkan oleh " + Objects.requireNonNullElse(userName(actorId), "seseorang")
                        + ", berlaku sampai " + fmt(inst(h.get("valid_to"))) + ".", meta));
    }

    /** POST /permits/{id}/suspend — body {@code { reason }}; Issued → Suspended. */
    @ErpTx
    public Map<String, Object> suspend(String id, JsonNode body, String userId) {
        Map<String, Object> h = lock(id);
        requireStatus(h, "Hanya izin kerja yang sedang terbit yang bisa ditangguhkan.", "Issued");
        String reason = required(body, "reason", 500, "Alasan penangguhan wajib diisi.");
        jdbc.update("UPDATE ga_work_permits SET status = 'Suspended', suspended_at = " + NOW_UTC + ", suspend_reason = :r, updated_at = "
                + NOW_UTC + " WHERE id = :id", p("r", reason, "id", id));
        event(id, "Suspended", reason, userId);
        return get(id);
    }

    /** POST /permits/{id}/resume — Suspended → Issued (kapabilitas); syarat terbit diperiksa ulang. */
    @ErpTx
    public Map<String, Object> resume(String id, String userId) {
        Map<String, Object> h = lock(id);
        requireStatus(h, "Hanya izin kerja yang ditangguhkan yang bisa dilanjutkan.", "Suspended");
        assertReady(id, h);
        jdbc.update("UPDATE ga_work_permits SET status = 'Issued', updated_at = " + NOW_UTC + " WHERE id = :id", p("id", id));
        event(id, "Resumed", null, userId);
        return get(id);
    }

    /** POST /permits/{id}/extend — body {@code { validTo, reason }}; Issued/Suspended (kapabilitas), total maks. 7 hari. */
    @ErpTx
    public Map<String, Object> extend(String id, JsonNode body, String userId) {
        Map<String, Object> h = lock(id);
        requireStatus(h, "Hanya izin kerja yang terbit atau ditangguhkan yang bisa diperpanjang.", "Issued", "Suspended");
        Instant to = instant(body, "validTo", "Akhir masa berlaku");
        if (to == null) {
            throw ErpException.business("Akhir masa berlaku baru wajib diisi.");
        }
        Instant cur = inst(h.get("valid_to"));
        if (!to.isAfter(cur)) {
            throw ErpException.business("Akhir masa berlaku baru harus setelah " + fmt(cur) + ".");
        }
        if (!to.isAfter(Instant.now())) {
            throw ErpException.business("Akhir masa berlaku baru harus di masa depan.");
        }
        validity(inst(h.get("valid_from")), to);
        String reason = required(body, "reason", 500, "Alasan perpanjangan wajib diisi.");
        jdbc.update("UPDATE ga_work_permits SET valid_to = " + utc("to") + ", updated_at = " + NOW_UTC + " WHERE id = :id",
                p("to", to.toString(), "id", id));
        event(id, "Extended", "Sampai " + fmt(to) + " — " + reason, userId);
        return get(id);
    }

    /** POST /permits/{id}/hand-back — body {@code { notes? }}; Issued/Suspended → HandedBack (pekerjaan selesai, area aman). */
    @ErpTx
    public Map<String, Object> handBack(String id, JsonNode body, String userId) {
        Map<String, Object> h = lock(id);
        requireStatus(h, "Hanya izin kerja yang terbit atau ditangguhkan yang bisa diserahkan kembali.", "Issued", "Suspended");
        String notes = text(body, "notes", 500, "Catatan");
        jdbc.update("UPDATE ga_work_permits SET status = 'HandedBack', handed_back_at = " + NOW_UTC + ", handed_back_by_id = :u, "
                + "handback_notes = :n, updated_at = " + NOW_UTC + " WHERE id = :id", p("u", userId, "n", notes, "id", id));
        event(id, "HandedBack", notes, userId);
        return get(id);
    }

    private List<String> inPlace(String id) {
        return isolations(id).stream().filter(i -> List.of("Isolated", "Verified").contains(isolationState(i)))
                .map(i -> (String) i.get("point")).toList();
    }

    /** POST /permits/{id}/close — HandedBack → Closed (kapabilitas) setelah semua isolasi dilepas. */
    @ErpTx
    public Map<String, Object> close(String id, String userId) {
        Map<String, Object> h = lock(id);
        requireStatus(h, "Izin kerja harus diserahkan kembali dulu sebelum ditutup.", "HandedBack");
        List<String> left = inPlace(id);
        if (!left.isEmpty()) {
            throw ErpException.business("Lepas dulu isolasi yang masih terpasang: " + String.join(", ", left) + ".");
        }
        jdbc.update("UPDATE ga_work_permits SET status = 'Closed', closed_at = " + NOW_UTC + ", closed_by_id = :u, updated_at = " + NOW_UTC
                + " WHERE id = :id", p("u", userId, "id", id));
        event(id, "Closed", null, userId);
        return get(id);
    }

    /**
     * POST /permits/{id}/cancel — body {@code { reason }}. Draft: hak ubah; Issued/Suspended: kapabilitas penerbit. Ditolak
     * selama masih ada isolasi terpasang.
     */
    @ErpTx
    public Map<String, Object> cancel(String id, JsonNode body, boolean canIssue, String userId) {
        Map<String, Object> h = lock(id);
        requireStatus(h, "Izin kerja ini tidak bisa dibatalkan.", "Draft", "Issued", "Suspended");
        if (!"Draft".equals(status(h)) && !canIssue) {
            throw ErpException.of(HttpStatus.FORBIDDEN, "Membatalkan izin kerja yang sudah terbit butuh hak penerbit izin kerja.");
        }
        String reason = required(body, "reason", 500, "Alasan pembatalan wajib diisi.");
        List<String> left = inPlace(id);
        if (!left.isEmpty()) {
            throw ErpException.business("Lepas dulu isolasi yang masih terpasang: " + String.join(", ", left)
                    + ". Untuk izin yang sudah terbit, serahkan kembali lalu lepas isolasinya.");
        }
        jdbc.update("UPDATE ga_work_permits SET status = 'Cancelled', cancelled_at = " + NOW_UTC + ", cancelled_by_id = :u, cancel_reason = :r, "
                + "updated_at = " + NOW_UTC + " WHERE id = :id", p("u", userId, "r", reason, "id", id));
        event(id, "Cancelled", reason, userId);
        return get(id);
    }
}
