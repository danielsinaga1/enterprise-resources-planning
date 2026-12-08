package id.neravoxa.erp.project;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static id.neravoxa.erp.project.ProjectSql.CATEGORIES;
import static id.neravoxa.erp.project.ProjectSql.HUNDRED;
import static id.neravoxa.erp.project.ProjectSql.NOW_UTC;
import static id.neravoxa.erp.project.ProjectSql.TAGGED_FROM;
import static id.neravoxa.erp.project.ProjectSql.day;
import static id.neravoxa.erp.project.ProjectSql.iso;
import static id.neravoxa.erp.project.ProjectSql.money;
import static id.neravoxa.erp.project.ProjectSql.num;
import static id.neravoxa.erp.project.ProjectSql.p;
import static id.neravoxa.erp.project.ProjectSql.parseDay;
import static id.neravoxa.erp.project.ProjectSql.required;
import static id.neravoxa.erp.project.ProjectSql.text;

/**
 * Proyek: master, WBS & anggaran, progres fisik, status, dan ringkasan biaya/pendapatan.
 *
 * <pre>
 *   Status     : Planned (bebas diubah) → Active → Completed → Closed (final); Completed bisa dibuka lagi; Planned tanpa
 *                transaksi bisa dibatalkan atau dihapus. Aktivasi/selesai/buka/tutup/batal butuh project.manage.
 *   Anggaran   : biaya per aktivitas × kategori (BAC). Nilai kontrak = pendapatan proyek sebelum PPN.
 *   Realisasi  : baris jurnal bertanda proyek (Submitted). Biaya terikat = sisa BOQ subkontrak aktif proyek.
 *   Metrik     : EAC = maks(BAC, biaya + terikat); progres fisik tertimbang anggaran; EV = progres × BAC; CPI = EV / biaya;
 *                pendapatan diakui (POC biaya) = nilai kontrak × biaya / EAC; selisih tagihan = ditagih − diakui.
 * </pre>
 */
@Service
public class ErpProjectService {

    public static final String MANAGE_CAP = "project.manage";
    static final List<String> STATUSES = List.of("Planned", "Active", "Completed", "Closed", "Cancelled");

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final id.neravoxa.erp.taxation.ErpTaxProfileService taxProfiles;

    public ErpProjectService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers,
                             id.neravoxa.erp.taxation.ErpTaxProfileService taxProfiles) {
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.taxProfiles = taxProfiles;
    }

    /** Parameter mode pajak pembelian untuk {@link #COMMITTED_SUM}. */
    private boolean pkp() {
        return taxProfiles.separatePurchaseTax();
    }

    // ───────────────────────────── kueri bersama ─────────────────────────────

    private static final String COST_SUM = "(SELECT COALESCE(SUM(l.debit - l.credit), 0)" + TAGGED_FROM
            + " WHERE t.project_id = p.id AND a.root_type <> 'REVENUE')";
    private static final String REVENUE_SUM = "(SELECT COALESCE(SUM(l.credit - l.debit), 0)" + TAGGED_FROM
            + " WHERE t.project_id = p.id AND a.root_type = 'REVENUE')";
    /**
     * Sisa BOQ subkontrak aktif yang belum disertifikasi, sebesar biaya yang nanti dibukukan: tanpa mode PKP PPN tidak
     * bisa dikreditkan dan PPh dipotong mengurangi tagihan, jadi sisa × (1 + (PPN − PPh)%); mode PKP = nilai sebelum pajak.
     * Parameter {@code :pkp} (mode PKP pembelian) diisi pemanggil dari {@link #pkp()}.
     */
    static final String COMMITTED_SUM = "(SELECT COALESCE(SUM(GREATEST((SELECT COALESCE(SUM(cl.quantity * cl.rate), 0) FROM purchase_contract_lines cl "
            + "WHERE cl.contract_id = k.id) - (SELECT COALESCE(SUM(x.gross_amount), 0) FROM purchase_contract_certificates x WHERE x.contract_id = k.id "
            + "AND x.status = 'Certified'), 0) * CASE WHEN CAST(:pkp AS boolean) THEN 1 ELSE 1 + (k.tax_pct - k.pph_pct) / 100 END), 0) "
            + "FROM purchase_contracts k WHERE k.project_id = p.id AND k.kind = 'Work' AND k.status = 'Active')";
    private static final String BUDGET_SUM = "(SELECT COALESCE(SUM(b.amount), 0) FROM project_budget_lines b WHERE b.project_id = p.id)";
    private static final String PROGRESS = "(SELECT CASE WHEN SUM(x.bt) > 0 THEN SUM(x.progress_pct * x.bt) / SUM(x.bt) ELSE AVG(x.progress_pct) END "
            + "FROM (SELECT pa.progress_pct, (SELECT COALESCE(SUM(b.amount), 0) FROM project_budget_lines b WHERE b.activity_id = pa.id) AS bt "
            + "FROM project_activities pa WHERE pa.project_id = p.id) x)";

    private static final String ROW_COLUMNS = "p.id, p.project_number, p.name, p.customer_id, c.name AS customer_name, p.manager_user_id, "
            + "coalesce(u.full_name, u.username) AS manager_name, " + day("p.start_date") + " AS start_date, " + day("p.end_date") + " AS end_date, "
            + "p.status, p.contract_value, " + BUDGET_SUM + " AS budget_cost, " + COST_SUM + " AS actual_cost, " + REVENUE_SUM + " AS revenue, "
            + COMMITTED_SUM + " AS committed_cost, " + PROGRESS + " AS progress";
    private static final String FROM = " FROM projects p LEFT JOIN parties c ON c.id = p.customer_id LEFT JOIN users u ON u.id = p.manager_user_id";

    private static BigDecimal pctOf(BigDecimal part, BigDecimal whole) {
        return whole.signum() == 0 ? null : part.multiply(HUNDRED).divide(whole, 1, RoundingMode.HALF_UP);
    }

    /** Metrik biaya/pendapatan proyek dari angka agregat. */
    static Map<String, Object> metrics(BigDecimal contractValue, BigDecimal budget, BigDecimal actual, BigDecimal committed, BigDecimal revenue,
                                       BigDecimal progressPct) {
        Map<String, Object> m = new LinkedHashMap<>();
        BigDecimal eac = budget.max(actual.add(committed));
        BigDecimal ev = Money.round2(budget.multiply(progressPct).divide(HUNDRED, 10, RoundingMode.HALF_UP));
        BigDecimal pocPct = eac.signum() == 0 ? BigDecimal.ZERO : actual.multiply(HUNDRED).divide(eac, 4, RoundingMode.HALF_UP).min(HUNDRED);
        BigDecimal earned = Money.round2(contractValue.multiply(pocPct).divide(HUNDRED, 10, RoundingMode.HALF_UP));
        m.put("contractValue", contractValue);
        m.put("budgetCost", budget);
        m.put("actualCost", actual);
        m.put("committedCost", committed);
        m.put("remainingBudget", budget.subtract(actual).subtract(committed));
        m.put("eac", eac);
        m.put("costPct", pctOf(actual, budget));
        m.put("progressPct", progressPct.setScale(1, RoundingMode.HALF_UP));
        m.put("earnedValue", ev);
        m.put("cpi", actual.signum() == 0 ? null : ev.divide(actual, 2, RoundingMode.HALF_UP));
        m.put("billed", revenue);
        m.put("pocPct", pocPct.setScale(1, RoundingMode.HALF_UP));
        m.put("earnedRevenue", earned);
        m.put("overUnderBilling", revenue.subtract(earned));
        m.put("marginToDate", earned.subtract(actual));
        BigDecimal forecastMargin = contractValue.subtract(eac);
        m.put("forecastMargin", forecastMargin);
        m.put("forecastMarginPct", pctOf(forecastMargin, contractValue));
        m.put("overBudget", budget.signum() > 0 && actual.compareTo(budget) > 0);
        m.put("forecastOverrun", budget.signum() > 0 && eac.compareTo(budget) > 0);
        return m;
    }

    private static Map<String, Object> row(Map<String, Object> r, LocalDate today) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("projectNumber", r.get("project_number"));
        m.put("name", r.get("name"));
        m.put("customerId", r.get("customer_id"));
        m.put("customerName", r.get("customer_name"));
        m.put("managerUserId", r.get("manager_user_id"));
        m.put("managerName", r.get("manager_name"));
        m.put("startDate", r.get("start_date"));
        m.put("endDate", r.get("end_date"));
        m.put("status", r.get("status"));
        LocalDate end = parseDay(r.get("end_date"));
        m.put("late", "Active".equals(r.get("status")) && end.isBefore(today));
        m.put("daysLeft", ChronoUnit.DAYS.between(today, end));
        BigDecimal progress = r.get("progress") == null ? BigDecimal.ZERO : num(r.get("progress"));
        m.putAll(metrics(money(r.get("contract_value")), money(r.get("budget_cost")), money(r.get("actual_cost")), money(r.get("committed_cost")),
                money(r.get("revenue")), progress));
        return m;
    }

    // ───────────────────────────── baca ─────────────────────────────

    /**
     * GET /projects — query: status (Planned|Active|Completed|Closed|Cancelled|Open), customerId, managerUserId, search,
     * page, limit → {@code { data, total, page, limit, summary }}.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        LocalDate today = ProjectSql.today();
        ListQuery.Paging paging = ListQuery.paging(query, 25, 200);
        List<String> where = new ArrayList<>();
        Map<String, Object> params = new HashMap<>();
        params.put("pkp", pkp());
        String status = ListQuery.str(query, "status");
        if (status != null) {
            if ("Open".equals(status)) {
                where.add("p.status IN ('Planned', 'Active')");
            } else if ("Late".equals(status)) {
                where.add("p.status = 'Active' AND p.end_date < CAST(:today AS date)");
                params.put("today", today.toString());
            } else if (STATUSES.contains(status)) {
                where.add("p.status = :status");
                params.put("status", status);
            } else {
                throw ErpException.business("Status proyek tidak dikenal.");
            }
        }
        for (String[] f : new String[][]{{"customerId", "p.customer_id"}, {"managerUserId", "p.manager_user_id"}}) {
            String v = ListQuery.str(query, f[0]);
            if (v != null) {
                where.add(f[1] + " = :" + f[0]);
                params.put(f[0], v);
            }
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.add("(lower(p.project_number) LIKE :q OR lower(p.name) LIKE :q OR lower(coalesce(c.name, '')) LIKE :q)");
            params.put("q", "%" + search.toLowerCase(Locale.ROOT) + "%");
        }
        String filtered = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
        long total = jdbc.queryForObject("SELECT count(*)" + FROM + filtered, params, Long.class);
        params.put("limit", paging.limit());
        params.put("offset", paging.skip());
        List<Map<String, Object>> data = jdbc.queryForList("SELECT " + ROW_COLUMNS + FROM + filtered
                        + " ORDER BY CASE p.status WHEN 'Active' THEN 0 WHEN 'Planned' THEN 1 WHEN 'Completed' THEN 2 ELSE 3 END, p.end_date, "
                        + "p.project_number DESC LIMIT :limit OFFSET :offset", params)
                .stream().map(r -> row(r, today)).toList();

        // Ringkasan seluruh proyek terbuka (tidak mengikuti filter status).
        Map<String, Object> summary = new LinkedHashMap<>();
        int planned = 0;
        int active = 0;
        int completed = 0;
        int late = 0;
        int overBudget = 0;
        BigDecimal activeValue = BigDecimal.ZERO;
        BigDecimal underBilled = BigDecimal.ZERO;
        for (Map<String, Object> r : jdbc.queryForList("SELECT " + ROW_COLUMNS + FROM + " WHERE p.status IN ('Planned', 'Active', 'Completed')",
                p("pkp", pkp()))) {
            Map<String, Object> m = row(r, today);
            switch ((String) m.get("status")) {
                case "Planned" -> planned++;
                case "Active" -> active++;
                default -> completed++;
            }
            if (Boolean.TRUE.equals(m.get("late"))) {
                late++;
            }
            if (Boolean.TRUE.equals(m.get("overBudget")) || Boolean.TRUE.equals(m.get("forecastOverrun"))) {
                overBudget++;
            }
            if (!"Planned".equals(m.get("status"))) {
                activeValue = activeValue.add((BigDecimal) m.get("contractValue"));
                BigDecimal oub = (BigDecimal) m.get("overUnderBilling");
                if (oub.signum() < 0) {
                    underBilled = underBilled.add(oub.negate());
                }
            }
        }
        summary.put("planned", planned);
        summary.put("active", active);
        summary.put("completed", completed);
        summary.put("late", late);
        summary.put("overBudget", overBudget);
        summary.put("contractValue", activeValue);
        summary.put("underBilled", underBilled);
        Map<String, Object> out = new LinkedHashMap<>(ListQuery.result(data, total, paging));
        out.put("summary", summary);
        return out;
    }

    /** GET /projects/options — proyek yang bisa dipilih (Planned/Active/Completed) beserta aktivitasnya. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> options() {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT p.id, p.project_number, p.name, p.status, c.name AS customer_name FROM projects p "
                + "LEFT JOIN parties c ON c.id = p.customer_id WHERE p.status IN ('Planned', 'Active', 'Completed') ORDER BY p.project_number DESC", Map.of())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("projectNumber", r.get("project_number"));
            m.put("name", r.get("name"));
            m.put("status", r.get("status"));
            m.put("customerName", r.get("customer_name"));
            m.put("activities", new ArrayList<Map<String, Object>>());
            out.put((String) r.get("id"), m);
        }
        if (!out.isEmpty()) {
            for (Map<String, Object> a : jdbc.queryForList("SELECT id, project_id, code, name FROM project_activities WHERE project_id IN (:ids) "
                    + "ORDER BY sort_order, code", p("ids", out.keySet()))) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> acts = (List<Map<String, Object>>) out.get(a.get("project_id")).get("activities");
                acts.add(Map.of("id", a.get("id"), "code", a.get("code"), "name", a.get("name")));
            }
        }
        return new ArrayList<>(out.values());
    }

    private Map<String, Object> header(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + ROW_COLUMNS + ", p.revenue_account_id, ra.account_number AS revenue_account_number, "
                + "ra.name AS revenue_account_name, p.tax_pct, p.pph_pct, p.payment_term_days, p.description, " + iso("p.activated_at") + " AS activated_at, "
                + iso("p.completed_at") + " AS completed_at, " + iso("p.closed_at") + " AS closed_at, " + iso("p.cancelled_at") + " AS cancelled_at, "
                + "p.cancel_reason, p.activated_by_id, p.completed_by_id, p.closed_by_id, p.cancelled_by_id, p.created_by_id, " + iso("p.created_at")
                + " AS created_at" + FROM + " LEFT JOIN accounts ra ON ra.id = p.revenue_account_id WHERE p.id = :id", p("id", id, "pkp", pkp()));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Proyek tidak ditemukan.");
        }
        return rows.get(0);
    }

    private String userName(Object id) {
        if (id == null) {
            return null;
        }
        List<String> r = jdbc.queryForList("SELECT coalesce(full_name, username) FROM users WHERE id = :id", p("id", id), String.class);
        return r.isEmpty() ? null : r.get(0);
    }

    /**
     * GET /projects/{id} — header + metrik, aktivitas (anggaran/realisasi per kategori, terikat, progres), total per kategori,
     * realisasi tanpa aktivitas, tren bulanan, dan subkontrak tertaut. Termin ditambahkan controller.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        LocalDate today = ProjectSql.today();
        Map<String, Object> h = header(id);
        Map<String, Object> out = row(h, today);
        out.put("revenueAccountId", h.get("revenue_account_id"));
        out.put("revenueAccountNumber", h.get("revenue_account_number"));
        out.put("revenueAccountName", h.get("revenue_account_name"));
        out.put("taxPct", money(h.get("tax_pct")));
        out.put("pphPct", money(h.get("pph_pct")));
        out.put("paymentTermDays", h.get("payment_term_days"));
        out.put("description", h.get("description"));
        out.put("activatedAt", h.get("activated_at"));
        out.put("activatedByName", userName(h.get("activated_by_id")));
        out.put("completedAt", h.get("completed_at"));
        out.put("completedByName", userName(h.get("completed_by_id")));
        out.put("closedAt", h.get("closed_at"));
        out.put("closedByName", userName(h.get("closed_by_id")));
        out.put("cancelledAt", h.get("cancelled_at"));
        out.put("cancelledByName", userName(h.get("cancelled_by_id")));
        out.put("cancelReason", h.get("cancel_reason"));
        out.put("createdByName", userName(h.get("created_by_id")));
        out.put("createdAt", h.get("created_at"));

        // Anggaran, realisasi, dan biaya terikat per aktivitas × kategori.
        Map<String, Map<String, BigDecimal>> budget = new HashMap<>();
        for (Map<String, Object> b : jdbc.queryForList("SELECT activity_id, category, amount FROM project_budget_lines WHERE project_id = :p", p("p", id))) {
            budget.computeIfAbsent((String) b.get("activity_id"), k -> new HashMap<>()).put((String) b.get("category"), money(b.get("amount")));
        }
        Map<String, Map<String, BigDecimal>> actual = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT COALESCE(t.activity_id, '') AS activity_id, COALESCE(t.category, 'Other') AS category, "
                + "SUM(l.debit - l.credit) AS amt" + TAGGED_FROM + " WHERE t.project_id = :p AND a.root_type <> 'REVENUE' GROUP BY 1, 2", p("p", id))) {
            actual.computeIfAbsent((String) r.get("activity_id"), k -> new HashMap<>()).put((String) r.get("category"), money(r.get("amt")));
        }
        Map<String, BigDecimal> committedByActivity = new HashMap<>();
        List<Map<String, Object>> contracts = new ArrayList<>();
        boolean pkp = pkp();
        for (Map<String, Object> k : jdbc.queryForList("SELECT k.id, k.contract_number, k.kind, k.title, k.status, pt.name AS party_name, k.tax_pct, k.pph_pct, "
                + "k.project_activity_id, pa.code AS activity_code, (SELECT COALESCE(SUM(cl.quantity * cl.rate), 0) FROM purchase_contract_lines cl "
                + "WHERE cl.contract_id = k.id AND cl.quantity IS NOT NULL) AS lines_value, (SELECT COALESCE(SUM(x.gross_amount), 0) FROM "
                + "purchase_contract_certificates x WHERE x.contract_id = k.id AND x.status = 'Certified') AS certified FROM purchase_contracts k "
                + "JOIN parties pt ON pt.id = k.party_id LEFT JOIN project_activities pa ON pa.id = k.project_activity_id WHERE k.project_id = :p "
                + "ORDER BY k.contract_number", p("p", id))) {
            BigDecimal value = money(k.get("lines_value"));
            BigDecimal certified = money(k.get("certified"));
            BigDecimal factor = pkp ? BigDecimal.ONE : BigDecimal.ONE.add(num(k.get("tax_pct")).subtract(num(k.get("pph_pct"))).divide(HUNDRED));
            BigDecimal committed = "Work".equals(k.get("kind")) && "Active".equals(k.get("status"))
                    ? Money.round2(value.subtract(certified).max(BigDecimal.ZERO).multiply(factor)) : BigDecimal.ZERO;
            committedByActivity.merge(k.get("project_activity_id") == null ? "" : (String) k.get("project_activity_id"), committed, BigDecimal::add);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", k.get("id"));
            m.put("contractNumber", k.get("contract_number"));
            m.put("kind", k.get("kind"));
            m.put("title", k.get("title"));
            m.put("status", k.get("status"));
            m.put("partyName", k.get("party_name"));
            m.put("activityId", k.get("project_activity_id"));
            m.put("activityCode", k.get("activity_code"));
            m.put("contractValue", value);
            m.put("certifiedGross", certified);
            m.put("committed", committed);
            contracts.add(m);
        }
        out.put("contracts", contracts);

        List<Map<String, Object>> activities = new ArrayList<>();
        Map<String, BigDecimal[]> byCategory = new LinkedHashMap<>();
        CATEGORIES.forEach(c -> byCategory.put(c, new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO}));
        for (Map<String, Object> a : jdbc.queryForList("SELECT pa.id, pa.code, pa.name, " + day("pa.planned_start") + " AS planned_start, "
                + day("pa.planned_end") + " AS planned_end, pa.progress_pct, pa.notes, " + iso("pa.progress_updated_at") + " AS progress_updated_at, "
                + "coalesce(u.full_name, u.username) AS progress_by FROM project_activities pa LEFT JOIN users u ON u.id = pa.progress_updated_by_id "
                + "WHERE pa.project_id = :p ORDER BY pa.sort_order, pa.code", p("p", id))) {
            String aid = (String) a.get("id");
            Map<String, BigDecimal> b = budget.getOrDefault(aid, Map.of());
            Map<String, BigDecimal> ac = actual.getOrDefault(aid, Map.of());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", aid);
            m.put("code", a.get("code"));
            m.put("name", a.get("name"));
            m.put("plannedStart", a.get("planned_start"));
            m.put("plannedEnd", a.get("planned_end"));
            m.put("progressPct", money(a.get("progress_pct")));
            m.put("progressUpdatedAt", a.get("progress_updated_at"));
            m.put("progressUpdatedByName", a.get("progress_by"));
            m.put("notes", a.get("notes"));
            m.put("late", a.get("planned_end") != null && parseDay(a.get("planned_end")).isBefore(today) && num(a.get("progress_pct")).compareTo(HUNDRED) < 0
                    && "Active".equals(h.get("status")));
            Map<String, BigDecimal> budgetOut = new LinkedHashMap<>();
            Map<String, BigDecimal> actualOut = new LinkedHashMap<>();
            BigDecimal bt = BigDecimal.ZERO;
            BigDecimal at = BigDecimal.ZERO;
            for (String c : CATEGORIES) {
                BigDecimal bv = b.getOrDefault(c, BigDecimal.ZERO);
                BigDecimal av = ac.getOrDefault(c, BigDecimal.ZERO);
                budgetOut.put(c, bv);
                actualOut.put(c, av);
                bt = bt.add(bv);
                at = at.add(av);
                byCategory.get(c)[0] = byCategory.get(c)[0].add(bv);
                byCategory.get(c)[1] = byCategory.get(c)[1].add(av);
            }
            BigDecimal committed = committedByActivity.getOrDefault(aid, BigDecimal.ZERO);
            m.put("budget", budgetOut);
            m.put("budgetTotal", bt);
            m.put("actual", actualOut);
            m.put("actualTotal", at);
            m.put("committed", committed);
            m.put("remaining", bt.subtract(at).subtract(committed));
            m.put("costPct", pctOf(at, bt));
            m.put("overBudget", bt.signum() > 0 && at.compareTo(bt) > 0);
            activities.add(m);
        }
        out.put("activities", activities);
        Map<String, BigDecimal> unassigned = new LinkedHashMap<>();
        BigDecimal unassignedTotal = BigDecimal.ZERO;
        for (String c : CATEGORIES) {
            BigDecimal v = actual.getOrDefault("", Map.of()).getOrDefault(c, BigDecimal.ZERO);
            unassigned.put(c, v);
            unassignedTotal = unassignedTotal.add(v);
            byCategory.get(c)[1] = byCategory.get(c)[1].add(v);
        }
        out.put("unassignedActual", unassigned);
        out.put("unassignedActualTotal", unassignedTotal);
        out.put("unassignedCommitted", committedByActivity.getOrDefault("", BigDecimal.ZERO));
        List<Map<String, Object>> categories = new ArrayList<>();
        byCategory.forEach((c, v) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("category", c);
            m.put("budget", v[0]);
            m.put("actual", v[1]);
            categories.add(m);
        });
        out.put("categories", categories);

        // Tren bulanan biaya & pendapatan (tanggal jurnal zona bisnis).
        int offset = ErpDates.businessOffset().getTotalSeconds();
        out.put("monthly", jdbc.queryForList("SELECT to_char(je.date + interval '" + offset + " seconds', 'YYYY-MM') AS period, "
                + "COALESCE(SUM(CASE WHEN a.root_type = 'REVENUE' THEN 0 ELSE l.debit - l.credit END), 0) AS cost, "
                + "COALESCE(SUM(CASE WHEN a.root_type = 'REVENUE' THEN l.credit - l.debit ELSE 0 END), 0) AS revenue" + TAGGED_FROM
                + " WHERE t.project_id = :p GROUP BY 1 ORDER BY 1", p("p", id)).stream().map(r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("period", r.get("period"));
                    m.put("cost", money(r.get("cost")));
                    m.put("revenue", money(r.get("revenue")));
                    return m;
                }).toList());
        out.put("taggedLines", jdbc.queryForObject("SELECT CAST(count(*) AS int)" + TAGGED_FROM + " WHERE t.project_id = :p", p("p", id), Integer.class));
        return out;
    }

    // ───────────────────────────── buat & ubah ─────────────────────────────

    record Input(String name, String customerId, String managerUserId, LocalDate startDate, LocalDate endDate, BigDecimal contractValue,
                 String revenueAccountId, BigDecimal taxPct, BigDecimal pphPct, Integer paymentTermDays, String description) {
    }

    Input input(JsonNode b) {
        if (b == null || !b.isObject()) {
            throw ErpException.business("Data proyek tidak valid.");
        }
        String name = required(b, "name", 200, "Nama proyek", "Nama proyek wajib diisi.");
        String customerId = text(b, "customerId", 64, "Pelanggan");
        if (customerId != null) {
            List<String> t = jdbc.queryForList("SELECT party_type FROM parties WHERE id = :id", p("id", customerId), String.class);
            if (t.isEmpty()) {
                throw ErpException.business("Pelanggan tidak ditemukan.");
            }
            if (!List.of("Customer", "Both").contains(t.get(0))) {
                throw ErpException.business("Mitra yang dipilih bukan pelanggan.");
            }
        }
        String managerUserId = text(b, "managerUserId", 64, "Manajer proyek");
        if (managerUserId != null) {
            Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM users WHERE id = :id", p("id", managerUserId), Integer.class);
            if (n == null || n == 0) {
                throw ErpException.business("Manajer proyek tidak ditemukan.");
            }
        }
        LocalDate start = ProjectSql.date(b, "startDate", "Tanggal mulai");
        LocalDate end = ProjectSql.date(b, "endDate", "Tanggal selesai");
        if (start == null || end == null) {
            throw ErpException.business("Masa proyek wajib diisi.");
        }
        if (end.isBefore(start)) {
            throw ErpException.business("Tanggal selesai tidak boleh sebelum tanggal mulai.");
        }
        BigDecimal value = ProjectSql.number(b, "contractValue", "Nilai kontrak");
        if (value != null && value.signum() < 0) {
            throw ErpException.business("Nilai kontrak tidak boleh negatif.");
        }
        String revenueAccountId = text(b, "revenueAccountId", 64, "Akun pendapatan");
        if (revenueAccountId != null) {
            List<Map<String, Object>> a = jdbc.queryForList("SELECT root_type, is_group, is_active FROM accounts WHERE id = :id", p("id", revenueAccountId));
            if (a.isEmpty() || !"REVENUE".equals(a.get(0).get("root_type")) || Boolean.TRUE.equals(a.get(0).get("is_group"))
                    || !Boolean.TRUE.equals(a.get(0).get("is_active"))) {
                throw ErpException.business("Akun pendapatan proyek harus akun pendapatan yang bukan grup.");
            }
        }
        return new Input(name, customerId, managerUserId, start, end, value == null ? BigDecimal.ZERO : Money.round2(value), revenueAccountId,
                ProjectSql.pct(b, "taxPct", "PPN"), ProjectSql.pct(b, "pphPct", "PPh"), ProjectSql.integer(b, "paymentTermDays", "Termin pembayaran", 0, 365),
                text(b, "description", 2000, "Keterangan"));
    }

    private static Map<String, Object> headerParams(Input in) {
        Map<String, Object> m = new HashMap<>();
        m.put("name", in.name());
        m.put("customer", in.customerId());
        m.put("manager", in.managerUserId());
        m.put("start", in.startDate().toString());
        m.put("end", in.endDate().toString());
        m.put("value", in.contractValue());
        m.put("revAcc", in.revenueAccountId());
        m.put("tax", in.taxPct());
        m.put("pph", in.pphPct());
        m.put("term", in.paymentTermDays());
        m.put("desc", in.description());
        return m;
    }

    Map<String, Object> lock(String id) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT id, project_number, status, customer_id, contract_value, revenue_account_id, tax_pct, pph_pct, "
                + "payment_term_days, " + day("start_date") + " AS start_date, " + day("end_date") + " AS end_date FROM projects WHERE id = :id FOR UPDATE",
                p("id", id));
        if (r.isEmpty()) {
            throw ErpException.notFound("Proyek tidak ditemukan.");
        }
        return r.get(0);
    }

    private static void assertEditable(Map<String, Object> c) {
        if ("Closed".equals(c.get("status")) || "Cancelled".equals(c.get("status"))) {
            throw ErpException.business("Proyek yang sudah ditutup atau dibatalkan tidak bisa diubah.");
        }
    }

    /** POST /projects — body header (+ activities opsional, seperti PUT /{id}/plan). */
    @ErpTx
    public Map<String, Object> create(JsonNode body, String userId) {
        Input in = input(body);
        String id = UUID.randomUUID().toString();
        Map<String, Object> params = headerParams(in);
        params.put("id", id);
        params.put("no", numbers.generateFor("PRJ", Instant.now(), "projects", "project_number"));
        params.put("u", userId);
        jdbc.update("INSERT INTO projects (id, project_number, name, customer_id, manager_user_id, start_date, end_date, status, contract_value, "
                + "revenue_account_id, tax_pct, pph_pct, payment_term_days, description, created_by_id, created_at, updated_at) VALUES (:id, :no, :name, "
                + ":customer, :manager, CAST(:start AS date), CAST(:end AS date), 'Planned', :value, :revAcc, :tax, :pph, :term, :desc, :u, " + NOW_UTC
                + ", " + NOW_UTC + ")", params);
        if (body.has("activities") && body.get("activities").isArray() && !body.get("activities").isEmpty()) {
            applyPlan(id, body.get("activities"));
        }
        return get(id);
    }

    /** PUT /projects/{id} — ubah header (bukan untuk proyek Closed/Cancelled). */
    @ErpTx
    public Map<String, Object> update(String id, JsonNode body) {
        Map<String, Object> cur = lock(id);
        assertEditable(cur);
        Input in = input(body);
        if (in.customerId() == null && cur.get("customer_id") != null && hasInvoicedMilestones(id)) {
            throw ErpException.business("Pelanggan tidak bisa dikosongkan karena termin proyek sudah ditagih.");
        }
        Map<String, Object> params = headerParams(in);
        params.put("id", id);
        jdbc.update("UPDATE projects SET name = :name, customer_id = :customer, manager_user_id = :manager, start_date = CAST(:start AS date), "
                + "end_date = CAST(:end AS date), contract_value = :value, revenue_account_id = :revAcc, tax_pct = :tax, pph_pct = :pph, "
                + "payment_term_days = :term, description = :desc, updated_at = " + NOW_UTC + " WHERE id = :id", params);
        return get(id);
    }

    boolean hasInvoicedMilestones(String projectId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM project_milestones m JOIN sales_invoices si ON si.id = m.sales_invoice_id "
                + "WHERE m.project_id = :p AND si.status <> 'Cancelled')", p("p", projectId), Boolean.class));
    }

    private boolean hasTaggedLines(String projectId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM journal_line_projects WHERE project_id = :p)", p("p", projectId),
                Boolean.class));
    }

    private boolean hasContracts(String projectId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM purchase_contracts WHERE project_id = :p)", p("p", projectId),
                Boolean.class));
    }

    /** DELETE /projects/{id} — hanya Planned tanpa transaksi (baris jurnal, subkontrak, termin tertagih). */
    @ErpTx
    public void delete(String id) {
        Map<String, Object> cur = lock(id);
        if (!"Planned".equals(cur.get("status"))) {
            throw ErpException.business("Hanya proyek berstatus Rencana yang bisa dihapus.");
        }
        if (hasTaggedLines(id) || hasContracts(id) || hasInvoicedMilestones(id)) {
            throw ErpException.business("Proyek sudah punya transaksi (baris jurnal, subkontrak, atau termin); tidak bisa dihapus.");
        }
        jdbc.update("DELETE FROM projects WHERE id = :id", p("id", id));
    }

    // ───────────────────────────── rencana (WBS & anggaran) ─────────────────────────────

    /**
     * PUT /projects/{id}/plan — body {@code { activities: [{ id?, code, name, plannedStart?, plannedEnd?, notes?, budget: { Material: n, ... } }] }}.
     * Aktivitas lama yang tidak dikirim dihapus (ditolak bila sudah dipakai baris jurnal, termin, atau subkontrak).
     */
    @ErpTx
    public Map<String, Object> savePlan(String id, JsonNode body) {
        Map<String, Object> cur = lock(id);
        assertEditable(cur);
        JsonNode arr = body == null ? null : body.get("activities");
        if (arr == null || !arr.isArray() || arr.isEmpty()) {
            throw ErpException.business("Tambahkan minimal satu aktivitas.");
        }
        applyPlan(id, arr);
        return get(id);
    }

    private void applyPlan(String projectId, JsonNode arr) {
        record Act(String id, String code, String name, LocalDate start, LocalDate end, String notes, Map<String, BigDecimal> budget) {
        }
        List<Act> acts = new ArrayList<>();
        Set<String> codes = new HashSet<>();
        Map<String, Object> existing = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT id, code FROM project_activities WHERE project_id = :p", p("p", projectId))) {
            existing.put((String) r.get("id"), r.get("code"));
        }
        for (JsonNode a : arr) {
            String code = required(a, "code", 30, "Kode aktivitas", "Kode aktivitas wajib diisi.");
            String where = "Aktivitas " + code;
            String name = required(a, "name", 200, where + ": nama", where + ": nama wajib diisi.");
            if (!codes.add(code.toLowerCase(Locale.ROOT))) {
                throw ErpException.business("Kode aktivitas " + code + " dipakai dua kali.");
            }
            String aid = text(a, "id", 64, "Id aktivitas");
            if (aid != null && !existing.containsKey(aid)) {
                throw ErpException.business(where + ": aktivitas tidak ditemukan di proyek ini.");
            }
            LocalDate s = ProjectSql.date(a, "plannedStart", where + ": rencana mulai");
            LocalDate e = ProjectSql.date(a, "plannedEnd", where + ": rencana selesai");
            if (s != null && e != null && e.isBefore(s)) {
                throw ErpException.business(where + ": rencana selesai sebelum rencana mulai.");
            }
            Map<String, BigDecimal> budget = new LinkedHashMap<>();
            JsonNode bn = a.get("budget");
            if (bn != null && !bn.isNull()) {
                if (!bn.isObject()) {
                    throw ErpException.business(where + ": anggaran tidak valid.");
                }
                bn.fieldNames().forEachRemaining(f -> {
                    if (!CATEGORIES.contains(f)) {
                        throw ErpException.business(where + ": kategori anggaran " + f + " tidak dikenal.");
                    }
                });
                for (String c : CATEGORIES) {
                    BigDecimal v = ProjectSql.number(bn, c, where + ": anggaran " + c);
                    if (v != null && v.signum() < 0) {
                        throw ErpException.business(where + ": anggaran tidak boleh negatif.");
                    }
                    if (v != null && v.signum() > 0) {
                        budget.put(c, Money.round2(v));
                    }
                }
            }
            acts.add(new Act(aid, code, name, s, e, text(a, "notes", 500, where + ": catatan"), budget));
        }
        Set<String> kept = new HashSet<>();
        acts.stream().filter(a -> a.id() != null).forEach(a -> kept.add(a.id()));
        for (Map.Entry<String, Object> old : existing.entrySet()) {
            if (kept.contains(old.getKey())) {
                continue;
            }
            Boolean used = jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM journal_line_projects WHERE activity_id = :a) OR EXISTS (SELECT 1 FROM "
                    + "project_milestones WHERE activity_id = :a) OR EXISTS (SELECT 1 FROM purchase_contracts WHERE project_activity_id = :a)",
                    p("a", old.getKey()), Boolean.class);
            if (Boolean.TRUE.equals(used)) {
                throw ErpException.business("Aktivitas " + old.getValue() + " sudah dipakai baris jurnal, termin, atau subkontrak; tidak bisa dihapus.");
            }
            jdbc.update("DELETE FROM project_activities WHERE id = :a", p("a", old.getKey()));
        }
        // Kode unik: kosongkan kode lama dulu agar tukar kode antar aktivitas tidak bentrok.
        jdbc.update("UPDATE project_activities SET code = '~' || id WHERE project_id = :p", p("p", projectId));
        int sort = 0;
        for (Act a : acts) {
            sort++;
            String aid = a.id() != null ? a.id() : UUID.randomUUID().toString();
            Map<String, Object> params = p("id", aid, "p", projectId, "code", a.code(), "name", a.name(), "sort", sort,
                    "s", a.start() == null ? null : a.start().toString(), "e", a.end() == null ? null : a.end().toString(), "notes", a.notes());
            if (a.id() != null) {
                jdbc.update("UPDATE project_activities SET code = :code, name = :name, sort_order = :sort, planned_start = CAST(:s AS date), "
                        + "planned_end = CAST(:e AS date), notes = :notes WHERE id = :id", params);
            } else {
                jdbc.update("INSERT INTO project_activities (id, project_id, code, name, sort_order, planned_start, planned_end, notes) VALUES (:id, :p, "
                        + ":code, :name, :sort, CAST(:s AS date), CAST(:e AS date), :notes)", params);
            }
            jdbc.update("DELETE FROM project_budget_lines WHERE activity_id = :a", p("a", aid));
            for (Map.Entry<String, BigDecimal> b : a.budget().entrySet()) {
                jdbc.update("INSERT INTO project_budget_lines (id, project_id, activity_id, category, amount) VALUES (:id, :p, :a, :c, :v)",
                        p("id", UUID.randomUUID().toString(), "p", projectId, "a", aid, "c", b.getKey(), "v", b.getValue()));
            }
        }
        jdbc.update("UPDATE projects SET updated_at = " + NOW_UTC + " WHERE id = :p", p("p", projectId));
    }

    /** PUT /projects/{id}/progress — body {@code { activities: [{ id, progressPct }] }}; hanya proyek aktif. */
    @ErpTx
    public Map<String, Object> updateProgress(String id, JsonNode body, String userId) {
        Map<String, Object> cur = lock(id);
        if (!"Active".equals(cur.get("status"))) {
            throw ErpException.business("Progres hanya bisa diperbarui saat proyek aktif.");
        }
        JsonNode arr = body == null ? null : body.get("activities");
        if (arr == null || !arr.isArray() || arr.isEmpty()) {
            throw ErpException.business("Isi progres minimal satu aktivitas.");
        }
        for (JsonNode a : arr) {
            String aid = text(a, "id", 64, "Aktivitas");
            List<Map<String, Object>> act = aid == null ? List.of()
                    : jdbc.queryForList("SELECT code, progress_pct FROM project_activities WHERE id = :a AND project_id = :p", p("a", aid, "p", id));
            if (act.isEmpty()) {
                throw ErpException.business("Aktivitas tidak termasuk proyek ini.");
            }
            BigDecimal v = ProjectSql.number(a, "progressPct", "Progres " + act.get(0).get("code"));
            if (v == null || v.signum() < 0 || v.compareTo(HUNDRED) > 0) {
                throw ErpException.business("Progres " + act.get(0).get("code") + " harus 0 sampai 100 persen.");
            }
            if (num(act.get(0).get("progress_pct")).compareTo(Money.round2(v)) != 0) {
                jdbc.update("UPDATE project_activities SET progress_pct = :v, progress_updated_at = " + NOW_UTC + ", progress_updated_by_id = :u "
                        + "WHERE id = :a", p("v", Money.round2(v), "u", userId, "a", aid));
            }
        }
        return get(id);
    }

    // ───────────────────────────── status ─────────────────────────────

    @ErpTx
    public Map<String, Object> activate(String id, String userId) {
        Map<String, Object> c = lock(id);
        if (!"Planned".equals(c.get("status"))) {
            throw ErpException.business("Hanya proyek berstatus Rencana yang bisa diaktifkan.");
        }
        Integer acts = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM project_activities WHERE project_id = :p", p("p", id), Integer.class);
        if (acts == null || acts == 0) {
            throw ErpException.business("Susun minimal satu aktivitas (WBS) sebelum mengaktifkan proyek.");
        }
        jdbc.update("UPDATE projects SET status = 'Active', activated_at = " + NOW_UTC + ", activated_by_id = :u, updated_at = " + NOW_UTC
                + " WHERE id = :id", p("u", userId, "id", id));
        return get(id);
    }

    @ErpTx
    public Map<String, Object> complete(String id, String userId) {
        Map<String, Object> c = lock(id);
        if (!"Active".equals(c.get("status"))) {
            throw ErpException.business("Hanya proyek aktif yang bisa diselesaikan.");
        }
        jdbc.update("UPDATE projects SET status = 'Completed', completed_at = " + NOW_UTC + ", completed_by_id = :u, updated_at = " + NOW_UTC
                + " WHERE id = :id", p("u", userId, "id", id));
        return get(id);
    }

    @ErpTx
    public Map<String, Object> reopen(String id) {
        Map<String, Object> c = lock(id);
        if (!"Completed".equals(c.get("status"))) {
            throw ErpException.business("Hanya proyek yang sudah selesai yang bisa dibuka kembali.");
        }
        jdbc.update("UPDATE projects SET status = 'Active', completed_at = NULL, completed_by_id = NULL, updated_at = " + NOW_UTC + " WHERE id = :id",
                p("id", id));
        return get(id);
    }

    @ErpTx
    public Map<String, Object> close(String id, String userId) {
        Map<String, Object> c = lock(id);
        if (!"Completed".equals(c.get("status"))) {
            throw ErpException.business("Hanya proyek yang sudah selesai yang bisa ditutup.");
        }
        List<String> active = jdbc.queryForList("SELECT contract_number FROM purchase_contracts WHERE project_id = :p AND status IN ('Draft', 'Active') "
                + "ORDER BY contract_number", p("p", id), String.class);
        if (!active.isEmpty()) {
            throw ErpException.business("Masih ada kontrak terbuka untuk proyek ini (" + String.join(", ", active) + "); tutup atau akhiri dulu.");
        }
        jdbc.update("UPDATE projects SET status = 'Closed', closed_at = " + NOW_UTC + ", closed_by_id = :u, updated_at = " + NOW_UTC + " WHERE id = :id",
                p("u", userId, "id", id));
        return get(id);
    }

    @ErpTx
    public Map<String, Object> cancel(String id, JsonNode body, String userId) {
        Map<String, Object> c = lock(id);
        if (!"Planned".equals(c.get("status"))) {
            throw ErpException.business("Hanya proyek berstatus Rencana yang bisa dibatalkan.");
        }
        String reason = required(body, "reason", 500, "Alasan", "Alasan pembatalan wajib diisi.");
        if (hasTaggedLines(id) || hasContracts(id) || hasInvoicedMilestones(id)) {
            throw ErpException.business("Proyek sudah punya transaksi (baris jurnal, subkontrak, atau termin); tidak bisa dibatalkan.");
        }
        jdbc.update("UPDATE projects SET status = 'Cancelled', cancelled_at = " + NOW_UTC + ", cancelled_by_id = :u, cancel_reason = :r, updated_at = "
                + NOW_UTC + " WHERE id = :id", p("u", userId, "r", reason, "id", id));
        return get(id);
    }

    /** Untuk modul lain (kontrak): validasi proyek & aktivitas yang ditautkan. */
    public void assertLinkable(String projectId, String activityId) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT project_number, status FROM projects WHERE id = :id", p("id", projectId));
        if (r.isEmpty()) {
            throw ErpException.business("Proyek tidak ditemukan.");
        }
        if (!List.of("Planned", "Active", "Completed").contains(String.valueOf(r.get(0).get("status")))) {
            throw ErpException.business("Proyek " + r.get(0).get("project_number") + " sudah ditutup atau dibatalkan.");
        }
        if (activityId != null) {
            Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM project_activities WHERE id = :a AND project_id = :p",
                    p("a", activityId, "p", projectId), Integer.class);
            if (n == null || n == 0) {
                throw ErpException.business("Aktivitas tidak termasuk proyek ini.");
            }
        }
    }
}
