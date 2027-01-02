package id.neravoxa.erp.contract;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;

/** Helper SQL native & parsing modul kontrak pembelian (tabel {@code 29_purchase_contracts.sql}). */
final class ContractSql {

    private ContractSql() {
    }

    static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";
    static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    static final BigDecimal EPS = new BigDecimal("0.0005");
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    static Map<String, Object> p(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    static String day(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD')";
    }

    static String iso(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"')";
    }

    static BigDecimal num(Object v) {
        return v == null ? BigDecimal.ZERO : Money.of(v);
    }

    static BigDecimal money(Object v) {
        return Money.round2(num(v));
    }

    /** Kuantitas tanpa nol di belakang koma (maks. 3 desimal); null tetap null. */
    static BigDecimal qty(Object v) {
        if (v == null) {
            return null;
        }
        BigDecimal q = Money.round(num(v), 3).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
    }

    /** Kuantitas untuk pesan: pemisah ribuan Indonesia, maks. 3 desimal (mis. 1.000 atau 12,5). */
    static String plain(BigDecimal v) {
        BigDecimal q = qty(v);
        if (q == null) {
            return "-";
        }
        java.text.NumberFormat nf = java.text.NumberFormat.getNumberInstance(java.util.Locale.forLanguageTag("id-ID"));
        nf.setMaximumFractionDigits(3);
        return nf.format(q);
    }

    static String rupiah(BigDecimal v) {
        return "Rp " + Money.idr(Money.round2(v));
    }

    static String dmy(LocalDate d) {
        return d == null ? "-" : d.format(DMY);
    }

    static LocalDate parseDay(Object v) {
        return v == null ? null : LocalDate.parse(String.valueOf(v));
    }

    static String text(JsonNode n, String field, int max, String label) {
        JsonNode v = n == null ? null : n.get(field);
        if (v == null || v.isNull()) {
            return null;
        }
        if (!v.isTextual()) {
            throw ErpException.business(label + " harus berupa teks.");
        }
        String s = v.asText().trim();
        if (s.isEmpty()) {
            return null;
        }
        if (s.length() > max) {
            throw ErpException.business(label + " maksimal " + max + " karakter.");
        }
        return s;
    }

    static String required(JsonNode n, String field, int max, String label, String message) {
        String s = text(n, field, max, label);
        if (s == null) {
            throw ErpException.business(message);
        }
        return s;
    }

    static LocalDate date(JsonNode n, String field, String label) {
        String raw = text(n, field, 40, label);
        if (raw == null) {
            return null;
        }
        try {
            return LocalDate.parse(raw.substring(0, Math.min(10, raw.length())));
        } catch (DateTimeParseException e) {
            throw ErpException.business(label + ": format tanggal harus YYYY-MM-DD.");
        }
    }

    static BigDecimal number(JsonNode n, String field, String label) {
        JsonNode v = n == null ? null : n.get(field);
        if (v == null || v.isNull() || (v.isTextual() && v.asText().isBlank())) {
            return null;
        }
        try {
            return v.isNumber() ? v.decimalValue() : new BigDecimal(v.asText().trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            throw ErpException.business(label + " harus berupa angka.");
        }
    }

    static Integer integer(JsonNode n, String field, String label, int min, int max) {
        BigDecimal v = number(n, field, label);
        if (v == null) {
            return null;
        }
        if (v.stripTrailingZeros().scale() > 0) {
            throw ErpException.business(label + " harus bilangan bulat.");
        }
        int i = v.intValue();
        if (i < min || i > max) {
            throw ErpException.business(label + " harus " + min + " sampai " + max + ".");
        }
        return i;
    }

    static BigDecimal pct(JsonNode n, String field, String label, BigDecimal max) {
        BigDecimal v = number(n, field, label);
        if (v == null) {
            return BigDecimal.ZERO;
        }
        if (v.signum() < 0 || v.compareTo(max) > 0) {
            throw ErpException.business(label + " harus 0 sampai " + max.stripTrailingZeros().toPlainString() + " persen.");
        }
        return Money.round2(v);
    }
}
