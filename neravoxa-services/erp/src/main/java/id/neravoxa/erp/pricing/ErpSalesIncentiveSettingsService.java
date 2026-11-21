package id.neravoxa.erp.pricing;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import static id.neravoxa.erp.pricing.PricingSql.blankToNull;
import static id.neravoxa.erp.pricing.PricingSql.iso;
import static id.neravoxa.erp.pricing.PricingSql.map;

/**
 * Pengaturan diskon, rebate & komisi penjualan (satu baris {@code sales_incentive_settings.id = 'default'}).
 *
 * <pre>
 *   discountMode    : Cascade (bertingkat) | Additive (dijumlah) — gabungan diskon daftar harga + aturan diskon.
 *   commissionBasis : Invoiced (invoice terbit) | Paid (invoice sudah lunas saat komisi dihitung).
 *   Akun            : rebate (pendapatan/beban), beban komisi (beban), utang komisi (kewajiban).
 * </pre>
 * Mengubah cara gabung diskon cukup izin tulis modul Sales Order; dasar komisi & akun butuh kapabilitas
 * {@link #POST_CAP}.
 */
@Service
public class ErpSalesIncentiveSettingsService {

    public static final String POST_CAP = "sales.incentive_post";

    private final NamedParameterJdbcTemplate jdbc;

    public ErpSalesIncentiveSettingsService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Settings(String discountMode, String commissionBasis, String rebateAccountId, String commissionExpenseAccountId,
                           String commissionPayableAccountId) {
    }

    /** Pengaturan saat ini (bawaan bila baris belum ada). */
    public Settings current() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT discount_mode, commission_basis, rebate_account_id, commission_expense_account_id, "
                + "commission_payable_account_id FROM sales_incentive_settings WHERE id = 'default'", map());
        if (rows.isEmpty()) {
            return new Settings("Cascade", "Invoiced", null, null, null);
        }
        Map<String, Object> r = rows.get(0);
        return new Settings((String) r.get("discount_mode"), (String) r.get("commission_basis"), (String) r.get("rebate_account_id"),
                (String) r.get("commission_expense_account_id"), (String) r.get("commission_payable_account_id"));
    }

    /** GET /sales-pricing/incentive-settings. */
    @ErpTx(readOnly = true)
    public Map<String, Object> get() {
        Settings s = current();
        Map<String, Object> out = map("discountMode", s.discountMode(), "commissionBasis", s.commissionBasis());
        account(out, "rebateAccount", s.rebateAccountId());
        account(out, "commissionExpenseAccount", s.commissionExpenseAccountId());
        account(out, "commissionPayableAccount", s.commissionPayableAccountId());
        List<String> at = jdbc.queryForList("SELECT " + iso("updated_at") + " FROM sales_incentive_settings WHERE id = 'default'", map(), String.class);
        out.put("updatedAt", at.isEmpty() ? null : at.get(0));
        return out;
    }

    private void account(Map<String, Object> out, String key, String id) {
        out.put(key + "Id", id);
        List<Map<String, Object>> a = id == null ? List.of()
                : jdbc.queryForList("SELECT account_number, name FROM accounts WHERE id = :id", map("id", id));
        out.put(key + "Number", a.isEmpty() ? null : a.get(0).get("account_number"));
        out.put(key + "Name", a.isEmpty() ? null : a.get(0).get("name"));
    }

    /** PUT /sales-pricing/incentive-settings — hanya field yang dikirim yang berubah. */
    @ErpTx
    public Map<String, Object> update(JsonNode raw, boolean canPost, String userId) {
        if (raw == null || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        Settings cur = current();
        String mode = raw.has("discountMode") ? blankToNull(raw.path("discountMode").asText(null)) : cur.discountMode();
        String basis = raw.has("commissionBasis") ? blankToNull(raw.path("commissionBasis").asText(null)) : cur.commissionBasis();
        String rebate = raw.has("rebateAccountId") ? blankToNull(raw.path("rebateAccountId").asText(null)) : cur.rebateAccountId();
        String expense = raw.has("commissionExpenseAccountId") ? blankToNull(raw.path("commissionExpenseAccountId").asText(null))
                : cur.commissionExpenseAccountId();
        String payable = raw.has("commissionPayableAccountId") ? blankToNull(raw.path("commissionPayableAccountId").asText(null))
                : cur.commissionPayableAccountId();
        if (!List.of("Cascade", "Additive").contains(mode)) {
            throw ErpException.business("Cara gabung diskon harus bertingkat atau dijumlah.");
        }
        if (!List.of("Invoiced", "Paid").contains(basis)) {
            throw ErpException.business("Dasar komisi harus invoice terbit atau invoice lunas.");
        }
        boolean postingChanged = !Objects.equals(basis, cur.commissionBasis()) || !Objects.equals(rebate, cur.rebateAccountId())
                || !Objects.equals(expense, cur.commissionExpenseAccountId()) || !Objects.equals(payable, cur.commissionPayableAccountId());
        if (postingChanged && !canPost) {
            throw ErpException.forbidden("Mengubah dasar komisi dan akun rebate/komisi butuh kapabilitas posting rebate & komisi.");
        }
        checkAccount(rebate, List.of("REVENUE", "EXPENSE"), "Akun rebate harus akun pendapatan (pengurang penjualan) atau beban.");
        checkAccount(expense, List.of("EXPENSE"), "Akun beban komisi harus akun beban.");
        checkAccount(payable, List.of("LIABILITY"), "Akun utang komisi harus akun kewajiban.");
        jdbc.update("INSERT INTO sales_incentive_settings (id, discount_mode, commission_basis, rebate_account_id, commission_expense_account_id, "
                + "commission_payable_account_id, updated_by_id, updated_at) VALUES ('default', :mode, :basis, :rebate, :expense, :payable, :uid, "
                + PricingSql.NOW_UTC + ") ON CONFLICT (id) DO UPDATE SET discount_mode = EXCLUDED.discount_mode, commission_basis = EXCLUDED.commission_basis, "
                + "rebate_account_id = EXCLUDED.rebate_account_id, commission_expense_account_id = EXCLUDED.commission_expense_account_id, "
                + "commission_payable_account_id = EXCLUDED.commission_payable_account_id, updated_by_id = EXCLUDED.updated_by_id, "
                + "updated_at = EXCLUDED.updated_at", map("mode", mode, "basis", basis, "rebate", rebate, "expense", expense, "payable", payable, "uid", userId));
        return get();
    }

    /** Akun posting: ada, bukan akun grup, aktif, dan jenisnya sesuai. */
    public void checkAccount(String id, List<String> rootTypes, String message) {
        if (id == null) {
            return;
        }
        List<Map<String, Object>> a = jdbc.queryForList("SELECT root_type, is_group, is_active FROM accounts WHERE id = :id", map("id", id));
        if (a.isEmpty()) {
            throw ErpException.business("Akun tidak ditemukan.");
        }
        if (Boolean.TRUE.equals(a.get(0).get("is_group"))) {
            throw ErpException.business("Akun grup tidak bisa dipakai untuk posting; pilih akun detail.");
        }
        if (!Boolean.TRUE.equals(a.get(0).get("is_active"))) {
            throw ErpException.business("Akun nonaktif tidak bisa dipakai untuk posting.");
        }
        if (!rootTypes.contains(String.valueOf(a.get(0).get("root_type")))) {
            throw ErpException.business(message);
        }
    }
}
