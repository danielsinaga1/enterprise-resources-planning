package id.neravoxa.erp.project;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Helper SQL native & validasi input modul akuntansi proyek (tabel 30_project_accounting.sql). */
final class ProjectSql {

    private ProjectSql() {
    }

    static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";
    static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    static final List<String> CATEGORIES = List.of("Material", "Labor", "Subcontract", "Equipment", "Overhead", "Other");
    static final List<String> COST_TYPES = List.of("EXPENSE", "ASSET");
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /**
     * Nilai bertanda baris jurnal bertanda proyek (alias akun {@code a}, baris {@code l}): pendapatan = kredit − debit,
     * biaya (beban/aset) = debit − kredit.
     */
    static final String SIGNED = "CASE WHEN a.root_type = 'REVENUE' THEN l.credit - l.debit ELSE l.debit - l.credit END";

    /** Baris jurnal bertanda proyek yang sudah diposting (alias t, l, je, a). */
    static final String TAGGED_FROM = " FROM journal_line_projects t JOIN journal_entry_accounts l ON l.id = t.journal_entry_account_id "
            + "JOIN journal_entries je ON je.id = l.journal_entry_id AND je.status = 'Submitted' JOIN accounts a ON a.id = l.account_id";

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

    static String rupiah(BigDecimal v) {
        return "Rp " + Money.idr(Money.round2(v));
    }

    static String dmy(LocalDate d) {
        return d == null ? "-" : d.format(DMY);
    }

    static LocalDate parseDay(Object v) {
        return v == null ? null : LocalDate.parse(String.valueOf(v));
    }

    static LocalDate today() {
        return ErpDates.businessToday();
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

    static BigDecimal pct(JsonNode n, String field, String label) {
        BigDecimal v = number(n, field, label);
        if (v == null) {
            return BigDecimal.ZERO;
        }
        if (v.signum() < 0 || v.compareTo(HUNDRED) > 0) {
            throw ErpException.business(label + " harus 0 sampai 100 persen.");
        }
        return Money.round2(v);
    }

    static Integer integer(JsonNode n, String field, String label, int min, int max) {
        BigDecimal v = number(n, field, label);
        if (v == null) {
            return null;
        }
        if (v.stripTrailingZeros().scale() > 0) {
            throw ErpException.business(label + " harus bilangan bulat.");
        }
        if (v.compareTo(BigDecimal.valueOf(min)) < 0 || v.compareTo(BigDecimal.valueOf(max)) > 0) {
            throw ErpException.business(label + " harus " + min + " sampai " + max + ".");
        }
        return v.intValue();
    }

    static void checkCategory(String category) {
        if (category != null && !CATEGORIES.contains(category)) {
            throw ErpException.business("Kategori biaya tidak dikenal.");
        }
    }
}
