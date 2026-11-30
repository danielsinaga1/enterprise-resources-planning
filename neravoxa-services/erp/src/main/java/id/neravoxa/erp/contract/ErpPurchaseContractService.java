package id.neravoxa.erp.contract;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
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
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static id.neravoxa.erp.contract.ContractSql.EPS;
import static id.neravoxa.erp.contract.ContractSql.HUNDRED;
import static id.neravoxa.erp.contract.ContractSql.NOW_UTC;
import static id.neravoxa.erp.contract.ContractSql.day;
import static id.neravoxa.erp.contract.ContractSql.dmy;
import static id.neravoxa.erp.contract.ContractSql.integer;
import static id.neravoxa.erp.contract.ContractSql.iso;
import static id.neravoxa.erp.contract.ContractSql.money;
import static id.neravoxa.erp.contract.ContractSql.num;
import static id.neravoxa.erp.contract.ContractSql.number;
import static id.neravoxa.erp.contract.ContractSql.p;
import static id.neravoxa.erp.contract.ContractSql.parseDay;
import static id.neravoxa.erp.contract.ContractSql.pct;
import static id.neravoxa.erp.contract.ContractSql.plain;
import static id.neravoxa.erp.contract.ContractSql.qty;
import static id.neravoxa.erp.contract.ContractSql.required;
import static id.neravoxa.erp.contract.ContractSql.rupiah;
import static id.neravoxa.erp.contract.ContractSql.text;

/**
 * Kontrak pembelian (pasokan/payung) & subkontrak pekerjaan — tabel {@code 29_purchase_contracts.sql}, SQL native.
 *
 * <pre>
 *   Draft      : bebas diubah/dihapus (hak ubah Purchase Order).
 *   Aktifkan   : kapabilitas purchase.contract_manage; minimal satu baris, masa berlaku belum lewat, subkontrak wajib akun
 *                beban/aset dan (bila retensi &gt; 0) akun Hutang Retensi.
 *   Adendum    : kontrak Active — baris, harga, masa berlaku, plafon; dicatat dengan alasan dan ringkasan sebelum → sesudah.
 *                Pasokan: komitmen ≥ sudah dipesan, baris yang dipakai PO tidak dihapus, plafon ≥ nilai PO. Subkontrak:
 *                kuantitas BOQ ≥ sudah disahkan; tarif baris yang sudah disahkan tetap.
 *   Tutup/akhiri: Active → Closed / Terminated (alasan). Ditolak selama ada sertifikat Draft.
 * </pre>
 */
@Service
public class ErpPurchaseContractService {

    public static final String MANAGE_CAP = "purchase.contract_manage";
    static final List<String> KINDS = List.of("Supply", "Work");
    static final List<String> FILTERS = List.of("Draft", "Active", "Expiring", "Expired", "Closed", "Terminated", "Open");
    static final int EXPIRING_DAYS = 30;

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final ErpContractPoGuard guard;
    private final id.neravoxa.erp.project.ErpProjectService projects;

    public ErpPurchaseContractService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers,
                                      ErpContractPoGuard guard, id.neravoxa.erp.project.ErpProjectService projects) {
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.guard = guard;
        this.projects = projects;
    }

    // ───────────────────────────── pengaturan ─────────────────────────────

    String defaultRetentionAccountId() {
        List<String> r = jdbc.queryForList("SELECT retention_account_id FROM purchase_contract_settings WHERE id = 'default'", Map.of(), String.class);
        return r.isEmpty() ? null : r.get(0);
    }

    @ErpTx(readOnly = true)
    public Map<String, Object> settings() {
        Map<String, Object> out = new LinkedHashMap<>();
        String id = defaultRetentionAccountId();
        out.put("retentionAccountId", id);
        Map<String, Object> a = account(id);
        out.put("retentionAccountNumber", a == null ? null : a.get("account_number"));
        out.put("retentionAccountName", a == null ? null : a.get("name"));
        return out;
    }

    @ErpTx
    public Map<String, Object> updateSettings(JsonNode body, String userId) {
        String id = text(body, "retentionAccountId", 64, "Akun Hutang Retensi");
        if (id == null) {
            throw ErpException.business("Akun Hutang Retensi wajib dipilih.");
        }
        checkAccount(id, Set.of("LIABILITY"), "Akun Hutang Retensi harus akun kewajiban yang bukan grup.");
        jdbc.update("UPDATE purchase_contract_settings SET retention_account_id = :a, updated_by_id = :u, updated_at = " + NOW_UTC
                + " WHERE id = 'default'", p("a", id, "u", userId));
        return settings();
    }

    private Map<String, Object> account(String id) {
        if (id == null) {
            return null;
        }
        List<Map<String, Object>> r = jdbc.queryForList("SELECT id, account_number, name, root_type, is_group, is_active FROM accounts WHERE id = :id",
                p("id", id));
        return r.isEmpty() ? null : r.get(0);
    }

    void checkAccount(String id, Set<String> rootTypes, String message) {
        Map<String, Object> a = account(id);
        if (a == null || Boolean.TRUE.equals(a.get("is_group")) || !Boolean.TRUE.equals(a.get("is_active"))
                || !rootTypes.contains(String.valueOf(a.get("root_type")))) {
            throw ErpException.business(message);
        }
    }

    // ───────────────────────────── baca ─────────────────────────────

    private static final String ROW_COLUMNS = "c.id, c.contract_number, c.kind, c.party_id, pt.name AS party_name, c.title, c.reference_no, "
            + day("c.start_date") + " AS start_date, " + day("c.end_date") + " AS end_date, c.status, c.value_cap, c.payment_term_days, "
            + "c.retention_pct, c.tax_pct, c.pph_pct, c.expense_account_id, c.retention_account_id, c.notes, c.project_id, c.project_activity_id, "
            + "(SELECT x.project_number FROM projects x WHERE x.id = c.project_id) AS project_number, "
            + "(SELECT COALESCE(SUM(l.quantity * l.rate), 0) FROM purchase_contract_lines l WHERE l.contract_id = c.id AND l.quantity IS NOT NULL) AS lines_value, "
            + "(SELECT count(*) FROM purchase_contract_lines l WHERE l.contract_id = c.id AND l.quantity IS NULL) AS open_lines, "
            + "(SELECT COALESCE(SUM(" + ErpContractPoGuard.USED_VALUE + "), 0) FROM purchase_order_items poi JOIN purchase_orders po ON po.id = poi.purchase_order_id "
            + "JOIN purchase_contract_lines l ON l.id = poi.contract_line_id WHERE l.contract_id = c.id AND po.status <> 'Cancelled') AS ordered_value, "
            + "(SELECT COALESCE(SUM(x.gross_amount), 0) FROM purchase_contract_certificates x WHERE x.contract_id = c.id AND x.status = 'Certified') AS certified_gross, "
            + "(SELECT COALESCE(SUM(x.retention_amount), 0) FROM purchase_contract_certificates x WHERE x.contract_id = c.id AND x.status = 'Certified') AS retention_held, "
            + "(SELECT COALESCE(SUM(r.amount), 0) FROM purchase_contract_retention_releases r WHERE r.contract_id = c.id AND r.status = 'Released') AS retention_released";
    private static final String FROM = " FROM purchase_contracts c JOIN parties pt ON pt.id = c.party_id";

    /** Nilai kontrak: subkontrak = Σ BOQ; pasokan = plafon, atau Σ komitmen bila semua baris berkomitmen (selain itu null). */
    private static BigDecimal contractValue(Map<String, Object> r) {
        if ("Work".equals(r.get("kind"))) {
            return money(r.get("lines_value"));
        }
        if (r.get("value_cap") != null) {
            return money(r.get("value_cap"));
        }
        return ((Number) r.get("open_lines")).intValue() == 0 ? money(r.get("lines_value")) : null;
    }

    private static Map<String, Object> row(Map<String, Object> r, LocalDate today) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("contractNumber", r.get("contract_number"));
        m.put("kind", r.get("kind"));
        m.put("partyId", r.get("party_id"));
        m.put("partyName", r.get("party_name"));
        m.put("title", r.get("title"));
        m.put("referenceNo", r.get("reference_no"));
        m.put("startDate", r.get("start_date"));
        m.put("endDate", r.get("end_date"));
        m.put("status", r.get("status"));
        m.put("projectId", r.get("project_id"));
        m.put("projectNumber", r.get("project_number"));
        LocalDate end = parseDay(r.get("end_date"));
        boolean active = "Active".equals(r.get("status"));
        m.put("expired", active && end.isBefore(today));
        long daysLeft = ChronoUnit.DAYS.between(today, end);
        m.put("daysLeft", daysLeft);
        m.put("expiringSoon", active && daysLeft >= 0 && daysLeft <= EXPIRING_DAYS);
        BigDecimal value = contractValue(r);
        BigDecimal used = "Work".equals(r.get("kind")) ? money(r.get("certified_gross")) : money(r.get("ordered_value"));
        m.put("contractValue", value);
        m.put("usedValue", used);
        m.put("usagePct", value == null || value.signum() == 0 ? null : used.multiply(HUNDRED).divide(value, 1, RoundingMode.HALF_UP));
        BigDecimal held = money(r.get("retention_held"));
        BigDecimal released = money(r.get("retention_released"));
        m.put("retentionBalance", held.subtract(released));
        return m;
    }

    /**
     * GET /purchase-contracts — query: kind, status (Draft|Active|Expiring|Expired|Closed|Terminated|Open), partyId, search, page,
     * limit → {@code { data, total, page, limit, summary }}. Ringkasan mengikuti filter jenis/pemasok/pencarian.
     */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        LocalDate today = ErpContractPoGuard.today();
        ListQuery.Paging paging = ListQuery.paging(query, 25, 200);
        List<String> where = new ArrayList<>();
        Map<String, Object> params = new HashMap<>();
        params.put("today", today.toString());
        params.put("soon", today.plusDays(EXPIRING_DAYS).toString());
        String kind = ListQuery.str(query, "kind");
        if (kind != null) {
            if (!KINDS.contains(kind)) {
                throw ErpException.business("Jenis kontrak tidak dikenal.");
            }
            where.add("c.kind = :kind");
            params.put("kind", kind);
        }
        String partyId = ListQuery.str(query, "partyId");
        if (partyId != null) {
            where.add("c.party_id = :party");
            params.put("party", partyId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.add("(lower(c.contract_number) LIKE :q OR lower(c.title) LIKE :q OR lower(coalesce(c.reference_no, '')) LIKE :q "
                    + "OR lower(pt.name) LIKE :q)");
            params.put("q", "%" + search.toLowerCase(Locale.ROOT) + "%");
        }
        String base = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
        Map<String, Object> s = jdbc.queryForMap("SELECT "
                + "count(*) FILTER (WHERE c.status = 'Draft') AS draft, "
                + "count(*) FILTER (WHERE c.status = 'Active' AND c.end_date >= CAST(:today AS date)) AS active, "
                + "count(*) FILTER (WHERE c.status = 'Active' AND c.end_date >= CAST(:today AS date) AND c.end_date <= CAST(:soon AS date)) AS expiring, "
                + "count(*) FILTER (WHERE c.status = 'Active' AND c.end_date < CAST(:today AS date)) AS expired" + FROM + base, params);
        Map<String, Object> summary = new LinkedHashMap<>();
        for (String k : List.of("draft", "active", "expiring", "expired")) {
            summary.put(k, ((Number) s.get(k)).intValue());
        }
        BigDecimal retention = BigDecimal.ZERO;
        BigDecimal activeValue = BigDecimal.ZERO;
        for (Map<String, Object> r : jdbc.queryForList("SELECT " + ROW_COLUMNS + FROM + base
                + (base.isEmpty() ? " WHERE " : " AND ") + "c.status IN ('Active', 'Closed', 'Terminated')", params)) {
            retention = retention.add(money(r.get("retention_held")).subtract(money(r.get("retention_released"))));
            if ("Active".equals(r.get("status"))) {
                BigDecimal v = contractValue(r);
                activeValue = activeValue.add(v == null ? BigDecimal.ZERO : v);
            }
        }
        summary.put("activeValue", activeValue);
        summary.put("retentionBalance", retention);

        String status = ListQuery.str(query, "status");
        if (status != null) {
            if (!FILTERS.contains(status)) {
                throw ErpException.business("Status kontrak tidak dikenal.");
            }
            where.add(switch (status) {
                case "Active" -> "c.status = 'Active' AND c.end_date >= CAST(:today AS date)";
                case "Expiring" -> "c.status = 'Active' AND c.end_date >= CAST(:today AS date) AND c.end_date <= CAST(:soon AS date)";
                case "Expired" -> "c.status = 'Active' AND c.end_date < CAST(:today AS date)";
                case "Open" -> "c.status IN ('Draft', 'Active')";
                default -> "c.status = '" + status + "'";
            });
        }
        String filtered = where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
        long total = jdbc.queryForObject("SELECT count(*)" + FROM + filtered, params, Long.class);
        params.put("limit", paging.limit());
        params.put("offset", paging.skip());
        List<Map<String, Object>> data = jdbc.queryForList("SELECT " + ROW_COLUMNS + FROM + filtered
                        + " ORDER BY CASE c.status WHEN 'Active' THEN 0 WHEN 'Draft' THEN 1 ELSE 2 END, c.end_date, c.contract_number DESC "
                        + "LIMIT :limit OFFSET :offset", params)
                .stream().map(r -> row(r, today)).toList();
        Map<String, Object> out = new LinkedHashMap<>(ListQuery.result(data, total, paging));
        out.put("summary", summary);
        return out;
    }

    private Map<String, Object> header(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + ROW_COLUMNS + ", "
                + iso("c.activated_at") + " AS activated_at, c.activated_by_id, " + iso("c.closed_at") + " AS closed_at, c.closed_by_id, "
                + iso("c.terminated_at") + " AS terminated_at, c.terminated_by_id, c.termination_reason, c.created_by_id, "
                + iso("c.created_at") + " AS created_at" + FROM + " WHERE c.id = :id", p("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Kontrak tidak ditemukan.");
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

    List<Map<String, Object>> lineRows(String contractId) {
        return jdbc.queryForList("SELECT l.id, l.line_no, l.inventory_item_id, l.service_item_id, l.description, l.unit, l.quantity, l.rate, "
                + "l.account_id, l.notes, coalesce(ii.code, sv.code) AS item_code, a.account_number, a.name AS account_name "
                + "FROM purchase_contract_lines l LEFT JOIN inventory_items ii ON ii.id = l.inventory_item_id "
                + "LEFT JOIN service_items sv ON sv.id = l.service_item_id LEFT JOIN accounts a ON a.id = l.account_id "
                + "WHERE l.contract_id = :id ORDER BY l.line_no, l.id", p("id", contractId));
    }

    /** Kumulatif tersertifikasi per baris BOQ dari sertifikat sah terakhir: lineId → [kuantitas, nilai]. */
    Map<String, BigDecimal[]> certifiedToDate(String contractId) {
        Map<String, BigDecimal[]> out = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT cl.contract_line_id, cl.qty_to_date, cl.amount_to_date "
                + "FROM purchase_contract_certificate_lines cl WHERE cl.certificate_id = (SELECT x.id FROM purchase_contract_certificates x "
                + "WHERE x.contract_id = :c AND x.status = 'Certified' ORDER BY x.seq DESC LIMIT 1)", p("c", contractId))) {
            out.put((String) r.get("contract_line_id"), new BigDecimal[]{num(r.get("qty_to_date")), money(r.get("amount_to_date"))});
        }
        return out;
    }

    /** GET /purchase-contracts/{id} — header, baris + pemakaian, PO call-off, sertifikat, pelepasan retensi, adendum. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        LocalDate today = ErpContractPoGuard.today();
        Map<String, Object> h = header(id);
        Map<String, Object> out = row(h, today);
        boolean work = "Work".equals(h.get("kind"));
        out.put("valueCap", h.get("value_cap"));
        out.put("paymentTermDays", h.get("payment_term_days"));
        out.put("retentionPct", h.get("retention_pct"));
        out.put("taxPct", h.get("tax_pct"));
        out.put("pphPct", h.get("pph_pct"));
        out.put("notes", h.get("notes"));
        Map<String, Object> exp = account((String) h.get("expense_account_id"));
        out.put("expenseAccountId", h.get("expense_account_id"));
        out.put("expenseAccountNumber", exp == null ? null : exp.get("account_number"));
        out.put("expenseAccountName", exp == null ? null : exp.get("name"));
        String retId = (String) h.get("retention_account_id");
        Map<String, Object> ret = account(retId);
        out.put("retentionAccountId", retId);
        out.put("retentionAccountNumber", ret == null ? null : ret.get("account_number"));
        out.put("retentionAccountName", ret == null ? null : ret.get("name"));
        out.put("projectName", h.get("project_id") == null ? null
                : jdbc.queryForObject("SELECT name FROM projects WHERE id = :id", p("id", h.get("project_id")), String.class));
        out.put("projectActivityId", h.get("project_activity_id"));
        List<Map<String, Object>> act = h.get("project_activity_id") == null ? List.of()
                : jdbc.queryForList("SELECT code, name FROM project_activities WHERE id = :id", p("id", h.get("project_activity_id")));
        out.put("projectActivityCode", act.isEmpty() ? null : act.get(0).get("code"));
        out.put("projectActivityName", act.isEmpty() ? null : act.get(0).get("name"));
        out.put("activatedAt", h.get("activated_at"));
        out.put("activatedByName", userName(h.get("activated_by_id")));
        out.put("closedAt", h.get("closed_at"));
        out.put("closedByName", userName(h.get("closed_by_id")));
        out.put("terminatedAt", h.get("terminated_at"));
        out.put("terminatedByName", userName(h.get("terminated_by_id")));
        out.put("terminationReason", h.get("termination_reason"));
        out.put("createdByName", userName(h.get("created_by_id")));
        out.put("createdAt", h.get("created_at"));

        List<Map<String, Object>> lineRows = lineRows(id);
        Map<String, BigDecimal[]> usage = work ? Map.of() : guard.lineUsage(lineRows.stream().map(l -> (String) l.get("id")).toList());
        Map<String, BigDecimal[]> certified = work ? certifiedToDate(id) : Map.of();
        List<Map<String, Object>> lines = new ArrayList<>();
        for (Map<String, Object> l : lineRows) {
            Map<String, Object> m = new LinkedHashMap<>();
            String lineId = (String) l.get("id");
            BigDecimal quantity = l.get("quantity") == null ? null : num(l.get("quantity"));
            BigDecimal rate = money(l.get("rate"));
            m.put("id", lineId);
            m.put("lineNo", l.get("line_no"));
            m.put("inventoryItemId", l.get("inventory_item_id"));
            m.put("serviceItemId", l.get("service_item_id"));
            m.put("itemCode", l.get("item_code"));
            m.put("description", l.get("description"));
            m.put("unit", l.get("unit"));
            m.put("quantity", qty(quantity));
            m.put("rate", rate);
            m.put("amount", quantity == null ? null : Money.round2(quantity.multiply(rate)));
            m.put("accountId", l.get("account_id"));
            m.put("accountNumber", l.get("account_number"));
            m.put("accountName", l.get("account_name"));
            m.put("notes", l.get("notes"));
            if (work) {
                BigDecimal[] c = certified.getOrDefault(lineId, new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                m.put("certifiedQty", qty(c[0]));
                m.put("certifiedAmount", c[1]);
                m.put("progressPct", quantity == null || quantity.signum() == 0 ? null
                        : c[0].multiply(HUNDRED).divide(quantity, 1, RoundingMode.HALF_UP));
            } else {
                BigDecimal[] u = usage.getOrDefault(lineId, new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                m.put("orderedQty", qty(u[0]));
                m.put("orderedValue", u[1]);
                m.put("remainingQty", quantity == null ? null : qty(quantity.subtract(u[0]).max(BigDecimal.ZERO)));
            }
            lines.add(m);
        }
        out.put("lines", lines);
        BigDecimal held = money(h.get("retention_held"));
        BigDecimal released = money(h.get("retention_released"));
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("contractValue", contractValue(h));
        totals.put("orderedValue", money(h.get("ordered_value")));
        totals.put("capRemaining", h.get("value_cap") == null ? null : money(h.get("value_cap")).subtract(money(h.get("ordered_value"))).max(BigDecimal.ZERO));
        totals.put("certifiedGross", money(h.get("certified_gross")));
        totals.put("retentionHeld", held);
        totals.put("retentionReleased", released);
        totals.put("retentionBalance", held.subtract(released));
        out.put("totals", totals);

        out.put("purchaseOrders", jdbc.queryForList("SELECT po.id, po.po_number, " + day("po.date") + " AS date, po.status, po.approval_status, "
                        + iso("po.closed_at") + " AS closed_at, COALESCE(SUM(round(poi.quantity * poi.estimated_rate * (1 - poi.discount / 100), 2)), 0) AS amount "
                        + "FROM purchase_orders po "
                        + "JOIN purchase_order_items poi ON poi.purchase_order_id = po.id JOIN purchase_contract_lines l ON l.id = poi.contract_line_id "
                        + "WHERE l.contract_id = :id GROUP BY po.id ORDER BY po.date DESC, po.po_number DESC", p("id", id)).stream()
                .map(r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", r.get("id"));
                    m.put("poNumber", r.get("po_number"));
                    m.put("date", r.get("date"));
                    m.put("status", r.get("status"));
                    m.put("approvalStatus", r.get("approval_status"));
                    m.put("closedAt", r.get("closed_at"));
                    m.put("amount", money(r.get("amount")));
                    return m;
                }).toList());
        out.put("amendments", jdbc.queryForList("SELECT x.id, x.seq, x.reason, x.value_before, x.value_after, CAST(x.changes AS text) AS changes, "
                        + "coalesce(u.full_name, u.username) AS by_name, " + iso("x.created_at") + " AS created_at FROM purchase_contract_amendments x "
                        + "LEFT JOIN users u ON u.id = x.created_by_id WHERE x.contract_id = :id ORDER BY x.seq DESC", p("id", id)).stream()
                .map(r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", r.get("id"));
                    m.put("seq", r.get("seq"));
                    m.put("reason", r.get("reason"));
                    m.put("valueBefore", r.get("value_before"));
                    m.put("valueAfter", r.get("value_after"));
                    m.put("changes", ErpJson.parse((String) r.get("changes")));
                    m.put("createdByName", r.get("by_name"));
                    m.put("createdAt", r.get("created_at"));
                    return m;
                }).toList());
        return out;
    }

    // ───────────────────────────── buat & ubah ─────────────────────────────

    record LineInput(String id, String inventoryItemId, String serviceItemId, String description, String unit, BigDecimal quantity,
                     BigDecimal rate, String accountId, String notes) {
    }

    record Input(String kind, String partyId, String title, String referenceNo, LocalDate startDate, LocalDate endDate, BigDecimal valueCap,
                 Integer paymentTermDays, BigDecimal retentionPct, BigDecimal taxPct, BigDecimal pphPct, String expenseAccountId,
                 String retentionAccountId, String projectId, String projectActivityId, String notes, List<LineInput> lines) {
    }

    List<LineInput> lines(JsonNode b, boolean work) {
        JsonNode arr = b.get("lines");
        if (arr == null || !arr.isArray() || arr.isEmpty()) {
            throw ErpException.business("Tambahkan minimal satu baris kontrak.");
        }
        List<LineInput> out = new ArrayList<>();
        int k = 0;
        for (JsonNode l : arr) {
            k++;
            String where = "Baris " + k;
            String inv = work ? null : text(l, "inventoryItemId", 64, where + ": barang");
            String svc = work ? null : text(l, "serviceItemId", 64, where + ": jasa");
            if (inv != null && svc != null) {
                throw ErpException.business(where + ": pilih barang atau jasa, tidak keduanya.");
            }
            String description = text(l, "description", 300, where + ": uraian");
            if (inv != null) {
                List<Map<String, Object>> it = jdbc.queryForList("SELECT name, unit FROM inventory_items WHERE id = :id", p("id", inv));
                if (it.isEmpty()) {
                    throw ErpException.business(where + ": barang tidak ditemukan.");
                }
                description = description != null ? description : (String) it.get(0).get("name");
            }
            if (svc != null) {
                List<Map<String, Object>> it = jdbc.queryForList("SELECT name FROM service_items WHERE id = :id", p("id", svc));
                if (it.isEmpty()) {
                    throw ErpException.business(where + ": jasa tidak ditemukan.");
                }
                description = description != null ? description : (String) it.get(0).get("name");
            }
            if (description == null) {
                throw ErpException.business(where + ": uraian wajib diisi.");
            }
            String unit = required(l, "unit", 30, where + ": satuan", where + ": satuan wajib diisi.");
            BigDecimal quantity = number(l, "quantity", where + ": kuantitas");
            if (quantity != null && quantity.compareTo(EPS) < 0) {
                throw ErpException.business(where + ": kuantitas harus lebih dari 0.");
            }
            if (work && quantity == null) {
                throw ErpException.business(where + ": kuantitas BOQ wajib diisi.");
            }
            BigDecimal rate = number(l, "rate", where + ": harga");
            if (rate == null || rate.signum() < 0) {
                throw ErpException.business(where + ": harga wajib diisi dan tidak boleh negatif.");
            }
            String accountId = work ? text(l, "accountId", 64, where + ": akun") : null;
            if (accountId != null) {
                checkAccount(accountId, Set.of("EXPENSE", "ASSET"), where + ": akun harus akun beban atau aset yang bukan grup.");
            }
            out.add(new LineInput(text(l, "id", 64, "Id baris"), inv, svc, description, unit, quantity == null ? null : Money.round(quantity, 3),
                    Money.round2(rate), accountId, text(l, "notes", 300, where + ": catatan")));
        }
        return out;
    }

    Input input(JsonNode b) {
        if (b == null || !b.isObject()) {
            throw ErpException.business("Data kontrak tidak valid.");
        }
        String kind = text(b, "kind", 10, "Jenis kontrak");
        if (kind == null || !KINDS.contains(kind)) {
            throw ErpException.business("Pilih jenis kontrak: pasokan (payung) atau subkontrak pekerjaan.");
        }
        boolean work = "Work".equals(kind);
        String partyId = text(b, "partyId", 64, "Pemasok");
        if (partyId == null) {
            throw ErpException.business("Pemasok wajib dipilih.");
        }
        List<Map<String, Object>> party = jdbc.queryForList("SELECT party_type FROM parties WHERE id = :id", p("id", partyId));
        if (party.isEmpty()) {
            throw ErpException.business("Pemasok tidak ditemukan.");
        }
        if (!List.of("Supplier", "Both").contains(String.valueOf(party.get(0).get("party_type")))) {
            throw ErpException.business("Mitra yang dipilih bukan pemasok.");
        }
        String title = required(b, "title", 200, "Judul kontrak", "Judul kontrak wajib diisi.");
        LocalDate start = ContractSql.date(b, "startDate", "Tanggal mulai");
        LocalDate end = ContractSql.date(b, "endDate", "Tanggal berakhir");
        if (start == null || end == null) {
            throw ErpException.business("Masa berlaku kontrak wajib diisi.");
        }
        if (end.isBefore(start)) {
            throw ErpException.business("Tanggal berakhir tidak boleh sebelum tanggal mulai.");
        }
        BigDecimal cap = work ? null : number(b, "valueCap", "Plafon nilai");
        if (cap != null && cap.signum() <= 0) {
            throw ErpException.business("Plafon nilai harus lebih dari 0, atau kosongkan.");
        }
        String expense = work ? text(b, "expenseAccountId", 64, "Akun beban") : null;
        if (expense != null) {
            checkAccount(expense, Set.of("EXPENSE", "ASSET"), "Akun beban/aset subkontrak harus akun beban atau aset yang bukan grup.");
        }
        String retention = work ? text(b, "retentionAccountId", 64, "Akun Hutang Retensi") : null;
        String projectId = text(b, "projectId", 64, "Proyek");
        String projectActivityId = text(b, "projectActivityId", 64, "Aktivitas proyek");
        if (projectId == null && projectActivityId != null) {
            throw ErpException.business("Pilih proyek untuk aktivitas proyek.");
        }
        if (projectId != null) {
            projects.assertLinkable(projectId, projectActivityId);
        }
        if (retention != null) {
            checkAccount(retention, Set.of("LIABILITY"), "Akun Hutang Retensi harus akun kewajiban yang bukan grup.");
        }
        return new Input(kind, partyId, title, text(b, "referenceNo", 100, "Nomor kontrak pemasok"), start, end,
                cap == null ? null : Money.round2(cap), integer(b, "paymentTermDays", "Termin pembayaran", 0, 365),
                work ? pct(b, "retentionPct", "Retensi", BigDecimal.valueOf(50)) : BigDecimal.ZERO,
                pct(b, "taxPct", "PPN", HUNDRED), work ? pct(b, "pphPct", "PPh", HUNDRED) : BigDecimal.ZERO, expense, retention,
                projectId, projectActivityId, text(b, "notes", 2000, "Catatan"), lines(b, work));
    }

    private static Map<String, Object> headerParams(Input in) {
        return p("kind", in.kind(), "party", in.partyId(), "title", in.title(), "ref", in.referenceNo(), "start", in.startDate().toString(),
                "end", in.endDate().toString(), "cap", in.valueCap(), "term", in.paymentTermDays(), "ret", in.retentionPct(), "tax", in.taxPct(),
                "pph", in.pphPct(), "exp", in.expenseAccountId(), "retAcc", in.retentionAccountId(), "notes", in.notes(), "project", in.projectId(),
                "projAct", in.projectActivityId());
    }

    private void insertLine(String contractId, int lineNo, LineInput l) {
        jdbc.update("INSERT INTO purchase_contract_lines (id, contract_id, line_no, inventory_item_id, service_item_id, description, unit, quantity, "
                + "rate, account_id, notes) VALUES (:id, :c, :n, :inv, :svc, :d, :u, :q, :r, :a, :notes)",
                p("id", UUID.randomUUID().toString(), "c", contractId, "n", lineNo, "inv", l.inventoryItemId(), "svc", l.serviceItemId(),
                        "d", l.description(), "u", l.unit(), "q", l.quantity(), "r", l.rate(), "a", l.accountId(), "notes", l.notes()));
    }

    private Map<String, Object> lock(String id) {
        List<Map<String, Object>> r = jdbc.queryForList("SELECT id, contract_number, kind, status, party_id, " + day("start_date") + " AS start_date, "
                + day("end_date") + " AS end_date, value_cap, retention_pct, expense_account_id, retention_account_id, project_id, project_activity_id "
                + "FROM purchase_contracts WHERE id = :id FOR UPDATE", p("id", id));
        if (r.isEmpty()) {
            throw ErpException.notFound("Kontrak tidak ditemukan.");
        }
        return r.get(0);
    }

    @ErpTx
    public Map<String, Object> create(JsonNode body, String userId) {
        Input in = input(body);
        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("KTR", Instant.now(), "purchase_contracts", "contract_number");
        Map<String, Object> params = headerParams(in);
        params.put("id", id);
        params.put("no", number);
        params.put("u", userId);
        jdbc.update("INSERT INTO purchase_contracts (id, contract_number, kind, party_id, title, reference_no, start_date, end_date, value_cap, "
                + "payment_term_days, retention_pct, tax_pct, pph_pct, expense_account_id, retention_account_id, notes, project_id, project_activity_id, "
                + "status, created_by_id, created_at, updated_at) VALUES (:id, :no, :kind, :party, :title, :ref, CAST(:start AS date), CAST(:end AS date), "
                + ":cap, :term, :ret, :tax, :pph, :exp, :retAcc, :notes, :project, :projAct, 'Draft', :u, " + NOW_UTC + ", " + NOW_UTC + ")", params);
        int n = 0;
        for (LineInput l : in.lines()) {
            insertLine(id, ++n, l);
        }
        return get(id);
    }

    @ErpTx
    public Map<String, Object> update(String id, JsonNode body) {
        Map<String, Object> cur = lock(id);
        if (!"Draft".equals(cur.get("status"))) {
            throw ErpException.business("Hanya kontrak Draft yang bisa diubah langsung; untuk kontrak aktif gunakan adendum.");
        }
        Input in = input(body);
        Map<String, Object> params = headerParams(in);
        params.put("id", id);
        jdbc.update("UPDATE purchase_contracts SET kind = :kind, party_id = :party, title = :title, reference_no = :ref, start_date = CAST(:start AS date), "
                + "end_date = CAST(:end AS date), value_cap = :cap, payment_term_days = :term, retention_pct = :ret, tax_pct = :tax, pph_pct = :pph, "
                + "expense_account_id = :exp, retention_account_id = :retAcc, notes = :notes, project_id = :project, project_activity_id = :projAct, "
                + "updated_at = " + NOW_UTC + " WHERE id = :id", params);
        jdbc.update("DELETE FROM purchase_contract_lines WHERE contract_id = :id", p("id", id));
        int n = 0;
        for (LineInput l : in.lines()) {
            insertLine(id, ++n, l);
        }
        return get(id);
    }

    @ErpTx
    public void delete(String id) {
        Map<String, Object> cur = lock(id);
        if (!"Draft".equals(cur.get("status"))) {
            throw ErpException.business("Hanya kontrak Draft yang bisa dihapus; kontrak aktif ditutup atau diakhiri.");
        }
        jdbc.update("DELETE FROM purchase_contracts WHERE id = :id", p("id", id));
    }

    // ───────────────────────────── status ─────────────────────────────

    /** POST /{id}/activate — Draft → Active (kapabilitas). */
    @ErpTx
    public Map<String, Object> activate(String id, String userId) {
        Map<String, Object> c = lock(id);
        if (!"Draft".equals(c.get("status"))) {
            throw ErpException.business("Hanya kontrak Draft yang bisa diaktifkan.");
        }
        if (parseDay(c.get("end_date")).isBefore(ErpContractPoGuard.today())) {
            throw ErpException.business("Masa berlaku kontrak sudah lewat; ubah tanggal berakhirnya dulu.");
        }
        if ("Work".equals(c.get("kind"))) {
            if (c.get("expense_account_id") == null) {
                throw ErpException.business("Pilih akun beban/aset subkontrak sebelum mengaktifkan kontrak.");
            }
            if (num(c.get("retention_pct")).signum() > 0 && c.get("retention_account_id") == null) {
                String def = defaultRetentionAccountId();
                if (def == null) {
                    throw ErpException.business("Pilih akun Hutang Retensi (atau atur akun bawaannya) sebelum mengaktifkan kontrak.");
                }
                jdbc.update("UPDATE purchase_contracts SET retention_account_id = :a WHERE id = :id", p("a", def, "id", id));
            }
        }
        jdbc.update("UPDATE purchase_contracts SET status = 'Active', activated_at = " + NOW_UTC + ", activated_by_id = :u, updated_at = " + NOW_UTC
                + " WHERE id = :id", p("u", userId, "id", id));
        return get(id);
    }

    private void assertNoDraftCertificate(String id) {
        Long drafts = jdbc.queryForObject("SELECT count(*) FROM purchase_contract_certificates WHERE contract_id = :id AND status = 'Draft'",
                p("id", id), Long.class);
        if (drafts != null && drafts > 0) {
            throw ErpException.business("Masih ada sertifikat progres Draft; sahkan atau hapus dulu.");
        }
    }

    /** POST /{id}/close — Active → Closed (kapabilitas). */
    @ErpTx
    public Map<String, Object> close(String id, String userId) {
        Map<String, Object> c = lock(id);
        if (!"Active".equals(c.get("status"))) {
            throw ErpException.business("Hanya kontrak aktif yang bisa ditutup.");
        }
        assertNoDraftCertificate(id);
        jdbc.update("UPDATE purchase_contracts SET status = 'Closed', closed_at = " + NOW_UTC + ", closed_by_id = :u, updated_at = " + NOW_UTC
                + " WHERE id = :id", p("u", userId, "id", id));
        return get(id);
    }

    /** POST /{id}/terminate — Active → Terminated dengan alasan (kapabilitas). */
    @ErpTx
    public Map<String, Object> terminate(String id, JsonNode body, String userId) {
        Map<String, Object> c = lock(id);
        if (!"Active".equals(c.get("status"))) {
            throw ErpException.business("Hanya kontrak aktif yang bisa diakhiri.");
        }
        String reason = required(body, "reason", 500, "Alasan", "Alasan pengakhiran kontrak wajib diisi.");
        assertNoDraftCertificate(id);
        jdbc.update("UPDATE purchase_contracts SET status = 'Terminated', terminated_at = " + NOW_UTC + ", terminated_by_id = :u, "
                + "termination_reason = :r, updated_at = " + NOW_UTC + " WHERE id = :id", p("u", userId, "r", reason, "id", id));
        return get(id);
    }

    // ───────────────────────────── adendum ─────────────────────────────

    private static Map<String, Object> lineSnapshot(Object description, Object unit, BigDecimal quantity, BigDecimal rate) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("description", description);
        m.put("unit", unit);
        m.put("quantity", qty(quantity));
        m.put("rate", rate);
        return m;
    }

    /**
     * POST /{id}/amend — body {@code { reason, endDate?, valueCap?, lines: [{ id?, ... }] }} (kapabilitas). Baris dengan id
     * lama diperbarui, baris tanpa id ditambahkan, baris lama yang tidak dikirim dihapus.
     */
    @ErpTx
    public Map<String, Object> amend(String id, JsonNode body, String userId) {
        Map<String, Object> c = lock(id);
        if (!"Active".equals(c.get("status"))) {
            throw ErpException.business("Adendum hanya untuk kontrak aktif.");
        }
        String reason = required(body, "reason", 500, "Alasan", "Alasan adendum wajib diisi.");
        boolean work = "Work".equals(c.get("kind"));
        LocalDate start = parseDay(c.get("start_date"));
        LocalDate oldEnd = parseDay(c.get("end_date"));
        LocalDate newEnd = ContractSql.date(body, "endDate", "Tanggal berakhir");
        if (newEnd == null) {
            newEnd = oldEnd;
        }
        if (newEnd.isBefore(start)) {
            throw ErpException.business("Tanggal berakhir tidak boleh sebelum tanggal mulai.");
        }
        BigDecimal oldCap = c.get("value_cap") == null ? null : money(c.get("value_cap"));
        BigDecimal newCap = oldCap;
        if (!work && body.has("valueCap")) {
            newCap = number(body, "valueCap", "Plafon nilai");
            if (newCap != null && newCap.signum() <= 0) {
                throw ErpException.business("Plafon nilai harus lebih dari 0, atau kosongkan.");
            }
            newCap = newCap == null ? null : Money.round2(newCap);
        }
        List<LineInput> inputs = lines(body, work);
        List<Map<String, Object>> existing = lineRows(id);
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        existing.forEach(l -> byId.put((String) l.get("id"), l));
        Map<String, BigDecimal[]> usage = work ? certifiedToDate(id) : guard.lineUsage(byId.keySet());
        BigDecimal valueBefore = contractValueOf(work, oldCap, existing);

        List<Map<String, Object>> changes = new ArrayList<>();
        Set<String> kept = new HashSet<>();
        for (LineInput in : inputs) {
            Map<String, Object> old = in.id() == null ? null : byId.get(in.id());
            if (in.id() != null && old == null) {
                throw ErpException.business("Baris kontrak " + in.description() + " tidak ditemukan.");
            }
            if (old == null) {
                Map<String, Object> ch = new LinkedHashMap<>();
                ch.put("type", "Added");
                ch.put("after", lineSnapshot(in.description(), in.unit(), in.quantity(), in.rate()));
                changes.add(ch);
                continue;
            }
            kept.add(in.id());
            BigDecimal oldQty = old.get("quantity") == null ? null : num(old.get("quantity"));
            BigDecimal oldRate = money(old.get("rate"));
            BigDecimal[] used = usage.getOrDefault(in.id(), new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            if (in.quantity() != null && used[0].subtract(in.quantity()).compareTo(EPS) > 0) {
                throw ErpException.business("Baris " + in.description() + ": kuantitas " + plain(in.quantity()) + " di bawah yang sudah "
                        + (work ? "disahkan" : "dipesan") + " (" + plain(used[0]) + " " + in.unit() + ").");
            }
            if (work && used[0].signum() > 0 && in.rate().compareTo(oldRate) != 0) {
                throw ErpException.business("Baris " + in.description() + ": tarif baris yang sudah disertifikasi tidak bisa diubah; tambahkan baris baru.");
            }
            boolean changed = !Objects.equals(qty(oldQty), qty(in.quantity())) || oldRate.compareTo(in.rate()) != 0
                    || !Objects.equals(old.get("description"), in.description()) || !Objects.equals(old.get("unit"), in.unit());
            if (changed) {
                Map<String, Object> ch = new LinkedHashMap<>();
                ch.put("type", "Changed");
                ch.put("before", lineSnapshot(old.get("description"), old.get("unit"), oldQty, oldRate));
                ch.put("after", lineSnapshot(in.description(), in.unit(), in.quantity(), in.rate()));
                changes.add(ch);
            }
        }
        for (Map<String, Object> old : existing) {
            String lineId = (String) old.get("id");
            if (kept.contains(lineId)) {
                continue;
            }
            BigDecimal[] used = usage.getOrDefault(lineId, new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            boolean referenced = work ? used[0].signum() > 0 : Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM purchase_order_items poi JOIN purchase_orders po ON po.id = poi.purchase_order_id "
                            + "WHERE poi.contract_line_id = :l AND po.status <> 'Cancelled')", p("l", lineId), Boolean.class));
            if (referenced) {
                throw ErpException.business("Baris " + old.get("description") + " sudah " + (work ? "disertifikasi" : "dipakai PO")
                        + "; tidak bisa dihapus.");
            }
            Map<String, Object> ch = new LinkedHashMap<>();
            ch.put("type", "Removed");
            ch.put("before", lineSnapshot(old.get("description"), old.get("unit"),
                    old.get("quantity") == null ? null : num(old.get("quantity")), money(old.get("rate"))));
            changes.add(ch);
        }
        if (!newEnd.equals(oldEnd)) {
            changes.add(ErpJson.map("type", "EndDate", "before", oldEnd.toString(), "after", newEnd.toString()));
        }
        if (!Objects.equals(oldCap, newCap)) {
            changes.add(ErpJson.map("type", "ValueCap", "before", oldCap, "after", newCap));
        }
        if (changes.isEmpty()) {
            throw ErpException.business("Tidak ada perubahan pada adendum.");
        }
        if (!work && newCap != null) {
            BigDecimal ordered = guard.contractUsedValue(id);
            if (ordered.subtract(newCap).compareTo(new BigDecimal("0.005")) > 0) {
                throw ErpException.business("Plafon baru di bawah nilai PO yang sudah dibuat (" + rupiah(ordered) + ").");
            }
        }

        // Terapkan: baris lama yang dihapus, perbarui yang ada, tambah yang baru (nomor baris berurutan).
        for (Map<String, Object> old : existing) {
            if (!kept.contains((String) old.get("id"))) {
                jdbc.update("DELETE FROM purchase_contract_lines WHERE id = :id", p("id", old.get("id")));
            }
        }
        int n = 0;
        for (LineInput in : inputs) {
            n++;
            if (in.id() != null) {
                jdbc.update("UPDATE purchase_contract_lines SET line_no = :n, inventory_item_id = :inv, service_item_id = :svc, description = :d, "
                        + "unit = :u, quantity = :q, rate = :r, account_id = :a, notes = :notes WHERE id = :id",
                        p("n", n, "inv", in.inventoryItemId(), "svc", in.serviceItemId(), "d", in.description(), "u", in.unit(), "q", in.quantity(),
                                "r", in.rate(), "a", in.accountId(), "notes", in.notes(), "id", in.id()));
            } else {
                insertLine(id, n, in);
            }
        }
        jdbc.update("UPDATE purchase_contracts SET end_date = CAST(:end AS date), value_cap = :cap, updated_at = " + NOW_UTC + " WHERE id = :id",
                p("end", newEnd.toString(), "cap", newCap, "id", id));
        BigDecimal valueAfter = contractValueOf(work, newCap, lineRows(id));
        Integer seq = jdbc.queryForObject("SELECT COALESCE(MAX(seq), 0) + 1 FROM purchase_contract_amendments WHERE contract_id = :c",
                p("c", id), Integer.class);
        jdbc.update("INSERT INTO purchase_contract_amendments (id, contract_id, seq, reason, value_before, value_after, changes, created_by_id, created_at) "
                + "VALUES (:id, :c, :s, :r, :vb, :va, CAST(:ch AS jsonb), :u, " + NOW_UTC + ")",
                p("id", UUID.randomUUID().toString(), "c", id, "s", seq, "r", reason, "vb", valueBefore, "va", valueAfter,
                        "ch", ErpJson.stringify(changes), "u", userId));
        // PO terbuka tetap divalidasi saat diubah berikutnya; nilai adendum sendiri sudah dicek di atas.
        return get(id);
    }

    private static BigDecimal contractValueOf(boolean work, BigDecimal cap, List<Map<String, Object>> lines) {
        if (!work && cap != null) {
            return cap;
        }
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> l : lines) {
            if (l.get("quantity") == null) {
                return work ? total : null;
            }
            total = total.add(Money.round2(num(l.get("quantity")).multiply(money(l.get("rate")))));
        }
        return total;
    }

    /** Header ringkas kontrak untuk service lain di paket ini (status, jenis, pemasok, masa berlaku, persen). */
    Map<String, Object> lockForWork(String id) {
        return lock(id);
    }

    static String describeDates(Map<String, Object> c) {
        return dmy(parseDay(c.get("start_date"))) + " – " + dmy(parseDay(c.get("end_date")));
    }
}
