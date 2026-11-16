package id.neravoxa.erp.manufacturing;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Helper SQL native modul BOM & Perintah Produksi. Tabelnya tidak punya entity JPA (dikelola lewat
 * {@code erpNamedJdbcTemplate} di transaksi {@code @ErpTx} yang sama); hanya {@code production_runs.production_order_id}
 * yang ikut di entity {@code ProductionRun}.
 */
final class MfgSql {

    private MfgSql() {
    }

    static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";
    static final BigDecimal EPS = new BigDecimal("0.0005");

    static final String DRAFT = "Draft";
    static final String RELEASED = "Released";
    static final String IN_PROGRESS = "InProgress";
    static final String COMPLETED = "Completed";
    static final String CANCELLED = "Cancelled";

    /** Baris hasil utama sebuah data produksi (bukan produk samping). */
    static final String MAIN_OUTPUT = "(ri.line_type = 'Output' AND ri.is_by_product = FALSE)";
    /** Baris produk samping. */
    static final String BY_PRODUCT = "(ri.line_type = 'ByProduct' OR (ri.line_type = 'Output' AND ri.is_by_product = TRUE))";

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

    /** Kuantitas tampil: 3 desimal, tanpa nol di belakang. */
    static BigDecimal qty(BigDecimal v) {
        BigDecimal q = Money.round(Money.nz(v), 3).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
    }

    static BigDecimal round3(BigDecimal v) {
        return Money.nz(v).setScale(3, RoundingMode.HALF_UP);
    }

    static LocalDate date(String raw, String label) {
        if (!has(raw)) {
            throw ErpException.business(label + " wajib diisi.");
        }
        String s = raw.trim();
        try {
            return LocalDate.parse(s.substring(0, Math.min(10, s.length())));
        } catch (DateTimeParseException e) {
            throw ErpException.business(label + ": format tanggal harus YYYY-MM-DD.");
        }
    }

    static LocalDate optionalDate(String raw, String label) {
        return has(raw) ? date(raw, label) : null;
    }

    static String text(LocalDate d) {
        return d == null ? null : d.toString();
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
