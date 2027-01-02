package id.neravoxa.erp.requisition;

import com.fasterxml.jackson.databind.node.ObjectNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.core.notification.ErpNotificationService;
import id.neravoxa.erp.purchase.ErpPurchaseOrderService;
import id.neravoxa.erp.purchase.PurchaseRequests;
import id.neravoxa.erp.requisition.ErpApprovalMatrixService.Eligibility;
import id.neravoxa.erp.requisition.ErpApprovalMatrixService.Level;
import id.neravoxa.erp.requisition.PrRequests.ItemInput;
import id.neravoxa.erp.requisition.PrRequests.RequisitionInput;
import id.neravoxa.erp.requisition.PrRequests.ToPoInput;
import id.neravoxa.erp.requisition.PrRequests.ToPoLine;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static id.neravoxa.erp.requisition.PrSql.blankToNull;
import static id.neravoxa.erp.requisition.PrSql.day;
import static id.neravoxa.erp.requisition.PrSql.has;
import static id.neravoxa.erp.requisition.PrSql.iso;
import static id.neravoxa.erp.requisition.PrSql.map;
import static id.neravoxa.erp.requisition.PrSql.num;
import static id.neravoxa.erp.requisition.PrSql.qty;

/**
 * Surat Permintaan Pembelian (SPP-YYYYMM-NNNN) dengan otorisasi bertingkat.
 *
 * <pre>
 *   Status : Draft → (Ajukan) → PendingApproval → Approved; ditolak → Rejected; minta revisi → kembali Draft
 *            (putaran baru saat diajukan ulang); Cancelled (sebelum ada PO aktif); Closed (sisa tidak dibutuhkan lagi).
 *   Ajukan : level matriks yang wajib untuk total SPP disalin menjadi langkah persetujuan putaran itu; tanpa level
 *            yang wajib SPP langsung Approved. Setiap level harus punya pemegang jabatan (selain pengaju).
 *   Pesan  : SPP Approved dibuatkan PO langsung (pilih pemasok & harga) atau lewat RFQ; kuantitas dipesan dilacak per
 *            baris dari pr_po_links (PO batal tidak dihitung) dan tidak boleh melebihi kuantitas diminta.
 * </pre>
 */
@Slf4j
@Service
public class ErpRequisitionService {

    static final String HEADER = "r.id, r.pr_number AS \"prNumber\", " + day("r.date") + " AS \"date\", r.requester_id AS \"requesterId\", "
            + "u.full_name AS \"requesterName\", r.department, " + day("r.needed_by") + " AS \"neededBy\", r.warehouse_id AS \"warehouseId\", "
            + "w.name AS \"warehouseName\", r.purpose, r.notes, r.status, r.total_estimated AS \"totalEstimated\", "
            + "r.approval_round AS \"approvalRound\", r.current_level AS \"currentLevel\", " + iso("r.submitted_at") + " AS \"submittedAt\", "
            + iso("r.approved_at") + " AS \"approvedAt\", " + iso("r.closed_at") + " AS \"closedAt\", r.close_reason AS \"closeReason\", "
            + "(SELECT s.position_name FROM pr_approval_steps s WHERE s.requisition_id = r.id AND s.round = r.approval_round "
            + " AND s.status = 'Pending' LIMIT 1) AS \"pendingPosition\", "
            + "(SELECT COALESCE(SUM(i.quantity), 0) FROM purchase_requisition_items i WHERE i.requisition_id = r.id) AS \"requestedQty\", "
            + "(SELECT COALESCE(SUM(LEAST(i.quantity, " + PrSql.orderedQty("i.id") + ")), 0) FROM purchase_requisition_items i "
            + " WHERE i.requisition_id = r.id) AS \"orderedQty\", "
            + "(SELECT CAST(count(*) AS int) FROM purchase_requisition_items i WHERE i.requisition_id = r.id) AS \"lineCount\"";

    static final String FROM = " FROM purchase_requisitions r JOIN users u ON u.id = r.requester_id LEFT JOIN warehouses w ON w.id = r.warehouse_id";

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpApprovalMatrixService matrix;
    private final ErpDocumentNumberService numbers;
    private final ErpNotificationService notifications;
    private final ErpPurchaseOrderService purchaseOrders;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpRequisitionService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpApprovalMatrixService matrix,
                                 ErpDocumentNumberService numbers, ErpNotificationService notifications,
                                 ErpPurchaseOrderService purchaseOrders) {
        this.jdbc = jdbc;
        this.matrix = matrix;
        this.numbers = numbers;
        this.notifications = notifications;
        this.purchaseOrders = purchaseOrders;
    }

    static void fulfillment(Map<String, Object> r) {
        BigDecimal requested = num(r.get("requestedQty"));
        BigDecimal ordered = num(r.get("orderedQty"));
        r.put("requestedQty", qty(requested));
        r.put("orderedQty", qty(ordered));
        r.put("fulfillment", ordered.signum() == 0 ? "None" : ordered.compareTo(requested) >= 0 ? "Full" : "Partial");
    }

    // ───────────────────────────── daftar & detail ─────────────────────────────

    /** GET /purchase-requisitions → { data, total, page, limit }. {@code mine=true}: hanya SPP saya. */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query, String userId) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String status = ListQuery.str(query, "status");
        if (status != null) {
            where.append(" AND r.status = :status");
            p.put("status", status);
        }
        if (ListQuery.bool(query, "mine")) {
            where.append(" AND r.requester_id = :me");
            p.put("me", userId);
        }
        String start = ListQuery.dateParam(query, "startDate", "Format tanggal harus YYYY-MM-DD.");
        if (start != null) {
            where.append(" AND r.date >= CAST(:start AS date)");
            p.put("start", start);
        }
        String end = ListQuery.dateParam(query, "endDate", "Format tanggal harus YYYY-MM-DD.");
        if (end != null) {
            where.append(" AND r.date <= CAST(:end AS date)");
            p.put("end", end);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (r.pr_number ILIKE :like OR r.purpose ILIKE :like OR r.department ILIKE :like OR u.full_name ILIKE :like "
                    + "OR EXISTS (SELECT 1 FROM purchase_requisition_items i WHERE i.requisition_id = r.id AND i.item_name ILIKE :like))");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + HEADER + FROM + where
                + " ORDER BY r.date DESC, r.pr_number DESC LIMIT :limit OFFSET :offset", p);
        rows.forEach(ErpRequisitionService::fulfillment);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    Map<String, Object> header(String id, boolean lock) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + HEADER + FROM + " WHERE r.id = :id" + (lock ? " FOR UPDATE OF r" : ""),
                map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("SPP tidak ditemukan.");
        }
        Map<String, Object> r = rows.get(0);
        fulfillment(r);
        return r;
    }

    /** Baris SPP dengan kuantitas dipesan & sisa. */
    List<Map<String, Object>> items(String id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT i.id, i.line_no AS \"lineNo\", i.inventory_item_id AS \"inventoryItemId\", "
                + "ii.code AS \"itemCode\", i.item_name AS \"itemName\", i.quantity, i.unit, i.estimated_rate AS \"estimatedRate\", "
                + "i.estimated_amount AS \"estimatedAmount\", i.suggested_party_id AS \"suggestedPartyId\", sp.name AS \"suggestedPartyName\", "
                + "i.notes, " + PrSql.orderedQty("i.id") + " AS \"orderedQty\" FROM purchase_requisition_items i "
                + "LEFT JOIN inventory_items ii ON ii.id = i.inventory_item_id LEFT JOIN parties sp ON sp.id = i.suggested_party_id "
                + "WHERE i.requisition_id = :id ORDER BY i.line_no", map("id", id));
        for (Map<String, Object> r : rows) {
            BigDecimal ordered = num(r.get("orderedQty"));
            BigDecimal remaining = num(r.get("quantity")).subtract(ordered).max(BigDecimal.ZERO);
            r.put("quantity", qty(num(r.get("quantity"))));
            r.put("orderedQty", qty(ordered));
            r.put("remainingQty", qty(remaining));
        }
        return rows;
    }

    /** GET /purchase-requisitions/:id — header, baris, langkah persetujuan, PO & RFQ terkait, hak memutuskan saya. */
    @ErpTx(readOnly = true)
    public Map<String, Object> detail(String id, String userId, boolean superAdmin) {
        Map<String, Object> r = header(id, false);
        r.put("items", items(id));
        r.put("steps", jdbc.queryForList("SELECT s.id, s.round, s.level_no AS \"levelNo\", s.position_id AS \"positionId\", "
                + "s.position_name AS \"positionName\", s.min_amount AS \"minAmount\", s.status, s.decided_by_id AS \"decidedById\", "
                + "du.full_name AS \"decidedByName\", s.on_behalf_of_id AS \"onBehalfOfId\", ou.full_name AS \"onBehalfOfName\", "
                + iso("s.decided_at") + " AS \"decidedAt\", s.note FROM pr_approval_steps s LEFT JOIN users du ON du.id = s.decided_by_id "
                + "LEFT JOIN users ou ON ou.id = s.on_behalf_of_id WHERE s.requisition_id = :id ORDER BY s.round DESC, s.level_no", map("id", id)));
        r.put("purchaseOrders", jdbc.queryForList("SELECT po.id, po.po_number AS \"poNumber\", po.status, " + iso("po.date") + " AS \"date\", "
                + "pp.name AS \"partyName\", po.grand_total AS \"grandTotal\", COALESCE(SUM(k.quantity), 0) AS \"quantity\", "
                + "MAX(q.rfq_number) AS \"rfqNumber\" FROM pr_po_links k JOIN purchase_requisition_items i ON i.id = k.requisition_item_id "
                + "JOIN purchase_orders po ON po.id = k.purchase_order_id LEFT JOIN parties pp ON pp.id = po.party_id "
                + "LEFT JOIN rfqs q ON q.id = k.rfq_id WHERE i.requisition_id = :id "
                + "GROUP BY po.id, po.po_number, po.status, po.date, pp.name, po.grand_total ORDER BY po.date, po.po_number", map("id", id)));
        r.put("rfqs", jdbc.queryForList("SELECT q.id, q.rfq_number AS \"rfqNumber\", " + day("q.date") + " AS \"date\", q.status, "
                + "(SELECT CAST(count(*) AS int) FROM rfq_suppliers s WHERE s.rfq_id = q.id) AS \"supplierCount\" "
                + "FROM rfqs q WHERE q.requisition_id = :id ORDER BY q.date DESC, q.rfq_number DESC", map("id", id)));
        r.put("canDecide", canDecide(r, userId, superAdmin));
        return r;
    }

    private boolean canDecide(Map<String, Object> r, String userId, boolean superAdmin) {
        if (!PrSql.PENDING_APPROVAL.equals(r.get("status")) || userId.equals(r.get("requesterId"))) {
            return false;
        }
        Map<String, Object> step = pendingStep((String) r.get("id"), ((Number) r.get("approvalRound")).intValue());
        return step != null && (superAdmin || matrix.eligibility(userId, (String) step.get("position_id"), ErpDates.businessToday()).eligible());
    }

    private Map<String, Object> pendingStep(String id, int round) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, level_no, position_id, position_name FROM pr_approval_steps "
                + "WHERE requisition_id = :id AND round = :round AND status = 'Pending' ORDER BY level_no LIMIT 1",
                map("id", id, "round", round));
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** GET /pr-approvals/inbox — SPP yang menunggu keputusan saya (pemegang jabatan atau pengganti). */
    @ErpTx(readOnly = true)
    public List<Map<String, Object>> inbox(String userId) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + HEADER + ", s.level_no AS \"stepLevel\", s.position_name AS \"stepPosition\" "
                + FROM + " JOIN pr_approval_steps s ON s.requisition_id = r.id AND s.round = r.approval_round AND s.status = 'Pending' "
                + "WHERE r.status = 'PendingApproval' AND r.requester_id <> :uid AND " + PrSql.eligible("s.position_id")
                + " ORDER BY r.submitted_at, r.pr_number LIMIT 300", map("uid", userId, "today", ErpDates.businessToday().toString()));
        rows.forEach(ErpRequisitionService::fulfillment);
        return rows;
    }

    // ───────────────────────────── simpan ─────────────────────────────

    private record Line(String inventoryItemId, String itemName, BigDecimal quantity, String unit, BigDecimal rate,
                        String suggestedPartyId, String notes) {
    }

    private List<Line> lines(RequisitionInput b) {
        List<Line> out = new ArrayList<>();
        Map<String, Map<String, Object>> invItems = new HashMap<>();
        Set<String> invIds = new LinkedHashSet<>();
        Set<String> partyIds = new LinkedHashSet<>();
        b.items().forEach(it -> {
            if (has(it.inventoryItemId())) {
                invIds.add(it.inventoryItemId());
            }
            if (has(it.suggestedPartyId())) {
                partyIds.add(it.suggestedPartyId());
            }
        });
        if (!invIds.isEmpty()) {
            jdbc.queryForList("SELECT id, name, unit, is_active FROM inventory_items WHERE id IN (:ids)", map("ids", invIds))
                    .forEach(r -> invItems.put((String) r.get("id"), r));
        }
        if (!partyIds.isEmpty()) {
            Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM parties WHERE id IN (:ids)", map("ids", partyIds), Integer.class);
            if (n == null || n != partyIds.size()) {
                throw ErpException.business("Pemasok usulan tidak ditemukan.");
            }
        }
        int no = 1;
        for (ItemInput it : b.items()) {
            Map<String, Object> inv = has(it.inventoryItemId()) ? invItems.get(it.inventoryItemId()) : null;
            if (has(it.inventoryItemId()) && inv == null) {
                throw ErpException.business("Baris " + no + ": item persediaan tidak ditemukan.");
            }
            if (inv != null && !Boolean.TRUE.equals(inv.get("is_active"))) {
                throw ErpException.business("Baris " + no + ": item " + inv.get("name") + " tidak aktif.");
            }
            String name = has(it.itemName()) ? it.itemName().trim() : (String) inv.get("name");
            String unit = has(it.unit()) ? it.unit().trim() : inv != null ? (String) inv.get("unit") : null;
            if (!has(unit)) {
                throw ErpException.business("Baris " + no + ": satuan wajib diisi.");
            }
            out.add(new Line(inv == null ? null : it.inventoryItemId(), name, Money.round(it.quantity(), 3), unit,
                    Money.round2(Money.nz(it.estimatedRate())), blankToNull(it.suggestedPartyId()), blankToNull(it.notes())));
            no++;
        }
        return out;
    }

    private BigDecimal writeItems(String id, List<Line> lines) {
        jdbc.update("DELETE FROM purchase_requisition_items WHERE requisition_id = :id", map("id", id));
        BigDecimal total = BigDecimal.ZERO;
        int no = 1;
        for (Line l : lines) {
            BigDecimal amount = Money.round2(l.quantity().multiply(l.rate()));
            jdbc.update("INSERT INTO purchase_requisition_items (id, requisition_id, line_no, inventory_item_id, item_name, quantity, unit, "
                    + "estimated_rate, estimated_amount, suggested_party_id, notes) VALUES (:id, :pr, :no, :inv, :name, :qty, :unit, :rate, "
                    + ":amount, :party, :notes)",
                    map("id", UUID.randomUUID().toString(), "pr", id, "no", no++, "inv", l.inventoryItemId(), "name", l.itemName(),
                            "qty", l.quantity(), "unit", l.unit(), "rate", l.rate(), "amount", amount, "party", l.suggestedPartyId(),
                            "notes", l.notes()));
            total = total.add(amount);
        }
        return total;
    }

    private void assertWarehouse(String warehouseId) {
        if (!has(warehouseId)) {
            return;
        }
        Integer n = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM warehouses WHERE id = :id AND is_active = TRUE",
                map("id", warehouseId), Integer.class);
        if (n == null || n == 0) {
            throw ErpException.business("Gudang tujuan tidak ditemukan atau tidak aktif.");
        }
    }

    /** POST /purchase-requisitions — pengaju = user yang membuat; selalu Draft. */
    @ErpTx
    public Map<String, Object> create(RequisitionInput b, String userId, boolean submit, boolean superAdmin) {
        LocalDate date = PrSql.date(b.date(), "Tanggal");
        assertWarehouse(b.warehouseId());
        List<Line> lines = lines(b);
        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("SPP", ErpDates.utcStartOfDay(date), "purchase_requisitions", "pr_number");
        jdbc.update("INSERT INTO purchase_requisitions (id, pr_number, date, requester_id, department, needed_by, warehouse_id, purpose, notes, "
                + "status, created_by_id, created_at, updated_at) VALUES (:id, :no, CAST(:date AS date), :uid, :dept, CAST(:need AS date), :wh, "
                + ":purpose, :notes, 'Draft', :uid, " + PrSql.NOW_UTC + ", " + PrSql.NOW_UTC + ")",
                map("id", id, "no", number, "date", date.toString(), "uid", userId, "dept", blankToNull(b.department()),
                        "need", has(b.neededBy()) ? PrSql.date(b.neededBy(), "Tanggal dibutuhkan").toString() : null,
                        "wh", blankToNull(b.warehouseId()), "purpose", blankToNull(b.purpose()), "notes", blankToNull(b.notes())));
        BigDecimal total = writeItems(id, lines);
        jdbc.update("UPDATE purchase_requisitions SET total_estimated = :t WHERE id = :id", map("t", total, "id", id));
        log.info("Purchase requisition created id={} number={} total={} lines={}", id, number, total, lines.size());
        if (submit) {
            return submit(id, userId, superAdmin);
        }
        return detail(id, userId, superAdmin);
    }

    /** PUT /purchase-requisitions/:id — hanya Draft. */
    @ErpTx
    public Map<String, Object> update(String id, RequisitionInput b, String userId, boolean superAdmin) {
        Map<String, Object> r = header(id, true);
        if (!PrSql.DRAFT.equals(r.get("status"))) {
            throw ErpException.business("SPP berstatus " + PrSql.statusLabel((String) r.get("status")) + " tidak bisa diubah.");
        }
        LocalDate date = PrSql.date(b.date(), "Tanggal");
        assertWarehouse(b.warehouseId());
        List<Line> lines = lines(b);
        BigDecimal total = writeItems(id, lines);
        jdbc.update("UPDATE purchase_requisitions SET date = CAST(:date AS date), department = :dept, needed_by = CAST(:need AS date), "
                + "warehouse_id = :wh, purpose = :purpose, notes = :notes, total_estimated = :t, updated_at = " + PrSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "date", date.toString(), "dept", blankToNull(b.department()),
                        "need", has(b.neededBy()) ? PrSql.date(b.neededBy(), "Tanggal dibutuhkan").toString() : null,
                        "wh", blankToNull(b.warehouseId()), "purpose", blankToNull(b.purpose()), "notes", blankToNull(b.notes()), "t", total));
        return detail(id, userId, superAdmin);
    }

    // ───────────────────────────── persetujuan ─────────────────────────────

    /** POST /purchase-requisitions/:id/submit. */
    @ErpTx
    public Map<String, Object> submit(String id, String userId, boolean superAdmin) {
        Map<String, Object> r = header(id, true);
        if (!PrSql.DRAFT.equals(r.get("status"))) {
            throw ErpException.business("Hanya SPP Draft yang bisa diajukan.");
        }
        if (((Number) r.get("lineCount")).intValue() == 0) {
            throw ErpException.business("SPP belum punya baris barang/jasa.");
        }
        String requester = (String) r.get("requesterId");
        BigDecimal total = num(r.get("totalEstimated"));
        int round = ((Number) r.get("approvalRound")).intValue() + 1;
        List<Level> levels = matrix.levelsFor(total);
        LocalDate today = ErpDates.businessToday();
        if (levels.isEmpty()) {
            jdbc.update("UPDATE purchase_requisitions SET status = 'Approved', approval_round = :round, current_level = NULL, "
                    + "submitted_at = " + PrSql.NOW_UTC + ", approved_at = " + PrSql.NOW_UTC + ", updated_at = " + PrSql.NOW_UTC
                    + " WHERE id = :id", map("id", id, "round", round));
            log.info("Purchase requisition approved without matrix level id={} total={}", id, total);
            return detail(id, userId, superAdmin);
        }
        for (Level l : levels) {
            if (matrix.eligibleUsers(l.positionId(), today, requester).isEmpty()) {
                throw ErpException.business("Level " + l.levelNo() + " (" + l.positionName() + ") belum punya pemegang jabatan aktif selain "
                        + "pengaju. Lengkapi matriks otorisasi dulu.");
            }
        }
        boolean first = true;
        for (Level l : levels) {
            jdbc.update("INSERT INTO pr_approval_steps (id, requisition_id, round, level_no, position_id, position_name, min_amount, status) "
                    + "VALUES (:id, :pr, :round, :no, :p, :pn, :min, :st)",
                    map("id", UUID.randomUUID().toString(), "pr", id, "round", round, "no", l.levelNo(), "p", l.positionId(),
                            "pn", l.positionName(), "min", l.minAmount(), "st", first ? "Pending" : "Waiting"));
            first = false;
        }
        jdbc.update("UPDATE purchase_requisitions SET status = 'PendingApproval', approval_round = :round, current_level = :lvl, "
                + "submitted_at = " + PrSql.NOW_UTC + ", updated_at = " + PrSql.NOW_UTC + " WHERE id = :id",
                map("id", id, "round", round, "lvl", levels.get(0).levelNo()));
        notifyApprovers(r, levels.get(0).positionId(), levels.get(0).levelNo(), levels.get(0).positionName(), requester, today);
        log.info("Purchase requisition submitted id={} total={} levels={}", id, total, levels.size());
        return detail(id, userId, superAdmin);
    }

    private void notifyApprovers(Map<String, Object> r, String positionId, int levelNo, String positionName, String requester, LocalDate today) {
        List<String> users = matrix.eligibleUsers(positionId, today, requester);
        notifications.notifyUsers(users, new ErpNotificationService.Notice("pr_approval_pending", "SPP menunggu persetujuan",
                r.get("prNumber") + " dari " + r.get("requesterName") + " senilai Rp " + Money.idr(num(r.get("totalEstimated")))
                        + " menunggu persetujuan Level " + levelNo + " (" + positionName + ").",
                map("link", "/purchase-requisitions?tab=approvals&pr=" + r.get("id"), "requisitionId", r.get("id"))));
    }

    private void notifyRequester(Map<String, Object> r, String type, String title, String message) {
        notifications.notifyUsers(List.of((String) r.get("requesterId")), new ErpNotificationService.Notice(type, title, message,
                map("link", "/purchase-requisitions?pr=" + r.get("id"), "requisitionId", r.get("id"))));
    }

    /** Keputusan langkah yang sedang berjalan: approve | reject | revise. */
    @ErpTx
    public Map<String, Object> decide(String id, String decision, String note, String actorId, boolean superAdmin) {
        Map<String, Object> r = header(id, true);
        if (!PrSql.PENDING_APPROVAL.equals(r.get("status"))) {
            throw ErpException.business("SPP " + r.get("prNumber") + " tidak sedang menunggu persetujuan.");
        }
        if (actorId.equals(r.get("requesterId"))) {
            throw ErpException.forbidden("Pengaju tidak bisa memutuskan SPP sendiri.");
        }
        int round = ((Number) r.get("approvalRound")).intValue();
        Map<String, Object> step = pendingStep(id, round);
        if (step == null) {
            throw ErpException.business("Tidak ada langkah persetujuan yang berjalan.");
        }
        LocalDate today = ErpDates.businessToday();
        Eligibility e = matrix.eligibility(actorId, (String) step.get("position_id"), today);
        if (!e.eligible() && !superAdmin) {
            throw ErpException.forbidden("Anda bukan pemegang jabatan " + step.get("position_name") + " atau penggantinya.");
        }
        String trimmed = blankToNull(note);
        if (!"approve".equals(decision) && trimmed == null) {
            throw ErpException.business("Catatan wajib diisi untuk menolak atau meminta revisi.");
        }
        String stepStatus = switch (decision) {
            case "approve" -> "Approved";
            case "reject" -> "Rejected";
            case "revise" -> "Revision";
            default -> throw ErpException.business("Keputusan tidak dikenal.");
        };
        jdbc.update("UPDATE pr_approval_steps SET status = :st, decided_by_id = :uid, on_behalf_of_id = :obo, decided_at = " + PrSql.NOW_UTC
                + ", note = :note WHERE id = :id", map("st", stepStatus, "uid", actorId, "obo", e.onBehalfOf(), "note", trimmed, "id", step.get("id")));
        String number = (String) r.get("prNumber");
        if ("approve".equals(decision)) {
            List<Map<String, Object>> next = jdbc.queryForList("SELECT id, level_no, position_id, position_name FROM pr_approval_steps "
                    + "WHERE requisition_id = :id AND round = :round AND status = 'Waiting' ORDER BY level_no LIMIT 1", map("id", id, "round", round));
            if (next.isEmpty()) {
                jdbc.update("UPDATE purchase_requisitions SET status = 'Approved', current_level = NULL, approved_at = " + PrSql.NOW_UTC
                        + ", updated_at = " + PrSql.NOW_UTC + " WHERE id = :id", map("id", id));
                notifyRequester(r, "pr_approved", "SPP disetujui", number + " sudah disetujui semua level dan siap dipesan.");
            } else {
                Map<String, Object> n = next.get(0);
                jdbc.update("UPDATE pr_approval_steps SET status = 'Pending' WHERE id = :id", map("id", n.get("id")));
                jdbc.update("UPDATE purchase_requisitions SET current_level = :lvl, updated_at = " + PrSql.NOW_UTC + " WHERE id = :id",
                        map("lvl", n.get("level_no"), "id", id));
                notifyApprovers(r, (String) n.get("position_id"), ((Number) n.get("level_no")).intValue(), (String) n.get("position_name"),
                        (String) r.get("requesterId"), today);
            }
        } else {
            jdbc.update("UPDATE pr_approval_steps SET status = 'Skipped' WHERE requisition_id = :id AND round = :round AND status = 'Waiting'",
                    map("id", id, "round", round));
            if ("reject".equals(decision)) {
                jdbc.update("UPDATE purchase_requisitions SET status = 'Rejected', current_level = NULL, rejected_at = " + PrSql.NOW_UTC
                        + ", updated_at = " + PrSql.NOW_UTC + " WHERE id = :id", map("id", id));
                notifyRequester(r, "pr_rejected", "SPP ditolak", number + " ditolak di " + step.get("position_name") + ": " + trimmed);
            } else {
                jdbc.update("UPDATE purchase_requisitions SET status = 'Draft', current_level = NULL, updated_at = " + PrSql.NOW_UTC
                        + " WHERE id = :id", map("id", id));
                notifyRequester(r, "pr_revision", "SPP perlu revisi", number + " dikembalikan oleh " + step.get("position_name") + ": " + trimmed);
            }
        }
        log.info("Purchase requisition decision id={} level={} decision={} actor={} onBehalfOf={}", id, step.get("level_no"), decision,
                actorId, e.onBehalfOf());
        return detail(id, actorId, superAdmin);
    }

    // ───────────────────────────── batal / tutup ─────────────────────────────

    private BigDecimal orderedTotal(String id) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(" + PrSql.orderedQty("i.id") + "), 0) FROM purchase_requisition_items i "
                + "WHERE i.requisition_id = :id", map("id", id), BigDecimal.class);
    }

    /** POST /purchase-requisitions/:id/cancel — sebelum ada PO aktif; RFQ terbuka ikut batal. */
    @ErpTx
    public Map<String, Object> cancel(String id, String note, String userId, boolean superAdmin) {
        Map<String, Object> r = header(id, true);
        String status = (String) r.get("status");
        if (!List.of(PrSql.DRAFT, PrSql.PENDING_APPROVAL, PrSql.APPROVED).contains(status)) {
            throw ErpException.business("SPP berstatus " + PrSql.statusLabel(status) + " tidak bisa dibatalkan.");
        }
        if (Money.nz(orderedTotal(id)).signum() > 0) {
            throw ErpException.business("SPP sudah dipesan lewat PO. Batalkan PO-nya dulu, atau tutup SPP bila sisanya tidak dibutuhkan.");
        }
        jdbc.update("UPDATE pr_approval_steps SET status = 'Skipped' WHERE requisition_id = :id AND status IN ('Pending', 'Waiting')", map("id", id));
        jdbc.update("UPDATE rfqs SET status = 'Cancelled', updated_at = " + PrSql.NOW_UTC + " WHERE requisition_id = :id AND status = 'Open'",
                map("id", id));
        jdbc.update("UPDATE purchase_requisitions SET status = 'Cancelled', current_level = NULL, cancelled_at = " + PrSql.NOW_UTC
                + ", close_reason = :r, updated_at = " + PrSql.NOW_UTC + " WHERE id = :id", map("id", id, "r", blankToNull(note)));
        return detail(id, userId, superAdmin);
    }

    /** POST /purchase-requisitions/:id/close — SPP Approved yang sisanya tidak dibutuhkan lagi. */
    @ErpTx
    public Map<String, Object> close(String id, String note, String userId, boolean superAdmin) {
        Map<String, Object> r = header(id, true);
        if (!PrSql.APPROVED.equals(r.get("status"))) {
            throw ErpException.business("Hanya SPP yang sudah disetujui yang bisa ditutup.");
        }
        jdbc.update("UPDATE rfqs SET status = 'Cancelled', updated_at = " + PrSql.NOW_UTC + " WHERE requisition_id = :id AND status = 'Open'",
                map("id", id));
        jdbc.update("UPDATE purchase_requisitions SET status = 'Closed', closed_at = " + PrSql.NOW_UTC + ", close_reason = :r, updated_at = "
                + PrSql.NOW_UTC + " WHERE id = :id", map("id", id, "r", blankToNull(note)));
        return detail(id, userId, superAdmin);
    }

    // ───────────────────────────── PO ─────────────────────────────

    /** Satu baris PO yang akan dibuat dari baris SPP. */
    record PoLine(String requisitionItemId, String inventoryItemId, String itemName, BigDecimal quantity, String unit, BigDecimal rate,
                  BigDecimal discount, BigDecimal taxPct, String description) {
    }

    /**
     * Buat PO dari baris SPP (dipakai PO langsung & RFQ). SPP harus Approved; kuantitas tiap baris ≤ sisa. PO dibuat lewat
     * layanan PO biasa (aturan approval PO tetap berlaku), lalu kuantitasnya dicatat di pr_po_links.
     */
    ObjectNode createPurchaseOrder(Map<String, Object> pr, String partyId, LocalDate date, String warehouseId, LocalDate expected,
                                   BigDecimal paymentTermDays, String quoteRef, String saveAs, List<PoLine> lines, String rfqId, String userId) {
        if (!PrSql.APPROVED.equals(pr.get("status"))) {
            throw ErpException.business("SPP " + pr.get("prNumber") + " belum disetujui atau sudah ditutup.");
        }
        Map<String, BigDecimal> remaining = new HashMap<>();
        for (Map<String, Object> it : items((String) pr.get("id"))) {
            remaining.put((String) it.get("id"), num(it.get("remainingQty")));
        }
        List<PurchaseRequests.PurchaseOrderItemInput> poItems = new ArrayList<>();
        for (PoLine l : lines) {
            BigDecimal left = remaining.get(l.requisitionItemId());
            if (left == null) {
                throw ErpException.business("Baris SPP tidak ditemukan.");
            }
            if (l.quantity().compareTo(left.add(new BigDecimal("0.0005"))) > 0) {
                throw ErpException.business(l.itemName() + ": jumlah dipesan " + qty(l.quantity()).toPlainString() + " melebihi sisa SPP "
                        + qty(left).toPlainString() + " " + l.unit() + ".");
            }
            remaining.put(l.requisitionItemId(), left.subtract(l.quantity()));
            poItems.add(new PurchaseRequests.PurchaseOrderItemInput(l.inventoryItemId(), l.itemName(), Money.round(l.quantity(), 3), l.unit(),
                    Money.round2(Money.nz(l.rate())), Money.nz(l.discount()), Money.nz(l.taxPct()), l.description(), null));
        }
        String notes = "Dari " + pr.get("prNumber") + (has((String) pr.get("purpose")) ? " — " + pr.get("purpose") : "");
        PurchaseRequests.CreatePurchaseOrderRequest req = new PurchaseRequests.CreatePurchaseOrderRequest(date.toString(), partyId,
                expected == null ? null : expected.toString(), notes, null, paymentTermDays, has(warehouseId) ? warehouseId : null,
                blankToNull(quoteRef), null, null, has(saveAs) ? saveAs : "draft", poItems);
        ObjectNode po = purchaseOrders.create(req, userId);
        String poId = po.get("id").asText();
        for (PoLine l : lines) {
            jdbc.update("INSERT INTO pr_po_links (id, requisition_item_id, purchase_order_id, rfq_id, quantity) VALUES (:id, :item, :po, :rfq, :qty)",
                    map("id", UUID.randomUUID().toString(), "item", l.requisitionItemId(), "po", poId, "rfq", rfqId, "qty", Money.round(l.quantity(), 3)));
        }
        log.info("Purchase order created from requisition pr={} po={} lines={} rfq={}", pr.get("prNumber"), po.path("poNumber").asText(),
                lines.size(), rfqId);
        return po;
    }

    /** POST /purchase-requisitions/:id/purchase-orders — PO langsung ke satu pemasok. */
    @ErpTx
    public Map<String, Object> toPurchaseOrder(String id, ToPoInput b, String userId) {
        Map<String, Object> pr = header(id, true);
        Map<String, Map<String, Object>> byId = new HashMap<>();
        items(id).forEach(it -> byId.put((String) it.get("id"), it));
        List<PoLine> lines = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (ToPoLine l : b.lines()) {
            Map<String, Object> it = byId.get(l.requisitionItemId());
            if (it == null) {
                throw ErpException.business("Baris SPP tidak ditemukan.");
            }
            if (!seen.add(l.requisitionItemId())) {
                throw ErpException.business("Baris " + it.get("itemName") + " dipilih lebih dari sekali.");
            }
            lines.add(new PoLine(l.requisitionItemId(), (String) it.get("inventoryItemId"), (String) it.get("itemName"), l.quantity(),
                    (String) it.get("unit"), l.rate() != null ? l.rate() : num(it.get("estimatedRate")), l.discount(), l.taxPct(),
                    pr.get("prNumber") + (has((String) it.get("notes")) ? " · " + it.get("notes") : "")));
        }
        LocalDate expected = has(b.expectedDeliveryDate()) ? PrSql.date(b.expectedDeliveryDate(), "Tanggal kirim")
                : pr.get("neededBy") == null ? null : LocalDate.parse((String) pr.get("neededBy"));
        ObjectNode po = createPurchaseOrder(pr, b.partyId(), PrSql.date(b.date(), "Tanggal PO"),
                has(b.warehouseId()) ? b.warehouseId() : (String) pr.get("warehouseId"), expected, b.paymentTermDays(), b.supplierQuoteRef(),
                b.saveAs(), lines, null, userId);
        return map("purchaseOrderId", po.get("id").asText(), "poNumber", po.path("poNumber").asText(), "status", po.path("status").asText(),
                "approvalRequestId", po.path("approvalRequestId").isNull() ? null : po.path("approvalRequestId").asText());
    }
}
