package id.neravoxa.erp.incentive;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Helper SQL native modul rebate & komisi penjualan ({@code erpNamedJdbcTemplate}; tabel tanpa entity JPA). */
final class IncentiveSql {

    private IncentiveSql() {
    }

    static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";
    static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** Ekspresi SQL: parameter ISO-8601 → timestamp UTC tanpa zona. */
    static String utc(String param) {
        return "(CAST(:" + param + " AS timestamptz) AT TIME ZONE 'UTC')";
    }

    static String day(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD')";
    }

    static String iso(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"')";
    }

    /**
     * Faktor potongan header invoice {@code si}: 1 − potongan / subtotal baris (DPP setelah diskon baris & potongan).
     * Dipakai sebagai {@code CROSS JOIN LATERAL (...) f}.
     */
    static final String FACTOR = "(SELECT CASE WHEN x.sub > 0 THEN 1 - LEAST(si.potongan, x.sub) / x.sub ELSE 1 END AS factor "
            + "FROM (SELECT COALESCE(SUM(z.amount), 0) AS sub FROM sales_invoice_items z WHERE z.sales_invoice_id = si.id) x)";

    static boolean has(String s) {
        return s != null && !s.isBlank();
    }

    static String blankToNull(String s) {
        return has(s) ? s.trim() : null;
    }

    static BigDecimal num(Object v) {
        return v == null ? BigDecimal.ZERO : Money.of(v);
    }

    static BigDecimal money(Object v) {
        return Money.round2(num(v));
    }

    static BigDecimal qty(Object v) {
        BigDecimal q = Money.round(num(v), 3).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
    }

    static BigDecimal pct(BigDecimal base, BigDecimal ratePct) {
        return base.multiply(ratePct).divide(HUNDRED, 2, RoundingMode.HALF_UP);
    }

    static LocalDate date(String raw, String label) {
        LocalDate d = optionalDate(raw, label);
        if (d == null) {
            throw ErpException.business(label + " wajib diisi.");
        }
        return d;
    }

    static LocalDate optionalDate(String raw, String label) {
        if (!has(raw)) {
            return null;
        }
        String s = raw.trim();
        try {
            return LocalDate.parse(s.substring(0, Math.min(10, s.length())));
        } catch (DateTimeParseException e) {
            throw ErpException.business(label + ": format tanggal harus YYYY-MM-DD.");
        }
    }

    /** Rentang setengah terbuka [awal hari from, awal hari setelah to) zona bisnis → string ISO untuk {@link #utc}. */
    static String[] range(LocalDate from, LocalDate to) {
        Instant[] r = ErpDates.localDayRange(from == null ? null : from.toString(), to == null ? null : to.toString());
        return new String[]{r[0] == null ? null : r[0].toString(), r[1] == null ? null : r[1].toString()};
    }

    /** Tanggal dokumen (instant tengah malam UTC) → tanggal kalender. */
    static Instant docInstant(LocalDate d) {
        return ErpDates.toInstant(d.toString());
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
