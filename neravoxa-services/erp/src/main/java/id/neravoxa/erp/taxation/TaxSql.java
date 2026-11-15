package id.neravoxa.erp.taxation;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Helper SQL native modul Pajak. Tabel modul ini tidak punya entity JPA (dikelola lewat
 * {@code erpNamedJdbcTemplate} di transaksi {@code @ErpTx} yang sama).
 *
 * <p>Tanggal dokumen pajak disimpan sebagai {@code DATE} (ditulis lewat {@code CAST(:x AS date)}, dibaca
 * dengan {@code to_char(..., 'YYYY-MM-DD')}); masa pajak sebagai teks {@code YYYY-MM}.
 */
final class TaxSql {

    private TaxSql() {
    }

    static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";
    static final String DATE_FORMAT = "Format tanggal harus YYYY-MM-DD.";

    private static final Pattern PERIOD = Pattern.compile("^\\d{4}-(0[1-9]|1[0-2])$");

    /** Ekspresi SQL: kolom DATE → {@code YYYY-MM-DD}. */
    static String day(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD')";
    }

    /** Ekspresi SQL: kolom timestamp → string ISO {@code 2026-10-19T00:00:00.000Z}. */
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

    /** Hanya digit (NPWP/NIK/NITKU ditulis pengguna dengan titik/strip). Null bila kosong. */
    static String digits(String s) {
        if (s == null) {
            return null;
        }
        String d = s.replaceAll("[^0-9]", "");
        return d.isEmpty() ? null : d;
    }

    /** NPWP 16 digit: NPWP lama 15 digit diberi awalan 0. Null bila bukan 15/16 digit. */
    static String npwp16(String raw) {
        String d = digits(raw);
        if (d == null) {
            return null;
        }
        if (d.length() == 15) {
            return "0" + d;
        }
        return d.length() == 16 ? d : null;
    }

    /** NITKU 22 digit; kosong = NPWP 16 digit + 000000 (kantor pusat). */
    static String nitku(String raw, String npwp16) {
        String d = digits(raw);
        if (d != null && d.length() == 22) {
            return d;
        }
        return npwp16 == null ? null : npwp16 + "000000";
    }

    static LocalDate date(String raw, String label) {
        if (!has(raw)) {
            throw ErpException.business(label + " wajib diisi.");
        }
        try {
            return LocalDate.parse(raw.trim().substring(0, Math.min(10, raw.trim().length())));
        } catch (DateTimeParseException e) {
            throw ErpException.business(label + ": " + DATE_FORMAT);
        }
    }

    static String period(String raw) {
        if (!has(raw) || !PERIOD.matcher(raw.trim()).matches()) {
            throw ErpException.business("Masa pajak harus berformat YYYY-MM.");
        }
        return raw.trim();
    }

    static String periodOf(LocalDate d) {
        return YearMonth.from(d).toString();
    }

    static YearMonth yearMonth(String period) {
        return YearMonth.parse(period(period));
    }

    static String periodLabel(String period) {
        String[] names = {"Januari", "Februari", "Maret", "April", "Mei", "Juni", "Juli", "Agustus", "September",
                "Oktober", "November", "Desember"};
        YearMonth ym = YearMonth.parse(period);
        return names[ym.getMonthValue() - 1] + " " + ym.getYear();
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    /** Angka XML Coretax: maksimal 2 desimal, tanpa nol ekor, tanpa notasi ilmiah. */
    static String xmlNum(BigDecimal v) {
        BigDecimal r = Money.round2(Money.nz(v)).stripTrailingZeros();
        return r.scale() < 0 ? r.setScale(0).toPlainString() : r.toPlainString();
    }

    static String xmlQty(BigDecimal v) {
        BigDecimal r = Money.round(Money.nz(v), 2).stripTrailingZeros();
        return r.scale() < 0 ? r.setScale(0).toPlainString() : r.toPlainString();
    }
}
