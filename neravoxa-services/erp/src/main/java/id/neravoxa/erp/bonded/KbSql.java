package id.neravoxa.erp.bonded;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Helper SQL native modul Kawasan Berikat. Tabel modul ini tidak punya entity JPA (dikelola lewat
 * {@code erpNamedJdbcTemplate} di transaksi {@code @ErpTx} yang sama).
 *
 * <p>Tanggal dokumen pabean bertipe {@code DATE}; tanggal gerakan stok adalah timestamp UTC tanpa zona (konvensi
 * kolom ERP) yang dibandingkan lewat {@link #utc(String)} dengan batas hari zona bisnis.
 */
final class KbSql {

    private KbSql() {
    }

    static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";

    static final String IN = "In";
    static final String OUT = "Out";
    static final String ACTIVE = "Active";
    static final String CANCELLED = "Cancelled";

    static final String SRC_RECEIPT = "GoodsReceipt";
    static final String SRC_DELIVERY = "DeliveryOrder";
    static final String SRC_MOVEMENT = "StockMovement";
    static final String SRC_SCRAP = "KbScrap";
    static final List<String> SOURCE_TYPES = List.of(SRC_RECEIPT, SRC_DELIVERY, SRC_MOVEMENT, SRC_SCRAP);

    /** Kelompok barang KB (kolom kb_item_profiles.category). */
    static final List<String> CATEGORIES = List.of("BahanBaku", "BahanPenolong", "BarangJadi", "BarangSisa", "Mesin", "Peralatan");

    /** Kelompok laporan mutasi → kategori. */
    static final Map<String, List<String>> GROUPS = Map.of(
            "material", List.of("BahanBaku", "BahanPenolong"),
            "finished", List.of("BarangJadi"),
            "scrap", List.of("BarangSisa"),
            "equipment", List.of("Mesin", "Peralatan"));

    static final String IN_TYPES = "('In', 'AdjustmentIn', 'TransferIn')";

    /**
     * Baris barang dokumen pabean: gerakan stok (tidak batal) milik dokumen sumber yang ditautkan. Gerakan manual
     * ditautkan per id gerakan; STT / Surat Jalan lewat reference_type + reference_id gerakannya.
     */
    static final String LINES = "(SELECT l.kb_document_id, l.source_type, l.source_id, l.source_number, m.id AS movement_id, "
            + "m.date, m.movement_type, m.item_id, m.warehouse_id, m.quantity, m.total_value "
            + "FROM kb_document_links l JOIN stock_movements m ON m.id = l.source_id "
            + "WHERE l.source_type = 'StockMovement' AND m.is_cancelled = FALSE "
            + "UNION ALL SELECT l.kb_document_id, l.source_type, l.source_id, l.source_number, m.id, m.date, m.movement_type, "
            + "m.item_id, m.warehouse_id, m.quantity, m.total_value FROM kb_document_links l JOIN stock_movements m "
            + "ON m.reference_type = l.source_type AND m.reference_id = l.source_id "
            + "WHERE l.source_type <> 'StockMovement' AND m.is_cancelled = FALSE)";

    /** Ekspresi SQL: parameter ISO-8601 → timestamp UTC tanpa zona. */
    static String utc(String param) {
        return "(CAST(:" + param + " AS timestamptz) AT TIME ZONE 'UTC')";
    }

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

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    /** Kuantitas 3 desimal tanpa nol ekor. */
    static BigDecimal qty(BigDecimal v) {
        BigDecimal q = Money.round(Money.nz(v), 3).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
    }

    static String sourceLabel(String sourceType) {
        return switch (sourceType) {
            case SRC_RECEIPT -> "STT";
            case SRC_DELIVERY -> "Surat jalan";
            case SRC_MOVEMENT -> "Gerakan stok";
            case SRC_SCRAP -> "Dokumen scrap";
            default -> sourceType;
        };
    }
}
