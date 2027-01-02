package id.neravoxa.erp.consolidation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.accounting.ErpSystemAccountService;
import id.neravoxa.erp.core.accounting.SystemAccountRole;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static id.neravoxa.erp.consolidation.ConsolidationSql.BASE;
import static id.neravoxa.erp.consolidation.ConsolidationSql.NOW_UTC;
import static id.neravoxa.erp.consolidation.ConsolidationSql.Period;
import static id.neravoxa.erp.consolidation.ConsolidationSql.bind;
import static id.neravoxa.erp.consolidation.ConsolidationSql.blankToNull;
import static id.neravoxa.erp.consolidation.ConsolidationSql.iso;
import static id.neravoxa.erp.consolidation.ConsolidationSql.map;
import static id.neravoxa.erp.consolidation.ConsolidationSql.money;
import static id.neravoxa.erp.consolidation.ConsolidationSql.num;
import static id.neravoxa.erp.consolidation.ConsolidationSql.trimCode;
import static id.neravoxa.erp.consolidation.ConsolidationSql.utc;

/**
 * Lembar kerja konsolidasi per periode.
 *
 * <pre>
 *   Induk       : neraca saldo dari buku besar ERP ini — akun neraca = saldo s.d. akhir periode, akun laba rugi = awal tahun buku
 *                 s.d. akhir periode. Saldo akun Laba Tahun Berjalan dan laba rugi tahun-tahun sebelumnya dilebur ke akun Laba
 *                 Ditahan, sehingga neraca saldo seimbang tanpa jurnal penutup.
 *   Antar perusahaan (induk): baris buku besar dengan pihak = pihak tertaut entitas anak (piutang, hutang, uang muka), ditambah
 *                 baris pendapatan/beban tanpa pihak pada jurnal yang memuat baris pihak itu (faktur, retur, jurnal manual) —
 *                 kecuali jurnal pembayaran (ada baris kas/bank) dan akun selisih kurs.
 *   Entitas anak: neraca saldo impor periode itu, kode akun dipetakan ke akun grup; baris tanpa pemetaan ke @UNMAPPED.
 *   Final       : snapshot lembar kerja disimpan; impor, kurs, dan penyesuaian periode itu terkunci sampai dibuka kembali.
 * </pre>
 */
@Service
public class ErpConsolidationWorksheetService {

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpConsolidationService master;
    private final ErpSystemAccountService systemAccounts;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpConsolidationWorksheetService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpConsolidationService master,
                                            ErpSystemAccountService systemAccounts) {
        this.jdbc = jdbc;
        this.master = master;
        this.systemAccounts = systemAccounts;
    }

    private String roleAccountId(SystemAccountRole role) {
        List<ErpSystemAccountService.MappedAccount> l = systemAccounts.getAccounts(role);
        return l.isEmpty() ? null : l.get(0).id();
    }

    private Map<String, Object> stored(String period) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT cp.status, CAST(cp.snapshot AS text) AS snapshot, " + iso("cp.finalized_at")
                + " AS \"finalizedAt\", fu.full_name AS \"finalizedByName\", cp.reopen_reason AS \"reopenReason\", " + iso("cp.reopened_at")
                + " AS \"reopenedAt\", ru.full_name AS \"reopenedByName\" FROM consolidation_periods cp LEFT JOIN users fu ON fu.id = cp.finalized_by_id "
                + "LEFT JOIN users ru ON ru.id = cp.reopened_by_id WHERE cp.period = :p", map("p", period));
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** GET /consolidation/worksheet?period — snapshot bila Final, selain itu dihitung langsung. */
    @ErpTx(readOnly = true)
    public Map<String, Object> worksheet(String rawPeriod) {
        em.flush();
        Period p = master.period(rawPeriod);
        Map<String, Object> st = stored(p.key());
        if (st != null && "Final".equals(st.get("status")) && st.get("snapshot") != null) {
            Map<String, Object> snap = ErpJson.convert(ErpJson.parse((String) st.get("snapshot")), new TypeReference<Map<String, Object>>() {
            });
            snap.put("status", "Final");
            snap.put("finalizedAt", st.get("finalizedAt"));
            snap.put("finalizedByName", st.get("finalizedByName"));
            snap.put("canFinalize", false);
            return snap;
        }
        Map<String, Object> out = compute(p);
        out.put("status", "Open");
        if (st != null) {
            out.put("reopenReason", st.get("reopenReason"));
            out.put("reopenedAt", st.get("reopenedAt"));
            out.put("reopenedByName", st.get("reopenedByName"));
        }
        out.put("canFinalize", ((Number) out.get("errorCount")).longValue() == 0);
        return out;
    }

    private record MemberData(Map<String, BigDecimal> lines, List<ConsolidationEngine.Ic> ic, Set<String> unmappedCodes) {
    }

    Map<String, Object> compute(Period p) {
        Map<String, ConsolidationEngine.Account> accounts = new HashMap<>();
        List<String> cashIds = new ArrayList<>();
        for (Map<String, Object> a : jdbc.queryForList("SELECT id, account_number, name, root_type, is_group FROM accounts", Map.of())) {
            String number = (String) a.get("account_number");
            accounts.put((String) a.get("id"), new ConsolidationEngine.Account((String) a.get("id"), number, (String) a.get("name"),
                    (String) a.get("root_type"), Boolean.TRUE.equals(a.get("is_group"))));
            if (systemAccounts.isCashAccount(number)) {
                cashIds.add((String) a.get("id"));
            }
        }
        String retained = roleAccountId(SystemAccountRole.RETAINED_EARNINGS);
        String currentProfit = roleAccountId(SystemAccountRole.CURRENT_PROFIT);
        List<ConsolidationEngine.Issue> issues = new ArrayList<>();

        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, code, name, is_parent, currency_code, ownership_pct, method, party_id, "
                + "investment_account_id, investment_cost, acquisition_equity, equity_rate FROM consolidation_entities WHERE is_parent OR is_active "
                + "ORDER BY is_parent DESC, upper(code)", Map.of());
        Set<String> currencies = new LinkedHashSet<>();
        Map<String, String> partyToEntity = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            if (!Boolean.TRUE.equals(r.get("is_parent"))) {
                currencies.add(trimCode(r.get("currency_code")));
                if (r.get("party_id") != null) {
                    partyToEntity.put((String) r.get("party_id"), (String) r.get("id"));
                }
            }
        }
        Map<String, ErpConsolidationService.EffectiveRate> rates = master.effectiveRates(p, currencies);

        Map<String, BigDecimal> parentLines = parentTrialBalance(p, retained, currentProfit, issues);
        List<ConsolidationEngine.Ic> parentIc = parentIntercompany(p, partyToEntity, cashIds);
        Map<String, MemberData> members = memberData(p.key());

        List<ConsolidationEngine.Entity> entities = new ArrayList<>();
        int memberCount = 0;
        for (Map<String, Object> r : rows) {
            boolean parent = Boolean.TRUE.equals(r.get("is_parent"));
            String id = (String) r.get("id");
            String code = (String) r.get("code");
            String currency = parent ? BASE : trimCode(r.get("currency_code"));
            ErpConsolidationService.EffectiveRate rate = rates.get(currency);
            Map<String, BigDecimal> lines;
            List<ConsolidationEngine.Ic> ic;
            boolean hasData;
            if (parent) {
                lines = parentLines;
                ic = parentIc;
                hasData = true;
            } else {
                memberCount++;
                MemberData d = members.get(id);
                hasData = d != null;
                lines = hasData ? d.lines() : Map.of();
                ic = hasData ? d.ic() : List.of();
                if (!hasData) {
                    issues.add(new ConsolidationEngine.Issue("error", "IMPORT_MISSING", "Neraca saldo " + code + " periode " + p.key()
                            + " belum diimpor.", id));
                } else if (!d.unmappedCodes().isEmpty()) {
                    List<String> sample = d.unmappedCodes().stream().limit(5).toList();
                    issues.add(new ConsolidationEngine.Issue("error", "UNMAPPED", d.unmappedCodes().size() + " kode akun " + code
                            + " belum dipetakan ke akun grup (" + String.join(", ", sample) + (d.unmappedCodes().size() > 5 ? ", …" : "")
                            + "); nilainya sementara di baris Belum dipetakan.", id));
                }
            }
            entities.add(new ConsolidationEngine.Entity(id, code, (String) r.get("name"), parent, currency,
                    parent ? BigDecimal.valueOf(100) : num(r.get("ownership_pct")), parent ? "Full" : (String) r.get("method"),
                    (String) r.get("investment_account_id"), r.get("investment_cost") == null ? null : money(r.get("investment_cost")),
                    r.get("acquisition_equity") == null ? null : money(r.get("acquisition_equity")),
                    r.get("equity_rate") == null ? null : num(r.get("equity_rate")),
                    rate == null ? null : rate.closing(), rate == null ? null : rate.average(), hasData, lines, ic));
        }
        if (memberCount == 0) {
            issues.add(new ConsolidationEngine.Issue("warning", "NO_MEMBERS", "Belum ada entitas anak aktif. Tambahkan di tab Entitas grup.", null));
        }
        if (retained == null) {
            issues.add(new ConsolidationEngine.Issue("error", "RETAINED_EARNINGS_MISSING",
                    "Akun sistem Laba Ditahan belum dipetakan (Pengaturan → Akun Sistem).", null));
        }

        ConsolidationEngine engine = new ConsolidationEngine(accounts, retained, entities, master.adjustmentsFor(p.key()), issues);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("period", p.key());
        out.put("periodStart", p.start().toString());
        out.put("periodEnd", p.end().toString());
        out.put("fiscalYearStart", p.fyStart().toString());
        out.put("computedAt", Instant.now().toString());
        out.putAll(engine.run());
        return out;
    }

    /**
     * Neraca saldo induk (kunci = id akun, debit positif): akun neraca s.d. akhir periode, laba rugi tahun buku berjalan; saldo
     * Laba Tahun Berjalan + laba rugi sebelum awal tahun buku dilebur ke Laba Ditahan.
     */
    private Map<String, BigDecimal> parentTrialBalance(Period p, String retained, String currentProfit, List<ConsolidationEngine.Issue> issues) {
        Map<String, Object> params = map("end", p.endInstant().toString(), "fy", p.fyStartInstant().toString());
        Map<String, BigDecimal> lines = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT le.account_id AS id, SUM(le.debit) - SUM(le.credit) AS net "
                + "FROM accounting_ledger_entries le JOIN accounts a ON a.id = le.account_id WHERE le.is_cancelled = false AND le.date <= "
                + utc("end") + " AND (a.root_type IN ('ASSET', 'LIABILITY', 'EQUITY') OR le.date >= " + utc("fy") + ") GROUP BY le.account_id",
                params)) {
            BigDecimal net = money(r.get("net"));
            if (net.signum() != 0) {
                lines.put((String) r.get("id"), net);
            }
        }
        BigDecimal priorProfit = money(jdbc.queryForObject("SELECT COALESCE(SUM(le.credit) - SUM(le.debit), 0) FROM accounting_ledger_entries le "
                + "JOIN accounts a ON a.id = le.account_id WHERE le.is_cancelled = false AND a.root_type IN ('REVENUE', 'EXPENSE') AND le.date < "
                + utc("fy"), params, BigDecimal.class));
        String target = retained != null ? retained : ConsolidationEngine.UNMAPPED;
        if (currentProfit != null && !currentProfit.equals(target)) {
            BigDecimal cp = lines.remove(currentProfit);
            if (cp != null) {
                lines.merge(target, cp, BigDecimal::add);
            }
        }
        if (priorProfit.signum() != 0) {
            lines.merge(target, priorProfit.negate(), BigDecimal::add);
        }
        lines.values().removeIf(v -> v.signum() == 0);
        return lines;
    }

    /** Saldo & transaksi induk dengan pihak tertaut entitas anak. */
    private List<ConsolidationEngine.Ic> parentIntercompany(Period p, Map<String, String> partyToEntity, List<String> cashIds) {
        List<ConsolidationEngine.Ic> out = new ArrayList<>();
        if (partyToEntity.isEmpty()) {
            return out;
        }
        Map<String, Object> params = map("end", p.endInstant().toString(), "fy", p.fyStartInstant().toString(), "parties", partyToEntity.keySet());
        for (Map<String, Object> r : jdbc.queryForList("SELECT le.party_id AS party, le.account_id AS id, SUM(le.debit) - SUM(le.credit) AS net "
                + "FROM accounting_ledger_entries le JOIN accounts a ON a.id = le.account_id WHERE le.is_cancelled = false "
                + "AND le.party_id IN (:parties) AND le.date <= " + utc("end") + " AND (a.root_type IN ('ASSET', 'LIABILITY', 'EQUITY') OR le.date >= "
                + utc("fy") + ") GROUP BY le.party_id, le.account_id", params)) {
            add(out, partyToEntity.get((String) r.get("party")), (String) r.get("id"), money(r.get("net")));
        }
        List<String> excluded = new ArrayList<>(systemAccounts.getAccountIds(SystemAccountRole.FX_GAIN_LOSS));
        excluded.addAll(systemAccounts.getAccountIds(SystemAccountRole.FX_UNREALIZED));
        if (!excluded.isEmpty()) {
            params.put("excluded", excluded);
        }
        if (!cashIds.isEmpty()) {
            params.put("cash", cashIds);
        }
        String sql = "SELECT x.party_id AS party, le.account_id AS id, SUM(le.debit) - SUM(le.credit) AS net FROM accounting_ledger_entries le "
                + "JOIN accounts a ON a.id = le.account_id JOIN (SELECT DISTINCT q.reference_id, q.party_id FROM accounting_ledger_entries q "
                + "WHERE q.reference_type = 'JournalEntry' AND q.is_cancelled = false AND q.party_id IN (:parties)) x ON x.reference_id = le.reference_id "
                + "WHERE le.reference_type = 'JournalEntry' AND le.is_cancelled = false AND le.party_id IS NULL "
                + "AND a.root_type IN ('REVENUE', 'EXPENSE') AND le.date >= " + utc("fy") + " AND le.date <= " + utc("end")
                + (excluded.isEmpty() ? "" : " AND le.account_id NOT IN (:excluded)")
                + (cashIds.isEmpty() ? "" : " AND NOT EXISTS (SELECT 1 FROM accounting_ledger_entries k WHERE k.reference_type = 'JournalEntry' "
                + "AND k.reference_id = le.reference_id AND k.is_cancelled = false AND k.account_id IN (:cash))")
                + " GROUP BY x.party_id, le.account_id";
        for (Map<String, Object> r : jdbc.queryForList(sql, params)) {
            add(out, partyToEntity.get((String) r.get("party")), (String) r.get("id"), money(r.get("net")));
        }
        return out;
    }

    private static void add(List<ConsolidationEngine.Ic> out, String entityId, String key, BigDecimal net) {
        if (entityId != null && net.signum() != 0) {
            out.add(new ConsolidationEngine.Ic(entityId, key, net));
        }
    }

    /** Neraca saldo entitas anak periode itu, dipetakan ke akun grup. */
    private Map<String, MemberData> memberData(String period) {
        Map<String, String> maps = new HashMap<>();
        for (Map<String, Object> m : jdbc.queryForList("SELECT entity_id, upper(source_code) AS code, account_id FROM consolidation_account_maps",
                Map.of())) {
            maps.put(m.get("entity_id") + "|" + m.get("code"), (String) m.get("account_id"));
        }
        Map<String, MemberData> out = new LinkedHashMap<>();
        for (Map<String, Object> b : jdbc.queryForList("SELECT i.entity_id, b.source_code, b.counterparty_id, b.debit, b.credit "
                + "FROM consolidation_balances b JOIN consolidation_imports i ON i.id = b.import_id WHERE i.period = :p ORDER BY i.entity_id, b.line_no",
                map("p", period))) {
            String entityId = (String) b.get("entity_id");
            MemberData d = out.computeIfAbsent(entityId, k -> new MemberData(new LinkedHashMap<>(), new ArrayList<>(), new LinkedHashSet<>()));
            String code = ((String) b.get("source_code")).trim();
            String key = maps.get(entityId + "|" + code.toUpperCase(Locale.ROOT));
            if (key == null) {
                key = ConsolidationEngine.UNMAPPED;
                d.unmappedCodes().add(code);
            }
            BigDecimal net = money(b.get("debit")).subtract(money(b.get("credit")));
            d.lines().merge(key, net, BigDecimal::add);
            if (b.get("counterparty_id") != null) {
                d.ic().add(new ConsolidationEngine.Ic((String) b.get("counterparty_id"), key, net));
            }
        }
        out.values().forEach(d -> d.lines().values().removeIf(v -> v.signum() == 0));
        return out;
    }

    /** POST /consolidation/periods/:period/finalize — simpan snapshot; ditolak bila masih ada masalah berat. */
    @ErpTx(timeout = 60)
    public Map<String, Object> finalizePeriod(String rawPeriod, String userId) {
        Period p = master.period(rawPeriod);
        master.assertOpen(p.key());
        em.flush();
        Map<String, Object> out = compute(p);
        if (((Number) out.get("errorCount")).longValue() > 0) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> issues = (List<Map<String, Object>>) out.get("issues");
            List<String> messages = issues.stream().filter(i -> "error".equals(i.get("severity"))).map(i -> (String) i.get("message")).limit(3).toList();
            throw ErpException.business("Periode " + p.key() + " belum bisa difinalkan: " + String.join(" ", messages));
        }
        jdbc.update("INSERT INTO consolidation_periods (period, status, snapshot, finalized_by_id, finalized_at, updated_at) VALUES (:p, 'Final', "
                + "CAST(:s AS jsonb), :u, " + NOW_UTC + ", " + NOW_UTC + ") ON CONFLICT (period) DO UPDATE SET status = 'Final', snapshot = EXCLUDED.snapshot, "
                + "finalized_by_id = EXCLUDED.finalized_by_id, finalized_at = EXCLUDED.finalized_at, updated_at = EXCLUDED.updated_at",
                map("p", p.key(), "s", ErpJson.stringify(out), "u", userId));
        return worksheet(p.key());
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ReopenInput(String reason) {
    }

    /** POST /consolidation/periods/:period/reopen — wajib alasan; snapshot dibuang, data periode bisa diubah lagi. */
    @ErpTx
    public Map<String, Object> reopen(String rawPeriod, JsonNode raw, String userId) {
        Period p = master.period(rawPeriod);
        ReopenInput in = bind(raw, ReopenInput.class);
        String reason = blankToNull(in.reason());
        if (reason == null) {
            throw ErpException.business("Alasan membuka kembali wajib diisi.");
        }
        if (reason.length() > 500) {
            throw ErpException.business("Alasan maksimal 500 karakter.");
        }
        if (!"Final".equals(master.status(p.key()))) {
            throw ErpException.business("Periode " + p.key() + " belum final.");
        }
        jdbc.update("UPDATE consolidation_periods SET status = 'Open', snapshot = NULL, reopen_reason = :r, reopened_by_id = :u, reopened_at = "
                + NOW_UTC + ", updated_at = " + NOW_UTC + " WHERE period = :p", map("p", p.key(), "r", reason, "u", userId));
        return worksheet(p.key());
    }
}
