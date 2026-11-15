package id.neravoxa.erp.requisition;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Helper SQL native modul Permintaan Pembelian (SPP), RFQ, dan matriks otorisasi. Tabel modul ini tidak punya entity
 * JPA (dikelola lewat {@code erpNamedJdbcTemplate} di transaksi {@code @ErpTx} yang sama).
 */
final class PrSql {

    private PrSql() {
    }

    static final String NOW_UTC = "(now() AT TIME ZONE 'UTC')";

    static final String DRAFT = "Draft";
    static final String PENDING_APPROVAL = "PendingApproval";
    static final String APPROVED = "Approved";
    static final String REJECTED = "Rejected";
    static final String CANCELLED = "Cancelled";
    static final String CLOSED = "Closed";

    /** Ekspresi SQL: kolom DATE → {@code YYYY-MM-DD}. */
    static String day(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD')";
    }

    /** Ekspresi SQL: kolom timestamp → string ISO {@code 2026-10-19T00:00:00.000Z}. */
    static String iso(String column) {
        return "to_char(" + column + ", 'YYYY-MM-DD\"T\"HH24:MI:SS.MS\"Z\"')";
    }

    /** Kuantitas baris SPP yang sudah dipesan di PO yang tidak batal. */
    static String orderedQty(String itemIdColumn) {
        return "(SELECT COALESCE(SUM(k.quantity), 0) FROM pr_po_links k JOIN purchase_orders po ON po.id = k.purchase_order_id "
                + "WHERE k.requisition_item_id = " + itemIdColumn + " AND po.status <> 'Cancelled')";
    }

    /**
     * Kondisi SQL: user {@code :uid} boleh memutuskan langkah {@code stepAlias} hari {@code :today} — pemegang jabatan
     * aktif, atau pengganti aktif dari pemegang jabatan.
     */
    static String eligible(String positionColumn) {
        return "(EXISTS (SELECT 1 FROM approval_position_members pm JOIN users pu ON pu.id = pm.user_id AND pu.is_active = TRUE "
                + "WHERE pm.position_id = " + positionColumn + " AND pm.user_id = :uid) "
                + "OR EXISTS (SELECT 1 FROM approval_position_members pm JOIN users pu ON pu.id = pm.user_id AND pu.is_active = TRUE "
                + "JOIN approval_delegations dg ON dg.from_user_id = pm.user_id WHERE pm.position_id = " + positionColumn
                + " AND dg.to_user_id = :uid AND dg.is_active = TRUE AND CAST(:today AS date) BETWEEN dg.start_date AND dg.end_date))";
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

    /** Kuantitas 3 desimal tanpa nol ekor. */
    static BigDecimal qty(BigDecimal v) {
        BigDecimal q = Money.round(Money.nz(v), 3).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
    }

    static String statusLabel(String status) {
        return switch (status) {
            case DRAFT -> "Draft";
            case PENDING_APPROVAL -> "Menunggu persetujuan";
            case APPROVED -> "Disetujui";
            case REJECTED -> "Ditolak";
            case CANCELLED -> "Dibatalkan";
            case CLOSED -> "Ditutup";
            default -> status;
        };
    }
}
