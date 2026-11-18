package id.neravoxa.erp.costing;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static id.neravoxa.erp.costing.CostSql.PL_TYPES;
import static id.neravoxa.erp.costing.CostSql.SIGNED;
import static id.neravoxa.erp.costing.CostSql.has;
import static id.neravoxa.erp.costing.CostSql.map;
import static id.neravoxa.erp.costing.CostSql.money;
import static id.neravoxa.erp.costing.CostSql.num;

/**
 * Pusat biaya di buku besar.
 *
 * <pre>
 *   Master      : ga_cost_centers (kode, nama, cabang, aktif) — dipakai bersama Aset &amp; Pengajuan Pembayaran.
 *   Penandaan   : journal_line_cost_centers per baris jurnal: aturan akun (trigger, otomatis), baris jurnal manual,
 *                 atau penandaan massal baris pendapatan/beban yang belum dialokasi.
 *   Laporan     : laba rugi per pusat biaya — akun pendapatan/beban × pusat biaya (+ "belum dialokasi").
 * </pre>
 */
@Service
public class ErpCostCenterService {

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpCostCenterService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ───────────────────────────── master pusat biaya ─────────────────────────────

    /** GET /cost-accounting/cost-centers (?activeOnly) — beserta cabang dan jumlah aturan akun. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> costCenters(boolean activeOnly) {
        return jdbc.queryForList("SELECT c.id, c.code, c.name, c.branch_id AS \"branchId\", b.name AS \"branchName\", c.is_active AS \"isActive\", "
                + "(SELECT CAST(count(*) AS int) FROM account_cost_center_rules r WHERE r.cost_center_id = c.id) AS \"ruleCount\" "
                + "FROM ga_cost_centers c JOIN ga_branches b ON b.id = c.branch_id" + (activeOnly ? " WHERE c.is_active = TRUE" : "")
                + " ORDER BY c.code", map());
    }

    @ErpTx(readOnly = true)
    public List<Map<String, Object>> branches() {
        return jdbc.queryForList("SELECT id, code, name FROM ga_branches WHERE is_active = TRUE ORDER BY code", map());
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CostCenterInput(String code, String name, String branchId, Boolean isActive) {
        public static CostCenterInput parse(JsonNode raw) {
            CostCenterInput b = CostSql.bind(raw, CostCenterInput.class);
            if (!has(b.code()) || b.code().trim().length() > 30) {
                throw ErpException.business("Kode pusat biaya wajib diisi (maksimal 30 karakter).");
            }
            if (!has(b.name())) {
                throw ErpException.business("Nama pusat biaya wajib diisi.");
            }
            return b;
        }
    }

    /** Cabang pusat biaya: pilihan pengguna; bila belum ada cabang sama sekali dibuat "Kantor Pusat". */
    private String resolveBranch(String branchId) {
        if (has(branchId)) {
            Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM ga_branches WHERE id = :id", map("id", branchId), Integer.class);
            if (n == null || n == 0) {
                throw ErpException.business("Cabang tidak ditemukan.");
            }
            return branchId;
        }
        List<String> any = jdbc.queryForList("SELECT id FROM ga_branches ORDER BY code LIMIT 2", map(), String.class);
        if (any.size() == 1) {
            return any.get(0);
        }
        if (!any.isEmpty()) {
            throw ErpException.business("Pilih cabang pusat biaya.");
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ga_branches (id, code, name, is_active, created_at) VALUES (:id, 'PUSAT', 'Kantor Pusat', TRUE, " + CostSql.NOW_UTC + ")",
                map("id", id));
        return id;
    }

    @ErpTx
    public Map<String, Object> createCostCenter(CostCenterInput b) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM ga_cost_centers WHERE lower(code) = lower(:c)", map("c", b.code().trim()), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Kode pusat biaya " + b.code().trim() + " sudah dipakai.");
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO ga_cost_centers (id, code, name, branch_id, is_active) VALUES (:id, :code, :name, :branch, :active)",
                map("id", id, "code", b.code().trim(), "name", b.name().trim(), "branch", resolveBranch(b.branchId()), "active", b.isActive() == null || b.isActive()));
        return costCenters(false).stream().filter(c -> id.equals(c.get("id"))).findFirst().orElseThrow();
    }

    @ErpTx
    public Map<String, Object> updateCostCenter(String id, CostCenterInput b) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM ga_cost_centers WHERE lower(code) = lower(:c) AND id <> :id",
                map("c", b.code().trim(), "id", id), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Kode pusat biaya " + b.code().trim() + " sudah dipakai.");
        }
        int n = jdbc.update("UPDATE ga_cost_centers SET code = :code, name = :name, branch_id = COALESCE(:branch, branch_id), is_active = :active WHERE id = :id",
                map("id", id, "code", b.code().trim(), "name", b.name().trim(), "branch", has(b.branchId()) ? resolveBranch(b.branchId()) : null,
                        "active", b.isActive() == null || b.isActive()));
        if (n == 0) {
            throw ErpException.notFound("Pusat biaya tidak ditemukan.");
        }
        return costCenters(false).stream().filter(c -> id.equals(c.get("id"))).findFirst().orElseThrow();
    }

    public void assertCostCenter(String id) {
        List<Boolean> rows = jdbc.queryForList("SELECT is_active FROM ga_cost_centers WHERE id = :id", map("id", id), Boolean.class);
        if (rows.isEmpty()) {
            throw ErpException.business("Pusat biaya tidak ditemukan.");
        }
        if (!Boolean.TRUE.equals(rows.get(0))) {
            throw ErpException.business("Pusat biaya sudah nonaktif.");
        }
    }

    // ───────────────────────────── aturan akun ─────────────────────────────

    /** GET /cost-accounting/rules — aturan pusat biaya bawaan per akun pendapatan/beban. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> rules() {
        return jdbc.queryForList("SELECT r.account_id AS \"accountId\", a.account_number AS \"accountNumber\", a.name AS \"accountName\", "
                + "r.cost_center_id AS \"costCenterId\", c.code AS \"costCenterCode\", c.name AS \"costCenterName\" FROM account_cost_center_rules r "
                + "JOIN accounts a ON a.id = r.account_id JOIN ga_cost_centers c ON c.id = r.cost_center_id ORDER BY a.account_number", map());
    }

    /** PUT /cost-accounting/rules/:accountId {costCenterId|null}. Hanya untuk baris jurnal BARU; baris lama lewat penandaan massal. */
    @ErpTx
    public List<Map<String, Object>> setRule(String accountId, String costCenterId, String userId) {
        List<String> rt = jdbc.queryForList("SELECT root_type FROM accounts WHERE id = :id AND is_group = FALSE", map("id", accountId), String.class);
        if (rt.isEmpty()) {
            throw ErpException.business("Akun tidak ditemukan atau berupa akun induk.");
        }
        if (!"REVENUE".equals(rt.get(0)) && !"EXPENSE".equals(rt.get(0))) {
            throw ErpException.business("Aturan pusat biaya hanya untuk akun pendapatan atau beban.");
        }
        if (!has(costCenterId)) {
            jdbc.update("DELETE FROM account_cost_center_rules WHERE account_id = :a", map("a", accountId));
        } else {
            assertCostCenter(costCenterId);
            jdbc.update("INSERT INTO account_cost_center_rules (account_id, cost_center_id, updated_by_id, updated_at) VALUES (:a, :c, :uid, " + CostSql.NOW_UTC
                    + ") ON CONFLICT (account_id) DO UPDATE SET cost_center_id = EXCLUDED.cost_center_id, updated_by_id = EXCLUDED.updated_by_id, "
                    + "updated_at = EXCLUDED.updated_at", map("a", accountId, "c", costCenterId, "uid", userId));
        }
        return rules();
    }

    // ───────────────────────────── penandaan baris ─────────────────────────────

    /** Tandai baris jurnal (dipakai jurnal manual). */
    public void tagLine(String journalLineId, String costCenterId, String source, String userId) {
        jdbc.update("INSERT INTO journal_line_cost_centers (journal_entry_account_id, cost_center_id, source, assigned_by_id, assigned_at) "
                + "VALUES (:l, :c, :s, :uid, " + CostSql.NOW_UTC + ") ON CONFLICT (journal_entry_account_id) DO UPDATE SET cost_center_id = EXCLUDED.cost_center_id, "
                + "source = EXCLUDED.source, assigned_by_id = EXCLUDED.assigned_by_id, assigned_at = EXCLUDED.assigned_at",
                map("l", journalLineId, "c", costCenterId, "s", source, "uid", userId));
    }

    private static Instant[] range(Map<String, String> query) {
        String start = ListQuery.str(query, "startDate");
        String end = ListQuery.str(query, "endDate");
        CostSql.date(start, "Tanggal mulai");
        CostSql.date(end, "Tanggal akhir");
        if (LocalDate.parse(end).isBefore(LocalDate.parse(start))) {
            throw ErpException.business("Tanggal akhir lebih awal dari tanggal mulai.");
        }
        return ErpDates.localDayRange(start, end);
    }

    private static final String LINE_FROM = " FROM journal_entry_accounts l JOIN journal_entries je ON je.id = l.journal_entry_id AND je.status = 'Submitted' "
            + "JOIN accounts a ON a.id = l.account_id AND a.root_type IN " + PL_TYPES + " LEFT JOIN journal_line_cost_centers t ON t.journal_entry_account_id = l.id";

    /** GET /cost-accounting/lines (?startDate, endDate, status=untagged|tagged|all, costCenterId, accountId, search) — baris pendapatan/beban. */
    @ErpTx(readOnly = true)
    public Map<String, Object> lines(Map<String, String> query) {
        Instant[] r = range(query);
        ListQuery.Paging paging = ListQuery.paging(query, 50, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("from", r[0].toString());
        p.put("to", r[1].toString());
        StringBuilder where = new StringBuilder(" WHERE je.date >= CAST(:from AS timestamptz) AT TIME ZONE 'UTC' AND je.date < CAST(:to AS timestamptz) AT TIME ZONE 'UTC'");
        String status = ListQuery.str(query, "status");
        if (status == null || "untagged".equals(status)) {
            where.append(" AND t.cost_center_id IS NULL");
        } else if ("tagged".equals(status)) {
            where.append(" AND t.cost_center_id IS NOT NULL");
        }
        for (String[] f : new String[][]{{"costCenterId", "t.cost_center_id"}, {"accountId", "l.account_id"}}) {
            String v = ListQuery.str(query, f[0]);
            if (v != null) {
                where.append(" AND ").append(f[1]).append(" = :").append(f[0]);
                p.put(f[0], v);
            }
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (je.entry_number ILIKE :like OR je.narration ILIKE :like OR l.description ILIKE :like OR a.name ILIKE :like "
                    + "OR a.account_number ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Map<String, Object> agg = jdbc.queryForMap("SELECT CAST(count(*) AS int) AS n, COALESCE(SUM(" + SIGNED + "), 0) AS amt" + LINE_FROM + where, p);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT l.id, je.id AS \"journalId\", je.entry_number AS \"entryNumber\", "
                + "to_char(je.date, 'YYYY-MM-DD') AS date, je.narration, l.description, a.id AS \"accountId\", a.account_number AS \"accountNumber\", "
                + "a.name AS \"accountName\", a.root_type AS \"rootType\", l.debit, l.credit, " + SIGNED + " AS amount, t.cost_center_id AS \"costCenterId\", "
                + "c.code AS \"costCenterCode\", c.name AS \"costCenterName\", t.source" + LINE_FROM + " LEFT JOIN ga_cost_centers c ON c.id = t.cost_center_id"
                + where + " ORDER BY je.date DESC, je.entry_number DESC, l.id LIMIT :limit OFFSET :offset", p);
        rows.forEach(x -> {
            x.put("debit", money(x.get("debit")));
            x.put("credit", money(x.get("credit")));
            x.put("amount", money(x.get("amount")));
        });
        Map<String, Object> out = ListQuery.result(rows, ((Number) agg.get("n")).longValue(), paging);
        out.put("totalAmount", money(agg.get("amt")));
        return out;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AssignInput(List<String> lineIds, String costCenterId) {
        public static AssignInput parse(JsonNode raw) {
            AssignInput b = CostSql.bind(raw, AssignInput.class);
            if (b.lineIds() == null || b.lineIds().isEmpty()) {
                throw ErpException.business("Pilih minimal satu baris jurnal.");
            }
            if (b.lineIds().size() > 1000) {
                throw ErpException.business("Maksimal 1.000 baris sekali tandai.");
            }
            return b;
        }
    }

    /** POST /cost-accounting/lines/assign — tandai (atau hapus tanda bila costCenterId kosong) baris pendapatan/beban. */
    @ErpTx
    public Map<String, Object> assign(AssignInput b, String userId) {
        Integer pl = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM journal_entry_accounts l JOIN accounts a ON a.id = l.account_id "
                + "WHERE l.id IN (:ids) AND a.root_type IN " + PL_TYPES, map("ids", b.lineIds()), Integer.class);
        if (pl == null || pl != b.lineIds().size()) {
            throw ErpException.business("Pusat biaya hanya untuk baris akun pendapatan atau beban.");
        }
        int n;
        if (!has(b.costCenterId())) {
            n = jdbc.update("DELETE FROM journal_line_cost_centers WHERE journal_entry_account_id IN (:ids)", map("ids", b.lineIds()));
        } else {
            assertCostCenter(b.costCenterId());
            n = 0;
            for (String id : b.lineIds()) {
                tagLine(id, b.costCenterId(), "Bulk", userId);
                n++;
            }
        }
        return map("updated", n);
    }

    // ───────────────────────────── laporan ─────────────────────────────

    /**
     * GET /cost-accounting/reports/profit-loss (?startDate, endDate) — akun pendapatan/beban × pusat biaya. Kolom
     * {@code null} = belum dialokasi.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> profitLoss(Map<String, String> query) {
        em.flush();
        Instant[] r = range(query);
        List<Map<String, Object>> centers = new ArrayList<>(jdbc.queryForList("SELECT DISTINCT c.id, c.code, c.name FROM journal_line_cost_centers t "
                + "JOIN ga_cost_centers c ON c.id = t.cost_center_id JOIN journal_entry_accounts l ON l.id = t.journal_entry_account_id "
                + "JOIN journal_entries je ON je.id = l.journal_entry_id AND je.status = 'Submitted' WHERE je.date >= CAST(:from AS timestamptz) AT TIME ZONE 'UTC' "
                + "AND je.date < CAST(:to AS timestamptz) AT TIME ZONE 'UTC' ORDER BY c.code", map("from", r[0].toString(), "to", r[1].toString())));
        Map<String, Map<String, Object>> accounts = new LinkedHashMap<>();
        Map<String, BigDecimal> colTotals = new LinkedHashMap<>();
        BigDecimal revenue = BigDecimal.ZERO;
        BigDecimal expense = BigDecimal.ZERO;
        for (Map<String, Object> x : jdbc.queryForList("SELECT a.id, a.account_number, a.name, a.root_type, t.cost_center_id, SUM(" + SIGNED + ") AS amt"
                + LINE_FROM + " WHERE je.date >= CAST(:from AS timestamptz) AT TIME ZONE 'UTC' AND je.date < CAST(:to AS timestamptz) AT TIME ZONE 'UTC' "
                + "GROUP BY a.id, a.account_number, a.name, a.root_type, t.cost_center_id ORDER BY a.account_number", map("from", r[0].toString(), "to", r[1].toString()))) {
            BigDecimal amt = money(x.get("amt"));
            Map<String, Object> row = accounts.computeIfAbsent((String) x.get("id"), k -> map("accountId", k, "accountNumber", x.get("account_number"),
                    "accountName", x.get("name"), "rootType", x.get("root_type"), "byCostCenter", new LinkedHashMap<String, BigDecimal>(), "total", BigDecimal.ZERO));
            String cc = x.get("cost_center_id") == null ? "" : (String) x.get("cost_center_id");
            @SuppressWarnings("unchecked")
            Map<String, BigDecimal> by = (Map<String, BigDecimal>) row.get("byCostCenter");
            by.merge(cc, amt, BigDecimal::add);
            row.put("total", ((BigDecimal) row.get("total")).add(amt));
            BigDecimal signed = "REVENUE".equals(x.get("root_type")) ? amt : amt.negate();
            colTotals.merge(cc, signed, BigDecimal::add);
            if ("REVENUE".equals(x.get("root_type"))) {
                revenue = revenue.add(amt);
            } else {
                expense = expense.add(amt);
            }
        }
        BigDecimal untagged = BigDecimal.ZERO;
        for (Map<String, Object> row : accounts.values()) {
            @SuppressWarnings("unchecked")
            Map<String, BigDecimal> by = (Map<String, BigDecimal>) row.get("byCostCenter");
            untagged = untagged.add(by.getOrDefault("", BigDecimal.ZERO).abs());
        }
        return map("startDate", ListQuery.str(query, "startDate"), "endDate", ListQuery.str(query, "endDate"), "costCenters", centers,
                "rows", new ArrayList<>(accounts.values()), "netByCostCenter", colTotals, "totalRevenue", revenue, "totalExpense", expense,
                "netIncome", revenue.subtract(expense), "untaggedAbs", untagged);
    }
}
