package id.neravoxa.erp.quality;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Helper SQL native modul Mutu (QC); tabelnya tanpa entity JPA ({@code erpNamedJdbcTemplate} di transaksi {@code @ErpTx}). */
final class QcSql {

    private QcSql() {
    }

    static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";
    static final String RECEIPT = "Receipt";
    static final String PRODUCTION = "Production";

    /** Sumber gerakan per tahap: STT (GoodsReceipt) atau hasil produksi (ProductionRun), selalu gerakan masuk. */
    static String sourceType(String stage) {
        return RECEIPT.equals(stage) ? "GoodsReceipt" : "ProductionRun";
    }

    /** Ekspresi tahap dari gerakan {@code m}. */
    static final String STAGE_OF = "CASE m.reference_type WHEN 'GoodsReceipt' THEN 'Receipt' ELSE 'Production' END";

    /** Pemasok STT (alias gerakan {@code m}). */
    static final String SUPPLIER = "(SELECT pp.name FROM goods_receipts g JOIN parties pp ON pp.id = g.party_id WHERE m.reference_type = 'GoodsReceipt' "
            + "AND g.id = m.reference_id)";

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

    static BigDecimal qty(BigDecimal v) {
        BigDecimal q = Money.round(Money.nz(v), 3).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
    }

    /** Nilai parameter tampil (4 desimal, tanpa nol di belakang) atau null. */
    static BigDecimal value(Object v) {
        if (v == null) {
            return null;
        }
        BigDecimal q = Money.of(v).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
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

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
