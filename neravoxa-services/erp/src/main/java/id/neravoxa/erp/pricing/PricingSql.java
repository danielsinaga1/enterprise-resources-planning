package id.neravoxa.erp.pricing;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Helper SQL native modul harga jual & batas kredit; tabelnya tanpa entity JPA ({@code erpNamedJdbcTemplate}). */
final class PricingSql {

    private PricingSql() {
    }

    static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";

    static String day(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD')";
    }

    static String iso(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"')";
    }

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

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
