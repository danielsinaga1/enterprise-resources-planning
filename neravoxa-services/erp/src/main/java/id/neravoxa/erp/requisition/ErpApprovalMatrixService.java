package id.neravoxa.erp.requisition;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.requisition.PrRequests.DelegationInput;
import id.neravoxa.erp.requisition.PrRequests.LevelInput;
import id.neravoxa.erp.requisition.PrRequests.LevelsInput;
import id.neravoxa.erp.requisition.PrRequests.MembersInput;
import id.neravoxa.erp.requisition.PrRequests.PositionInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static id.neravoxa.erp.requisition.PrSql.blankToNull;
import static id.neravoxa.erp.requisition.PrSql.day;
import static id.neravoxa.erp.requisition.PrSql.map;
import static id.neravoxa.erp.requisition.PrSql.num;

/**
 * Matriks otorisasi pembelian: jabatan (pemegangnya user ERP), level otorisasi berdasarkan batas nilai, dan pengganti
 * sementara.
 *
 * <pre>
 *   Level  : level n wajib bila total SPP ≥ batas nilai level itu; level wajib disetujui berurutan (1 → 2 → …).
 *            Contoh: L1 Kepala Bagian ≥ 0, L2 Manajer ≥ 10 jt, L3 Direktur ≥ 100 jt → SPP 30 jt butuh L1 lalu L2.
 *   Hak    : pemegang jabatan aktif, atau pengganti aktif dari pemegang jabatan pada hari itu. Pengaju tidak pernah
 *            boleh menyetujui SPP-nya sendiri.
 * </pre>
 */
@Service
public class ErpApprovalMatrixService {

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpApprovalMatrixService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ───────────────────────────── user & jabatan ─────────────────────────────

    /** User aktif untuk pemilih (id, nama, email). */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> users() {
        return jdbc.queryForList("SELECT id, full_name AS \"fullName\", email FROM users WHERE is_active = TRUE ORDER BY full_name", map());
    }

    /** GET /approval-matrix/positions — jabatan beserta pemegangnya. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> positions() {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT p.id, p.code, p.name, p.is_active AS \"isActive\", "
                + "(SELECT CAST(count(*) AS int) FROM pr_approval_levels l WHERE l.position_id = p.id) AS \"levelCount\" "
                + "FROM approval_positions p ORDER BY p.is_active DESC, p.name", map());
        Map<String, List<Map<String, Object>>> members = new LinkedHashMap<>();
        for (Map<String, Object> m : jdbc.queryForList("SELECT m.position_id, u.id AS \"userId\", u.full_name AS \"fullName\", "
                + "u.email, u.is_active AS \"isActive\" FROM approval_position_members m JOIN users u ON u.id = m.user_id "
                + "ORDER BY u.full_name", map())) {
            members.computeIfAbsent((String) m.remove("position_id"), k -> new ArrayList<>()).add(m);
        }
        rows.forEach(r -> r.put("members", members.getOrDefault((String) r.get("id"), List.of())));
        return rows;
    }

    private Map<String, Object> position(String id) {
        return positions().stream().filter(p -> id.equals(p.get("id"))).findFirst()
                .orElseThrow(() -> ErpException.notFound("Jabatan tidak ditemukan."));
    }

    @ErpTx
    public Map<String, Object> createPosition(PositionInput b) {
        assertUniqueCode(b.code().trim(), null);
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO approval_positions (id, code, name, is_active) VALUES (:id, :code, :name, :active)",
                map("id", id, "code", b.code().trim(), "name", b.name().trim(), "active", b.isActive() == null || b.isActive()));
        return position(id);
    }

    @ErpTx
    public Map<String, Object> updatePosition(String id, PositionInput b) {
        position(id);
        assertUniqueCode(b.code().trim(), id);
        boolean active = b.isActive() == null || b.isActive();
        if (!active) {
            Integer used = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM pr_approval_levels WHERE position_id = :id AND is_active = TRUE",
                    map("id", id), Integer.class);
            if (used != null && used > 0) {
                throw ErpException.business("Jabatan masih dipakai di matriks otorisasi. Ganti levelnya dulu.");
            }
        }
        jdbc.update("UPDATE approval_positions SET code = :code, name = :name, is_active = :active, updated_at = " + PrSql.NOW_UTC
                + " WHERE id = :id", map("id", id, "code", b.code().trim(), "name", b.name().trim(), "active", active));
        return position(id);
    }

    private void assertUniqueCode(String code, String selfId) {
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM approval_positions WHERE lower(code) = lower(:c) AND id <> :self",
                map("c", code, "self", selfId == null ? "" : selfId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Kode jabatan " + code + " sudah dipakai.");
        }
    }

    /** PUT /approval-matrix/positions/:id/members — ganti seluruh pemegang jabatan. */
    @ErpTx
    public Map<String, Object> setMembers(String id, MembersInput b) {
        position(id);
        List<String> userIds = new ArrayList<>(new LinkedHashSet<>(b.userIds()));
        if (!userIds.isEmpty()) {
            Integer found = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM users WHERE id IN (:ids) AND is_active = TRUE",
                    map("ids", userIds), Integer.class);
            if (found == null || found != userIds.size()) {
                throw ErpException.business("Sebagian user tidak ditemukan atau tidak aktif.");
            }
        }
        jdbc.update("DELETE FROM approval_position_members WHERE position_id = :id", map("id", id));
        for (String uid : userIds) {
            jdbc.update("INSERT INTO approval_position_members (position_id, user_id) VALUES (:p, :u)", map("p", id, "u", uid));
        }
        return position(id);
    }

    // ───────────────────────────── level ─────────────────────────────

    /** GET /approval-matrix/levels. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> levels() {
        return jdbc.queryForList("SELECT l.id, l.level_no AS \"levelNo\", l.position_id AS \"positionId\", p.code AS \"positionCode\", "
                + "p.name AS \"positionName\", l.min_amount AS \"minAmount\", l.is_active AS \"isActive\", "
                + "(SELECT CAST(count(*) AS int) FROM approval_position_members m JOIN users u ON u.id = m.user_id AND u.is_active = TRUE "
                + "WHERE m.position_id = l.position_id) AS \"memberCount\" FROM pr_approval_levels l "
                + "JOIN approval_positions p ON p.id = l.position_id ORDER BY l.level_no", map());
    }

    /**
     * PUT /approval-matrix/levels — ganti seluruh matriks. Nomor level unik; batas nilai tidak boleh turun saat level
     * naik. Hanya berlaku untuk pengajuan SPP berikutnya (langkah SPP yang sudah diajukan tidak berubah).
     */
    @ErpTx
    public List<Map<String, Object>> saveLevels(LevelsInput b) {
        List<LevelInput> levels = new ArrayList<>(b.levels());
        levels.sort(Comparator.comparing(LevelInput::levelNo));
        Set<Integer> seen = new HashSet<>();
        BigDecimal previous = null;
        for (LevelInput l : levels) {
            if (!seen.add(l.levelNo())) {
                throw ErpException.business("Level " + l.levelNo() + " tercantum lebih dari sekali.");
            }
            List<Boolean> active = jdbc.queryForList("SELECT is_active FROM approval_positions WHERE id = :id", map("id", l.positionId()), Boolean.class);
            if (active.isEmpty()) {
                throw ErpException.business("Jabatan level " + l.levelNo() + " tidak ditemukan.");
            }
            boolean levelActive = l.isActive() == null || l.isActive();
            if (levelActive && !Boolean.TRUE.equals(active.get(0))) {
                throw ErpException.business("Jabatan level " + l.levelNo() + " tidak aktif.");
            }
            BigDecimal min = Money.round2(Money.nz(l.minAmount()));
            if (levelActive) {
                if (previous != null && min.compareTo(previous) < 0) {
                    throw ErpException.business("Batas nilai level " + l.levelNo() + " tidak boleh lebih kecil dari level sebelumnya.");
                }
                previous = min;
            }
        }
        jdbc.update("DELETE FROM pr_approval_levels", map());
        for (LevelInput l : levels) {
            jdbc.update("INSERT INTO pr_approval_levels (id, level_no, position_id, min_amount, is_active) VALUES (:id, :no, :p, :min, :active)",
                    map("id", UUID.randomUUID().toString(), "no", l.levelNo(), "p", l.positionId(),
                            "min", Money.round2(Money.nz(l.minAmount())), "active", l.isActive() == null || l.isActive()));
        }
        return levels();
    }

    /** Level aktif yang wajib untuk total {@code amount}, berurutan. */
    record Level(int levelNo, String positionId, String positionName, BigDecimal minAmount) {
    }

    @ErpTx(readOnly = true)
    public List<Level> levelsFor(BigDecimal amount) {
        List<Level> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT l.level_no, l.position_id, p.name, l.min_amount FROM pr_approval_levels l "
                + "JOIN approval_positions p ON p.id = l.position_id WHERE l.is_active = TRUE AND l.min_amount <= :amt ORDER BY l.level_no",
                map("amt", Money.nz(amount)))) {
            out.add(new Level(((Number) r.get("level_no")).intValue(), (String) r.get("position_id"), (String) r.get("name"),
                    num(r.get("min_amount"))));
        }
        return out;
    }

    // ───────────────────────────── hak memutuskan ─────────────────────────────

    /** Hasil cek hak: {@code onBehalfOf} = user yang diwakili bila lewat pengganti, null bila pemegang jabatan langsung. */
    public record Eligibility(boolean eligible, String onBehalfOf) {
        static final Eligibility NO = new Eligibility(false, null);
    }

    @ErpTx(readOnly = true)
    public Eligibility eligibility(String userId, String positionId, LocalDate day) {
        Integer direct = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM approval_position_members m JOIN users u ON u.id = m.user_id "
                + "AND u.is_active = TRUE WHERE m.position_id = :p AND m.user_id = :u", map("p", positionId, "u", userId), Integer.class);
        if (direct != null && direct > 0) {
            return new Eligibility(true, null);
        }
        List<String> via = jdbc.queryForList("SELECT m.user_id FROM approval_position_members m JOIN users u ON u.id = m.user_id "
                + "AND u.is_active = TRUE JOIN approval_delegations d ON d.from_user_id = m.user_id WHERE m.position_id = :p "
                + "AND d.to_user_id = :u AND d.is_active = TRUE AND CAST(:day AS date) BETWEEN d.start_date AND d.end_date "
                + "ORDER BY d.created_at LIMIT 1", map("p", positionId, "u", userId, "day", day.toString()), String.class);
        return via.isEmpty() ? Eligibility.NO : new Eligibility(true, via.get(0));
    }

    /** User yang berhak memutuskan jabatan {@code positionId} hari ini (pemegang + penggantinya), tanpa {@code exclude}. */
    @ErpTx(readOnly = true)
    public List<String> eligibleUsers(String positionId, LocalDate day, String exclude) {
        return jdbc.queryForList("SELECT DISTINCT x.user_id FROM (SELECT m.user_id FROM approval_position_members m JOIN users u "
                + "ON u.id = m.user_id AND u.is_active = TRUE WHERE m.position_id = :p UNION SELECT d.to_user_id FROM approval_position_members m "
                + "JOIN users u ON u.id = m.user_id AND u.is_active = TRUE JOIN approval_delegations d ON d.from_user_id = m.user_id "
                + "JOIN users t ON t.id = d.to_user_id AND t.is_active = TRUE WHERE m.position_id = :p AND d.is_active = TRUE "
                + "AND CAST(:day AS date) BETWEEN d.start_date AND d.end_date) x WHERE x.user_id <> :ex",
                map("p", positionId, "day", day.toString(), "ex", exclude == null ? "" : exclude), String.class);
    }

    // ───────────────────────────── pengganti ─────────────────────────────

    private static final String DELEGATION_COLUMNS = "d.id, d.from_user_id AS \"fromUserId\", f.full_name AS \"fromUserName\", "
            + "d.to_user_id AS \"toUserId\", t.full_name AS \"toUserName\", " + day("d.start_date") + " AS \"startDate\", "
            + day("d.end_date") + " AS \"endDate\", d.reason, d.is_active AS \"isActive\" FROM approval_delegations d "
            + "JOIN users f ON f.id = d.from_user_id JOIN users t ON t.id = d.to_user_id";

    /** Pengganti yang diberikan atau diterima {@code userId}; semua bila {@code all}. */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> delegations(String userId, boolean all) {
        em.flush();
        if (all) {
            return jdbc.queryForList("SELECT " + DELEGATION_COLUMNS + " ORDER BY d.is_active DESC, d.end_date DESC LIMIT 300", map());
        }
        return jdbc.queryForList("SELECT " + DELEGATION_COLUMNS + " WHERE d.from_user_id = :u OR d.to_user_id = :u "
                + "ORDER BY d.is_active DESC, d.end_date DESC LIMIT 300", map("u", userId));
    }

    /** POST /pr-approvals/delegations — pengguna biasa hanya untuk dirinya; admin pengaturan untuk siapa saja. */
    @ErpTx
    public Map<String, Object> createDelegation(DelegationInput b, String actorId, boolean admin) {
        String from = PrSql.has(b.fromUserId()) ? b.fromUserId() : actorId;
        if (!from.equals(actorId) && !admin) {
            throw ErpException.forbidden("Hanya admin yang boleh mengatur pengganti untuk user lain.");
        }
        if (from.equals(b.toUserId())) {
            throw ErpException.business("Pengganti tidak boleh diri sendiri.");
        }
        LocalDate start = PrSql.date(b.startDate(), "Tanggal mulai");
        LocalDate end = PrSql.date(b.endDate(), "Tanggal selesai");
        if (end.isBefore(start)) {
            throw ErpException.business("Tanggal selesai tidak boleh sebelum tanggal mulai.");
        }
        if (end.isBefore(ErpDates.businessToday())) {
            throw ErpException.business("Masa pengganti sudah lewat.");
        }
        Integer found = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM users WHERE id IN (:a, :b) AND is_active = TRUE",
                map("a", from, "b", b.toUserId()), Integer.class);
        if (found == null || found != 2) {
            throw ErpException.business("User atau pengganti tidak ditemukan / tidak aktif.");
        }
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO approval_delegations (id, from_user_id, to_user_id, start_date, end_date, reason, is_active, created_by_id) "
                + "VALUES (:id, :f, :t, CAST(:s AS date), CAST(:e AS date), :r, TRUE, :uid)",
                map("id", id, "f", from, "t", b.toUserId(), "s", start.toString(), "e", end.toString(), "r", blankToNull(b.reason()), "uid", actorId));
        return jdbc.queryForMap("SELECT " + DELEGATION_COLUMNS + " WHERE d.id = :id", map("id", id));
    }

    /** POST /pr-approvals/delegations/:id/cancel. */
    @ErpTx
    public Map<String, Object> cancelDelegation(String id, String actorId, boolean admin) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT from_user_id, created_by_id FROM approval_delegations WHERE id = :id",
                map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Pengganti tidak ditemukan.");
        }
        if (!admin && !actorId.equals(rows.get(0).get("from_user_id")) && !actorId.equals(rows.get(0).get("created_by_id"))) {
            throw ErpException.forbidden("Hanya pemberi kuasa atau admin yang boleh mencabut pengganti.");
        }
        jdbc.update("UPDATE approval_delegations SET is_active = FALSE WHERE id = :id", map("id", id));
        return jdbc.queryForMap("SELECT " + DELEGATION_COLUMNS + " WHERE d.id = :id", map("id", id));
    }
}
