package id.neravoxa.erp.incentive;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.core.accounting.ErpFiscalYearService;
import id.neravoxa.erp.core.accounting.ErpGlPostingService;
import id.neravoxa.erp.entity.FiscalYear;
import id.neravoxa.erp.pricing.ErpSalesIncentiveSettingsService;
import id.neravoxa.erp.pricing.ErpSalespersonService;
import id.neravoxa.erp.pricing.SalesScope;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static id.neravoxa.erp.incentive.IncentiveSql.FACTOR;
import static id.neravoxa.erp.incentive.IncentiveSql.HUNDRED;
import static id.neravoxa.erp.incentive.IncentiveSql.blankToNull;
import static id.neravoxa.erp.incentive.IncentiveSql.day;
import static id.neravoxa.erp.incentive.IncentiveSql.iso;
import static id.neravoxa.erp.incentive.IncentiveSql.map;
import static id.neravoxa.erp.incentive.IncentiveSql.money;
import static id.neravoxa.erp.incentive.IncentiveSql.utc;

/**
 * Aturan & perhitungan komisi penjualan (padanan IFS "Commission Agreement" + "Commission Calculation").
 *
 * <pre>
 *   Sales invoice : sales di invoice → sales Sales Order asal → sales bawaan pelanggan (fungsi sales_invoice_salesperson).
 *   Aturan        : tarif per sales (atau semua sales) × pelanggan/grup/semua × barang/grup/semua, masa berlaku pada tanggal
 *                   invoice. Aturan khusus sales didahulukan, lalu yang paling spesifik (pelanggan + barang; seri →
 *                   pelanggan), lalu tarif terbesar. Baris tanpa aturan yang cocok tidak mendapat komisi.
 *   Dasar         : DPP baris (setelah diskon baris & potongan header, tanpa PPN & biaya lain) dikurangi retur.
 *                   Invoiced = invoice terbit s.d. tanggal hitung; Paid = hanya invoice yang sudah lunas saat dihitung.
 *   Kumulatif     : baris invoice yang belum pernah dihitung mendapat komisi baru (tarif & sales dikunci sejak itu);
 *                   baris yang sudah dihitung hanya dikoreksi bila ada retur atau invoicenya dibatalkan s.d. tanggal hitung
 *                   (komisi sekarang − komisi yang sudah diposting).
 *   Posting       : Beban Komisi (D) / Hutang Komisi (K, mitra sales) per sales; koreksi negatif membalik arahnya.
 *   Batal         : wajib alasan; jurnal dibalik dan baris invoice kembali dihitung pada perhitungan berikutnya.
 * </pre>
 */
@Service
public class ErpCommissionService {

    private static final BigDecimal PAID_TOLERANCE = new BigDecimal("0.005");

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpSalesIncentiveSettingsService settings;
    private final ErpSalespersonService salespeople;
    private final ErpGlPostingService gl;
    private final ErpFiscalYearService fiscalYears;
    private final ErpDocumentNumberService numbers;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpCommissionService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpSalesIncentiveSettingsService settings,
                                ErpSalespersonService salespeople, ErpGlPostingService gl, ErpFiscalYearService fiscalYears,
                                ErpDocumentNumberService numbers) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.salespeople = salespeople;
        this.gl = gl;
        this.fiscalYears = fiscalYears;
        this.numbers = numbers;
    }

    private static String today() {
        return ErpDates.businessToday().toString();
    }

    // ───────────────────────────── aturan komisi ─────────────────────────────

    private static final String RULE_COLUMNS = "r.id, r.salesperson_id AS \"salespersonId\", spp.code AS \"salespersonCode\", spp.name AS \"salespersonName\", "
            + SalesScope.LABEL_COLUMNS + ", r.rate_pct AS \"ratePct\", " + day("r.valid_from") + " AS \"validFrom\", " + day("r.valid_to") + " AS \"validTo\", "
            + "r.is_active AS \"isActive\", r.notes, " + SalesScope.STATUS + " AS status, " + iso("r.updated_at") + " AS \"updatedAt\"";
    private static final String RULE_FROM = " FROM sales_commission_rules r" + SalesScope.LABEL_JOINS + " LEFT JOIN sales_people spp ON spp.id = r.salesperson_id";

    /** GET /sales-incentives/commission-rules (?salespersonId, status, search). */
    @ErpTx(readOnly = true)
    public Map<String, Object> rules(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 100, 500);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("today", today());
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String sp = ListQuery.str(query, "salespersonId");
        if (sp != null) {
            where.append(" AND (r.salesperson_id = :sp OR r.salesperson_id IS NULL)");
            p.put("sp", sp);
        }
        String status = ListQuery.str(query, "status");
        if (status != null) {
            if (!List.of("Active", "Scheduled", "Expired", "Inactive").contains(status)) {
                throw ErpException.business("Filter status tidak valid.");
            }
            where.append(" AND ").append(SalesScope.STATUS).append(" = :status");
            p.put("status", status);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (spp.name ILIKE :like OR cp.name ILIKE :like OR cg.name ILIKE :like OR ig.name ILIKE :like OR ii.name ILIKE :like "
                    + "OR sv.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + RULE_FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + RULE_COLUMNS + RULE_FROM + where
                + " ORDER BY r.is_active DESC, spp.name NULLS FIRST, r.rate_pct DESC LIMIT :limit OFFSET :offset", p);
        rows.forEach(r -> r.put("ratePct", money(r.get("ratePct"))));
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    private Map<String, Object> rule(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + RULE_COLUMNS + RULE_FROM + " WHERE r.id = :id", map("id", id, "today", today()));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Aturan komisi tidak ditemukan.");
        }
        rows.get(0).put("ratePct", money(rows.get(0).get("ratePct")));
        return rows.get(0);
    }

    private Map<String, Object> ruleParams(String id, JsonNode raw) {
        if (raw == null || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        String sp = blankToNull(raw.path("salespersonId").asText(null));
        if (sp != null) {
            salespeople.assertUsable(sp, false);
        }
        SalesScope.Input scope = SalesScope.Input.of(raw);
        SalesScope.validate(jdbc, scope, false);
        BigDecimal rate;
        JsonNode r = raw.get("ratePct");
        try {
            rate = r == null || r.isNull() || r.asText().isBlank() ? null : new BigDecimal(r.asText().trim());
        } catch (NumberFormatException e) {
            throw ErpException.business("Tarif komisi harus berupa angka.");
        }
        if (rate == null || rate.signum() < 0 || rate.compareTo(HUNDRED) > 0) {
            throw ErpException.business("Tarif komisi harus antara 0 dan 100 persen.");
        }
        LocalDate from = IncentiveSql.optionalDate(raw.path("validFrom").asText(null), "Berlaku mulai");
        LocalDate to = IncentiveSql.optionalDate(raw.path("validTo").asText(null), "Berlaku sampai");
        if (from != null && to != null && to.isBefore(from)) {
            throw ErpException.business("Tanggal berlaku sampai lebih awal dari tanggal berlaku mulai.");
        }
        JsonNode active = raw.get("isActive");
        Map<String, Object> p = scope.params();
        p.putAll(map("id", id, "sp", sp, "rate", rate.setScale(2, RoundingMode.HALF_UP), "from", from == null ? null : from.toString(),
                "to", to == null ? null : to.toString(), "active", active == null || active.isNull() || active.asBoolean(),
                "notes", blankToNull(raw.path("notes").asText(null))));
        return p;
    }

    /** POST /sales-incentives/commission-rules. */
    @ErpTx
    public Map<String, Object> createRule(JsonNode raw, String userId) {
        String id = UUID.randomUUID().toString();
        Map<String, Object> p = ruleParams(id, raw);
        p.put("uid", userId);
        jdbc.update("INSERT INTO sales_commission_rules (id, salesperson_id, party_id, customer_group_id, item_group_id, inventory_item_id, service_item_id, "
                + "rate_pct, valid_from, valid_to, is_active, notes, created_by_id, created_at, updated_at) VALUES (:id, :sp, :party, :cgroup, :igroup, "
                + ":item, :svc, :rate, CAST(:from AS date), CAST(:to AS date), :active, :notes, :uid, " + IncentiveSql.NOW_UTC + ", "
                + IncentiveSql.NOW_UTC + ")", p);
        return rule(id);
    }

    /** PUT /sales-incentives/commission-rules/:id — komisi yang sudah dihitung tetap memakai tarif lamanya. */
    @ErpTx
    public Map<String, Object> updateRule(String id, JsonNode raw) {
        rule(id);
        jdbc.update("UPDATE sales_commission_rules SET salesperson_id = :sp, party_id = :party, customer_group_id = :cgroup, item_group_id = :igroup, "
                + "inventory_item_id = :item, service_item_id = :svc, rate_pct = :rate, valid_from = CAST(:from AS date), valid_to = CAST(:to AS date), "
                + "is_active = :active, notes = :notes, updated_at = " + IncentiveSql.NOW_UTC + " WHERE id = :id", ruleParams(id, raw));
        return rule(id);
    }

    /** DELETE /sales-incentives/commission-rules/:id. */
    @ErpTx
    public void deleteRule(String id) {
        rule(id);
        jdbc.update("DELETE FROM sales_commission_rules WHERE id = :id", map("id", id));
    }

    // ───────────────────────────── perhitungan ─────────────────────────────

    record Rule(String id, String salespersonId, String partyId, String customerGroupId, String itemGroupId, String inventoryItemId,
                String serviceItemId, BigDecimal rate, LocalDate validFrom, LocalDate validTo) {

        int customerRank() {
            return partyId != null ? 2 : customerGroupId != null ? 1 : 0;
        }

        int itemRank() {
            return inventoryItemId != null || serviceItemId != null ? 2 : itemGroupId != null ? 1 : 0;
        }

        boolean matches(String sp, String party, String cgroup, String item, String svc, String igroup, LocalDate d) {
            if (salespersonId != null && !salespersonId.equals(sp)) {
                return false;
            }
            if ((validFrom != null && d.isBefore(validFrom)) || (validTo != null && d.isAfter(validTo))) {
                return false;
            }
            boolean customer = (partyId == null && customerGroupId == null) || Objects.equals(partyId, party)
                    || (customerGroupId != null && customerGroupId.equals(cgroup));
            boolean product = (itemGroupId == null && inventoryItemId == null && serviceItemId == null)
                    || (inventoryItemId != null && inventoryItemId.equals(item)) || (serviceItemId != null && serviceItemId.equals(svc))
                    || (itemGroupId != null && itemGroupId.equals(igroup));
            return customer && product;
        }

        /** Positif bila aturan ini lebih diutamakan daripada {@code o}. */
        int compareTo(Rule o) {
            int c = Integer.compare(salespersonId != null ? 1 : 0, o.salespersonId != null ? 1 : 0);
            if (c == 0) {
                c = Integer.compare(customerRank() + itemRank(), o.customerRank() + o.itemRank());
            }
            if (c == 0) {
                c = Integer.compare(customerRank(), o.customerRank());
            }
            if (c == 0) {
                c = rate.compareTo(o.rate);
            }
            if (c == 0) {
                c = o.id.compareTo(id);
            }
            return c;
        }
    }

    private record Context(List<Rule> rules, Map<String, String> customerGroups, Map<String, String> itemGroups, Map<String, String> serviceGroups) {
    }

    private Context context() {
        List<Rule> rules = jdbc.queryForList("SELECT r.id, r.salesperson_id, r.party_id, r.customer_group_id, r.item_group_id, r.inventory_item_id, "
                        + "r.service_item_id, r.rate_pct, " + day("r.valid_from") + " AS vf, " + day("r.valid_to") + " AS vt FROM sales_commission_rules r "
                        + "LEFT JOIN sales_customer_groups g1 ON g1.id = r.customer_group_id LEFT JOIN sales_item_groups g2 ON g2.id = r.item_group_id "
                        + "LEFT JOIN sales_people s ON s.id = r.salesperson_id WHERE r.is_active = TRUE AND (r.customer_group_id IS NULL OR g1.is_active = TRUE) "
                        + "AND (r.item_group_id IS NULL OR g2.is_active = TRUE)", map())
                .stream().map(r -> new Rule((String) r.get("id"), (String) r.get("salesperson_id"), (String) r.get("party_id"),
                        (String) r.get("customer_group_id"), (String) r.get("item_group_id"), (String) r.get("inventory_item_id"),
                        (String) r.get("service_item_id"), money(r.get("rate_pct")), r.get("vf") == null ? null : LocalDate.parse((String) r.get("vf")),
                        r.get("vt") == null ? null : LocalDate.parse((String) r.get("vt")))).toList();
        Map<String, String> cg = new HashMap<>();
        jdbc.queryForList("SELECT t.party_id, t.customer_group_id FROM party_sales_terms t JOIN sales_customer_groups g ON g.id = t.customer_group_id "
                + "AND g.is_active = TRUE", map()).forEach(r -> cg.put((String) r.get("party_id"), (String) r.get("customer_group_id")));
        Map<String, String> ig = new HashMap<>();
        Map<String, String> sg = new HashMap<>();
        jdbc.queryForList("SELECT m.inventory_item_id, m.service_item_id, m.group_id FROM sales_item_group_members m JOIN sales_item_groups g "
                + "ON g.id = m.group_id AND g.is_active = TRUE", map()).forEach(r -> {
                    if (r.get("inventory_item_id") != null) {
                        ig.put((String) r.get("inventory_item_id"), (String) r.get("group_id"));
                    } else {
                        sg.put((String) r.get("service_item_id"), (String) r.get("group_id"));
                    }
                });
        return new Context(rules, cg, ig, sg);
    }

    private static Rule pick(Context ctx, String sp, String party, String item, String svc, LocalDate d) {
        String cgroup = ctx.customerGroups().get(party);
        String igroup = item != null ? ctx.itemGroups().get(item) : svc != null ? ctx.serviceGroups().get(svc) : null;
        Rule best = null;
        for (Rule r : ctx.rules()) {
            if (r.matches(sp, party, cgroup, item, svc, igroup, d) && (best == null || r.compareTo(best) > 0)) {
                best = r;
            }
        }
        return best;
    }

    private static final String RETURNED = "COALESCE((SELECT SUM(ri.amount) FROM sales_return_items ri JOIN sales_returns sr ON sr.id = ri.sales_return_id "
            + "WHERE ri.sales_invoice_item_id = ii.id AND sr.status <> 'Cancelled' AND sr.date < " + utc("lt") + "), 0)";

    private static BigDecimal base(Object amount, Object returned, Object factor) {
        BigDecimal net = IncentiveSql.num(amount).subtract(IncentiveSql.num(returned)).max(BigDecimal.ZERO);
        return net.multiply(IncentiveSql.num(factor)).setScale(2, RoundingMode.HALF_UP);
    }

    /** Hitung baris komisi s.d. tanggal (tanpa menyimpan). */
    private Map<String, Object> compute(LocalDate asOf, String salespersonId, String basis) {
        String[] range = IncentiveSql.range(null, asOf);
        Map<String, Object> p = map("lt", range[1], "sp", salespersonId, "tol", PAID_TOLERANCE);
        Context ctx = context();
        List<Map<String, Object>> lines = new ArrayList<>();
        int skipped = 0;

        // (A) Baris invoice yang belum pernah dihitung.
        if (!ctx.rules().isEmpty()) {
            LocalDate minFrom = ctx.rules().stream().anyMatch(r -> r.validFrom() == null) ? null
                    : ctx.rules().stream().map(Rule::validFrom).min(LocalDate::compareTo).orElse(null);
            if (minFrom != null) {
                p.put("gte", IncentiveSql.range(minFrom, null)[0]);
            }
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT ii.id AS line_id, si.id AS invoice_id, si.invoice_number, " + iso("si.date")
                    + " AS inv_date, si.party_id, pa.name AS party_name, ii.inventory_item_id, ii.service_item_id, ii.item_name, ii.amount, f.factor, "
                    + "sp.sp_id, " + RETURNED + " AS returned FROM sales_invoices si JOIN parties pa ON pa.id = si.party_id "
                    + "CROSS JOIN LATERAL (SELECT sales_invoice_salesperson(si.id) AS sp_id) sp JOIN sales_invoice_items ii ON ii.sales_invoice_id = si.id "
                    + "CROSS JOIN LATERAL " + FACTOR + " f WHERE si.status NOT IN ('Draft', 'Cancelled') AND si.date < " + utc("lt")
                    + (minFrom != null ? " AND si.date >= " + utc("gte") : "") + " AND sp.sp_id IS NOT NULL"
                    + (salespersonId != null ? " AND sp.sp_id = :sp" : "") + ("Paid".equals(basis) ? " AND si.outstanding <= :tol" : "")
                    + " AND NOT EXISTS (SELECT 1 FROM sales_commission_lines cl JOIN sales_commission_runs cr ON cr.id = cl.run_id AND cr.status = 'Posted' "
                    + "WHERE cl.sales_invoice_item_id = ii.id) ORDER BY si.date, si.invoice_number, ii.id", p);
            for (Map<String, Object> r : rows) {
                LocalDate d = ErpDates.businessDate(Instant.parse((String) r.get("inv_date")));
                Rule rule = pick(ctx, (String) r.get("sp_id"), (String) r.get("party_id"), (String) r.get("inventory_item_id"),
                        (String) r.get("service_item_id"), d);
                if (rule == null) {
                    skipped++;
                    continue;
                }
                BigDecimal base = base(r.get("amount"), r.get("returned"), r.get("factor"));
                BigDecimal commission = IncentiveSql.pct(base, rule.rate());
                if (commission.signum() == 0) {
                    continue;
                }
                lines.add(line(r, (String) r.get("sp_id"), "New", rule.id(), rule.rate(), base, commission, BigDecimal.ZERO.setScale(2)));
            }
        }

        // (B) Koreksi baris yang sudah dihitung (retur / invoice batal s.d. tanggal hitung).
        List<Map<String, Object>> posted = jdbc.queryForList("WITH posted AS (SELECT cl.sales_invoice_item_id AS line_id, SUM(cl.amount) AS posted, "
                + "(array_agg(cl.salesperson_id ORDER BY cr.created_at, cl.id))[1] AS sp_id, (array_agg(cl.rate_pct ORDER BY cr.created_at, cl.id))[1] AS rate, "
                + "(array_agg(cl.rule_id ORDER BY cr.created_at, cl.id))[1] AS rule_id FROM sales_commission_lines cl JOIN sales_commission_runs cr "
                + "ON cr.id = cl.run_id AND cr.status = 'Posted' GROUP BY cl.sales_invoice_item_id) "
                + "SELECT posted.line_id, posted.posted, posted.sp_id, posted.rate, posted.rule_id, si.id AS invoice_id, si.invoice_number, " + iso("si.date")
                + " AS inv_date, si.party_id, pa.name AS party_name, ii.inventory_item_id, ii.service_item_id, ii.item_name, ii.amount, f.factor, "
                + RETURNED + " AS returned, (si.status = 'Cancelled' AND (si.cancelled_at IS NULL OR si.cancelled_at < " + utc("lt") + ")) AS cancelled "
                + "FROM posted JOIN sales_invoice_items ii ON ii.id = posted.line_id JOIN sales_invoices si ON si.id = ii.sales_invoice_id "
                + "JOIN parties pa ON pa.id = si.party_id CROSS JOIN LATERAL " + FACTOR + " f"
                + (salespersonId != null ? " WHERE posted.sp_id = :sp" : "") + " ORDER BY si.date, si.invoice_number, ii.id", p);
        for (Map<String, Object> r : posted) {
            BigDecimal rate = money(r.get("rate"));
            BigDecimal base = Boolean.TRUE.equals(r.get("cancelled")) ? BigDecimal.ZERO.setScale(2) : base(r.get("amount"), r.get("returned"), r.get("factor"));
            BigDecimal commission = IncentiveSql.pct(base, rate);
            BigDecimal previous = money(r.get("posted"));
            if (commission.subtract(previous).abs().compareTo(new BigDecimal("0.01")) < 0) {
                continue;
            }
            lines.add(line(r, (String) r.get("sp_id"), "Adjustment", (String) r.get("rule_id"), rate, base, commission, previous));
        }

        // Nama sales & ringkasan per sales.
        Set<String> spIds = new LinkedHashSet<>();
        lines.forEach(l -> spIds.add((String) l.get("salespersonId")));
        Map<String, Map<String, Object>> people = new HashMap<>();
        if (!spIds.isEmpty()) {
            jdbc.queryForList("SELECT s.id, s.code, s.name, s.party_id, pa.name AS party_name FROM sales_people s LEFT JOIN parties pa ON pa.id = s.party_id "
                    + "WHERE s.id IN (:ids)", map("ids", new ArrayList<>(spIds))).forEach(r -> people.put((String) r.get("id"), r));
        }
        Map<String, Map<String, Object>> summary = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        Set<String> invoices = new LinkedHashSet<>();
        for (Map<String, Object> l : lines) {
            Map<String, Object> person = people.getOrDefault((String) l.get("salespersonId"), Map.of());
            l.put("salespersonCode", person.get("code"));
            l.put("salespersonName", person.get("name"));
            Map<String, Object> s = summary.computeIfAbsent((String) l.get("salespersonId"), k -> map("salespersonId", k, "salespersonCode", person.get("code"),
                    "salespersonName", person.get("name"), "partyId", person.get("party_id"), "partyName", person.get("party_name"),
                    "invoiceIds", new LinkedHashSet<String>(), "base", BigDecimal.ZERO, "newAmount", BigDecimal.ZERO, "adjustment", BigDecimal.ZERO,
                    "amount", BigDecimal.ZERO));
            @SuppressWarnings("unchecked")
            Set<String> ids = (Set<String>) s.get("invoiceIds");
            ids.add((String) l.get("invoiceId"));
            invoices.add((String) l.get("invoiceId"));
            BigDecimal amt = (BigDecimal) l.get("amount");
            if ("New".equals(l.get("kind"))) {
                s.put("base", ((BigDecimal) s.get("base")).add((BigDecimal) l.get("baseAmount")));
                s.put("newAmount", ((BigDecimal) s.get("newAmount")).add(amt));
            } else {
                s.put("adjustment", ((BigDecimal) s.get("adjustment")).add(amt));
            }
            s.put("amount", ((BigDecimal) s.get("amount")).add(amt));
            total = total.add(amt);
        }
        List<Map<String, Object>> people2 = new ArrayList<>();
        for (Map<String, Object> s : summary.values()) {
            @SuppressWarnings("unchecked")
            Set<String> ids = (Set<String>) s.remove("invoiceIds");
            s.put("invoiceCount", ids.size());
            people2.add(s);
        }
        return map("date", asOf.toString(), "basis", basis, "salespersonId", salespersonId, "lines", lines, "salespeople", people2,
                "totals", map("lineCount", lines.size(), "invoiceCount", invoices.size(), "amount", total.setScale(2, RoundingMode.HALF_UP),
                        "skippedNoRule", skipped));
    }

    private static Map<String, Object> line(Map<String, Object> r, String sp, String kind, String ruleId, BigDecimal rate, BigDecimal base,
                                            BigDecimal commission, BigDecimal previous) {
        return map("lineId", r.get("line_id"), "invoiceId", r.get("invoice_id"), "invoiceNumber", r.get("invoice_number"),
                "invoiceDate", r.get("inv_date"), "partyId", r.get("party_id"), "partyName", r.get("party_name"), "itemName", r.get("item_name"),
                "salespersonId", sp, "kind", kind, "ruleId", ruleId, "ratePct", rate, "baseAmount", base, "commission", commission,
                "previous", previous, "amount", commission.subtract(previous));
    }

    private LocalDate runDate(String raw) {
        LocalDate d = raw == null || raw.isBlank() ? ErpDates.businessToday() : IncentiveSql.date(raw, "Tanggal hitung");
        if (d.isAfter(ErpDates.businessToday())) {
            throw ErpException.business("Tanggal hitung komisi tidak boleh melewati hari ini.");
        }
        return d;
    }

    /** GET /sales-incentives/commission/preview?date=&salespersonId= — komisi yang akan diposting. */
    @ErpTx(readOnly = true)
    public Map<String, Object> preview(String date, String salespersonId) {
        em.flush();
        String sp = blankToNull(salespersonId);
        if (sp != null) {
            salespeople.assertUsable(sp, false);
        }
        return compute(runDate(date), sp, settings.current().commissionBasis());
    }

    /** POST /sales-incentives/commission-runs — body {date, salespersonId?, notes}. */
    @ErpTx
    public Map<String, Object> run(JsonNode raw, String userId) {
        em.flush();
        if (raw == null || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        LocalDate date = IncentiveSql.date(raw.path("date").asText(null), "Tanggal hitung");
        runDate(date.toString());
        String sp = blankToNull(raw.path("salespersonId").asText(null));
        if (sp != null) {
            salespeople.assertUsable(sp, false);
        }
        ErpSalesIncentiveSettingsService.Settings s = settings.current();
        if (s.commissionExpenseAccountId() == null || s.commissionPayableAccountId() == null) {
            throw ErpException.business("Akun beban komisi dan akun utang komisi belum diatur. Atur di Rebate & Komisi → Pengaturan.");
        }
        settings.checkAccount(s.commissionExpenseAccountId(), List.of("EXPENSE"), "Akun beban komisi harus akun beban.");
        settings.checkAccount(s.commissionPayableAccountId(), List.of("LIABILITY"), "Akun utang komisi harus akun kewajiban.");
        Map<String, Object> result = compute(date, sp, s.commissionBasis());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = (List<Map<String, Object>>) result.get("lines");
        if (lines.isEmpty()) {
            throw ErpException.business("Tidak ada komisi baru maupun koreksi s.d. tanggal ini.");
        }
        Instant at = IncentiveSql.docInstant(date);
        FiscalYear fy = fiscalYears.getOpenFiscalYear(at);
        String number = numbers.generateFor("KMS", at, "sales_commission_runs", "run_number");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> people = (List<Map<String, Object>>) result.get("salespeople");
        String journalId = null;
        if (people.stream().anyMatch(x -> ((BigDecimal) x.get("amount")).signum() != 0)) {
            var je = gl.journal().number("JV-" + number).date(at).fiscalYear(fy.getId()).createdBy(userId).narration("Komisi penjualan s.d. " + date + ": " + number);
            for (Map<String, Object> x : people) {
                BigDecimal amt = (BigDecimal) x.get("amount");
                String label = x.get("salespersonCode") + " " + x.get("salespersonName");
                if (amt.signum() > 0) {
                    je.line(s.commissionExpenseAccountId(), amt, BigDecimal.ZERO, "Komisi " + label);
                    je.line(s.commissionPayableAccountId(), BigDecimal.ZERO, amt, "Utang komisi " + number + " - " + label, (String) x.get("partyId"));
                } else if (amt.signum() < 0) {
                    je.line(s.commissionPayableAccountId(), amt.negate(), BigDecimal.ZERO, "Koreksi utang komisi " + number + " - " + label,
                            (String) x.get("partyId"));
                    je.line(s.commissionExpenseAccountId(), BigDecimal.ZERO, amt.negate(), "Koreksi komisi " + label);
                }
            }
            journalId = je.post().getId();
            em.flush();
        }
        String runId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO sales_commission_runs (id, run_number, date, basis, salesperson_id, total_amount, journal_entry_id, status, notes, "
                + "created_by_id, created_at) VALUES (:id, :no, CAST(:d AS date), :basis, :sp, :total, :je, 'Posted', :notes, :uid, " + IncentiveSql.NOW_UTC + ")",
                map("id", runId, "no", number, "d", date.toString(), "basis", s.commissionBasis(), "sp", sp,
                        "total", ((Map<?, ?>) result.get("totals")).get("amount"), "je", journalId, "notes", blankToNull(raw.path("notes").asText(null)),
                        "uid", userId));
        for (Map<String, Object> l : lines) {
            jdbc.update("INSERT INTO sales_commission_lines (id, run_id, salesperson_id, sales_invoice_id, sales_invoice_item_id, kind, rule_id, rate_pct, "
                    + "base_amount, commission, previous_amount, amount) VALUES (:id, :run, :sp, :inv, :line, :kind, :rule, :rate, :base, :commission, "
                    + ":prev, :amount)", map("id", UUID.randomUUID().toString(), "run", runId, "sp", l.get("salespersonId"), "inv", l.get("invoiceId"),
                    "line", l.get("lineId"), "kind", l.get("kind"), "rule", l.get("ruleId"), "rate", l.get("ratePct"), "base", l.get("baseAmount"),
                    "commission", l.get("commission"), "prev", l.get("previous"), "amount", l.get("amount")));
        }
        return runDetail(runId);
    }

    private static final String RUN_COLUMNS = "r.id, r.run_number AS \"runNumber\", " + day("r.date") + " AS date, r.basis, r.salesperson_id AS \"salespersonId\", "
            + "sp.code AS \"salespersonCode\", sp.name AS \"salespersonName\", r.total_amount AS \"totalAmount\", r.status, r.notes, "
            + "r.cancel_reason AS \"cancelReason\", r.journal_entry_id AS \"journalEntryId\", je.entry_number AS \"journalNumber\", "
            + "u.full_name AS \"createdByName\", " + iso("r.created_at") + " AS \"createdAt\", cu.full_name AS \"cancelledByName\", "
            + iso("r.cancelled_at") + " AS \"cancelledAt\", (SELECT CAST(count(*) AS int) FROM sales_commission_lines l WHERE l.run_id = r.id) AS \"lineCount\", "
            + "(SELECT CAST(count(DISTINCT l.sales_invoice_id) AS int) FROM sales_commission_lines l WHERE l.run_id = r.id) AS \"invoiceCount\", "
            + "(SELECT CAST(count(DISTINCT l.salesperson_id) AS int) FROM sales_commission_lines l WHERE l.run_id = r.id) AS \"salespersonCount\"";
    private static final String RUN_FROM = " FROM sales_commission_runs r LEFT JOIN sales_people sp ON sp.id = r.salesperson_id "
            + "LEFT JOIN journal_entries je ON je.id = r.journal_entry_id LEFT JOIN users u ON u.id = r.created_by_id LEFT JOIN users cu ON cu.id = r.cancelled_by_id";

    /** GET /sales-incentives/commission-runs (?status, salespersonId, startDate, endDate, search). */
    @ErpTx(readOnly = true)
    public Map<String, Object> runs(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String status = ListQuery.str(query, "status");
        if (status != null) {
            if (!List.of("Posted", "Cancelled").contains(status)) {
                throw ErpException.business("Filter status tidak valid.");
            }
            where.append(" AND r.status = :status");
            p.put("status", status);
        }
        String sp = ListQuery.str(query, "salespersonId");
        if (sp != null) {
            where.append(" AND EXISTS (SELECT 1 FROM sales_commission_lines l WHERE l.run_id = r.id AND l.salesperson_id = :sp)");
            p.put("sp", sp);
        }
        LocalDate start = IncentiveSql.optionalDate(ListQuery.str(query, "startDate"), "Tanggal mulai");
        LocalDate end = IncentiveSql.optionalDate(ListQuery.str(query, "endDate"), "Tanggal akhir");
        if (start != null) {
            where.append(" AND r.date >= CAST(:start AS date)");
            p.put("start", start.toString());
        }
        if (end != null) {
            where.append(" AND r.date <= CAST(:end AS date)");
            p.put("end", end.toString());
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND r.run_number ILIKE :like");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + RUN_FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + RUN_COLUMNS + RUN_FROM + where
                + " ORDER BY r.date DESC, r.run_number DESC LIMIT :limit OFFSET :offset", p);
        rows.forEach(r -> r.put("totalAmount", money(r.get("totalAmount"))));
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    /** GET /sales-incentives/commission-runs/:id — ringkasan per sales & baris invoice. */
    @ErpTx(readOnly = true)
    public Map<String, Object> runDetail(String id) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + RUN_COLUMNS + RUN_FROM + " WHERE r.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Perhitungan komisi tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        r.put("totalAmount", money(r.get("totalAmount")));
        List<Map<String, Object>> lines = jdbc.queryForList("SELECT l.salesperson_id AS \"salespersonId\", sp.code AS \"salespersonCode\", "
                + "sp.name AS \"salespersonName\", l.sales_invoice_id AS \"invoiceId\", si.invoice_number AS \"invoiceNumber\", " + iso("si.date")
                + " AS \"invoiceDate\", pa.name AS \"partyName\", ii.item_name AS \"itemName\", l.kind, l.rate_pct AS \"ratePct\", l.base_amount AS \"baseAmount\", "
                + "l.commission, l.previous_amount AS previous, l.amount FROM sales_commission_lines l JOIN sales_people sp ON sp.id = l.salesperson_id "
                + "JOIN sales_invoices si ON si.id = l.sales_invoice_id JOIN parties pa ON pa.id = si.party_id "
                + "LEFT JOIN sales_invoice_items ii ON ii.id = l.sales_invoice_item_id WHERE l.run_id = :id ORDER BY sp.name, si.date, si.invoice_number",
                map("id", id));
        Map<String, Map<String, Object>> summary = new LinkedHashMap<>();
        for (Map<String, Object> l : lines) {
            for (String k : List.of("ratePct", "baseAmount", "commission", "previous", "amount")) {
                l.put(k, money(l.get(k)));
            }
            Map<String, Object> s = summary.computeIfAbsent((String) l.get("salespersonId"), k -> map("salespersonId", k,
                    "salespersonCode", l.get("salespersonCode"), "salespersonName", l.get("salespersonName"), "amount", BigDecimal.ZERO.setScale(2),
                    "lineCount", 0));
            s.put("amount", ((BigDecimal) s.get("amount")).add((BigDecimal) l.get("amount")));
            s.put("lineCount", (Integer) s.get("lineCount") + 1);
        }
        r.put("salespeople", new ArrayList<>(summary.values()));
        r.put("lines", lines);
        return r;
    }

    /** POST /sales-incentives/commission-runs/:id/cancel — body {reason}. */
    @ErpTx
    public Map<String, Object> cancel(String id, String reason, String userId) {
        Map<String, Object> r = runDetail(id);
        if ("Cancelled".equals(r.get("status"))) {
            throw ErpException.business("Perhitungan komisi sudah dibatalkan.");
        }
        if (!IncentiveSql.has(reason)) {
            throw ErpException.business("Alasan pembatalan wajib diisi.");
        }
        fiscalYears.getOpenFiscalYear(IncentiveSql.docInstant(LocalDate.parse((String) r.get("date"))));
        if (r.get("journalEntryId") != null) {
            gl.cancelJournal((String) r.get("journalEntryId"));
        }
        jdbc.update("UPDATE sales_commission_runs SET status = 'Cancelled', cancel_reason = :reason, cancelled_by_id = :uid, cancelled_at = "
                + IncentiveSql.NOW_UTC + " WHERE id = :id", map("id", id, "reason", reason.trim(), "uid", userId));
        return runDetail(id);
    }

    // ───────────────────────────── sales per invoice ─────────────────────────────

    /** GET /sales/invoices/:id/salesperson — sales invoice beserta sumbernya dan status komisinya. */
    @ErpTx(readOnly = true)
    public Map<String, Object> invoiceSalesperson(String invoiceId) {
        em.flush();
        List<Map<String, Object>> inv = jdbc.queryForList("SELECT id, status, salesperson_id FROM sales_invoices WHERE id = :id", map("id", invoiceId));
        if (inv.isEmpty()) {
            throw ErpException.notFound("Invoice tidak ditemukan.");
        }
        String explicit = (String) inv.get(0).get("salesperson_id");
        String effective = jdbc.queryForObject("SELECT sales_invoice_salesperson(:id)", map("id", invoiceId), String.class);
        String source = null;
        if (explicit != null) {
            source = "Invoice";
        } else if (effective != null) {
            Integer fromCustomer = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM sales_invoices si JOIN party_sales_terms t ON t.party_id = si.party_id "
                    + "WHERE si.id = :id AND t.salesperson_id = :sp", map("id", invoiceId, "sp", effective), Integer.class);
            Integer fromOrder = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM sales_invoice_items sii LEFT JOIN delivery_order_items doi "
                    + "ON doi.id = sii.delivery_order_item_id JOIN sales_order_items soi ON soi.id = COALESCE(sii.sales_order_item_id, doi.sales_order_item_id) "
                    + "JOIN sales_orders so ON so.id = soi.sales_order_id WHERE sii.sales_invoice_id = :id AND so.salesperson_id IS NOT NULL",
                    map("id", invoiceId), Integer.class);
            source = fromOrder != null && fromOrder > 0 ? "SalesOrder" : fromCustomer != null && fromCustomer > 0 ? "Customer" : null;
        }
        List<Map<String, Object>> person = effective == null ? List.of()
                : jdbc.queryForList("SELECT code, name FROM sales_people WHERE id = :id", map("id", effective));
        List<Map<String, Object>> runs = jdbc.queryForList("SELECT cr.id, cr.run_number AS \"runNumber\", " + day("cr.date") + " AS date, "
                + "SUM(cl.amount) AS amount FROM sales_commission_lines cl JOIN sales_commission_runs cr ON cr.id = cl.run_id AND cr.status = 'Posted' "
                + "WHERE cl.sales_invoice_id = :id GROUP BY cr.id, cr.run_number, cr.date ORDER BY cr.date, cr.run_number", map("id", invoiceId));
        BigDecimal commission = BigDecimal.ZERO.setScale(2);
        for (Map<String, Object> run : runs) {
            run.put("amount", money(run.get("amount")));
            commission = commission.add((BigDecimal) run.get("amount"));
        }
        return map("invoiceId", invoiceId, "salespersonId", effective, "salespersonCode", person.isEmpty() ? null : person.get(0).get("code"),
                "salespersonName", person.isEmpty() ? null : person.get(0).get("name"), "source", source, "explicitSalespersonId", explicit,
                "commissionRuns", runs, "commission", commission, "locked", !runs.isEmpty());
    }

    /** PUT /sales/invoices/:id/salesperson — body {salespersonId|null}; ditolak bila komisinya sudah dihitung. */
    @ErpTx
    public Map<String, Object> setInvoiceSalesperson(String invoiceId, JsonNode raw) {
        Map<String, Object> cur = invoiceSalesperson(invoiceId);
        String status = jdbc.queryForObject("SELECT status FROM sales_invoices WHERE id = :id", map("id", invoiceId), String.class);
        if ("Cancelled".equals(status)) {
            throw ErpException.business("Invoice yang dibatalkan tidak bisa diubah salesnya.");
        }
        if (Boolean.TRUE.equals(cur.get("locked"))) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> runs = (List<Map<String, Object>>) cur.get("commissionRuns");
            throw ErpException.business("Komisi invoice ini sudah dihitung di " + String.join(", ", runs.stream().map(x -> (String) x.get("runNumber")).toList())
                    + ". Batalkan perhitungan komisinya dulu bila salesnya perlu diubah.");
        }
        String sp = raw == null ? null : blankToNull(raw.path("salespersonId").asText(null));
        if (sp != null) {
            salespeople.assertUsable(sp, true);
        }
        jdbc.update("UPDATE sales_invoices SET salesperson_id = :sp, updated_at = " + IncentiveSql.NOW_UTC + " WHERE id = :id", map("id", invoiceId, "sp", sp));
        return invoiceSalesperson(invoiceId);
    }
}
