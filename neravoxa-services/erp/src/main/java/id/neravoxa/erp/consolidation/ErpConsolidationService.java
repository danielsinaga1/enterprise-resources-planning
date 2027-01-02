package id.neravoxa.erp.consolidation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

import static id.neravoxa.erp.consolidation.ConsolidationSql.BASE;
import static id.neravoxa.erp.consolidation.ConsolidationSql.NOW_UTC;
import static id.neravoxa.erp.consolidation.ConsolidationSql.Period;
import static id.neravoxa.erp.consolidation.ConsolidationSql.bind;
import static id.neravoxa.erp.consolidation.ConsolidationSql.blankToNull;
import static id.neravoxa.erp.consolidation.ConsolidationSql.day;
import static id.neravoxa.erp.consolidation.ConsolidationSql.has;
import static id.neravoxa.erp.consolidation.ConsolidationSql.iso;
import static id.neravoxa.erp.consolidation.ConsolidationSql.map;
import static id.neravoxa.erp.consolidation.ConsolidationSql.money;
import static id.neravoxa.erp.consolidation.ConsolidationSql.moneyOrNull;
import static id.neravoxa.erp.consolidation.ConsolidationSql.num;
import static id.neravoxa.erp.consolidation.ConsolidationSql.optionalDate;
import static id.neravoxa.erp.consolidation.ConsolidationSql.plain;
import static id.neravoxa.erp.consolidation.ConsolidationSql.trimCode;
import static id.neravoxa.erp.consolidation.ConsolidationSql.utc;
import static id.neravoxa.erp.consolidation.ConsolidationSql.yearMonth;

/**
 * Konsolidasi — data master: entitas grup, pemetaan akun entitas anak, impor neraca saldo per periode, kurs penjabaran,
 * jurnal penyesuaian konsolidasi, dan status periode. Lembar kerja dihitung di {@link ErpConsolidationWorksheetService}.
 *
 * <p>Periode yang sudah Final mengunci impor, kurs, dan penyesuaian periode itu sampai dibuka kembali.
 */
@Service
public class ErpConsolidationService {

    static final List<String> METHODS = List.of("Full", "Proportional");
    static final List<String> KINDS = List.of("Elimination", "Adjustment", "Reclass");
    static final List<String> SPECIAL_LINES = List.of("GOODWILL", "NCI", "CTA", "NCI_PROFIT");
    private static final Pattern CODE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,19}$");
    private static final int MAX_LINES = 5000;
    private static final int MAX_ADJ_LINES = 200;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpConsolidationService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers) {
        this.jdbc = jdbc;
        this.numbers = numbers;
    }

    // ───────────────────────────── periode ─────────────────────────────

    /** Periode YYYY-MM + awal tahun buku (tabel tahun fiskal; bila tidak ada, bulan awal tahun buku di pengaturan perusahaan). */
    Period period(String raw) {
        YearMonth ym = yearMonth(raw);
        LocalDate start = ym.atDay(1);
        LocalDate end = ym.atEndOfMonth();
        Period probe = new Period(ym.toString(), start, end, end);
        String lastDayStart = end.atStartOfDay(ErpDates.businessOffset()).toInstant().toString();
        List<Map<String, Object>> fy = jdbc.queryForList("SELECT start_date AS s FROM fiscal_years WHERE start_date <= "
                + utc("end") + " AND end_date >= " + utc("lastDay") + " ORDER BY start_date DESC LIMIT 1",
                map("end", probe.endInstant().toString(), "lastDay", lastDayStart));
        LocalDate fyStart;
        if (!fy.isEmpty()) {
            fyStart = businessDay(fy.get(0).get("s"), start);
        } else {
            Integer month = jdbc.query("SELECT fiscal_year_start_month FROM company_settings WHERE slug = 'default' LIMIT 1", Map.of(),
                    rs -> rs.next() ? rs.getInt(1) : null);
            int m = month == null || month < 1 || month > 12 ? 1 : month;
            fyStart = LocalDate.of(end.getYear(), m, 1);
            if (fyStart.isAfter(end)) {
                fyStart = fyStart.minusYears(1);
            }
        }
        if (fyStart.isAfter(start)) {
            fyStart = start;
        }
        return new Period(ym.toString(), start, end, fyStart);
    }

    /** Tanggal kalender (zona bisnis) dari kolom TIMESTAMP berisi waktu UTC. */
    private static LocalDate businessDay(Object v, LocalDate fallback) {
        LocalDateTime utcWallClock = v instanceof java.sql.Timestamp ts ? ts.toLocalDateTime()
                : v instanceof LocalDateTime ldt ? ldt : null;
        return utcWallClock == null ? fallback : ErpDates.businessDate(utcWallClock.toInstant(ZoneOffset.UTC));
    }

    String status(String period) {
        List<String> rows = jdbc.queryForList("SELECT status FROM consolidation_periods WHERE period = :p", map("p", period), String.class);
        return rows.isEmpty() ? "Open" : rows.get(0);
    }

    void assertOpen(String period) {
        if ("Final".equals(status(period))) {
            throw ErpException.business("Periode konsolidasi " + period + " sudah final. Buka kembali dulu untuk mengubah datanya.");
        }
    }

    /** GET /consolidation/periods — periode yang punya status, impor, atau penyesuaian. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> periods() {
        em.flush();
        return jdbc.queryForList("SELECT k.period, COALESCE(cp.status, 'Open') AS status, " + iso("cp.finalized_at") + " AS \"finalizedAt\", "
                + "fu.full_name AS \"finalizedByName\", cp.reopen_reason AS \"reopenReason\", " + iso("cp.reopened_at") + " AS \"reopenedAt\", "
                + "ru.full_name AS \"reopenedByName\", "
                + "(SELECT CAST(count(*) AS int) FROM consolidation_imports i WHERE i.period = k.period) AS \"importCount\", "
                + "(SELECT CAST(count(*) AS int) FROM consolidation_adjustments a WHERE a.period = k.period) AS \"adjustmentCount\" "
                + "FROM (SELECT period FROM consolidation_periods UNION SELECT period FROM consolidation_imports "
                + "UNION SELECT period FROM consolidation_adjustments) k LEFT JOIN consolidation_periods cp ON cp.period = k.period "
                + "LEFT JOIN users fu ON fu.id = cp.finalized_by_id LEFT JOIN users ru ON ru.id = cp.reopened_by_id ORDER BY k.period DESC",
                Map.of());
    }

    // ───────────────────────────── entitas ─────────────────────────────

    private static final String ENTITY_SELECT = "SELECT e.id, e.code, e.name, e.is_parent AS \"isParent\", e.currency_code AS \"currencyCode\", "
            + "e.ownership_pct AS \"ownershipPct\", e.method, e.party_id AS \"partyId\", p.name AS \"partyName\", "
            + "e.investment_account_id AS \"investmentAccountId\", a.account_number AS \"investmentAccountNumber\", a.name AS \"investmentAccountName\", "
            + "e.investment_cost AS \"investmentCost\", " + day("e.acquisition_date") + " AS \"acquisitionDate\", "
            + "e.acquisition_equity AS \"acquisitionEquity\", e.equity_rate AS \"equityRate\", e.is_active AS \"isActive\", e.notes, "
            + "(SELECT CAST(count(*) AS int) FROM consolidation_account_maps m WHERE m.entity_id = e.id) AS \"mapCount\", "
            + "(SELECT max(i.period) FROM consolidation_imports i WHERE i.entity_id = e.id) AS \"lastPeriod\" "
            + "FROM consolidation_entities e LEFT JOIN parties p ON p.id = e.party_id LEFT JOIN accounts a ON a.id = e.investment_account_id";

    private static Map<String, Object> shapeEntity(Map<String, Object> r) {
        r.put("currencyCode", trimCode(r.get("currencyCode")));
        r.put("ownershipPct", plain(r.get("ownershipPct")));
        r.put("investmentCost", moneyOrNull(r.get("investmentCost")));
        r.put("acquisitionEquity", moneyOrNull(r.get("acquisitionEquity")));
        r.put("equityRate", plain(r.get("equityRate")));
        r.put("lastPeriod", trimCode(r.get("lastPeriod")));
        return r;
    }

    /** GET /consolidation/entities — induk dulu, lalu entitas anak urut kode. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> entities() {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList(ENTITY_SELECT + " ORDER BY e.is_parent DESC, upper(e.code)", Map.of());
        rows.forEach(ErpConsolidationService::shapeEntity);
        return rows;
    }

    Map<String, Object> entity(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList(ENTITY_SELECT + " WHERE e.id = :id", map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Entitas konsolidasi tidak ditemukan.");
        }
        return shapeEntity(rows.get(0));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EntityInput(String code, String name, String currencyCode, BigDecimal ownershipPct, String method, String partyId,
                              String investmentAccountId, BigDecimal investmentCost, String acquisitionDate, BigDecimal acquisitionEquity,
                              BigDecimal equityRate, Boolean isActive, String notes) {
    }

    /** Validasi + parameter SQL entitas. {@code id} null = entitas baru. */
    private Map<String, Object> entityParams(EntityInput in, String id, boolean parent) {
        String code = blankToNull(in.code());
        if (code == null) {
            throw ErpException.business("Kode entitas wajib diisi.");
        }
        if (!CODE.matcher(code).matches()) {
            throw ErpException.business("Kode entitas hanya boleh huruf, angka, titik, garis bawah, atau tanda hubung (maks. 20 karakter).");
        }
        code = code.toUpperCase(Locale.ROOT);
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM consolidation_entities WHERE upper(code) = :c AND id <> :id",
                map("c", code, "id", id == null ? "" : id), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Kode entitas " + code + " sudah dipakai.");
        }
        String name = blankToNull(in.name());
        if (name == null) {
            throw ErpException.business("Nama entitas wajib diisi.");
        }
        if (name.length() > 200) {
            throw ErpException.business("Nama entitas maksimal 200 karakter.");
        }
        String notes = blankToNull(in.notes());
        if (notes != null && notes.length() > 1000) {
            throw ErpException.business("Catatan maksimal 1000 karakter.");
        }
        Map<String, Object> p = map("id", id, "code", code, "name", name, "notes", notes);
        if (parent) {
            return p;
        }

        String currency = has(in.currencyCode()) ? in.currencyCode().trim().toUpperCase(Locale.ROOT) : BASE;
        List<Boolean> active = jdbc.queryForList("SELECT is_active FROM currencies WHERE code = :c", map("c", currency), Boolean.class);
        if (active.isEmpty()) {
            throw ErpException.business("Mata uang " + currency + " tidak dikenal. Tambahkan dulu di menu Valas & Kurs.");
        }
        if (!Boolean.TRUE.equals(active.get(0))) {
            throw ErpException.business("Mata uang " + currency + " nonaktif.");
        }
        BigDecimal pct = in.ownershipPct() == null ? HUNDRED : in.ownershipPct().setScale(4, RoundingMode.HALF_UP);
        if (pct.signum() <= 0 || pct.compareTo(HUNDRED) > 0) {
            throw ErpException.business("Kepemilikan harus lebih dari 0% dan paling banyak 100%.");
        }
        String method = has(in.method()) ? in.method().trim() : "Full";
        if (!METHODS.contains(method)) {
            throw ErpException.business("Metode konsolidasi harus Full atau Proportional.");
        }
        String partyId = blankToNull(in.partyId());
        if (partyId != null) {
            Integer exists = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM parties WHERE id = :p", map("p", partyId), Integer.class);
            if (exists == null || exists == 0) {
                throw ErpException.business("Pihak tertaut tidak ditemukan.");
            }
            List<String> used = jdbc.queryForList("SELECT code FROM consolidation_entities WHERE party_id = :p AND id <> :id",
                    map("p", partyId, "id", id == null ? "" : id), String.class);
            if (!used.isEmpty()) {
                throw ErpException.business("Pihak ini sudah ditautkan ke entitas " + used.get(0) + ".");
            }
        }
        String investmentAccountId = blankToNull(in.investmentAccountId());
        if (investmentAccountId != null) {
            List<Map<String, Object>> acc = jdbc.queryForList("SELECT is_group, root_type FROM accounts WHERE id = :a",
                    map("a", investmentAccountId));
            if (acc.isEmpty() || Boolean.TRUE.equals(acc.get(0).get("is_group")) || !"ASSET".equals(acc.get(0).get("root_type"))) {
                throw ErpException.business("Akun investasi harus akun detail (bukan induk) berjenis aset.");
            }
        }
        BigDecimal cost = in.investmentCost() == null ? null : money(in.investmentCost());
        if (cost != null && cost.signum() < 0) {
            throw ErpException.business("Biaya investasi tidak boleh negatif.");
        }
        BigDecimal acqEquity = in.acquisitionEquity() == null ? null : money(in.acquisitionEquity());
        int filled = (investmentAccountId != null ? 1 : 0) + (cost != null ? 1 : 0) + (acqEquity != null ? 1 : 0);
        if (filled != 0 && filled != 3) {
            throw ErpException.business("Lengkapi akun investasi, biaya investasi, dan ekuitas saat akuisisi sekaligus (atau kosongkan ketiganya).");
        }
        BigDecimal equityRate = in.equityRate() == null || BASE.equals(currency) ? null : in.equityRate().setScale(6, RoundingMode.HALF_UP);
        if (equityRate != null && equityRate.signum() <= 0) {
            throw ErpException.business("Kurs historis ekuitas harus lebih dari 0.");
        }
        LocalDate acqDate = optionalDate(in.acquisitionDate(), "Tanggal akuisisi");
        p.put("cur", currency);
        p.put("pct", pct);
        p.put("method", method);
        p.put("party", partyId);
        p.put("inv", investmentAccountId);
        p.put("cost", cost);
        p.put("acq", acqDate == null ? null : acqDate.toString());
        p.put("acqEq", acqEquity);
        p.put("rate", equityRate);
        p.put("active", in.isActive() == null || in.isActive());
        return p;
    }

    /** POST /consolidation/entities — entitas anak baru. */
    @ErpTx
    public Map<String, Object> createEntity(JsonNode raw, String userId) {
        EntityInput in = bind(raw, EntityInput.class);
        String id = UUID.randomUUID().toString();
        Map<String, Object> p = entityParams(in, null, false);
        p.put("id", id);
        p.put("user", userId);
        jdbc.update("INSERT INTO consolidation_entities (id, code, name, is_parent, currency_code, ownership_pct, method, party_id, "
                + "investment_account_id, investment_cost, acquisition_date, acquisition_equity, equity_rate, is_active, notes, created_by_id, "
                + "created_at, updated_at) VALUES (:id, :code, :name, FALSE, :cur, :pct, :method, :party, :inv, :cost, CAST(:acq AS date), :acqEq, "
                + ":rate, :active, :notes, :user, " + NOW_UTC + ", " + NOW_UTC + ")", p);
        return entity(id);
    }

    /** PUT /consolidation/entities/:id — induk hanya kode, nama, catatan. */
    @ErpTx
    public Map<String, Object> updateEntity(String id, JsonNode raw) {
        Map<String, Object> current = entity(id);
        EntityInput in = bind(raw, EntityInput.class);
        boolean parent = Boolean.TRUE.equals(current.get("isParent"));
        Map<String, Object> p = entityParams(in, id, parent);
        if (parent) {
            jdbc.update("UPDATE consolidation_entities SET code = :code, name = :name, notes = :notes, updated_at = " + NOW_UTC
                    + " WHERE id = :id", p);
            return entity(id);
        }
        if (!p.get("cur").equals(current.get("currencyCode"))) {
            Integer imports = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM consolidation_imports WHERE entity_id = :id",
                    map("id", id), Integer.class);
            if (imports != null && imports > 0) {
                throw ErpException.business("Mata uang tidak bisa diubah karena entitas sudah punya neraca saldo yang diimpor.");
            }
        }
        jdbc.update("UPDATE consolidation_entities SET code = :code, name = :name, currency_code = :cur, ownership_pct = :pct, method = :method, "
                + "party_id = :party, investment_account_id = :inv, investment_cost = :cost, acquisition_date = CAST(:acq AS date), "
                + "acquisition_equity = :acqEq, equity_rate = :rate, is_active = :active, notes = :notes, updated_at = " + NOW_UTC
                + " WHERE id = :id", p);
        return entity(id);
    }

    /** DELETE /consolidation/entities/:id — hanya entitas anak tanpa neraca saldo dan bukan lawan entitas di neraca saldo lain. */
    @ErpTx
    public void deleteEntity(String id) {
        Map<String, Object> current = entity(id);
        if (Boolean.TRUE.equals(current.get("isParent"))) {
            throw ErpException.business("Entitas induk tidak bisa dihapus.");
        }
        Integer used = jdbc.queryForObject("SELECT CAST((SELECT count(*) FROM consolidation_imports WHERE entity_id = :id) "
                + "+ (SELECT count(*) FROM consolidation_balances WHERE counterparty_id = :id) AS int)", map("id", id), Integer.class);
        if (used != null && used > 0) {
            throw ErpException.business("Entitas sudah punya neraca saldo atau menjadi lawan entitas di neraca saldo lain. Nonaktifkan saja.");
        }
        jdbc.update("DELETE FROM consolidation_entities WHERE id = :id", map("id", id));
    }

    // ───────────────────────────── pemetaan akun ─────────────────────────────

    private Map<String, Object> memberEntity(String id) {
        Map<String, Object> e = entity(id);
        if (Boolean.TRUE.equals(e.get("isParent"))) {
            throw ErpException.business("Entitas induk memakai bagan akun ERP ini langsung; tidak perlu pemetaan atau impor neraca saldo.");
        }
        return e;
    }

    /** GET /consolidation/entities/:id/maps — kode akun yang sudah dipetakan + kode yang muncul di neraca saldo. */
    @ErpTx(readOnly = true)
    public Map<String, Object> maps(String entityId) {
        em.flush();
        Map<String, Object> e = memberEntity(entityId);
        List<Map<String, Object>> codes = jdbc.queryForList("WITH seen AS (SELECT upper(b.source_code) AS k, min(b.source_code) AS code, "
                + "max(b.source_name) AS name, max(i.period) AS last_period, count(*) AS n FROM consolidation_balances b "
                + "JOIN consolidation_imports i ON i.id = b.import_id WHERE i.entity_id = :e GROUP BY upper(b.source_code)), "
                + "mp AS (SELECT upper(source_code) AS k, source_code, source_name, account_id FROM consolidation_account_maps WHERE entity_id = :e) "
                + "SELECT COALESCE(mp.source_code, s.code) AS \"sourceCode\", COALESCE(s.name, mp.source_name) AS \"sourceName\", "
                + "mp.account_id AS \"accountId\", a.account_number AS \"accountNumber\", a.name AS \"accountName\", a.root_type AS \"rootType\", "
                + "s.last_period AS \"lastPeriod\", CAST(COALESCE(s.n, 0) AS int) AS \"occurrences\" "
                + "FROM mp FULL OUTER JOIN seen s ON s.k = mp.k LEFT JOIN accounts a ON a.id = mp.account_id", map("e", entityId));
        codes.forEach(r -> r.put("lastPeriod", trimCode(r.get("lastPeriod"))));
        codes.sort((x, y) -> ConsolidationEngine.compareNumbers(String.valueOf(x.get("sourceCode")).toUpperCase(Locale.ROOT),
                String.valueOf(y.get("sourceCode")).toUpperCase(Locale.ROOT)));
        long mapped = codes.stream().filter(r -> r.get("accountId") != null).count();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("entity", e);
        out.put("codes", codes);
        out.put("mappedCount", mapped);
        out.put("unmappedCount", codes.size() - mapped);
        return out;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MapInput(String sourceCode, String sourceName, String accountId) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MapsInput(List<MapInput> maps) {
    }

    /** PUT /consolidation/entities/:id/maps — upsert per kode; accountId kosong menghapus pemetaan. */
    @ErpTx
    public Map<String, Object> saveMaps(String entityId, JsonNode raw, String userId) {
        memberEntity(entityId);
        MapsInput in = bind(raw, MapsInput.class);
        if (in.maps() == null || in.maps().isEmpty()) {
            throw ErpException.business("Tidak ada pemetaan yang disimpan.");
        }
        if (in.maps().size() > MAX_LINES) {
            throw ErpException.business("Maksimal " + MAX_LINES + " kode akun sekali simpan.");
        }
        Set<String> accountIds = new LinkedHashSet<>();
        for (MapInput m : in.maps()) {
            if (has(m.accountId())) {
                accountIds.add(m.accountId().trim());
            }
        }
        if (!accountIds.isEmpty()) {
            List<String> ok = jdbc.queryForList("SELECT id FROM accounts WHERE id IN (:ids) AND is_group = false", map("ids", accountIds), String.class);
            if (ok.size() != accountIds.size()) {
                throw ErpException.business("Akun grup harus akun detail (bukan akun induk) yang ada di bagan akun.");
            }
        }
        for (MapInput m : in.maps()) {
            String code = blankToNull(m.sourceCode());
            if (code == null) {
                throw ErpException.business("Kode akun entitas wajib diisi.");
            }
            if (!has(m.accountId())) {
                jdbc.update("DELETE FROM consolidation_account_maps WHERE entity_id = :e AND upper(source_code) = upper(:c)",
                        map("e", entityId, "c", code));
                continue;
            }
            jdbc.update("INSERT INTO consolidation_account_maps (id, entity_id, source_code, source_name, account_id, updated_by_id, updated_at) "
                    + "VALUES (:id, :e, :c, :n, :a, :u, " + NOW_UTC + ") ON CONFLICT (entity_id, (upper(source_code))) DO UPDATE SET "
                    + "account_id = EXCLUDED.account_id, source_name = COALESCE(EXCLUDED.source_name, consolidation_account_maps.source_name), "
                    + "updated_by_id = EXCLUDED.updated_by_id, updated_at = EXCLUDED.updated_at",
                    map("id", UUID.randomUUID().toString(), "e", entityId, "c", code, "n", blankToNull(m.sourceName()), "a", m.accountId().trim(),
                            "u", userId));
        }
        return maps(entityId);
    }

    /** POST /consolidation/entities/:id/maps/auto — petakan kode yang belum dipetakan: nomor akun sama, lalu nama akun sama (unik). */
    @ErpTx
    public Map<String, Object> autoMap(String entityId, String userId) {
        memberEntity(entityId);
        int mapped = autoMapInternal(entityId, userId);
        Map<String, Object> out = maps(entityId);
        out.put("autoMapped", mapped);
        return out;
    }

    private int autoMapInternal(String entityId, String userId) {
        return jdbc.update("INSERT INTO consolidation_account_maps (id, entity_id, source_code, source_name, account_id, updated_by_id, updated_at) "
                + "SELECT gen_random_uuid()::text, :e, s.code, s.name, COALESCE(an.id, nm.id), :u, " + NOW_UTC + " "
                + "FROM (SELECT DISTINCT ON (upper(b.source_code)) b.source_code AS code, b.source_name AS name FROM consolidation_balances b "
                + "JOIN consolidation_imports i ON i.id = b.import_id WHERE i.entity_id = :e AND NOT EXISTS (SELECT 1 FROM consolidation_account_maps m "
                + "WHERE m.entity_id = :e AND upper(m.source_code) = upper(b.source_code)) ORDER BY upper(b.source_code), i.period DESC) s "
                + "LEFT JOIN accounts an ON an.account_number = s.code AND an.is_group = false "
                + "LEFT JOIN LATERAL (SELECT min(a.id) AS id FROM accounts a WHERE a.is_group = false AND s.name IS NOT NULL "
                + "AND lower(trim(a.name)) = lower(trim(s.name)) HAVING count(*) = 1) nm ON true "
                + "WHERE COALESCE(an.id, nm.id) IS NOT NULL ON CONFLICT DO NOTHING", map("e", entityId, "u", userId));
    }

    // ───────────────────────────── impor neraca saldo ─────────────────────────────

    /** GET /consolidation/imports?period — status impor per entitas anak. */
    @ErpTx(readOnly = true)
    public Map<String, Object> imports(String rawPeriod) {
        em.flush();
        String period = yearMonth(rawPeriod).toString();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT e.id AS \"entityId\", e.code, e.name, e.currency_code AS \"currencyCode\", "
                + "e.is_active AS \"isActive\", e.ownership_pct AS \"ownershipPct\", e.method, i.id AS \"importId\", i.line_count AS \"lineCount\", "
                + "i.total_debit AS \"totalDebit\", i.total_credit AS \"totalCredit\", i.file_name AS \"fileName\", i.notes, "
                + iso("i.imported_at") + " AS \"importedAt\", u.full_name AS \"importedByName\", "
                + "(SELECT CAST(count(DISTINCT upper(b.source_code)) AS int) FROM consolidation_balances b WHERE b.import_id = i.id AND NOT EXISTS "
                + "(SELECT 1 FROM consolidation_account_maps m WHERE m.entity_id = e.id AND upper(m.source_code) = upper(b.source_code))) AS \"unmappedCount\", "
                + "(SELECT CAST(count(*) AS int) FROM consolidation_balances b WHERE b.import_id = i.id AND b.counterparty_id IS NOT NULL) AS \"icLineCount\" "
                + "FROM consolidation_entities e LEFT JOIN consolidation_imports i ON i.entity_id = e.id AND i.period = :p "
                + "LEFT JOIN users u ON u.id = i.imported_by_id WHERE NOT e.is_parent AND (e.is_active OR i.id IS NOT NULL) ORDER BY upper(e.code)",
                map("p", period));
        for (Map<String, Object> r : rows) {
            r.put("currencyCode", trimCode(r.get("currencyCode")));
            r.put("ownershipPct", plain(r.get("ownershipPct")));
            r.put("totalDebit", moneyOrNull(r.get("totalDebit")));
            r.put("totalCredit", moneyOrNull(r.get("totalCredit")));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("period", period);
        out.put("status", status(period));
        out.put("entities", rows);
        return out;
    }

    /** GET /consolidation/imports/:entityId/:period — baris neraca saldo + pemetaan akunnya. */
    @ErpTx(readOnly = true)
    public Map<String, Object> importDetail(String entityId, String rawPeriod) {
        em.flush();
        String period = yearMonth(rawPeriod).toString();
        Map<String, Object> e = memberEntity(entityId);
        List<Map<String, Object>> head = jdbc.queryForList("SELECT i.id, i.file_name AS \"fileName\", i.notes, i.line_count AS \"lineCount\", "
                + "i.total_debit AS \"totalDebit\", i.total_credit AS \"totalCredit\", " + iso("i.imported_at") + " AS \"importedAt\", "
                + "u.full_name AS \"importedByName\" FROM consolidation_imports i LEFT JOIN users u ON u.id = i.imported_by_id "
                + "WHERE i.entity_id = :e AND i.period = :p", map("e", entityId, "p", period));
        if (head.isEmpty()) {
            throw ErpException.notFound("Neraca saldo " + e.get("code") + " periode " + period + " belum diimpor.");
        }
        Map<String, Object> out = head.get(0);
        out.put("totalDebit", money(out.get("totalDebit")));
        out.put("totalCredit", money(out.get("totalCredit")));
        List<Map<String, Object>> lines = jdbc.queryForList("SELECT b.line_no AS \"lineNo\", b.source_code AS \"sourceCode\", "
                + "b.source_name AS \"sourceName\", b.counterparty_id AS \"counterpartyId\", c.code AS \"counterpartyCode\", b.debit, b.credit, "
                + "m.account_id AS \"accountId\", a.account_number AS \"accountNumber\", a.name AS \"accountName\", a.root_type AS \"rootType\" "
                + "FROM consolidation_balances b JOIN consolidation_imports i ON i.id = b.import_id "
                + "LEFT JOIN consolidation_entities c ON c.id = b.counterparty_id "
                + "LEFT JOIN consolidation_account_maps m ON m.entity_id = i.entity_id AND upper(m.source_code) = upper(b.source_code) "
                + "LEFT JOIN accounts a ON a.id = m.account_id WHERE i.id = :i ORDER BY b.line_no", map("i", out.get("id")));
        for (Map<String, Object> l : lines) {
            l.put("debit", money(l.get("debit")));
            l.put("credit", money(l.get("credit")));
        }
        out.put("entity", e);
        out.put("period", period);
        out.put("status", status(period));
        out.put("lines", lines);
        out.put("unmappedCount", lines.stream().filter(l -> l.get("accountId") == null)
                .map(l -> String.valueOf(l.get("sourceCode")).toUpperCase(Locale.ROOT)).distinct().count());
        return out;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ImportLine(String sourceCode, String sourceName, BigDecimal debit, BigDecimal credit, String counterpartyCode) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ImportInput(String fileName, String notes, List<ImportLine> lines) {
    }

    /** PUT /consolidation/imports/:entityId/:period — ganti neraca saldo periode itu (wajib seimbang), lalu petakan otomatis kode baru. */
    @ErpTx(timeout = 60)
    public Map<String, Object> saveImport(String entityId, String rawPeriod, JsonNode raw, String userId) {
        String period = yearMonth(rawPeriod).toString();
        assertOpen(period);
        Map<String, Object> e = memberEntity(entityId);
        if (!Boolean.TRUE.equals(e.get("isActive"))) {
            throw ErpException.business("Entitas " + e.get("code") + " nonaktif; aktifkan dulu sebelum mengimpor neraca saldo.");
        }
        ImportInput in = bind(raw, ImportInput.class);
        if (in.lines() == null || in.lines().isEmpty()) {
            throw ErpException.business("Neraca saldo tidak memiliki baris.");
        }
        if (in.lines().size() > MAX_LINES) {
            throw ErpException.business("Maksimal " + MAX_LINES + " baris neraca saldo.");
        }
        Map<String, String> codes = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT id, upper(code) AS code FROM consolidation_entities", Map.of())) {
            codes.put((String) r.get("code"), (String) r.get("id"));
        }
        List<SqlParameterSource> batch = new ArrayList<>();
        String importId = UUID.randomUUID().toString();
        BigDecimal totalDebit = BigDecimal.ZERO;
        BigDecimal totalCredit = BigDecimal.ZERO;
        int lineNo = 0;
        for (int i = 0; i < in.lines().size(); i++) {
            ImportLine l = in.lines().get(i);
            String at = "Baris " + (i + 1) + ": ";
            String code = blankToNull(l.sourceCode());
            if (code == null) {
                throw ErpException.business(at + "kode akun wajib diisi.");
            }
            if (code.length() > 60) {
                throw ErpException.business(at + "kode akun maksimal 60 karakter.");
            }
            String name = blankToNull(l.sourceName());
            if (name != null && name.length() > 200) {
                name = name.substring(0, 200);
            }
            BigDecimal debit = l.debit() == null ? BigDecimal.ZERO : money(l.debit());
            BigDecimal credit = l.credit() == null ? BigDecimal.ZERO : money(l.credit());
            if (debit.signum() < 0 || credit.signum() < 0) {
                throw ErpException.business(at + "debit dan kredit tidak boleh negatif.");
            }
            String counterparty = null;
            if (has(l.counterpartyCode())) {
                counterparty = codes.get(l.counterpartyCode().trim().toUpperCase(Locale.ROOT));
                if (counterparty == null) {
                    throw ErpException.business(at + "kode lawan entitas " + l.counterpartyCode().trim() + " tidak dikenal.");
                }
                if (counterparty.equals(entityId)) {
                    throw ErpException.business(at + "lawan entitas tidak boleh entitas itu sendiri.");
                }
            }
            if (debit.signum() == 0 && credit.signum() == 0) {
                continue;
            }
            totalDebit = totalDebit.add(debit);
            totalCredit = totalCredit.add(credit);
            lineNo++;
            batch.add(new MapSqlParameterSource(map("id", UUID.randomUUID().toString(), "imp", importId, "no", lineNo, "code", code,
                    "name", name, "cp", counterparty, "d", debit, "c", credit)));
        }
        if (batch.isEmpty()) {
            throw ErpException.business("Neraca saldo kosong: semua baris bernilai nol.");
        }
        if (totalDebit.compareTo(totalCredit) != 0) {
            throw ErpException.business("Neraca saldo tidak seimbang: total debit " + ConsolidationEngine.money(totalDebit) + " ≠ total kredit "
                    + ConsolidationEngine.money(totalCredit) + " (selisih " + ConsolidationEngine.money(totalDebit.subtract(totalCredit)) + ").");
        }
        String fileName = blankToNull(in.fileName());
        String notes = blankToNull(in.notes());
        jdbc.update("DELETE FROM consolidation_imports WHERE entity_id = :e AND period = :p", map("e", entityId, "p", period));
        jdbc.update("INSERT INTO consolidation_imports (id, entity_id, period, file_name, notes, line_count, total_debit, total_credit, "
                + "imported_by_id, imported_at) VALUES (:id, :e, :p, :f, :n, :lc, :td, :tc, :u, " + NOW_UTC + ")",
                map("id", importId, "e", entityId, "p", period, "f", fileName == null ? null : fileName.substring(0, Math.min(200, fileName.length())),
                        "n", notes == null ? null : notes.substring(0, Math.min(1000, notes.length())), "lc", batch.size(), "td", totalDebit,
                        "tc", totalCredit, "u", userId));
        jdbc.batchUpdate("INSERT INTO consolidation_balances (id, import_id, line_no, source_code, source_name, counterparty_id, debit, credit) "
                + "VALUES (:id, :imp, :no, :code, :name, :cp, :d, :c)", batch.toArray(new SqlParameterSource[0]));
        int autoMapped = autoMapInternal(entityId, userId);
        Map<String, Object> out = importDetail(entityId, period);
        out.put("autoMapped", autoMapped);
        return out;
    }

    /** DELETE /consolidation/imports/:entityId/:period. */
    @ErpTx
    public void deleteImport(String entityId, String rawPeriod) {
        String period = yearMonth(rawPeriod).toString();
        assertOpen(period);
        int n = jdbc.update("DELETE FROM consolidation_imports WHERE entity_id = :e AND period = :p", map("e", entityId, "p", period));
        if (n == 0) {
            throw ErpException.notFound("Neraca saldo periode " + period + " tidak ditemukan.");
        }
    }

    // ───────────────────────────── kurs penjabaran ─────────────────────────────

    /** Kurs efektif per mata uang: override periode, atau bawaan dari menu Valas &amp; Kurs. */
    record EffectiveRate(String currency, BigDecimal defaultClosing, String defaultClosingDate, BigDecimal defaultAverage, int averageCount,
                         BigDecimal closingOverride, BigDecimal averageOverride, BigDecimal closing, BigDecimal average, String averageSource) {
        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("currencyCode", currency);
            m.put("defaultClosing", plain(defaultClosing));
            m.put("defaultClosingDate", defaultClosingDate);
            m.put("defaultAverage", plain(defaultAverage));
            m.put("averageCount", averageCount);
            m.put("closingRate", plain(closingOverride));
            m.put("averageRate", plain(averageOverride));
            m.put("effectiveClosing", plain(closing));
            m.put("effectiveAverage", plain(average));
            m.put("averageSource", averageSource);
            return m;
        }
    }

    Map<String, EffectiveRate> effectiveRates(Period p, Collection<String> currencies) {
        Map<String, EffectiveRate> out = new LinkedHashMap<>();
        for (String c : new TreeSet<>(currencies)) {
            if (BASE.equals(c)) {
                continue;
            }
            List<Map<String, Object>> closing = jdbc.queryForList("SELECT rate, to_char(rate_date, 'YYYY-MM-DD') AS d FROM exchange_rates "
                    + "WHERE currency_code = :c AND rate_date <= CAST(:end AS date) ORDER BY rate_date DESC LIMIT 1", map("c", c, "end", p.end().toString()));
            Map<String, Object> avg = jdbc.queryForMap("SELECT avg(rate) AS a, CAST(count(*) AS int) AS n FROM exchange_rates WHERE currency_code = :c "
                    + "AND rate_date BETWEEN CAST(:fy AS date) AND CAST(:end AS date)", map("c", c, "fy", p.fyStart().toString(), "end", p.end().toString()));
            List<Map<String, Object>> ov = jdbc.queryForList("SELECT closing_rate, average_rate FROM consolidation_rates WHERE period = :p "
                    + "AND currency_code = :c", map("p", p.key(), "c", c));
            BigDecimal defaultClosing = closing.isEmpty() ? null : num(closing.get(0).get("rate"));
            String defaultClosingDate = closing.isEmpty() ? null : (String) closing.get(0).get("d");
            int n = avg.get("n") == null ? 0 : ((Number) avg.get("n")).intValue();
            BigDecimal defaultAverage = n == 0 ? null : num(avg.get("a")).setScale(6, RoundingMode.HALF_UP);
            BigDecimal closingOverride = ov.isEmpty() || ov.get(0).get("closing_rate") == null ? null : num(ov.get(0).get("closing_rate"));
            BigDecimal averageOverride = ov.isEmpty() || ov.get(0).get("average_rate") == null ? null : num(ov.get(0).get("average_rate"));
            BigDecimal eClosing = closingOverride != null ? closingOverride : defaultClosing;
            BigDecimal eAverage;
            String source;
            if (averageOverride != null) {
                eAverage = averageOverride;
                source = "override";
            } else if (defaultAverage != null) {
                eAverage = defaultAverage;
                source = "daily";
            } else {
                eAverage = eClosing;
                source = eClosing == null ? "missing" : "closing";
            }
            out.put(c, new EffectiveRate(c, defaultClosing, defaultClosingDate, defaultAverage, n, closingOverride, averageOverride,
                    eClosing, eAverage, source));
        }
        return out;
    }

    /** GET /consolidation/rates?period — mata uang entitas anak aktif + override periode. */
    @ErpTx(readOnly = true)
    public Map<String, Object> rates(String rawPeriod) {
        em.flush();
        Period p = period(rawPeriod);
        Map<String, List<String>> users = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT currency_code AS c, code FROM consolidation_entities WHERE NOT is_parent AND is_active "
                + "AND currency_code <> 'IDR' ORDER BY upper(code)", Map.of())) {
            users.computeIfAbsent(trimCode(r.get("c")), k -> new ArrayList<>()).add((String) r.get("code"));
        }
        Set<String> currencies = new LinkedHashSet<>(users.keySet());
        currencies.addAll(jdbc.queryForList("SELECT currency_code FROM consolidation_rates WHERE period = :p", map("p", p.key()), String.class)
                .stream().map(String::trim).toList());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (EffectiveRate r : effectiveRates(p, currencies).values()) {
            Map<String, Object> m = r.toMap();
            m.put("entities", users.getOrDefault(r.currency(), List.of()));
            rows.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("period", p.key());
        out.put("periodEnd", p.end().toString());
        out.put("fiscalYearStart", p.fyStart().toString());
        out.put("status", status(p.key()));
        out.put("currencies", rows);
        return out;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RateInput(String period, String currencyCode, BigDecimal closingRate, BigDecimal averageRate) {
    }

    /** PUT /consolidation/rates — override kurs penutup/rata-rata periode (null = pakai bawaan). */
    @ErpTx
    public Map<String, Object> saveRate(JsonNode raw, String userId) {
        RateInput in = bind(raw, RateInput.class);
        String period = yearMonth(in.period()).toString();
        assertOpen(period);
        String c = has(in.currencyCode()) ? in.currencyCode().trim().toUpperCase(Locale.ROOT) : "";
        if (BASE.equals(c)) {
            throw ErpException.business("Rupiah tidak perlu kurs penjabaran.");
        }
        Integer exists = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM currencies WHERE code = :c", map("c", c), Integer.class);
        if (exists == null || exists == 0) {
            throw ErpException.business("Mata uang " + c + " tidak dikenal.");
        }
        BigDecimal closing = in.closingRate() == null ? null : in.closingRate().setScale(6, RoundingMode.HALF_UP);
        BigDecimal average = in.averageRate() == null ? null : in.averageRate().setScale(6, RoundingMode.HALF_UP);
        if ((closing != null && closing.signum() <= 0) || (average != null && average.signum() <= 0)) {
            throw ErpException.business("Kurs harus lebih dari 0.");
        }
        if (closing == null && average == null) {
            jdbc.update("DELETE FROM consolidation_rates WHERE period = :p AND currency_code = :c", map("p", period, "c", c));
        } else {
            jdbc.update("INSERT INTO consolidation_rates (period, currency_code, closing_rate, average_rate, updated_by_id, updated_at) VALUES "
                    + "(:p, :c, :cl, :av, :u, " + NOW_UTC + ") ON CONFLICT (period, currency_code) DO UPDATE SET closing_rate = EXCLUDED.closing_rate, "
                    + "average_rate = EXCLUDED.average_rate, updated_by_id = EXCLUDED.updated_by_id, updated_at = EXCLUDED.updated_at",
                    map("p", period, "c", c, "cl", closing, "av", average, "u", userId));
        }
        return rates(period);
    }

    // ───────────────────────────── penyesuaian konsolidasi ─────────────────────────────

    /** Penyesuaian periode untuk mesin lembar kerja. */
    List<ConsolidationEngine.Adjustment> adjustmentsFor(String period) {
        List<Map<String, Object>> heads = jdbc.queryForList("SELECT a.id, a.adj_number, a.kind, a.description, a.entity_id, e.code AS entity_code "
                + "FROM consolidation_adjustments a LEFT JOIN consolidation_entities e ON e.id = a.entity_id WHERE a.period = :p "
                + "ORDER BY a.adj_number", map("p", period));
        if (heads.isEmpty()) {
            return List.of();
        }
        Map<String, List<ConsolidationEngine.AdjLine>> lines = new LinkedHashMap<>();
        for (Map<String, Object> l : jdbc.queryForList("SELECT l.adjustment_id, l.account_id, l.special_line, l.description, l.debit, l.credit "
                + "FROM consolidation_adjustment_lines l JOIN consolidation_adjustments a ON a.id = l.adjustment_id WHERE a.period = :p "
                + "ORDER BY l.adjustment_id, l.line_no", map("p", period))) {
            String key = l.get("special_line") != null ? "@" + l.get("special_line") : (String) l.get("account_id");
            lines.computeIfAbsent((String) l.get("adjustment_id"), k -> new ArrayList<>())
                    .add(new ConsolidationEngine.AdjLine(key, (String) l.get("description"), money(l.get("debit")), money(l.get("credit"))));
        }
        List<ConsolidationEngine.Adjustment> out = new ArrayList<>();
        for (Map<String, Object> h : heads) {
            out.add(new ConsolidationEngine.Adjustment((String) h.get("id"), (String) h.get("adj_number"), (String) h.get("kind"),
                    (String) h.get("description"), (String) h.get("entity_id"), (String) h.get("entity_code"),
                    lines.getOrDefault((String) h.get("id"), List.of())));
        }
        return out;
    }

    /** GET /consolidation/adjustments?period. */
    @ErpTx(readOnly = true)
    public Map<String, Object> adjustments(String rawPeriod) {
        em.flush();
        String period = yearMonth(rawPeriod).toString();
        List<Map<String, Object>> heads = jdbc.queryForList("SELECT a.id, a.adj_number AS number, a.kind, a.description, a.entity_id AS \"entityId\", "
                + "e.code AS \"entityCode\", cu.full_name AS \"createdByName\", " + iso("a.created_at") + " AS \"createdAt\" "
                + "FROM consolidation_adjustments a LEFT JOIN consolidation_entities e ON e.id = a.entity_id LEFT JOIN users cu ON cu.id = a.created_by_id "
                + "WHERE a.period = :p ORDER BY a.adj_number", map("p", period));
        Map<String, List<Map<String, Object>>> lines = new LinkedHashMap<>();
        for (Map<String, Object> l : jdbc.queryForList("SELECT l.adjustment_id AS aid, l.line_no AS \"lineNo\", l.account_id AS \"accountId\", "
                + "ac.account_number AS \"accountNumber\", ac.name AS \"accountName\", l.special_line AS \"specialLine\", l.description, l.debit, l.credit "
                + "FROM consolidation_adjustment_lines l JOIN consolidation_adjustments a ON a.id = l.adjustment_id "
                + "LEFT JOIN accounts ac ON ac.id = l.account_id WHERE a.period = :p ORDER BY l.adjustment_id, l.line_no", map("p", period))) {
            String aid = (String) l.remove("aid");
            l.put("debit", money(l.get("debit")));
            l.put("credit", money(l.get("credit")));
            if (l.get("specialLine") != null) {
                l.put("accountName", ConsolidationEngine.SPECIAL_NAMES.get("@" + l.get("specialLine")));
            }
            lines.computeIfAbsent(aid, k -> new ArrayList<>()).add(l);
        }
        for (Map<String, Object> h : heads) {
            List<Map<String, Object>> ls = lines.getOrDefault((String) h.get("id"), List.of());
            h.put("lines", ls);
            h.put("total", ls.stream().map(x -> (BigDecimal) x.get("debit")).reduce(BigDecimal.ZERO, BigDecimal::add));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("period", period);
        out.put("status", status(period));
        out.put("data", heads);
        return out;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AdjLineInput(String accountId, String specialLine, String description, BigDecimal debit, BigDecimal credit) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AdjustmentInput(String period, String kind, String description, String entityId, List<AdjLineInput> lines) {
    }

    /** POST /consolidation/adjustments — jurnal penyesuaian konsolidasi (seimbang, minimal 2 baris). */
    @ErpTx
    public Map<String, Object> createAdjustment(JsonNode raw, String userId) {
        AdjustmentInput in = bind(raw, AdjustmentInput.class);
        Period p = period(in.period());
        assertOpen(p.key());
        String kind = has(in.kind()) ? in.kind().trim() : "Adjustment";
        if (!KINDS.contains(kind)) {
            throw ErpException.business("Jenis penyesuaian tidak valid.");
        }
        String description = blankToNull(in.description());
        if (description == null) {
            throw ErpException.business("Keterangan penyesuaian wajib diisi.");
        }
        if (description.length() > 500) {
            throw ErpException.business("Keterangan maksimal 500 karakter.");
        }
        String entityId = blankToNull(in.entityId());
        if (entityId != null) {
            entity(entityId);
        }
        List<AdjLineInput> lines = in.lines() == null ? List.of() : in.lines();
        if (lines.size() < 2) {
            throw ErpException.business("Penyesuaian minimal 2 baris.");
        }
        if (lines.size() > MAX_ADJ_LINES) {
            throw ErpException.business("Penyesuaian maksimal " + MAX_ADJ_LINES + " baris.");
        }
        Set<String> accountIds = new LinkedHashSet<>();
        for (AdjLineInput l : lines) {
            if (has(l.accountId())) {
                accountIds.add(l.accountId().trim());
            }
        }
        if (!accountIds.isEmpty()) {
            List<String> ok = jdbc.queryForList("SELECT id FROM accounts WHERE id IN (:ids) AND is_group = false", map("ids", accountIds), String.class);
            if (ok.size() != accountIds.size()) {
                throw ErpException.business("Akun penyesuaian harus akun detail (bukan akun induk).");
            }
        }
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            AdjLineInput l = lines.get(i);
            String at = "Baris " + (i + 1) + ": ";
            String accountId = blankToNull(l.accountId());
            String special = has(l.specialLine()) ? l.specialLine().trim().toUpperCase(Locale.ROOT) : null;
            if ((accountId == null) == (special == null)) {
                throw ErpException.business(at + "pilih akun atau baris khusus konsolidasi (salah satu).");
            }
            if (special != null && !SPECIAL_LINES.contains(special)) {
                throw ErpException.business(at + "baris khusus tidak dikenal.");
            }
            BigDecimal d = l.debit() == null ? BigDecimal.ZERO : money(l.debit());
            BigDecimal c = l.credit() == null ? BigDecimal.ZERO : money(l.credit());
            if (d.signum() < 0 || c.signum() < 0 || (d.signum() > 0) == (c.signum() > 0)) {
                throw ErpException.business(at + "isi debit atau kredit (salah satu, lebih dari 0).");
            }
            debit = debit.add(d);
            credit = credit.add(c);
            String desc = blankToNull(l.description());
            rows.add(map("acc", accountId, "sp", special, "desc", desc == null ? null : desc.substring(0, Math.min(300, desc.length())),
                    "d", d, "c", c, "no", i + 1));
        }
        if (debit.compareTo(credit) != 0) {
            throw ErpException.business("Penyesuaian tidak seimbang: debit " + ConsolidationEngine.money(debit) + " ≠ kredit "
                    + ConsolidationEngine.money(credit) + ".");
        }
        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("KON", p.numberingDate(), "consolidation_adjustments", "adj_number");
        jdbc.update("INSERT INTO consolidation_adjustments (id, adj_number, period, kind, description, entity_id, created_by_id, created_at) "
                + "VALUES (:id, :no, :p, :k, :d, :e, :u, " + NOW_UTC + ")",
                map("id", id, "no", number, "p", p.key(), "k", kind, "d", description, "e", entityId, "u", userId));
        List<SqlParameterSource> batch = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> params = new LinkedHashMap<>(r);
            params.put("id", UUID.randomUUID().toString());
            params.put("adj", id);
            batch.add(new MapSqlParameterSource(params));
        }
        jdbc.batchUpdate("INSERT INTO consolidation_adjustment_lines (id, adjustment_id, line_no, account_id, special_line, description, debit, credit) "
                + "VALUES (:id, :adj, :no, :acc, :sp, :desc, :d, :c)", batch.toArray(new SqlParameterSource[0]));
        Map<String, Object> all = adjustments(p.key());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> data = (List<Map<String, Object>>) all.get("data");
        return data.stream().filter(a -> id.equals(a.get("id"))).findFirst().orElseThrow();
    }

    /** DELETE /consolidation/adjustments/:id — hanya selama periodenya belum final. */
    @ErpTx
    public void deleteAdjustment(String id) {
        List<String> period = jdbc.queryForList("SELECT period FROM consolidation_adjustments WHERE id = :id", map("id", id), String.class);
        if (period.isEmpty()) {
            throw ErpException.notFound("Penyesuaian konsolidasi tidak ditemukan.");
        }
        assertOpen(period.get(0).trim());
        jdbc.update("DELETE FROM consolidation_adjustments WHERE id = :id", map("id", id));
    }
}
