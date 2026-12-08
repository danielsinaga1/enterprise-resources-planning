package id.neravoxa.erp.project;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static id.neravoxa.erp.project.ProjectSql.CATEGORIES;
import static id.neravoxa.erp.project.ProjectSql.COST_TYPES;
import static id.neravoxa.erp.project.ProjectSql.NOW_UTC;
import static id.neravoxa.erp.project.ProjectSql.SIGNED;
import static id.neravoxa.erp.project.ProjectSql.money;
import static id.neravoxa.erp.project.ProjectSql.p;
import static id.neravoxa.erp.project.ProjectSql.text;

/**
 * Penandaan proyek per baris jurnal (journal_line_projects).
 *
 * <pre>
 *   Sumber    : Bulk (penandaan massal di halaman proyek), Document (invoice termin, sertifikat subkontrak), Manual.
 *   Akun      : pendapatan & beban; akun aset hanya lewat dokumen (mis. aset dalam penyelesaian dari subkontrak).
 *   Kategori  : biaya = pilihan pengguna → aturan akun (account_project_categories) → Other; pendapatan tanpa kategori.
 *   Proyek    : hanya Planned/Active/Completed yang menerima tanda; tanda pada proyek Closed/Cancelled terkunci.
 * </pre>
 */
@Service
public class ErpProjectLedgerService {

    private final NamedParameterJdbcTemplate jdbc;

    public ErpProjectLedgerService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ───────────────────────────── validasi ─────────────────────────────

    /** Proyek yang boleh menerima tanda baris jurnal; kembalikan nomor proyek. */
    public String assertTaggable(String projectId) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT project_number, status FROM projects WHERE id = :id", p("id", projectId));
        if (r.isEmpty()) {
            throw ErpException.business("Proyek tidak ditemukan.");
        }
        String status = (String) r.get(0).get("status");
        if ("Closed".equals(status) || "Cancelled".equals(status)) {
            throw ErpException.business("Proyek " + r.get(0).get("project_number") + " sudah " + ("Closed".equals(status) ? "ditutup" : "dibatalkan")
                    + "; baris jurnal tidak bisa ditandai ke proyek ini.");
        }
        return (String) r.get(0).get("project_number");
    }

    public void assertActivity(String projectId, String activityId) {
        if (activityId == null) {
            return;
        }
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM project_activities WHERE id = :a AND project_id = :p",
                p("a", activityId, "p", projectId), Integer.class);
        if (n == null || n == 0) {
            throw ErpException.business("Aktivitas tidak termasuk proyek ini.");
        }
    }

    private String defaultCategory(String accountId) {
        List<String> r = jdbc.queryForList("SELECT category FROM account_project_categories WHERE account_id = :a", p("a", accountId), String.class);
        return r.isEmpty() ? "Other" : r.get(0);
    }

    // ───────────────────────────── penandaan ─────────────────────────────

    void tagLine(String lineId, String projectId, String activityId, String category, String source, String userId) {
        jdbc.update("INSERT INTO journal_line_projects (journal_entry_account_id, project_id, activity_id, category, source, assigned_by_id, assigned_at) "
                + "VALUES (:l, :p, :a, :c, :s, :u, " + NOW_UTC + ") ON CONFLICT (journal_entry_account_id) DO UPDATE SET project_id = EXCLUDED.project_id, "
                + "activity_id = EXCLUDED.activity_id, category = EXCLUDED.category, source = EXCLUDED.source, assigned_by_id = EXCLUDED.assigned_by_id, "
                + "assigned_at = EXCLUDED.assigned_at", p("l", lineId, "p", projectId, "a", activityId, "c", category, "s", source, "u", userId));
    }

    /** Baris jurnal manual (form Jurnal Umum): hanya akun pendapatan/beban; proyek harus terbuka. */
    public void tagManualLine(String lineId, String rootType, String accountId, String projectId, String activityId, String userId) {
        if (!"REVENUE".equals(rootType) && !"EXPENSE".equals(rootType)) {
            throw ErpException.business("Proyek hanya untuk baris akun pendapatan atau beban.");
        }
        assertTaggable(projectId);
        assertActivity(projectId, activityId);
        tagLine(lineId, projectId, activityId, "REVENUE".equals(rootType) ? null : defaultCategory(accountId), "Manual", userId);
    }

    /**
     * Tandai baris jurnal dokumen ({@code entryNumber}) ke proyek: baris dengan akun di {@code accountIds} (bila diisi)
     * atau berjenis {@code rootTypes}. Kategori untuk baris biaya: {@code category}, atau aturan akun; pendapatan tanpa
     * kategori. Dipakai invoice termin proyek dan sertifikat subkontrak. Mengembalikan jumlah baris yang ditandai.
     */
    public int tagJournal(String entryNumber, String projectId, String activityId, String category, Collection<String> accountIds,
                          Collection<String> rootTypes, String userId) {
        assertTaggable(projectId);
        assertActivity(projectId, activityId);
        StringBuilder sql = new StringBuilder("SELECT l.id, l.account_id, a.root_type FROM journal_entry_accounts l JOIN journal_entries je ON je.id = l.journal_entry_id "
                + "JOIN accounts a ON a.id = l.account_id WHERE je.entry_number = :no");
        Map<String, Object> params = new HashMap<>(p("no", entryNumber));
        if (accountIds != null && !accountIds.isEmpty()) {
            sql.append(" AND l.account_id IN (:accounts)");
            params.put("accounts", accountIds);
        }
        if (rootTypes != null && !rootTypes.isEmpty()) {
            sql.append(" AND a.root_type IN (:types)");
            params.put("types", rootTypes);
        }
        int n = 0;
        for (Map<String, Object> r : jdbc.queryForList(sql.toString(), params)) {
            boolean revenue = "REVENUE".equals(r.get("root_type"));
            String cat = revenue ? null : category != null ? category : defaultCategory((String) r.get("account_id"));
            tagLine((String) r.get("id"), projectId, activityId, cat, "Document", userId);
            n++;
        }
        return n;
    }

    private static final String LINE_FROM = " FROM journal_entry_accounts l JOIN journal_entries je ON je.id = l.journal_entry_id AND je.status = 'Submitted' "
            + "JOIN accounts a ON a.id = l.account_id LEFT JOIN journal_line_projects t ON t.journal_entry_account_id = l.id "
            + "LEFT JOIN projects pr ON pr.id = t.project_id LEFT JOIN project_activities pa ON pa.id = t.activity_id";

    /**
     * GET /projects/lines (?projectId, activityId, status=untagged|tagged|all, rootType=EXPENSE|REVENUE, accountId, startDate,
     * endDate, search, page, limit) — baris pendapatan/beban (dan baris aset yang sudah bertanda proyek).
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> lines(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> params = new HashMap<>();
        StringBuilder where = new StringBuilder(" WHERE (a.root_type IN ('REVENUE', 'EXPENSE') OR t.project_id IS NOT NULL)");
        String projectId = ListQuery.str(query, "projectId");
        String status = ListQuery.str(query, "status");
        if (status == null) {
            status = projectId != null ? "all" : "untagged";
        }
        switch (status) {
            case "untagged" -> where.append(" AND t.project_id IS NULL");
            case "tagged" -> where.append(" AND t.project_id IS NOT NULL");
            case "all" -> { }
            default -> throw ErpException.business("Filter status baris tidak dikenal.");
        }
        if (projectId != null) {
            where.append(" AND t.project_id = :project");
            params.put("project", projectId);
        }
        String activityId = ListQuery.str(query, "activityId");
        if (activityId != null) {
            if ("none".equals(activityId)) {
                where.append(" AND t.project_id IS NOT NULL AND t.activity_id IS NULL");
            } else {
                where.append(" AND t.activity_id = :activity");
                params.put("activity", activityId);
            }
        }
        String rootType = ListQuery.str(query, "rootType");
        if (rootType != null) {
            if (!List.of("EXPENSE", "REVENUE").contains(rootType)) {
                throw ErpException.business("Jenis akun tidak dikenal.");
            }
            where.append(rootType.equals("EXPENSE") ? " AND a.root_type <> 'REVENUE'" : " AND a.root_type = 'REVENUE'");
        }
        String accountId = ListQuery.str(query, "accountId");
        if (accountId != null) {
            where.append(" AND l.account_id = :account");
            params.put("account", accountId);
        }
        for (String[] f : new String[][]{{"startDate", ">="}, {"endDate", "<"}}) {
            String raw = ListQuery.str(query, f[0]);
            if (raw == null) {
                continue;
            }
            LocalDate d;
            try {
                d = LocalDate.parse(raw.substring(0, Math.min(10, raw.length())));
            } catch (RuntimeException e) {
                throw ErpException.business("Format tanggal harus YYYY-MM-DD.");
            }
            if (f[0].equals("endDate")) {
                d = d.plusDays(1);
            }
            // Tanggal jurnal = awal hari bisnis dalam UTC; bandingkan per tanggal zona bisnis.
            where.append(" AND (je.date + interval '").append(id.neravoxa.erp.core.ErpDates.businessOffset().getTotalSeconds())
                    .append(" seconds') ").append(f[1]).append(" CAST(:").append(f[0]).append(" AS date)");
            params.put(f[0], d.toString());
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (je.entry_number ILIKE :like OR je.narration ILIKE :like OR l.description ILIKE :like OR a.name ILIKE :like "
                    + "OR a.account_number ILIKE :like OR pr.project_number ILIKE :like)");
            params.put("like", "%" + search + "%");
        }
        Map<String, Object> agg = jdbc.queryForMap("SELECT CAST(count(*) AS int) AS n, "
                + "COALESCE(SUM(CASE WHEN a.root_type = 'REVENUE' THEN 0 ELSE l.debit - l.credit END), 0) AS cost, "
                + "COALESCE(SUM(CASE WHEN a.root_type = 'REVENUE' THEN l.credit - l.debit ELSE 0 END), 0) AS revenue" + LINE_FROM + where, params);
        params.put("limit", paging.limit());
        params.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT l.id, je.entry_number AS \"entryNumber\", to_char(je.date + interval '"
                + id.neravoxa.erp.core.ErpDates.businessOffset().getTotalSeconds() + " seconds', 'YYYY-MM-DD') AS date, je.narration, l.description, "
                + "a.id AS \"accountId\", a.account_number AS \"accountNumber\", a.name AS \"accountName\", a.root_type AS \"rootType\", l.debit, l.credit, "
                + SIGNED + " AS amount, t.project_id AS \"projectId\", pr.project_number AS \"projectNumber\", pr.name AS \"projectName\", "
                + "pr.status AS \"projectStatus\", t.activity_id AS \"activityId\", pa.code AS \"activityCode\", pa.name AS \"activityName\", t.category, t.source"
                + LINE_FROM + where + " ORDER BY je.date DESC, je.entry_number DESC, l.id LIMIT :limit OFFSET :offset", params);
        rows.forEach(x -> {
            x.put("debit", money(x.get("debit")));
            x.put("credit", money(x.get("credit")));
            x.put("amount", money(x.get("amount")));
        });
        Map<String, Object> out = new LinkedHashMap<>(ListQuery.result(rows, ((Number) agg.get("n")).longValue(), paging));
        out.put("totalCost", money(agg.get("cost")));
        out.put("totalRevenue", money(agg.get("revenue")));
        return out;
    }

    /**
     * POST /projects/lines/assign — body {@code { lineIds, projectId|null, activityId?, category? }}: tandai (atau hapus
     * tanda bila projectId kosong) baris pendapatan/beban.
     */
    @ErpTx
    public Map<String, Object> assign(JsonNode body, String userId) {
        JsonNode arr = body == null ? null : body.get("lineIds");
        if (arr == null || !arr.isArray() || arr.isEmpty()) {
            throw ErpException.business("Pilih minimal satu baris jurnal.");
        }
        if (arr.size() > 1000) {
            throw ErpException.business("Maksimal 1.000 baris sekali tandai.");
        }
        List<String> ids = new ArrayList<>();
        arr.forEach(x -> ids.add(x.asText()));
        String projectId = text(body, "projectId", 64, "Proyek");
        String activityId = text(body, "activityId", 64, "Aktivitas");
        String category = text(body, "category", 20, "Kategori biaya");
        ProjectSql.checkCategory(category);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT l.id, l.account_id, a.root_type, t.project_id, pr.project_number, pr.status "
                + "FROM journal_entry_accounts l JOIN accounts a ON a.id = l.account_id LEFT JOIN journal_line_projects t ON t.journal_entry_account_id = l.id "
                + "LEFT JOIN projects pr ON pr.id = t.project_id WHERE l.id IN (:ids)", p("ids", ids));
        if (rows.size() != ids.size()) {
            throw ErpException.business("Sebagian baris jurnal tidak ditemukan.");
        }
        for (Map<String, Object> r : rows) {
            boolean pl = List.of("REVENUE", "EXPENSE").contains(String.valueOf(r.get("root_type")));
            if (!pl && r.get("project_id") == null) {
                throw ErpException.business("Proyek hanya untuk baris akun pendapatan atau beban.");
            }
            if ("Closed".equals(r.get("status")) || "Cancelled".equals(r.get("status"))) {
                throw ErpException.business("Baris jurnal sudah ditandai ke proyek " + r.get("project_number") + " yang sudah "
                        + ("Closed".equals(r.get("status")) ? "ditutup" : "dibatalkan") + "; tandanya tidak bisa diubah.");
            }
        }
        if (projectId == null) {
            int n = jdbc.update("DELETE FROM journal_line_projects WHERE journal_entry_account_id IN (:ids)", p("ids", ids));
            return Map.of("updated", n);
        }
        assertTaggable(projectId);
        assertActivity(projectId, activityId);
        int n = 0;
        for (Map<String, Object> r : rows) {
            boolean revenue = "REVENUE".equals(r.get("root_type"));
            String cat = revenue ? null : category != null ? category : defaultCategory((String) r.get("account_id"));
            tagLine((String) r.get("id"), projectId, activityId, cat, "Bulk", userId);
            n++;
        }
        return Map.of("updated", n);
    }

    // ───────────────────────────── aturan kategori ─────────────────────────────

    /** GET /projects/category-rules — kategori biaya bawaan per akun beban/aset. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> categoryRules() {
        return jdbc.queryForList("SELECT r.account_id AS \"accountId\", a.account_number AS \"accountNumber\", a.name AS \"accountName\", r.category "
                + "FROM account_project_categories r JOIN accounts a ON a.id = r.account_id ORDER BY a.account_number", Map.of());
    }

    /** PUT /projects/category-rules/{accountId} — body {@code { category|null }}. Berlaku untuk penandaan berikutnya. */
    @ErpTx
    public List<Map<String, Object>> setCategoryRule(String accountId, JsonNode body, String userId) {
        List<Map<String, Object>> a = jdbc.queryForList("SELECT root_type, is_group FROM accounts WHERE id = :id", p("id", accountId));
        if (a.isEmpty() || Boolean.TRUE.equals(a.get(0).get("is_group"))) {
            throw ErpException.business("Akun tidak ditemukan atau berupa akun induk.");
        }
        if (!COST_TYPES.contains(String.valueOf(a.get(0).get("root_type")))) {
            throw ErpException.business("Kategori biaya proyek hanya untuk akun beban atau aset.");
        }
        String category = text(body, "category", 20, "Kategori biaya");
        if (category == null) {
            jdbc.update("DELETE FROM account_project_categories WHERE account_id = :a", p("a", accountId));
        } else {
            if (!CATEGORIES.contains(category)) {
                throw ErpException.business("Kategori biaya tidak dikenal.");
            }
            jdbc.update("INSERT INTO account_project_categories (account_id, category, updated_by_id, updated_at) VALUES (:a, :c, :u, " + NOW_UTC
                    + ") ON CONFLICT (account_id) DO UPDATE SET category = EXCLUDED.category, updated_by_id = EXCLUDED.updated_by_id, "
                    + "updated_at = EXCLUDED.updated_at", p("a", accountId, "c", category, "u", userId));
        }
        return categoryRules();
    }
}
