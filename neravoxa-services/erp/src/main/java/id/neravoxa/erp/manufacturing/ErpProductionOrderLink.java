package id.neravoxa.erp.manufacturing;

import id.neravoxa.erp.core.ErpException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static id.neravoxa.erp.manufacturing.MfgSql.map;

/**
 * Tautan Perintah Produksi (SPK) ↔ data produksi. Dipakai modul produksi (posting, edit, batal, peringatan draft); hanya
 * JDBC supaya tidak ada ketergantungan melingkar dengan layanan produksi.
 *
 * <pre>
 *   Pakai   : data produksi baru hanya boleh menautkan SPK berstatus Released / InProgress, hasil utamanya harus produk
 *             SPK, dan bukan data produksi jasa maklon. Run lama yang tetap pada SPK yang sama boleh diedit apa pun
 *             status SPK-nya.
 *   Status  : Released ↔ InProgress mengikuti ada/tidaknya data produksi aktif; Completed / Cancelled tidak berubah.
 * </pre>
 */
@Slf4j
@Service
public class ErpProductionOrderLink {

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpProductionOrderLink(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record OrderRef(String id, String orderNumber, String itemId, String itemName, String status) {
        public boolean usable() {
            return MfgSql.RELEASED.equals(status) || MfgSql.IN_PROGRESS.equals(status);
        }
    }

    /** SPK atau null bila id kosong / tidak ditemukan. */
    public OrderRef ref(String id) {
        if (!MfgSql.has(id)) {
            return null;
        }
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT o.id, o.order_number, o.item_id, i.name AS item_name, o.status "
                + "FROM production_orders o JOIN inventory_items i ON i.id = o.item_id WHERE o.id = :id", map("id", id));
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> r = rows.get(0);
        return new OrderRef((String) r.get("id"), (String) r.get("order_number"), (String) r.get("item_id"), (String) r.get("item_name"),
                (String) r.get("status"));
    }

    /**
     * Validasi SPK sebuah data produksi sebelum diposting/diedit.
     *
     * @param previousOrderId SPK run sebelum diedit (null untuk run baru); bila sama, status SPK tidak diperiksa
     * @param mainOutputItemIds item hasil utama (bukan produk samping)
     */
    public void assertUsableForRun(String orderId, String previousOrderId, String tollOrderId, Collection<String> mainOutputItemIds) {
        if (!MfgSql.has(orderId)) {
            return;
        }
        if (MfgSql.has(tollOrderId)) {
            throw ErpException.business("Data produksi jasa maklon tidak bisa ditautkan ke perintah produksi.");
        }
        OrderRef o = ref(orderId);
        if (o == null) {
            throw ErpException.business("Perintah produksi tidak ditemukan.");
        }
        if (!orderId.equals(previousOrderId) && !o.usable()) {
            throw ErpException.business("Perintah produksi " + o.orderNumber() + " berstatus " + statusLabel(o.status())
                    + ". Hanya SPK yang sudah dirilis atau sedang berjalan yang bisa dikerjakan.");
        }
        if (mainOutputItemIds == null || !mainOutputItemIds.contains(o.itemId())) {
            throw ErpException.business("Hasil utama data produksi harus " + o.itemName() + " sesuai perintah produksi " + o.orderNumber() + ".");
        }
    }

    /** Peringatan draft (tidak melempar): status SPK & kecocokan hasil. */
    public List<String> warnings(String orderId, String tollOrderId, Collection<String> mainOutputItemIds) {
        try {
            assertUsableForRun(orderId, null, tollOrderId, mainOutputItemIds);
            return List.of();
        } catch (ErpException e) {
            return List.of(e.getMessage() + " Dicek ulang saat posting.");
        }
    }

    /** Released ↔ InProgress diselaraskan dengan data produksi aktif SPK. */
    public void refreshStatus(String... orderIds) {
        Set<String> ids = new LinkedHashSet<>();
        for (String id : orderIds) {
            if (MfgSql.has(id)) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        em.flush();
        for (String id : ids) {
            Integer active = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM production_runs WHERE production_order_id = :id "
                    + "AND is_cancelled = FALSE", map("id", id), Integer.class);
            boolean running = active != null && active > 0;
            int n = jdbc.update("UPDATE production_orders SET status = :to, updated_at = " + MfgSql.NOW_UTC + " WHERE id = :id AND status = :from",
                    map("id", id, "from", running ? MfgSql.RELEASED : MfgSql.IN_PROGRESS, "to", running ? MfgSql.IN_PROGRESS : MfgSql.RELEASED));
            if (n > 0) {
                log.info("Production order {} status -> {}", id, running ? MfgSql.IN_PROGRESS : MfgSql.RELEASED);
            }
        }
    }

    static String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case MfgSql.DRAFT -> "Draft";
            case MfgSql.RELEASED -> "Dirilis";
            case MfgSql.IN_PROGRESS -> "Berjalan";
            case MfgSql.COMPLETED -> "Selesai";
            case MfgSql.CANCELLED -> "Batal";
            default -> status;
        };
    }
}
