package id.neravoxa.erp.incentive;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.core.accounting.ErpFiscalYearService;
import id.neravoxa.erp.core.accounting.ErpGlPostingService;
import id.neravoxa.erp.core.accounting.ErpPartyBalanceService;
import id.neravoxa.erp.core.accounting.ErpSystemAccountService;
import id.neravoxa.erp.core.accounting.SystemAccountRole;
import id.neravoxa.erp.entity.DocumentStatus;
import id.neravoxa.erp.entity.FiscalYear;
import id.neravoxa.erp.entity.JournalEntry;
import id.neravoxa.erp.entity.Payment;
import id.neravoxa.erp.entity.PaymentType;
import id.neravoxa.erp.pricing.ErpSalesIncentiveSettingsService;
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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
import static id.neravoxa.erp.incentive.IncentiveSql.qty;
import static id.neravoxa.erp.incentive.IncentiveSql.utc;

/**
 * Perjanjian & penyelesaian rebate penjualan (padanan IFS "Rebate Agreement" + "Rebate Settlement").
 *
 * <pre>
 *   Cakupan   : satu pelanggan, atau grup pelanggan (tiap anggota dihitung sendiri-sendiri); barang tertentu, grup
 *               barang, atau semua barang & jasa.
 *   Volume    : invoice penjualan (bukan draft/batal) bertanggal dalam masa berlaku s.d. tanggal hitung — nilai DPP baris
 *               setelah diskon baris & potongan header (biaya lain dan PPN tidak ikut) atau kuantitas — dikurangi retur
 *               bertanggal dalam rentang yang sama.
 *   Tingkat   : Retro = seluruh nilai memakai tarif tingkat tertinggi yang tercapai; Progressive = tiap lapisan volume
 *               memakai tarif lapisannya (dasar kuantitas: nilai dibagi proporsional per lapisan).
 *   Penyelesaian (kumulatif): hak rebate s.d. tanggal − rebate yang sudah diselesaikan (penyelesaian aktif). Kelebihan
 *               (mis. karena retur setelah penyelesaian) hanya ditampilkan, tidak ditarik otomatis.
 *               Jurnal: Rebate Penjualan (D) / Uang Muka Pelanggan (K, per pelanggan) + payment CustomerDeposit per
 *               pelanggan (kredit yang bisa dipakai di invoice berikutnya atau dikembalikan).
 *   Batal     : wajib alasan; ditolak bila kredit rebate sudah dipakai atau dikembalikan. Jurnal & kredit dibalik.
 * </pre>
 */
@Service
public class ErpRebateService {

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpSalesIncentiveSettingsService settings;
    private final ErpGlPostingService gl;
    private final ErpFiscalYearService fiscalYears;
    private final ErpSystemAccountService systemAccounts;
    private final ErpDocumentNumberService numbers;
    private final ErpPartyBalanceService partyBalances;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpRebateService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpSalesIncentiveSettingsService settings,
                            ErpGlPostingService gl, ErpFiscalYearService fiscalYears, ErpSystemAccountService systemAccounts,
                            ErpDocumentNumberService numbers, ErpPartyBalanceService partyBalances) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.gl = gl;
        this.fiscalYears = fiscalYears;
        this.systemAccounts = systemAccounts;
        this.numbers = numbers;
        this.partyBalances = partyBalances;
    }

    private static String today() {
        return ErpDates.businessToday().toString();
    }

    private static final String COLUMNS = "r.id, r.code, r.name, " + SalesScope.LABEL_COLUMNS + ", r.basis, r.method, "
            + day("r.valid_from") + " AS \"validFrom\", " + day("r.valid_to") + " AS \"validTo\", r.account_id AS \"accountId\", "
            + "a.account_number AS \"accountNumber\", a.name AS \"accountName\", r.is_active AS \"isActive\", r.notes, "
            + SalesScope.STATUS + " AS status, "
            + "(SELECT CAST(count(*) AS int) FROM sales_rebate_tiers t WHERE t.agreement_id = r.id) AS \"tierCount\", "
            + "(SELECT MAX(t.rate_pct) FROM sales_rebate_tiers t WHERE t.agreement_id = r.id) AS \"maxRate\", "
            + "(SELECT COALESCE(SUM(s.total_amount), 0) FROM sales_rebate_settlements s WHERE s.agreement_id = r.id AND s.status = 'Posted') AS \"settledTotal\", "
            + "(SELECT " + day("MAX(s.date)") + " FROM sales_rebate_settlements s WHERE s.agreement_id = r.id AND s.status = 'Posted') AS \"lastSettledTo\", "
            + "(SELECT CAST(count(*) AS int) FROM party_sales_terms m WHERE m.customer_group_id = r.customer_group_id) AS \"memberCount\", "
            + iso("r.updated_at") + " AS \"updatedAt\"";
    private static final String FROM = " FROM sales_rebate_agreements r" + SalesScope.LABEL_JOINS + " LEFT JOIN accounts a ON a.id = r.account_id";

    private static Map<String, Object> shape(Map<String, Object> r) {
        r.put("maxRate", r.get("maxRate") == null ? null : money(r.get("maxRate")));
        r.put("settledTotal", money(r.get("settledTotal")));
        if (r.get("customerGroupId") == null) {
            r.put("memberCount", null);
        }
        return r;
    }

    // ───────────────────────────── perjanjian ─────────────────────────────

    /** GET /sales-incentives/rebates (?search, status, partyId, customerGroupId). */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("today", today());
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (r.code ILIKE :like OR r.name ILIKE :like OR cp.name ILIKE :like OR cg.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        String status = ListQuery.str(query, "status");
        if (status != null) {
            if (!List.of("Active", "Scheduled", "Expired", "Inactive").contains(status)) {
                throw ErpException.business("Filter status tidak valid.");
            }
            where.append(" AND ").append(SalesScope.STATUS).append(" = :status");
            p.put("status", status);
        }
        for (String[] f : new String[][]{{"partyId", "r.party_id"}, {"customerGroupId", "r.customer_group_id"}}) {
            String v = ListQuery.str(query, f[0]);
            if (v != null) {
                where.append(" AND ").append(f[1]).append(" = :").append(f[0]);
                p.put(f[0], v);
            }
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where
                + " ORDER BY r.is_active DESC, r.valid_to DESC, r.code LIMIT :limit OFFSET :offset", p);
        return ListQuery.result(rows.stream().map(ErpRebateService::shape).toList(), total == null ? 0 : total, paging);
    }

    private Map<String, Object> row(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE r.id = :id", map("id", id, "today", today()));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Perjanjian rebate tidak ditemukan.");
        }
        return shape(rows.get(0));
    }

    record Tier(BigDecimal threshold, BigDecimal rate) {
    }

    private List<Tier> tiers(String agreementId) {
        return jdbc.queryForList("SELECT threshold, rate_pct FROM sales_rebate_tiers WHERE agreement_id = :id ORDER BY threshold", map("id", agreementId))
                .stream().map(t -> new Tier(IncentiveSql.num(t.get("threshold")), money(t.get("rate_pct")))).toList();
    }

    /** GET /sales-incentives/rebates/:id — beserta tingkat & riwayat penyelesaian. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get(String id) {
        Map<String, Object> r = row(id);
        r.put("tiers", tiers(id).stream().map(t -> map("threshold", qty(t.threshold()), "ratePct", t.rate())).toList());
        r.put("settlements", settlementRows(" WHERE s.agreement_id = :agreement", map("agreement", id), 200, 0));
        return r;
    }

    record Input(String code, String name, SalesScope.Input scope, String basis, String method, LocalDate validFrom, LocalDate validTo,
                 String accountId, boolean active, String notes, List<Tier> tiers) {
    }

    private Input parse(JsonNode raw) {
        if (raw == null || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        String code = blankToNull(raw.path("code").asText(null));
        String name = blankToNull(raw.path("name").asText(null));
        if (code == null) {
            throw ErpException.business("Kode perjanjian rebate wajib diisi.");
        }
        if (code.length() > 30) {
            throw ErpException.business("Kode perjanjian rebate maksimal 30 karakter.");
        }
        if (name == null) {
            throw ErpException.business("Nama perjanjian rebate wajib diisi.");
        }
        SalesScope.Input scope = SalesScope.Input.of(raw);
        SalesScope.validate(jdbc, scope, true);
        String basis = blankToNull(raw.path("basis").asText("Value"));
        if (!List.of("Value", "Quantity").contains(basis)) {
            throw ErpException.business("Dasar rebate harus nilai penjualan atau kuantitas.");
        }
        if ("Quantity".equals(basis) && scope.itemGroupId() == null && scope.inventoryItemId() == null && scope.serviceItemId() == null) {
            throw ErpException.business("Dasar kuantitas butuh cakupan barang, jasa, atau grup barang dengan satuan yang sebanding.");
        }
        String method = blankToNull(raw.path("method").asText("Retro"));
        if (!List.of("Retro", "Progressive").contains(method)) {
            throw ErpException.business("Cara hitung tingkat harus retro atau progresif.");
        }
        LocalDate from = IncentiveSql.optionalDate(raw.path("validFrom").asText(null), "Berlaku mulai");
        LocalDate to = IncentiveSql.optionalDate(raw.path("validTo").asText(null), "Berlaku sampai");
        if (from == null || to == null) {
            throw ErpException.business("Masa berlaku perjanjian rebate wajib diisi.");
        }
        if (to.isBefore(from)) {
            throw ErpException.business("Tanggal berlaku sampai lebih awal dari tanggal berlaku mulai.");
        }
        String account = blankToNull(raw.path("accountId").asText(null));
        settings.checkAccount(account, List.of("REVENUE", "EXPENSE"), "Akun rebate harus akun pendapatan (pengurang penjualan) atau beban.");
        JsonNode t = raw.get("tiers");
        if (t == null || !t.isArray() || t.isEmpty()) {
            throw ErpException.business("Isi minimal satu tingkat rebate.");
        }
        if (t.size() > 20) {
            throw ErpException.business("Maksimal 20 tingkat rebate.");
        }
        List<Tier> tiers = new ArrayList<>();
        Set<BigDecimal> seen = new HashSet<>();
        int n = 1;
        for (JsonNode tn : t) {
            BigDecimal threshold = decimal(tn.get("threshold"), "Tingkat " + n + ": batas minimum");
            BigDecimal rate = decimal(tn.get("ratePct"), "Tingkat " + n + ": tarif");
            if (threshold == null) {
                threshold = BigDecimal.ZERO;
            }
            if (threshold.signum() < 0) {
                throw ErpException.business("Tingkat " + n + ": batas minimum tidak boleh negatif.");
            }
            if (rate == null || rate.signum() <= 0 || rate.compareTo(HUNDRED) > 0) {
                throw ErpException.business("Tingkat " + n + ": tarif rebate harus lebih dari 0 dan paling besar 100 persen.");
            }
            if (!seen.add(threshold.stripTrailingZeros())) {
                throw ErpException.business("Tingkat " + n + ": batas minimum yang sama sudah ada.");
            }
            tiers.add(new Tier(threshold, rate.setScale(2, RoundingMode.HALF_UP)));
            n++;
        }
        tiers.sort(Comparator.comparing(Tier::threshold));
        JsonNode active = raw.get("isActive");
        return new Input(code, name, scope, basis, method, from, to, account, active == null || active.isNull() || active.asBoolean(),
                blankToNull(raw.path("notes").asText(null)), tiers);
    }

    private static BigDecimal decimal(JsonNode n, String label) {
        if (n == null || n.isNull() || (n.isTextual() && n.asText().isBlank())) {
            return null;
        }
        try {
            return new BigDecimal(n.asText().trim());
        } catch (NumberFormatException e) {
            throw ErpException.business(label + " harus berupa angka.");
        }
    }

    private void assertUniqueCode(String code, String selfId) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM sales_rebate_agreements WHERE lower(code) = lower(:code) AND id <> :self",
                map("code", code, "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Kode perjanjian rebate " + code + " sudah dipakai.");
        }
    }

    private Map<String, Object> params(String id, Input b) {
        Map<String, Object> p = b.scope().params();
        p.putAll(map("id", id, "code", b.code(), "name", b.name(), "basis", b.basis(), "method", b.method(), "from", b.validFrom().toString(),
                "to", b.validTo().toString(), "account", b.accountId(), "active", b.active(), "notes", b.notes()));
        return p;
    }

    private void writeTiers(String id, List<Tier> tiers) {
        jdbc.update("DELETE FROM sales_rebate_tiers WHERE agreement_id = :id", map("id", id));
        for (Tier t : tiers) {
            jdbc.update("INSERT INTO sales_rebate_tiers (id, agreement_id, threshold, rate_pct) VALUES (:tid, :id, :th, :rate)",
                    map("tid", UUID.randomUUID().toString(), "id", id, "th", t.threshold(), "rate", t.rate()));
        }
    }

    /** POST /sales-incentives/rebates. */
    @ErpTx
    public Map<String, Object> create(JsonNode raw, String userId) {
        Input b = parse(raw);
        assertUniqueCode(b.code(), null);
        String id = UUID.randomUUID().toString();
        Map<String, Object> p = params(id, b);
        p.put("uid", userId);
        jdbc.update("INSERT INTO sales_rebate_agreements (id, code, name, party_id, customer_group_id, item_group_id, inventory_item_id, service_item_id, "
                + "basis, method, valid_from, valid_to, account_id, is_active, notes, created_by_id, created_at, updated_at) VALUES (:id, :code, :name, "
                + ":party, :cgroup, :igroup, :item, :svc, :basis, :method, CAST(:from AS date), CAST(:to AS date), :account, :active, :notes, :uid, "
                + IncentiveSql.NOW_UTC + ", " + IncentiveSql.NOW_UTC + ")", p);
        writeTiers(id, b.tiers());
        return get(id);
    }

    /**
     * PUT /sales-incentives/rebates/:id. Setelah ada penyelesaian aktif, pelanggan, cakupan barang, dasar, cara hitung,
     * dan tanggal mulai dikunci (tingkat, tanggal akhir, akun, status, dan catatan tetap bisa diubah).
     */
    @ErpTx
    public Map<String, Object> update(String id, JsonNode raw) {
        Map<String, Object> cur = row(id);
        Input b = parse(raw);
        assertUniqueCode(b.code(), id);
        Integer posted = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM sales_rebate_settlements WHERE agreement_id = :id AND status = 'Posted'",
                map("id", id), Integer.class);
        if (posted != null && posted > 0) {
            boolean locked = !Objects.equals(cur.get("partyId"), b.scope().partyId()) || !Objects.equals(cur.get("customerGroupId"), b.scope().customerGroupId())
                    || !Objects.equals(cur.get("itemGroupId"), b.scope().itemGroupId()) || !Objects.equals(cur.get("inventoryItemId"), b.scope().inventoryItemId())
                    || !Objects.equals(cur.get("serviceItemId"), b.scope().serviceItemId()) || !Objects.equals(cur.get("basis"), b.basis())
                    || !Objects.equals(cur.get("method"), b.method()) || !Objects.equals(cur.get("validFrom"), b.validFrom().toString());
            if (locked) {
                throw ErpException.business("Perjanjian sudah punya penyelesaian rebate: pelanggan, cakupan barang, dasar, cara hitung, dan tanggal mulai "
                        + "tidak bisa diubah. Buat perjanjian baru bila syaratnya berubah.");
            }
        }
        jdbc.update("UPDATE sales_rebate_agreements SET code = :code, name = :name, party_id = :party, customer_group_id = :cgroup, "
                + "item_group_id = :igroup, inventory_item_id = :item, service_item_id = :svc, basis = :basis, method = :method, "
                + "valid_from = CAST(:from AS date), valid_to = CAST(:to AS date), account_id = :account, is_active = :active, notes = :notes, "
                + "updated_at = " + IncentiveSql.NOW_UTC + " WHERE id = :id", params(id, b));
        writeTiers(id, b.tiers());
        return get(id);
    }

    /** DELETE /sales-incentives/rebates/:id — ditolak bila sudah punya penyelesaian (termasuk yang dibatalkan). */
    @ErpTx
    public void delete(String id) {
        row(id);
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM sales_rebate_settlements WHERE agreement_id = :id", map("id", id), Integer.class);
        if (n != null && n > 0) {
            throw ErpException.business("Perjanjian sudah punya penyelesaian rebate. Nonaktifkan saja.");
        }
        jdbc.update("DELETE FROM sales_rebate_agreements WHERE id = :id", map("id", id));
    }

    // ───────────────────────────── perhitungan ─────────────────────────────

    record Earned(BigDecimal earned, BigDecimal ratePct, BigDecimal reachedThreshold, BigDecimal nextThreshold, BigDecimal nextRate) {
    }

    /** Hak rebate dari volume (nilai & kuantitas) menurut tingkat, dasar, dan cara hitung. */
    static Earned earn(List<Tier> tiers, String basis, String method, BigDecimal value, BigDecimal quantity) {
        BigDecimal measure = "Quantity".equals(basis) ? quantity : value;
        Tier reached = null;
        Tier next = null;
        for (Tier t : tiers) {
            if (measure.signum() > 0 && t.threshold().compareTo(measure) <= 0) {
                reached = t;
            } else if (next == null && (measure.signum() <= 0 || t.threshold().compareTo(measure) > 0)) {
                next = t;
            }
        }
        BigDecimal zero = BigDecimal.ZERO.setScale(2);
        if (reached == null || value.signum() <= 0 || measure.signum() <= 0) {
            return new Earned(zero, BigDecimal.ZERO.setScale(4), null, next == null ? null : next.threshold(), next == null ? null : next.rate());
        }
        BigDecimal earned;
        BigDecimal rate;
        if ("Progressive".equals(method)) {
            BigDecimal e = BigDecimal.ZERO;
            for (int i = 0; i < tiers.size(); i++) {
                Tier t = tiers.get(i);
                if (t.threshold().compareTo(measure) >= 0) {
                    break;
                }
                BigDecimal upper = i + 1 < tiers.size() ? tiers.get(i + 1).threshold().min(measure) : measure;
                BigDecimal layer = upper.subtract(t.threshold()).max(BigDecimal.ZERO);
                BigDecimal layerValue = "Quantity".equals(basis) ? value.multiply(layer).divide(measure, 8, RoundingMode.HALF_UP) : layer;
                e = e.add(layerValue.multiply(t.rate()).divide(HUNDRED, 8, RoundingMode.HALF_UP));
            }
            earned = e.setScale(2, RoundingMode.HALF_UP);
            rate = earned.multiply(HUNDRED).divide(value, 4, RoundingMode.HALF_UP);
        } else {
            earned = IncentiveSql.pct(value, reached.rate());
            rate = reached.rate().setScale(4, RoundingMode.HALF_UP);
        }
        return new Earned(earned, rate, reached.threshold(), next == null ? null : next.threshold(), next == null ? null : next.rate());
    }

    /** Fragment SQL cakupan barang pada baris invoice {@code ii}. */
    private static String itemScope(Map<String, Object> a) {
        if (a.get("inventoryItemId") != null) {
            return " AND ii.inventory_item_id = :item";
        }
        if (a.get("serviceItemId") != null) {
            return " AND ii.service_item_id = :svc";
        }
        if (a.get("itemGroupId") != null) {
            return " AND EXISTS (SELECT 1 FROM sales_item_group_members g WHERE g.group_id = :igroup AND (g.inventory_item_id = ii.inventory_item_id "
                    + "OR g.service_item_id = ii.service_item_id))";
        }
        return "";
    }

    private record Volume(BigDecimal value, BigDecimal quantity) {
    }

    /** Volume per pelanggan dalam [from, to] (invoice dikurangi retur). */
    private Map<String, Volume> volumes(Map<String, Object> a, List<String> partyIds, LocalDate from, LocalDate to) {
        Map<String, Volume> out = new HashMap<>();
        if (partyIds.isEmpty() || to.isBefore(from)) {
            return out;
        }
        String[] range = IncentiveSql.range(from, to);
        Map<String, Object> p = map("parties", partyIds, "gte", range[0], "lt", range[1], "item", a.get("inventoryItemId"), "svc", a.get("serviceItemId"),
                "igroup", a.get("itemGroupId"));
        String scope = itemScope(a);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT party_id, SUM(net) AS value, SUM(qty) AS qty FROM ("
                + "SELECT si.party_id, ii.quantity AS qty, ii.amount * f.factor AS net FROM sales_invoices si "
                + "JOIN sales_invoice_items ii ON ii.sales_invoice_id = si.id CROSS JOIN LATERAL " + FACTOR + " f "
                + "WHERE si.party_id IN (:parties) AND si.status NOT IN ('Draft', 'Cancelled') AND si.date >= " + utc("gte") + " AND si.date < " + utc("lt")
                + scope
                + " UNION ALL SELECT sr.party_id, -ri.quantity, -ri.amount * f.factor FROM sales_returns sr "
                + "JOIN sales_return_items ri ON ri.sales_return_id = sr.id JOIN sales_invoice_items ii ON ii.id = ri.sales_invoice_item_id "
                + "JOIN sales_invoices si ON si.id = sr.sales_invoice_id CROSS JOIN LATERAL " + FACTOR + " f "
                + "WHERE sr.party_id IN (:parties) AND sr.status <> 'Cancelled' AND si.status NOT IN ('Draft', 'Cancelled') "
                + "AND sr.date >= " + utc("gte") + " AND sr.date < " + utc("lt") + scope
                + ") v GROUP BY party_id", p);
        for (Map<String, Object> r : rows) {
            out.put((String) r.get("party_id"), new Volume(money(r.get("value")), IncentiveSql.num(r.get("qty"))));
        }
        return out;
    }

    /** Laporan rebate berjalan satu perjanjian s.d. tanggal (dipakai tampilan & penyelesaian). */
    private Map<String, Object> compute(Map<String, Object> a, LocalDate asOf) {
        String id = (String) a.get("id");
        LocalDate validFrom = LocalDate.parse((String) a.get("validFrom"));
        LocalDate validTo = LocalDate.parse((String) a.get("validTo"));
        LocalDate periodTo = asOf.isBefore(validTo) ? asOf : validTo;
        List<Tier> tiers = tiers(id);
        // Pelanggan: pelanggan perjanjian, atau anggota grup saat ini + pelanggan yang sudah pernah menerima rebate.
        Map<String, String> names = new LinkedHashMap<>();
        if (a.get("partyId") != null) {
            names.put((String) a.get("partyId"), (String) a.get("partyName"));
        } else {
            jdbc.queryForList("SELECT p.id, p.name FROM party_sales_terms t JOIN parties p ON p.id = t.party_id WHERE t.customer_group_id = :g "
                    + "AND p.party_type <> 'Supplier' ORDER BY p.name", map("g", a.get("customerGroupId"))).forEach(r -> names.put((String) r.get("id"),
                    (String) r.get("name")));
        }
        Map<String, BigDecimal> previous = new HashMap<>();
        jdbc.queryForList("SELECT l.party_id, p.name, SUM(l.amount) AS amount FROM sales_rebate_settlement_lines l JOIN sales_rebate_settlements s "
                        + "ON s.id = l.settlement_id AND s.status = 'Posted' JOIN parties p ON p.id = l.party_id WHERE s.agreement_id = :id "
                        + "GROUP BY l.party_id, p.name", map("id", id))
                .forEach(r -> {
                    names.putIfAbsent((String) r.get("party_id"), (String) r.get("name"));
                    previous.put((String) r.get("party_id"), money(r.get("amount")));
                });
        Map<String, Volume> vol = volumes(a, new ArrayList<>(names.keySet()), validFrom, periodTo);
        List<Map<String, Object>> lines = new ArrayList<>();
        BigDecimal tValue = BigDecimal.ZERO;
        BigDecimal tEarned = BigDecimal.ZERO;
        BigDecimal tPrev = BigDecimal.ZERO;
        BigDecimal tDue = BigDecimal.ZERO;
        BigDecimal tOver = BigDecimal.ZERO;
        for (Map.Entry<String, String> e : names.entrySet()) {
            Volume v = vol.getOrDefault(e.getKey(), new Volume(BigDecimal.ZERO.setScale(2), BigDecimal.ZERO));
            BigDecimal prev = previous.getOrDefault(e.getKey(), BigDecimal.ZERO.setScale(2));
            if (v.value().signum() == 0 && v.quantity().signum() == 0 && prev.signum() == 0) {
                continue;
            }
            Earned earned = earn(tiers, (String) a.get("basis"), (String) a.get("method"), v.value(), v.quantity());
            BigDecimal diff = earned.earned().subtract(prev);
            BigDecimal due = diff.signum() > 0 ? diff : BigDecimal.ZERO.setScale(2);
            BigDecimal over = diff.signum() < 0 ? diff.negate() : BigDecimal.ZERO.setScale(2);
            BigDecimal measure = "Quantity".equals(a.get("basis")) ? v.quantity() : v.value();
            lines.add(map("partyId", e.getKey(), "partyName", e.getValue(), "basisValue", v.value(), "basisQty", qty(v.quantity()),
                    "reachedThreshold", earned.reachedThreshold() == null ? null : qty(earned.reachedThreshold()), "ratePct", earned.ratePct(),
                    "nextThreshold", earned.nextThreshold() == null ? null : qty(earned.nextThreshold()), "nextRate", earned.nextRate(),
                    "toNextTier", earned.nextThreshold() == null ? null : qty(earned.nextThreshold().subtract(measure).max(BigDecimal.ZERO)),
                    "earned", earned.earned(), "previouslySettled", prev, "due", due, "overSettled", over));
            tValue = tValue.add(v.value());
            tEarned = tEarned.add(earned.earned());
            tPrev = tPrev.add(prev);
            tDue = tDue.add(due);
            tOver = tOver.add(over);
        }
        lines.sort(Comparator.comparing((Map<String, Object> l) -> (BigDecimal) l.get("basisValue")).reversed());
        return map("asOf", asOf.toString(), "periodFrom", validFrom.toString(), "periodTo", periodTo.toString(), "started", !asOf.isBefore(validFrom),
                "tiers", tiers.stream().map(t -> map("threshold", qty(t.threshold()), "ratePct", t.rate())).toList(), "lines", lines,
                "totals", map("basisValue", tValue, "earned", tEarned, "previouslySettled", tPrev, "due", tDue, "overSettled", tOver));
    }

    /** GET /sales-incentives/rebates/:id/statement?date= — rebate berjalan s.d. tanggal (bawaan hari ini). */
    @ErpTx(readOnly = true)
    public Map<String, Object> statement(String id, String date) {
        em.flush();
        Map<String, Object> a = row(id);
        LocalDate asOf = IncentiveSql.optionalDate(date, "Tanggal");
        Map<String, Object> out = compute(a, asOf == null ? ErpDates.businessToday() : asOf);
        out.put("agreement", a);
        return out;
    }

    // ───────────────────────────── penyelesaian ─────────────────────────────

    /** POST /sales-incentives/rebates/:id/settle — body {date, notes}. */
    @ErpTx
    public Map<String, Object> settle(String id, JsonNode raw, String userId) {
        em.flush();
        Map<String, Object> a = row(id);
        if (!Boolean.TRUE.equals(a.get("isActive"))) {
            throw ErpException.business("Perjanjian rebate nonaktif tidak bisa diselesaikan.");
        }
        LocalDate date = IncentiveSql.date(raw == null ? null : raw.path("date").asText(null), "Tanggal penyelesaian");
        if (date.isAfter(ErpDates.businessToday())) {
            throw ErpException.business("Tanggal penyelesaian tidak boleh melewati hari ini.");
        }
        if (date.isBefore(LocalDate.parse((String) a.get("validFrom")))) {
            throw ErpException.business("Tanggal penyelesaian lebih awal dari masa berlaku perjanjian.");
        }
        Map<String, Object> st = compute(a, date);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> due = ((List<Map<String, Object>>) st.get("lines")).stream()
                .filter(l -> ((BigDecimal) l.get("due")).signum() > 0).toList();
        if (due.isEmpty()) {
            throw ErpException.business("Tidak ada rebate yang perlu diselesaikan s.d. tanggal ini.");
        }
        String account = a.get("accountId") != null ? (String) a.get("accountId") : settings.current().rebateAccountId();
        if (account == null) {
            throw ErpException.business("Akun rebate belum diatur. Atur di Harga & Kredit → Pengaturan, atau pilih akun di perjanjian.");
        }
        settings.checkAccount(account, List.of("REVENUE", "EXPENSE"), "Akun rebate harus akun pendapatan (pengurang penjualan) atau beban.");
        String depositAccount = systemAccounts.getAccount(SystemAccountRole.CUSTOMER_DEPOSIT).id();
        Instant at = IncentiveSql.docInstant(date);
        FiscalYear fy = fiscalYears.getOpenFiscalYear(at);
        String number = numbers.generateFor("RBT", at, "sales_rebate_settlements", "settlement_number");
        BigDecimal total = due.stream().map(l -> (BigDecimal) l.get("due")).reduce(BigDecimal.ZERO, BigDecimal::add);

        var je = gl.journal().number("JV-" + number).date(at).fiscalYear(fy.getId()).createdBy(userId)
                .narration("Rebate " + a.get("code") + " s.d. " + date + ": " + number);
        for (Map<String, Object> l : due) {
            BigDecimal amt = (BigDecimal) l.get("due");
            je.line(account, amt, BigDecimal.ZERO, "Rebate " + a.get("code") + " - " + l.get("partyName"));
            je.line(depositAccount, BigDecimal.ZERO, amt, "Kredit rebate " + number + " - " + l.get("partyName"), (String) l.get("partyId"));
        }
        JournalEntry posted = je.post();

        String settlementId = UUID.randomUUID().toString();
        List<String[]> deposits = new ArrayList<>();
        for (Map<String, Object> l : due) {
            Payment deposit = new Payment();
            deposit.setPaymentNumber(numbers.generate("PAY", at, fy.getId()));
            deposit.setDate(at);
            deposit.setPaymentType(PaymentType.CustomerDeposit);
            deposit.setPartyId((String) l.get("partyId"));
            deposit.setAccountId(depositAccount);
            deposit.setAmount((BigDecimal) l.get("due"));
            deposit.setStatus(DocumentStatus.Submitted);
            deposit.setReferenceNo(number);
            deposit.setNotes("Kredit rebate " + a.get("code") + " s.d. " + date + " (" + number + ")");
            deposit.setFiscalYearId(fy.getId());
            deposit.setCreatedBy(userId);
            deposit.setSubmittedAt(Instant.now());
            em.persist(deposit);
            em.flush();
            deposits.add(new String[]{(String) l.get("partyId"), deposit.getId()});
            partyBalances.incrementParty((String) l.get("partyId"), "customer_deposit_balance", (BigDecimal) l.get("due"));
        }
        em.flush();
        jdbc.update("INSERT INTO sales_rebate_settlements (id, settlement_number, agreement_id, date, period_from, period_to, total_amount, journal_entry_id, "
                + "status, notes, created_by_id, created_at) VALUES (:id, :no, :a, CAST(:d AS date), CAST(:from AS date), CAST(:to AS date), :total, :je, "
                + "'Posted', :notes, :uid, " + IncentiveSql.NOW_UTC + ")", map("id", settlementId, "no", number, "a", id, "d", date.toString(),
                "from", st.get("periodFrom"), "to", st.get("periodTo"), "total", total, "je", posted.getId(),
                "notes", blankToNull(raw == null ? null : raw.path("notes").asText(null)), "uid", userId));
        for (int i = 0; i < due.size(); i++) {
            Map<String, Object> l = due.get(i);
            jdbc.update("INSERT INTO sales_rebate_settlement_lines (id, settlement_id, party_id, basis_value, basis_qty, rate_pct, earned, previously_settled, "
                    + "amount, deposit_payment_id) VALUES (:id, :s, :party, :value, :qty, :rate, :earned, :prev, :amount, :dep)",
                    map("id", UUID.randomUUID().toString(), "s", settlementId, "party", l.get("partyId"), "value", l.get("basisValue"),
                            "qty", l.get("basisQty"), "rate", l.get("ratePct"), "earned", l.get("earned"), "prev", l.get("previouslySettled"),
                            "amount", l.get("due"), "dep", deposits.get(i)[1]));
        }
        return settlement(settlementId);
    }

    private static final String SETTLEMENT_COLUMNS = "s.id, s.settlement_number AS \"settlementNumber\", s.agreement_id AS \"agreementId\", "
            + "r.code AS \"agreementCode\", r.name AS \"agreementName\", " + day("s.date") + " AS date, " + day("s.period_from") + " AS \"periodFrom\", "
            + day("s.period_to") + " AS \"periodTo\", s.total_amount AS \"totalAmount\", s.status, s.notes, s.cancel_reason AS \"cancelReason\", "
            + "je.entry_number AS \"journalNumber\", s.journal_entry_id AS \"journalEntryId\", u.full_name AS \"createdByName\", "
            + iso("s.created_at") + " AS \"createdAt\", cu.full_name AS \"cancelledByName\", " + iso("s.cancelled_at") + " AS \"cancelledAt\", "
            + "(SELECT CAST(count(*) AS int) FROM sales_rebate_settlement_lines l WHERE l.settlement_id = s.id) AS \"partyCount\"";
    private static final String SETTLEMENT_FROM = " FROM sales_rebate_settlements s JOIN sales_rebate_agreements r ON r.id = s.agreement_id "
            + "LEFT JOIN journal_entries je ON je.id = s.journal_entry_id LEFT JOIN users u ON u.id = s.created_by_id LEFT JOIN users cu ON cu.id = s.cancelled_by_id";

    private List<Map<String, Object>> settlementRows(String where, Map<String, Object> p, int limit, int offset) {
        Map<String, Object> q = new LinkedHashMap<>(p);
        q.put("limit", limit);
        q.put("offset", offset);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + SETTLEMENT_COLUMNS + SETTLEMENT_FROM + where
                + " ORDER BY s.date DESC, s.settlement_number DESC LIMIT :limit OFFSET :offset", q);
        rows.forEach(r -> r.put("totalAmount", money(r.get("totalAmount"))));
        return rows;
    }

    /** GET /sales-incentives/rebate-settlements (?agreementId, status, partyId, search). */
    @ErpTx(readOnly = true)
    public Map<String, Object> settlements(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String agreement = ListQuery.str(query, "agreementId");
        if (agreement != null) {
            where.append(" AND s.agreement_id = :agreement");
            p.put("agreement", agreement);
        }
        String status = ListQuery.str(query, "status");
        if (status != null) {
            if (!List.of("Posted", "Cancelled").contains(status)) {
                throw ErpException.business("Filter status tidak valid.");
            }
            where.append(" AND s.status = :status");
            p.put("status", status);
        }
        String party = ListQuery.str(query, "partyId");
        if (party != null) {
            where.append(" AND EXISTS (SELECT 1 FROM sales_rebate_settlement_lines l WHERE l.settlement_id = s.id AND l.party_id = :party)");
            p.put("party", party);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (s.settlement_number ILIKE :like OR r.code ILIKE :like OR r.name ILIKE :like)");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + SETTLEMENT_FROM + where, p, Integer.class);
        return ListQuery.result(settlementRows(where.toString(), p, paging.limit(), paging.skip()), total == null ? 0 : total, paging);
    }

    /** GET /sales-incentives/rebate-settlements/:id — beserta baris per pelanggan & kredit pelanggannya. */
    @ErpTx(readOnly = true)
    public Map<String, Object> settlement(String id) {
        em.flush();
        List<Map<String, Object>> rows = settlementRows(" WHERE s.id = :id", map("id", id), 1, 0);
        if (rows.isEmpty()) {
            throw ErpException.notFound("Penyelesaian rebate tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        List<Map<String, Object>> lines = jdbc.queryForList("SELECT l.party_id AS \"partyId\", p.name AS \"partyName\", l.basis_value AS \"basisValue\", "
                + "l.basis_qty AS \"basisQty\", l.rate_pct AS \"ratePct\", l.earned, l.previously_settled AS \"previouslySettled\", l.amount, "
                + "l.deposit_payment_id AS \"depositPaymentId\", d.payment_number AS \"depositNumber\", d.status AS \"depositStatus\", "
                + "d.refunded_amount AS \"refunded\", (SELECT COALESCE(SUM(x.applied_amount), 0) FROM customer_deposit_applications x "
                + "WHERE x.deposit_payment_id = l.deposit_payment_id AND x.is_cancelled = FALSE) AS applied "
                + "FROM sales_rebate_settlement_lines l JOIN parties p ON p.id = l.party_id LEFT JOIN payments d ON d.id = l.deposit_payment_id "
                + "WHERE l.settlement_id = :id ORDER BY l.amount DESC, p.name", map("id", id));
        lines.forEach(l -> {
            for (String k : List.of("basisValue", "earned", "previouslySettled", "amount", "refunded", "applied")) {
                l.put(k, money(l.get(k)));
            }
            l.put("basisQty", qty(l.get("basisQty")));
            l.put("ratePct", IncentiveSql.num(l.get("ratePct")).setScale(4, RoundingMode.HALF_UP));
        });
        r.put("lines", lines);
        return r;
    }

    /** POST /sales-incentives/rebate-settlements/:id/cancel — body {reason}. */
    @ErpTx
    public Map<String, Object> cancel(String id, String reason, String userId) {
        em.flush();
        Map<String, Object> s = settlement(id);
        if ("Cancelled".equals(s.get("status"))) {
            throw ErpException.business("Penyelesaian rebate sudah dibatalkan.");
        }
        if (!IncentiveSql.has(reason)) {
            throw ErpException.business("Alasan pembatalan wajib diisi.");
        }
        fiscalYears.getOpenFiscalYear(IncentiveSql.docInstant(LocalDate.parse((String) s.get("date"))));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = (List<Map<String, Object>>) s.get("lines");
        for (Map<String, Object> l : lines) {
            if (((BigDecimal) l.get("applied")).signum() > 0) {
                throw ErpException.business("Kredit rebate " + l.get("partyName") + " sudah dipakai di invoice. Batalkan pemakaian kreditnya dulu.");
            }
            if (((BigDecimal) l.get("refunded")).signum() > 0) {
                throw ErpException.business("Kredit rebate " + l.get("partyName") + " sudah dikembalikan. Batalkan pengembaliannya dulu.");
            }
        }
        if (s.get("journalEntryId") != null) {
            gl.cancelJournal((String) s.get("journalEntryId"));
        }
        for (Map<String, Object> l : lines) {
            if (l.get("depositPaymentId") == null) {
                continue;
            }
            Payment dep = em.find(Payment.class, (String) l.get("depositPaymentId"));
            if (dep != null && dep.getStatus() != DocumentStatus.Cancelled) {
                dep.setStatus(DocumentStatus.Cancelled);
                dep.setCancelledAt(Instant.now());
                em.flush();
                partyBalances.incrementParty((String) l.get("partyId"), "customer_deposit_balance", ((BigDecimal) l.get("amount")).negate());
            }
        }
        jdbc.update("UPDATE sales_rebate_settlements SET status = 'Cancelled', cancel_reason = :reason, cancelled_by_id = :uid, cancelled_at = "
                + IncentiveSql.NOW_UTC + " WHERE id = :id", map("id", id, "reason", reason.trim(), "uid", userId));
        return settlement(id);
    }
}
