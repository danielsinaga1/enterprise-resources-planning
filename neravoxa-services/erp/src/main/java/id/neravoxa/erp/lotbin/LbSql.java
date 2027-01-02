package id.neravoxa.erp.lotbin;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Helper SQL native modul Lot & Rak. Tabel modul ini tidak punya entity JPA (dikelola lewat {@code erpNamedJdbcTemplate}
 * di transaksi {@code @ErpTx} yang sama).
 */
final class LbSql {

    private LbSql() {
    }

    static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";
    static final BigDecimal EPS = new BigDecimal("0.0005");

    static final String IN = "In";
    static final String OUT = "Out";
    static final String IN_TYPES = "('In', 'AdjustmentIn', 'TransferIn')";

    /** Alokasi aktif: tidak dibatalkan, dan gerakan sumbernya (bila ada) tidak dibatalkan. Alias {@code a} & {@code am}. */
    static final String ALLOC_FROM = " FROM stock_allocations a LEFT JOIN stock_movements am ON am.id = a.stock_movement_id ";
    static final String ALLOC_ACTIVE = " a.is_cancelled = FALSE AND (a.stock_movement_id IS NULL OR am.is_cancelled = FALSE) ";
    static final String SIGNED = "CASE WHEN a.direction = 'In' THEN a.quantity ELSE -a.quantity END";

    /** Kuantitas teralokasi (aktif) sebuah gerakan. */
    static String allocated(String movementIdColumn) {
        return "(SELECT COALESCE(SUM(x.quantity), 0) FROM stock_allocations x WHERE x.stock_movement_id = " + movementIdColumn
                + " AND x.is_cancelled = FALSE)";
    }

    /** Kondisi: gerakan {@code m} untuk item ber-lot atau di gudang ber-rak. */
    static String tracked(String alias) {
        return "(EXISTS (SELECT 1 FROM item_lot_settings ts WHERE ts.item_id = " + alias + ".item_id AND ts.track_lots = TRUE) "
                + "OR EXISTS (SELECT 1 FROM warehouse_bins tb WHERE tb.warehouse_id = " + alias + ".warehouse_id AND tb.is_active = TRUE))";
    }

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

    /** Nama mitra dokumen sumber gerakan (STT → pemasok, surat jalan → pelanggan). */
    static String partyOf(String alias) {
        return "CASE " + alias + ".reference_type WHEN 'GoodsReceipt' THEN (SELECT pp.name FROM goods_receipts g JOIN parties pp ON pp.id = g.party_id "
                + "WHERE g.id = " + alias + ".reference_id) WHEN 'DeliveryOrder' THEN (SELECT pp.name FROM delivery_orders d "
                + "JOIN parties pp ON pp.id = d.party_id WHERE d.id = " + alias + ".reference_id) ELSE NULL END";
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

    /** Kunci saldo (rak|lot) — null diganti "-". */
    static String key(String binId, String lotId) {
        return (binId == null ? "-" : binId) + "|" + (lotId == null ? "-" : lotId);
    }
}
