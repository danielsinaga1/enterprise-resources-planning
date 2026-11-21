package id.neravoxa.erp.pricing;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.pricing.PricingRequests.SettingsInput;
import id.neravoxa.erp.pricing.PricingRequests.TermsInput;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import static id.neravoxa.erp.pricing.PricingSql.iso;
import static id.neravoxa.erp.pricing.PricingSql.map;
import static id.neravoxa.erp.pricing.PricingSql.money;

/**
 * Batas kredit pelanggan.
 *
 * <pre>
 *   Pemakaian : piutang pelanggan (parties.outstanding_amount) + nilai Sales Order aktif yang belum ditagih
 *               (bila pengaturan includeOpenOrders aktif).
 *   Batas     : party_sales_terms.credit_limit; kosong = tanpa batas.
 *   Pemeriksaan (saat Sales Order di-submit): pemakaian + nilai SO dibanding batas.
 *                 Off   → tidak diperiksa.
 *                 Warn  → SO tetap tersimpan; halaman menampilkan peringatan.
 *                 Block → ditolak (kode CREDIT_LIMIT), kecuali pemegang kapabilitas sales.credit_manage menyetujui
 *                         pelampauan secara eksplisit — dicatat di sales_orders.credit_override_*.
 *   Penahanan : is_on_hold menolak submit Sales Order dan Surat Jalan apa pun mode-nya, sampai penahanan dilepas.
 * </pre>
 * Surat Jalan tanpa Sales Order tidak diperiksa terhadap batas (dokumennya tidak bernilai rupiah); hanya penahanan.
 */
@Service
public class ErpCreditService {

    public static final String MANAGE_CAP = "sales.credit_manage";
    public static final String LIMIT_CODE = "CREDIT_LIMIT";
    public static final String HOLD_CODE = "CREDIT_HOLD";

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpCreditService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ───────────────────────────── pengaturan ─────────────────────────────

    record Settings(String mode, boolean includeOpenOrders) {
    }

    Settings settingsRef() {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT mode, include_open_orders FROM sales_credit_settings WHERE id = 'default'", map());
        if (rows.isEmpty()) {
            return new Settings("Off", true);
        }
        return new Settings((String) rows.get(0).get("mode"), Boolean.TRUE.equals(rows.get(0).get("include_open_orders")));
    }

    /** GET /sales-pricing/settings. */
    @ErpTx(readOnly = true)
    public Map<String, Object> settings() {
        Settings s = settingsRef();
        return map("mode", s.mode(), "includeOpenOrders", s.includeOpenOrders(),
                "customersWithLimit", jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM party_sales_terms WHERE credit_limit IS NOT NULL", map(), Integer.class),
                "customersOnHold", jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM party_sales_terms WHERE is_on_hold = TRUE", map(), Integer.class));
    }

    /** PUT /sales-pricing/settings. */
    @ErpTx
    public Map<String, Object> updateSettings(SettingsInput b, String userId) {
        jdbc.update("UPDATE sales_credit_settings SET mode = :mode, include_open_orders = :open, updated_by_id = :uid, updated_at = " + PricingSql.NOW_UTC
                + " WHERE id = 'default'", map("mode", b.mode(), "open", b.includeOpenOrders() == null || b.includeOpenOrders(), "uid", userId));
        return settings();
    }

    // ───────────────────────────── status kredit ─────────────────────────────

    private static final String FROM = " FROM parties p LEFT JOIN party_sales_terms t ON t.party_id = p.id LEFT JOIN price_lists pl ON pl.id = t.price_list_id "
            + "LEFT JOIN sales_customer_groups cg ON cg.id = t.customer_group_id LEFT JOIN sales_people sp ON sp.id = t.salesperson_id";

    private static final String COLUMNS = "p.id AS \"partyId\", p.name AS \"partyName\", p.is_active AS \"isActive\", p.outstanding_amount, "
            + "t.credit_limit, COALESCE(t.is_on_hold, FALSE) AS on_hold, t.hold_reason, t.price_list_id, pl.code AS pl_code, pl.name AS pl_name, "
            + iso("t.updated_at") + " AS terms_updated_at, sales_open_order_value(p.id) AS open_orders, t.customer_group_id, cg.code AS cg_code, "
            + "cg.name AS cg_name, t.salesperson_id, sp.code AS sp_code, sp.name AS sp_name";

    private static Map<String, Object> shape(Map<String, Object> r, Settings s) {
        BigDecimal ar = money(r.get("outstanding_amount"));
        BigDecimal open = s.includeOpenOrders() ? money(r.get("open_orders")) : BigDecimal.ZERO.setScale(2);
        BigDecimal exposure = ar.add(open);
        BigDecimal limit = r.get("credit_limit") == null ? null : money(r.get("credit_limit"));
        Map<String, Object> out = map("partyId", r.get("partyId"), "partyName", r.get("partyName"), "isActive", r.get("isActive"),
                "creditLimit", limit, "arOutstanding", ar, "openOrders", open, "exposure", exposure,
                "available", limit == null ? null : limit.subtract(exposure),
                "usagePct", limit == null || limit.signum() == 0 ? null : exposure.multiply(BigDecimal.valueOf(100)).divide(limit, 1, RoundingMode.HALF_UP),
                "isOverLimit", limit != null && exposure.compareTo(limit) > 0,
                "isOnHold", Boolean.TRUE.equals(r.get("on_hold")), "holdReason", r.get("hold_reason"),
                "priceListId", r.get("price_list_id"), "priceListCode", r.get("pl_code"), "priceListName", r.get("pl_name"),
                "customerGroupId", r.get("customer_group_id"), "customerGroupCode", r.get("cg_code"), "customerGroupName", r.get("cg_name"),
                "salespersonId", r.get("salesperson_id"), "salespersonCode", r.get("sp_code"), "salespersonName", r.get("sp_name"),
                "updatedAt", r.get("terms_updated_at"), "mode", s.mode());
        return out;
    }

    /** GET /sales-pricing/customers (?search, filter=limited|hold|over, customerGroupId, salespersonId). */
    @ErpTx(readOnly = true)
    public Map<String, Object> customers(Map<String, String> query) {
        em.flush();
        Settings s = settingsRef();
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE p.party_type IN ('Customer', 'Both')");
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND p.name ILIKE :like");
            p.put("like", "%" + search + "%");
        }
        for (String[] f : new String[][]{{"customerGroupId", "t.customer_group_id"}, {"salespersonId", "t.salesperson_id"}}) {
            String v = ListQuery.str(query, f[0]);
            if (v != null) {
                where.append(" AND ").append(f[1]).append(" = :").append(f[0]);
                p.put(f[0], v);
            }
        }
        String filter = ListQuery.str(query, "filter");
        if ("limited".equals(filter)) {
            where.append(" AND t.credit_limit IS NOT NULL");
        } else if ("hold".equals(filter)) {
            where.append(" AND t.is_on_hold = TRUE");
        } else if ("over".equals(filter)) {
            where.append(" AND t.credit_limit IS NOT NULL AND p.outstanding_amount").append(s.includeOpenOrders() ? " + sales_open_order_value(p.id)" : "")
                    .append(" > t.credit_limit");
        } else {
            where.append(" AND p.is_active = TRUE");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + where + " ORDER BY p.name LIMIT :limit OFFSET :offset", p);
        return ListQuery.result(rows.stream().map(r -> shape(r, s)).toList(), total == null ? 0 : total, paging);
    }

    /** GET /sales-pricing/customers/:partyId — status kredit & daftar harga satu pelanggan. */
    @ErpTx(readOnly = true)
    public Map<String, Object> customer(String partyId) {
        em.flush();
        return status(partyId, settingsRef());
    }

    private Map<String, Object> status(String partyId, Settings s) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLUMNS + FROM + " WHERE p.id = :id", map("id", partyId));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Pelanggan tidak ditemukan.");
        }
        return shape(rows.get(0), s);
    }

    /**
     * PUT /sales-pricing/customers/:partyId — hanya field yang dikirim yang berubah. Mengubah batas kredit atau
     * penahanan butuh kapabilitas {@link #MANAGE_CAP}; memilih daftar harga cukup izin tulis modulnya.
     */
    @ErpTx
    public Map<String, Object> updateTerms(String partyId, TermsInput b, boolean canManageCredit, String userId) {
        List<Map<String, Object>> party = jdbc.queryForList("SELECT party_type FROM parties WHERE id = :id", map("id", partyId));
        if (party.isEmpty()) {
            throw ErpException.notFound("Pelanggan tidak ditemukan.");
        }
        if ("Supplier".equals(party.get(0).get("party_type"))) {
            throw ErpException.business("Syarat penjualan hanya untuk pelanggan.");
        }
        List<Map<String, Object>> cur = jdbc.queryForList("SELECT credit_limit, is_on_hold, hold_reason, price_list_id, customer_group_id, salesperson_id "
                + "FROM party_sales_terms WHERE party_id = :id", map("id", partyId));
        BigDecimal limit = cur.isEmpty() || cur.get(0).get("credit_limit") == null ? null : money(cur.get(0).get("credit_limit"));
        boolean hold = !cur.isEmpty() && Boolean.TRUE.equals(cur.get(0).get("is_on_hold"));
        String reason = cur.isEmpty() ? null : (String) cur.get(0).get("hold_reason");
        String priceList = cur.isEmpty() ? null : (String) cur.get(0).get("price_list_id");
        String group = cur.isEmpty() ? null : (String) cur.get(0).get("customer_group_id");
        String salesperson = cur.isEmpty() ? null : (String) cur.get(0).get("salesperson_id");

        BigDecimal newLimit = b.creditLimitPresent() ? (b.creditLimit() == null ? null : money(b.creditLimit())) : limit;
        boolean newHold = b.isOnHold() == null ? hold : b.isOnHold();
        String newReason = newHold ? (b.holdReasonPresent() ? b.holdReason() : reason) : null;
        String newPriceList = b.priceListPresent() ? b.priceListId() : priceList;
        String newGroup = b.customerGroupPresent() ? b.customerGroupId() : group;
        String newSalesperson = b.salespersonPresent() ? b.salespersonId() : salesperson;

        boolean creditChanged = !same(limit, newLimit) || hold != newHold || !Objects.equals(reason, newReason);
        if (creditChanged && !canManageCredit) {
            throw ErpException.forbidden("Mengubah batas kredit atau penahanan kredit butuh kapabilitas pengelolaan kredit pelanggan.");
        }
        if (newHold && !hold && !PricingSql.has(newReason)) {
            throw ErpException.business("Alasan penahanan kredit wajib diisi.");
        }
        if (newPriceList != null && !newPriceList.equals(priceList)) {
            Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM price_lists WHERE id = :id", map("id", newPriceList), Integer.class);
            if (n == null || n == 0) {
                throw ErpException.business("Daftar harga tidak ditemukan.");
            }
        }
        if (newGroup != null && !newGroup.equals(group)) {
            Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM sales_customer_groups WHERE id = :id", map("id", newGroup), Integer.class);
            if (n == null || n == 0) {
                throw ErpException.business("Grup pelanggan tidak ditemukan.");
            }
        }
        if (newSalesperson != null && !newSalesperson.equals(salesperson)) {
            List<Boolean> active = jdbc.queryForList("SELECT is_active FROM sales_people WHERE id = :id", map("id", newSalesperson), Boolean.class);
            if (active.isEmpty()) {
                throw ErpException.business("Sales tidak ditemukan.");
            }
            if (!Boolean.TRUE.equals(active.get(0))) {
                throw ErpException.business("Sales nonaktif; pilih sales yang aktif.");
            }
        }
        jdbc.update("INSERT INTO party_sales_terms (party_id, credit_limit, is_on_hold, hold_reason, price_list_id, customer_group_id, salesperson_id, "
                + "updated_by_id, updated_at) VALUES (:id, :limit, :hold, :reason, :pl, :cg, :sp, :uid, " + PricingSql.NOW_UTC + ") ON CONFLICT (party_id) "
                + "DO UPDATE SET credit_limit = EXCLUDED.credit_limit, is_on_hold = EXCLUDED.is_on_hold, hold_reason = EXCLUDED.hold_reason, "
                + "price_list_id = EXCLUDED.price_list_id, customer_group_id = EXCLUDED.customer_group_id, salesperson_id = EXCLUDED.salesperson_id, "
                + "updated_by_id = EXCLUDED.updated_by_id, updated_at = EXCLUDED.updated_at",
                map("id", partyId, "limit", newLimit, "hold", newHold, "reason", newReason, "pl", newPriceList, "cg", newGroup, "sp", newSalesperson,
                        "uid", userId));
        return status(partyId, settingsRef());
    }

    private static boolean same(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    // ───────────────────────────── gerbang dokumen ─────────────────────────────

    private static String rupiah(BigDecimal v) {
        DecimalFormatSymbols sym = new DecimalFormatSymbols(Locale.ROOT);
        sym.setGroupingSeparator('.');
        return "Rp " + new DecimalFormat("#,##0", sym).format(v.setScale(0, RoundingMode.HALF_UP));
    }

    /** Menolak dokumen penjualan baru (SO / Surat Jalan) selama kredit pelanggan ditahan. */
    public void assertNotOnHold(String partyId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT p.name, t.hold_reason FROM party_sales_terms t JOIN parties p ON p.id = t.party_id "
                + "WHERE t.party_id = :id AND t.is_on_hold = TRUE", map("id", partyId));
        if (!rows.isEmpty()) {
            String reason = (String) rows.get(0).get("hold_reason");
            throw ErpException.business("Kredit pelanggan " + rows.get(0).get("name") + " sedang ditahan" + (PricingSql.has(reason) ? ": " + reason : "")
                    + ". Lepas penahanannya di menu Harga, Diskon & Kredit dulu.", HOLD_CODE);
        }
    }

    /**
     * Hasil pemeriksaan kredit Sales Order.
     *
     * @param overridden SO melampaui batas dan lolos karena pelampauan disetujui (pemanggil mencatatnya)
     * @param warning    kalimat pelampauan untuk ditampilkan (mode Warn, atau pelampauan yang disetujui); null bila aman
     */
    public record OrderCheck(boolean overridden, String warning) {
        static final OrderCheck OK = new OrderCheck(false, null);
    }

    /**
     * Pemeriksaan batas kredit saat Sales Order di-submit (SO masih Draft, jadi belum terhitung di pemakaian).
     * Baris pelanggan dikunci selama transaksi agar dua SO yang di-submit bersamaan tidak sama-sama lolos.
     *
     * @param override    pengguna menyetujui pelampauan batas secara eksplisit
     * @param canOverride pengguna memegang kapabilitas {@link #MANAGE_CAP}
     */
    public OrderCheck checkOrder(String partyId, BigDecimal orderValue, boolean override, boolean canOverride) {
        assertNotOnHold(partyId);
        Settings s = settingsRef();
        if ("Off".equals(s.mode())) {
            return OrderCheck.OK;
        }
        em.flush();
        jdbc.queryForList("SELECT id FROM parties WHERE id = :id FOR UPDATE", map("id", partyId));
        Map<String, Object> st = status(partyId, s);
        BigDecimal limit = (BigDecimal) st.get("creditLimit");
        if (limit == null) {
            return OrderCheck.OK;
        }
        BigDecimal exposure = (BigDecimal) st.get("exposure");
        BigDecimal projected = exposure.add(money(orderValue));
        if (projected.compareTo(limit) <= 0) {
            return OrderCheck.OK;
        }
        String detail = "pemakaian " + rupiah(exposure) + " + pesanan " + rupiah(money(orderValue)) + " = " + rupiah(projected) + ", batas "
                + rupiah(limit) + " (lebih " + rupiah(projected.subtract(limit)) + ")";
        if ("Warn".equals(s.mode())) {
            return new OrderCheck(false, "Sales Order ini melampaui batas kredit " + st.get("partyName") + ": " + detail + ".");
        }
        if (override && canOverride) {
            return new OrderCheck(true, "Pelampauan batas kredit " + st.get("partyName") + " disetujui: " + detail + ".");
        }
        throw ErpException.business("Sales Order ini melampaui batas kredit " + st.get("partyName") + ": " + detail + "."
                + (canOverride ? " Anda dapat menyetujui pelampauan ini." : " Minta pengelola kredit menaikkan batas atau menyetujui pelampauan."), LIMIT_CODE);
    }

    /** Catat siapa yang menyetujui SO di atas batas kredit. */
    public void recordOverride(String salesOrderId, String userId) {
        em.flush();
        jdbc.update("UPDATE sales_orders SET credit_override_by_id = :uid, credit_override_at = " + PricingSql.NOW_UTC + " WHERE id = :id",
                map("uid", userId, "id", salesOrderId));
    }
}
