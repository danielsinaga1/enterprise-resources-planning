package id.neravoxa.erp.consolidation;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Helper SQL native modul Konsolidasi (tabel tanpa entity JPA, {@code erpNamedJdbcTemplate} di transaksi {@code @ErpTx}). */
final class ConsolidationSql {

    static final String BASE = "IDR";
    static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";
    private static final Pattern PERIOD = Pattern.compile("^\\d{4}-(0[1-9]|1[0-2])$");

    private ConsolidationSql() {
    }

    /**
     * Periode bulanan konsolidasi. {@code endInstant} = akhir hari terakhir bulan (zona bisnis); {@code fyStartInstant} = awal
     * hari pertama tahun buku yang memuat akhir periode (zona bisnis).
     */
    record Period(String key, LocalDate start, LocalDate end, LocalDate fyStart) {
        Instant endInstant() {
            return end.atTime(LocalTime.of(23, 59, 59, 999_000_000)).toInstant(ErpDates.businessOffset());
        }

        Instant fyStartInstant() {
            return fyStart.atStartOfDay(ErpDates.businessOffset()).toInstant();
        }

        /** Tengah malam UTC tanggal 1 — dipakai untuk nomor dokumen KON-YYYYMM-NNNN. */
        Instant numberingDate() {
            return ErpDates.utcStartOfDay(start);
        }
    }

    static YearMonth yearMonth(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (!PERIOD.matcher(s).matches()) {
            throw ErpException.business("Periode wajib berformat YYYY-MM.");
        }
        return YearMonth.parse(s);
    }

    static String utc(String param) {
        return "(CAST(:" + param + " AS timestamptz) AT TIME ZONE 'UTC')";
    }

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
        return num(v).setScale(2, RoundingMode.HALF_UP);
    }

    static BigDecimal moneyOrNull(Object v) {
        return v == null ? null : money(v);
    }

    /** Kurs/persentase tampil: hingga 6 desimal tanpa nol di belakang. */
    static BigDecimal plain(Object v) {
        if (v == null) {
            return null;
        }
        BigDecimal r = Money.of(v).setScale(6, RoundingMode.HALF_UP).stripTrailingZeros();
        return r.scale() < 0 ? r.setScale(0) : r;
    }

    static String trimCode(Object v) {
        return v == null ? null : v.toString().trim();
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

    static <T> T bind(JsonNode raw, Class<T> type) {
        if (raw == null || raw.isNull() || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        try {
            return ErpJson.convert(raw, type);
        } catch (IllegalArgumentException e) {
            throw ErpException.business("Format data tidak valid: periksa angka dan tanggal.");
        }
    }
}
