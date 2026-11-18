package id.neravoxa.erp.costing;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Helper SQL native modul pusat biaya & anggaran (tabel tanpa entity JPA; {@code erpNamedJdbcTemplate}). */
final class CostSql {

    private CostSql() {
    }

    static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";
    static final String PL_TYPES = "('REVENUE', 'EXPENSE')";

    /** Realisasi bertanda: beban = debit − kredit, pendapatan = kredit − debit (alias akun {@code a}, baris {@code l}). */
    static final String SIGNED = "CASE WHEN a.root_type = 'REVENUE' THEN l.credit - l.debit ELSE l.debit - l.credit END";

    /** Periode YYYY-MM tanggal jurnal {@code je} di zona bisnis. */
    static String period() {
        ZoneOffset off = ErpDates.businessOffset();
        int seconds = off.getTotalSeconds();
        return "to_char(je.date + interval '" + seconds + " seconds', 'YYYY-MM')";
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

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
