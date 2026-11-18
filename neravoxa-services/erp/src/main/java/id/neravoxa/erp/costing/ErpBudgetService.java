package id.neravoxa.erp.costing;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static id.neravoxa.erp.costing.CostSql.PL_TYPES;
import static id.neravoxa.erp.costing.CostSql.SIGNED;
import static id.neravoxa.erp.costing.CostSql.blankToNull;
import static id.neravoxa.erp.costing.CostSql.has;
import static id.neravoxa.erp.costing.CostSql.map;
import static id.neravoxa.erp.costing.CostSql.money;

/**
 * Anggaran per tahun fiskal × akun pendapatan/beban × (opsional) pusat biaya × bulan.
 *
 * <pre>
 *   Draft     : baris bisa diubah (disimpan utuh sekaligus).
 *   Approved  : terkunci; dibuka kembali oleh pemegang approval.decide.
 *   Realisasi : baris jurnal Submitted di periode yang sama (beban = debit − kredit, pendapatan = kredit − debit); bila
 *               baris anggaran berpusat biaya, realisasi hanya dari baris jurnal yang ditandai pusat biaya itu.
 * </pre>
 */
@Service
public class ErpBudgetService {

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpCostCenterService costCenters;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpBudgetService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpCostCenterService costCenters) {
        this.jdbc = jdbc;
        this.costCenters = costCenters;
    }

    record Fy(String id, String name, LocalDate start, LocalDate end) {
        List<String> periods() {
            List<String> out = new ArrayList<>();
            for (YearMonth m = YearMonth.from(start); !m.isAfter(YearMonth.from(end)); m = m.plusMonths(1)) {
                out.add(m.toString());
            }
            return out;
        }
    }

    private Fy fiscalYear(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, name, to_char(start_date, 'YYYY-MM-DD') AS s, to_char(end_date, 'YYYY-MM-DD') AS e "
                + "FROM fiscal_years WHERE id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.business("Tahun fiskal tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        return new Fy(id, (String) r.get("name"), LocalDate.parse((String) r.get("s")), LocalDate.parse((String) r.get("e")));
    }

    private static final String COLUMNS = "b.id, b.fiscal_year_id AS \"fiscalYearId\", f.name AS \"fiscalYearName\", b.name, b.status, b.notes, "
            + "u.full_name AS \"approvedByName\", to_char(b.approved_at, 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"') AS \"approvedAt\", "
            + "(SELECT COALESCE(SUM(x.amount), 0) FROM budget_lines x JOIN accounts xa ON xa.id = x.account_id WHERE x.budget_id = b.id "
            + "AND xa.root_type = 'EXPENSE') AS \"expenseTotal\", (SELECT COALESCE(SUM(x.amount), 0) FROM budget_lines x JOIN accounts xa ON xa.id = x.account_id "
            + "WHERE x.budget_id = b.id AND xa.root_type = 'REVENUE') AS \"revenueTotal\", "
            + "to_char(b.updated_at, 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"') AS \"updatedAt\"";
    private static final String FROM = " FROM budgets b JOIN fiscal_years f ON f.id = b.fiscal_year_id LEFT JOIN users u ON u.id = b.approved_by_id";

    private static void shape(Map<String, Object> r) {
        r.put("expenseTotal", money(r.get("expenseTotal")));
        r.put("revenueTotal", money(r.get("revenueTotal")));
    }

    /** GET /cost-accounting/budgets. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " ORDER BY f.start_date DESC, b.name", map());
        rows.forEach(ErpBudgetService::shape);
        return rows;
    }

    private Map<String, Object> header(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE b.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Anggaran tidak ditemukan.");
        }
        shape(rows.get(0));
        return rows.get(0);
    }

    /** GET /cost-accounting/budgets/:id — header, periode tahun fiskal, dan baris per akun × pusat biaya (nilai per bulan). */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        Map<String, Object> h = header(id);
        Fy fy = fiscalYear((String) h.get("fiscalYearId"));
        Map<String, Map<String, Object>> rows = new LinkedHashMap<>();
        for (Map<String, Object> l : jdbc.queryForList("SELECT l.account_id, a.account_number, a.name, a.root_type, l.cost_center_id, c.code, c.name AS cname, "
                + "l.period, l.amount FROM budget_lines l JOIN accounts a ON a.id = l.account_id LEFT JOIN ga_cost_centers c ON c.id = l.cost_center_id "
                + "WHERE l.budget_id = :id ORDER BY a.account_number, c.code NULLS FIRST, l.period", map("id", id))) {
            String key = l.get("account_id") + "|" + (l.get("cost_center_id") == null ? "" : l.get("cost_center_id"));
            Map<String, Object> row = rows.computeIfAbsent(key, k -> map("accountId", l.get("account_id"), "accountNumber", l.get("account_number"),
                    "accountName", l.get("name"), "rootType", l.get("root_type"), "costCenterId", l.get("cost_center_id"), "costCenterCode", l.get("code"),
                    "costCenterName", l.get("cname"), "amounts", new LinkedHashMap<String, BigDecimal>()));
            @SuppressWarnings("unchecked")
            Map<String, BigDecimal> amounts = (Map<String, BigDecimal>) row.get("amounts");
            amounts.put((String) l.get("period"), money(l.get("amount")));
        }
        h.put("periods", fy.periods());
        h.put("rows", new ArrayList<>(rows.values()));
        return h;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record HeaderInput(String fiscalYearId, String name, String notes, String copyFromId) {
        public static HeaderInput parse(JsonNode raw) {
            HeaderInput b = CostSql.bind(raw, HeaderInput.class);
            if (!has(b.name()) || b.name().trim().length() > 100) {
                throw ErpException.business("Nama anggaran wajib diisi (maksimal 100 karakter).");
            }
            return b;
        }
    }

    /** POST /cost-accounting/budgets — opsional salin baris dari anggaran lain (periode digeser ke tahun fiskal baru). */
    @ErpTx
    public Map<String, Object> create(HeaderInput b, String userId) {
        if (!has(b.fiscalYearId())) {
            throw ErpException.business("Tahun fiskal wajib dipilih.");
        }
        Fy fy = fiscalYear(b.fiscalYearId());
        assertUniqueName(b.fiscalYearId(), b.name().trim(), null);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO budgets (id, fiscal_year_id, name, status, notes, created_by_id, created_at, updated_at) VALUES (:id, :fy, :n, 'Draft', :notes, "
                + ":uid, " + CostSql.NOW_UTC + ", " + CostSql.NOW_UTC + ")", map("id", id, "fy", fy.id(), "n", b.name().trim(), "notes", blankToNull(b.notes()),
                "uid", userId));
        if (has(b.copyFromId())) {
            Map<String, Object> src = header(b.copyFromId());
            List<String> from = fiscalYear((String) src.get("fiscalYearId")).periods();
            List<String> to = fy.periods();
            for (Map<String, Object> l : jdbc.queryForList("SELECT account_id, cost_center_id, period, amount FROM budget_lines WHERE budget_id = :id",
                    map("id", b.copyFromId()))) {
                int idx = from.indexOf((String) l.get("period"));
                if (idx < 0 || idx >= to.size()) {
                    continue;
                }
                jdbc.update("INSERT INTO budget_lines (id, budget_id, account_id, cost_center_id, period, amount) VALUES (:id, :b, :a, :c, :p, :amt)",
                        map("id", UUID.randomUUID().toString(), "b", id, "a", l.get("account_id"), "c", l.get("cost_center_id"), "p", to.get(idx),
                                "amt", l.get("amount")));
            }
        }
        return get(id);
    }

    private void assertUniqueName(String fyId, String name, String selfId) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM budgets WHERE fiscal_year_id = :fy AND lower(name) = lower(:n) AND id <> :self",
                map("fy", fyId, "n", name, "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Nama anggaran sudah dipakai di tahun fiskal ini.");
        }
    }

    private static void assertDraft(Map<String, Object> h) {
        if (!"Draft".equals(h.get("status"))) {
            throw ErpException.business("Anggaran yang sudah disetujui terkunci. Buka kembali dulu untuk mengubahnya.");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LineInput(String accountId, String costCenterId, Map<String, BigDecimal> amounts) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LinesInput(String name, String notes, List<LineInput> rows) {
        public static LinesInput parse(JsonNode raw) {
            LinesInput b = CostSql.bind(raw, LinesInput.class);
            if (b.rows() == null) {
                throw ErpException.business("Baris anggaran wajib diisi.");
            }
            if (b.rows().size() > 2000) {
                throw ErpException.business("Maksimal 2.000 baris anggaran.");
            }
            return b;
        }
    }

    /** PUT /cost-accounting/budgets/:id — nama/catatan dan seluruh baris (diganti utuh). Hanya Draft. */
    @ErpTx
    public Map<String, Object> save(String id, LinesInput b) {
        Map<String, Object> h = header(id);
        assertDraft(h);
        Fy fy = fiscalYear((String) h.get("fiscalYearId"));
        Set<String> periods = new HashSet<>(fy.periods());
        if (has(b.name())) {
            assertUniqueName(fy.id(), b.name().trim(), id);
        }
        Set<String> seen = new HashSet<>();
        Set<String> accountIds = new HashSet<>();
        for (LineInput l : b.rows()) {
            if (l == null || !has(l.accountId())) {
                throw ErpException.business("Setiap baris anggaran wajib memilih akun.");
            }
            if (!seen.add(l.accountId() + "|" + (has(l.costCenterId()) ? l.costCenterId() : ""))) {
                throw ErpException.business("Akun dan pusat biaya yang sama muncul lebih dari sekali.");
            }
            accountIds.add(l.accountId());
            if (has(l.costCenterId())) {
                costCenters.assertCostCenter(l.costCenterId());
            }
            if (l.amounts() != null) {
                for (Map.Entry<String, BigDecimal> e : l.amounts().entrySet()) {
                    if (!periods.contains(e.getKey())) {
                        throw ErpException.business("Periode " + e.getKey() + " di luar tahun fiskal " + fy.name() + ".");
                    }
                    if (e.getValue() != null && e.getValue().abs().compareTo(new BigDecimal("9999999999999")) > 0) {
                        throw ErpException.business("Nilai anggaran terlalu besar.");
                    }
                }
            }
        }
        if (!accountIds.isEmpty()) {
            Integer pl = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM accounts WHERE id IN (:ids) AND is_group = FALSE AND root_type IN " + PL_TYPES,
                    map("ids", new ArrayList<>(accountIds)), Integer.class);
            if (pl == null || pl != accountIds.size()) {
                throw ErpException.business("Anggaran hanya untuk akun pendapatan atau beban (bukan akun induk).");
            }
        }
        jdbc.update("DELETE FROM budget_lines WHERE budget_id = :id", map("id", id));
        for (LineInput l : b.rows()) {
            if (l.amounts() == null) {
                continue;
            }
            for (Map.Entry<String, BigDecimal> e : l.amounts().entrySet()) {
                if (e.getValue() == null || e.getValue().signum() == 0) {
                    continue;
                }
                jdbc.update("INSERT INTO budget_lines (id, budget_id, account_id, cost_center_id, period, amount) VALUES (:id, :b, :a, :c, :p, :amt)",
                        map("id", UUID.randomUUID().toString(), "b", id, "a", l.accountId(), "c", has(l.costCenterId()) ? l.costCenterId() : null,
                                "p", e.getKey(), "amt", e.getValue().setScale(2, RoundingMode.HALF_UP)));
            }
        }
        jdbc.update("UPDATE budgets SET name = COALESCE(:n, name), notes = :notes, updated_at = " + CostSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "n", has(b.name()) ? b.name().trim() : null, "notes", blankToNull(b.notes())));
        return get(id);
    }

    /** POST /cost-accounting/budgets/:id/approve | /reopen. */
    @ErpTx
    public Map<String, Object> setStatus(String id, boolean approve, String userId) {
        Map<String, Object> h = header(id);
        if (approve) {
            assertDraft(h);
            Integer lines = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM budget_lines WHERE budget_id = :id", map("id", id), Integer.class);
            if (lines == null || lines == 0) {
                throw ErpException.business("Anggaran masih kosong.");
            }
            jdbc.update("UPDATE budgets SET status = 'Approved', approved_by_id = :uid, approved_at = " + CostSql.NOW_UTC + ", updated_at = " + CostSql.NOW_UTC
                    + " WHERE id = :id", map("id", id, "uid", userId));
        } else {
            if (!"Approved".equals(h.get("status"))) {
                throw ErpException.business("Anggaran ini belum disetujui.");
            }
            jdbc.update("UPDATE budgets SET status = 'Draft', approved_by_id = NULL, approved_at = NULL, updated_at = " + CostSql.NOW_UTC + " WHERE id = :id",
                    map("id", id));
        }
        return get(id);
    }

    @ErpTx
    public void delete(String id) {
        assertDraft(header(id));
        jdbc.update("DELETE FROM budgets WHERE id = :id", map("id", id));
    }

    /**
     * GET /cost-accounting/budgets/:id/vs-actual (?upTo=YYYY-MM) — per baris anggaran: anggaran &amp; realisasi per bulan, total
     * s.d. bulan {@code upTo} (bawaan: bulan terakhir tahun fiskal), selisih, persen terpakai, dan tanda melampaui.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> vsActual(String id, String upTo) {
        em.flush();
        Map<String, Object> b = get(id);
        @SuppressWarnings("unchecked")
        List<String> periods = (List<String>) b.get("periods");
        String last = has(upTo) && periods.contains(upTo) ? upTo : periods.get(periods.size() - 1);
        int cut = periods.indexOf(last);
        Map<String, BigDecimal> byCc = new LinkedHashMap<>();
        Map<String, BigDecimal> byAccount = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT l.account_id, t.cost_center_id, " + CostSql.period() + " AS p, SUM(" + SIGNED + ") AS amt "
                + "FROM journal_entry_accounts l JOIN journal_entries je ON je.id = l.journal_entry_id AND je.status = 'Submitted' JOIN accounts a ON a.id = l.account_id "
                + "AND a.root_type IN " + PL_TYPES + " LEFT JOIN journal_line_cost_centers t ON t.journal_entry_account_id = l.id "
                + "WHERE l.account_id IN (SELECT DISTINCT account_id FROM budget_lines WHERE budget_id = :id) GROUP BY l.account_id, t.cost_center_id, p",
                map("id", id))) {
            BigDecimal amt = money(r.get("amt"));
            byCc.merge(r.get("account_id") + "|" + (r.get("cost_center_id") == null ? "" : r.get("cost_center_id")) + "|" + r.get("p"), amt, BigDecimal::add);
            byAccount.merge(r.get("account_id") + "|" + r.get("p"), amt, BigDecimal::add);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        BigDecimal expenseBudget = BigDecimal.ZERO;
        BigDecimal expenseActual = BigDecimal.ZERO;
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) b.get("rows");
        for (Map<String, Object> row : rows) {
            @SuppressWarnings("unchecked")
            Map<String, BigDecimal> amounts = (Map<String, BigDecimal>) row.get("amounts");
            String cc = (String) row.get("costCenterId");
            Map<String, BigDecimal> actuals = new LinkedHashMap<>();
            BigDecimal budgetToDate = BigDecimal.ZERO;
            BigDecimal actualToDate = BigDecimal.ZERO;
            for (int i = 0; i < periods.size(); i++) {
                String p = periods.get(i);
                BigDecimal a = cc == null ? byAccount.getOrDefault(row.get("accountId") + "|" + p, BigDecimal.ZERO)
                        : byCc.getOrDefault(row.get("accountId") + "|" + cc + "|" + p, BigDecimal.ZERO);
                actuals.put(p, a);
                if (i <= cut) {
                    budgetToDate = budgetToDate.add(amounts.getOrDefault(p, BigDecimal.ZERO));
                    actualToDate = actualToDate.add(a);
                }
            }
            Map<String, Object> r = new LinkedHashMap<>(row);
            r.put("actuals", actuals);
            r.put("budgetToDate", budgetToDate);
            r.put("actualToDate", actualToDate);
            r.put("variance", budgetToDate.subtract(actualToDate));
            r.put("usedPct", budgetToDate.signum() == 0 ? null : actualToDate.multiply(BigDecimal.valueOf(100)).divide(budgetToDate, 1, RoundingMode.HALF_UP));
            boolean expense = "EXPENSE".equals(row.get("rootType"));
            r.put("isOver", expense ? actualToDate.compareTo(budgetToDate) > 0 : actualToDate.compareTo(budgetToDate) < 0);
            out.add(r);
            if (expense) {
                expenseBudget = expenseBudget.add(budgetToDate);
                expenseActual = expenseActual.add(actualToDate);
            }
        }
        b.put("rows", out);
        b.put("upTo", last);
        b.put("expenseBudgetToDate", expenseBudget);
        b.put("expenseActualToDate", expenseActual);
        return b;
    }
}
