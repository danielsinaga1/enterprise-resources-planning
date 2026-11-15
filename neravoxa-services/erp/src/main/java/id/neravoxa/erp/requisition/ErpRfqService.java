package id.neravoxa.erp.requisition;

import com.fasterxml.jackson.databind.node.ObjectNode;
import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.ListQuery;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.core.accounting.ErpDocumentNumberService;
import id.neravoxa.erp.requisition.ErpRequisitionService.PoLine;
import id.neravoxa.erp.requisition.PrRequests.AwardInput;
import id.neravoxa.erp.requisition.PrRequests.AwardLine;
import id.neravoxa.erp.requisition.PrRequests.PriceInput;
import id.neravoxa.erp.requisition.PrRequests.QuoteInput;
import id.neravoxa.erp.requisition.PrRequests.RfqInput;
import id.neravoxa.erp.requisition.PrRequests.RfqPoInput;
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
import static id.neravoxa.erp.requisition.PrSql.map;
import static id.neravoxa.erp.requisition.PrSql.num;
import static id.neravoxa.erp.requisition.PrSql.qty;

/**
 * Permintaan Penawaran Harga (RFQ-YYYYMM-NNNN) dari SPP yang sudah disetujui.
 *
 * <pre>
 *   Alur   : buat RFQ (baris SPP yang masih bersisa + daftar pemasok) → catat penawaran tiap pemasok (harga per baris,
 *            waktu kirim, masa berlaku) → bandingkan (harga terendah per baris ditandai) → tentukan pemenang per baris
 *            (manual atau otomatis termurah) → buat PO per pemasok pemenang (status RFQ Awarded).
 *   Batal  : RFQ Open bisa dibatalkan; SPP yang dibatalkan/ditutup ikut membatalkan RFQ Open-nya.
 * </pre>
 */
@Slf4j
@Service
public class ErpRfqService {

    private static final String HEADER = "q.id, q.rfq_number AS \"rfqNumber\", " + day("q.date") + " AS \"date\", " + day("q.due_date")
            + " AS \"dueDate\", q.requisition_id AS \"requisitionId\", r.pr_number AS \"prNumber\", q.status, q.notes, "
            + "(SELECT CAST(count(*) AS int) FROM rfq_suppliers s WHERE s.rfq_id = q.id) AS \"supplierCount\", "
            + "(SELECT CAST(count(*) AS int) FROM rfq_suppliers s WHERE s.rfq_id = q.id AND s.status = 'Quoted') AS \"quotedCount\", "
            + "(SELECT CAST(count(*) AS int) FROM rfq_items i WHERE i.rfq_id = q.id) AS \"itemCount\"";
    private static final String FROM = " FROM rfqs q LEFT JOIN purchase_requisitions r ON r.id = q.requisition_id";

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpDocumentNumberService numbers;
    private final ErpRequisitionService requisitions;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpRfqService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpDocumentNumberService numbers,
                         ErpRequisitionService requisitions) {
        this.jdbc = jdbc;
        this.numbers = numbers;
        this.requisitions = requisitions;
    }

    /** GET /rfqs → { data, total, page, limit }. */
    @ErpTx(readOnly = true)
    public Map<String, Object> list(Map<String, String> query) {
        ListQuery.Paging paging = ListQuery.paging(query, 50, 200);
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        String status = ListQuery.str(query, "status");
        if (status != null) {
            where.append(" AND q.status = :status");
            p.put("status", status);
        }
        String requisitionId = ListQuery.str(query, "requisitionId");
        if (requisitionId != null) {
            where.append(" AND q.requisition_id = :pr");
            p.put("pr", requisitionId);
        }
        String search = ListQuery.str(query, "search");
        if (search != null) {
            where.append(" AND (q.rfq_number ILIKE :like OR r.pr_number ILIKE :like OR EXISTS (SELECT 1 FROM rfq_suppliers s "
                    + "JOIN parties pp ON pp.id = s.party_id WHERE s.rfq_id = q.id AND pp.name ILIKE :like))");
            p.put("like", "%" + search + "%");
        }
        Integer total = jdbc.queryForObject("SELECT CAST(count(*) AS int)" + FROM + where, p, Integer.class);
        p.put("limit", paging.limit());
        p.put("offset", paging.skip());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + HEADER + FROM + where
                + " ORDER BY q.date DESC, q.rfq_number DESC LIMIT :limit OFFSET :offset", p);
        return ListQuery.result(rows, total == null ? 0 : total, paging);
    }

    private Map<String, Object> header(String id, boolean lock) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + HEADER + FROM + " WHERE q.id = :id" + (lock ? " FOR UPDATE OF q" : ""),
                map("id", id));
        if (rows.isEmpty()) {
            throw ErpException.notFound("RFQ tidak ditemukan.");
        }
        return rows.get(0);
    }

    /** GET /rfqs/:id — header, pemasok (penawaran), baris dengan harga per pemasok, termurah, dan pemenang. */
    @ErpTx(readOnly = true)
    public Map<String, Object> detail(String id) {
        Map<String, Object> q = header(id, false);
        List<Map<String, Object>> suppliers = jdbc.queryForList("SELECT s.id, s.party_id AS \"partyId\", pp.name AS \"partyName\", s.status, "
                + "s.quote_ref AS \"quoteRef\", " + day("s.quote_date") + " AS \"quoteDate\", " + day("s.valid_until") + " AS \"validUntil\", "
                + "s.lead_days AS \"leadDays\", s.payment_term_days AS \"paymentTermDays\", s.notes FROM rfq_suppliers s "
                + "JOIN parties pp ON pp.id = s.party_id WHERE s.rfq_id = :id ORDER BY pp.name", map("id", id));
        List<Map<String, Object>> items = jdbc.queryForList("SELECT i.id, i.line_no AS \"lineNo\", i.requisition_item_id AS \"requisitionItemId\", "
                + "i.inventory_item_id AS \"inventoryItemId\", i.item_name AS \"itemName\", i.quantity, i.unit, "
                + "i.awarded_supplier_id AS \"awardedSupplierId\", i.purchase_order_id AS \"purchaseOrderId\", po.po_number AS \"poNumber\", "
                + "po.status AS \"poStatus\" FROM rfq_items i LEFT JOIN purchase_orders po ON po.id = i.purchase_order_id "
                + "WHERE i.rfq_id = :id ORDER BY i.line_no", map("id", id));
        Map<String, List<Map<String, Object>>> quotes = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT x.rfq_item_id, x.rfq_supplier_id AS \"rfqSupplierId\", x.unit_price AS \"unitPrice\", "
                + "x.tax_pct AS \"taxPct\", x.notes FROM rfq_quotes x JOIN rfq_items i ON i.id = x.rfq_item_id WHERE i.rfq_id = :id", map("id", id))) {
            quotes.computeIfAbsent((String) r.remove("rfq_item_id"), k -> new ArrayList<>()).add(r);
        }
        Map<String, BigDecimal> supplierTotals = new LinkedHashMap<>();
        for (Map<String, Object> it : items) {
            BigDecimal q2 = num(it.get("quantity"));
            List<Map<String, Object>> list = quotes.getOrDefault((String) it.get("id"), List.of());
            String lowest = null;
            BigDecimal lowestPrice = null;
            for (Map<String, Object> x : list) {
                BigDecimal price = num(x.get("unitPrice"));
                x.put("amount", Money.round2(price.multiply(q2)));
                supplierTotals.merge((String) x.get("rfqSupplierId"), Money.round2(price.multiply(q2)), BigDecimal::add);
                if (lowestPrice == null || price.compareTo(lowestPrice) < 0) {
                    lowestPrice = price;
                    lowest = (String) x.get("rfqSupplierId");
                }
            }
            it.put("quantity", qty(q2));
            it.put("quotes", list);
            it.put("lowestSupplierId", lowest);
        }
        suppliers.forEach(s -> s.put("quotedTotal", supplierTotals.get((String) s.get("id"))));
        q.put("suppliers", suppliers);
        q.put("items", items);
        return q;
    }

    /** POST /rfqs — baris default: semua baris SPP yang masih bersisa (kuantitas = sisa). */
    @ErpTx
    public Map<String, Object> create(RfqInput b, String userId) {
        Map<String, Object> pr = requisitions.header(b.requisitionId(), true);
        if (!PrSql.APPROVED.equals(pr.get("status"))) {
            throw ErpException.business("RFQ hanya bisa dibuat dari SPP yang sudah disetujui.");
        }
        Set<String> wanted = b.requisitionItemIds() == null || b.requisitionItemIds().isEmpty() ? null : new LinkedHashSet<>(b.requisitionItemIds());
        List<Map<String, Object>> lines = new ArrayList<>();
        for (Map<String, Object> it : requisitions.items(b.requisitionId())) {
            if ((wanted == null || wanted.contains((String) it.get("id"))) && num(it.get("remainingQty")).signum() > 0) {
                lines.add(it);
            }
        }
        if (wanted != null && lines.size() != wanted.size()) {
            throw ErpException.business("Sebagian baris SPP tidak ditemukan atau sudah dipesan penuh.");
        }
        if (lines.isEmpty()) {
            throw ErpException.business("Semua baris SPP sudah dipesan.");
        }
        List<String> suppliers = new ArrayList<>(new LinkedHashSet<>(b.supplierIds()));
        assertSuppliers(suppliers);
        LocalDate date = PrSql.date(b.date(), "Tanggal RFQ");
        String id = UUID.randomUUID().toString();
        String number = numbers.generateFor("RFQ", ErpDates.utcStartOfDay(date), "rfqs", "rfq_number");
        jdbc.update("INSERT INTO rfqs (id, rfq_number, date, due_date, requisition_id, status, notes, created_by_id, created_at, updated_at) "
                + "VALUES (:id, :no, CAST(:date AS date), CAST(:due AS date), :pr, 'Open', :notes, :uid, " + PrSql.NOW_UTC + ", " + PrSql.NOW_UTC + ")",
                map("id", id, "no", number, "date", date.toString(),
                        "due", has(b.dueDate()) ? PrSql.date(b.dueDate(), "Batas penawaran").toString() : null,
                        "pr", b.requisitionId(), "notes", blankToNull(b.notes()), "uid", userId));
        int no = 1;
        for (Map<String, Object> it : lines) {
            jdbc.update("INSERT INTO rfq_items (id, rfq_id, requisition_item_id, line_no, inventory_item_id, item_name, quantity, unit) "
                    + "VALUES (:id, :rfq, :pri, :no, :inv, :name, :qty, :unit)",
                    map("id", UUID.randomUUID().toString(), "rfq", id, "pri", it.get("id"), "no", no++, "inv", it.get("inventoryItemId"),
                            "name", it.get("itemName"), "qty", it.get("remainingQty"), "unit", it.get("unit")));
        }
        for (String partyId : suppliers) {
            jdbc.update("INSERT INTO rfq_suppliers (id, rfq_id, party_id, status) VALUES (:id, :rfq, :p, 'Invited')",
                    map("id", UUID.randomUUID().toString(), "rfq", id, "p", partyId));
        }
        log.info("RFQ created id={} number={} pr={} lines={} suppliers={}", id, number, pr.get("prNumber"), lines.size(), suppliers.size());
        return detail(id);
    }

    private void assertSuppliers(List<String> partyIds) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, name, party_type, is_active FROM parties WHERE id IN (:ids)",
                map("ids", partyIds));
        if (rows.size() != partyIds.size()) {
            throw ErpException.business("Sebagian pemasok tidak ditemukan.");
        }
        for (Map<String, Object> r : rows) {
            if (!Boolean.TRUE.equals(r.get("is_active"))) {
                throw ErpException.business("Pemasok " + r.get("name") + " tidak aktif.");
            }
            if (!"Supplier".equals(r.get("party_type")) && !"Both".equals(r.get("party_type"))) {
                throw ErpException.business(r.get("name") + " bukan pemasok.");
            }
        }
    }

    private void requireOpen(Map<String, Object> q) {
        if (!"Open".equals(q.get("status"))) {
            throw ErpException.business("RFQ " + q.get("rfqNumber") + " sudah " + ("Awarded".equals(q.get("status")) ? "dibuatkan PO." : "dibatalkan."));
        }
    }

    /** POST /rfqs/:id/suppliers — tambah pemasok. */
    @ErpTx
    public Map<String, Object> addSupplier(String id, String partyId) {
        requireOpen(header(id, true));
        assertSuppliers(List.of(partyId));
        Integer dup = jdbc.queryForObject("SELECT CAST(count(*) AS int) FROM rfq_suppliers WHERE rfq_id = :id AND party_id = :p",
                map("id", id, "p", partyId), Integer.class);
        if (dup != null && dup > 0) {
            throw ErpException.business("Pemasok sudah ada di RFQ ini.");
        }
        jdbc.update("INSERT INTO rfq_suppliers (id, rfq_id, party_id, status) VALUES (:sid, :id, :p, 'Invited')",
                map("sid", UUID.randomUUID().toString(), "id", id, "p", partyId));
        return detail(id);
    }

    /** PUT /rfqs/:id/suppliers/:supplierId — catat penawaran (harga per baris) atau tandai pemasok menolak. */
    @ErpTx
    public Map<String, Object> saveQuote(String id, String supplierId, QuoteInput b) {
        requireOpen(header(id, true));
        List<String> sup = jdbc.queryForList("SELECT id FROM rfq_suppliers WHERE id = :s AND rfq_id = :id", map("s", supplierId, "id", id), String.class);
        if (sup.isEmpty()) {
            throw ErpException.notFound("Pemasok RFQ tidak ditemukan.");
        }
        Set<String> itemIds = new LinkedHashSet<>(jdbc.queryForList("SELECT id FROM rfq_items WHERE rfq_id = :id", map("id", id), String.class));
        boolean declined = Boolean.TRUE.equals(b.declined());
        jdbc.update("DELETE FROM rfq_quotes WHERE rfq_supplier_id = :s", map("s", supplierId));
        int priced = 0;
        if (!declined && b.prices() != null) {
            Set<String> seen = new LinkedHashSet<>();
            for (PriceInput p : b.prices()) {
                if (!itemIds.contains(p.rfqItemId())) {
                    throw ErpException.business("Baris RFQ tidak ditemukan.");
                }
                if (p.unitPrice() == null) {
                    continue;
                }
                if (!seen.add(p.rfqItemId())) {
                    throw ErpException.business("Harga satu baris dicatat lebih dari sekali.");
                }
                jdbc.update("INSERT INTO rfq_quotes (id, rfq_supplier_id, rfq_item_id, unit_price, tax_pct, notes) VALUES (:id, :s, :i, :price, :tax, :notes)",
                        map("id", UUID.randomUUID().toString(), "s", supplierId, "i", p.rfqItemId(), "price", Money.round2(p.unitPrice()),
                                "tax", Money.round2(Money.nz(p.taxPct())), "notes", blankToNull(p.notes())));
                priced++;
            }
        }
        if (!declined && priced == 0) {
            throw ErpException.business("Isi harga minimal satu baris, atau tandai pemasok menolak.");
        }
        // Pemasok yang menolak tidak boleh tetap menjadi pemenang.
        if (declined) {
            jdbc.update("UPDATE rfq_items SET awarded_supplier_id = NULL WHERE rfq_id = :id AND awarded_supplier_id = :s AND purchase_order_id IS NULL",
                    map("id", id, "s", supplierId));
        }
        jdbc.update("UPDATE rfq_suppliers SET status = :st, quote_ref = :ref, quote_date = CAST(:qd AS date), valid_until = CAST(:vu AS date), "
                + "lead_days = :lead, payment_term_days = :term, notes = :notes, updated_at = " + PrSql.NOW_UTC + " WHERE id = :s",
                map("st", declined ? "Declined" : "Quoted", "ref", blankToNull(b.quoteRef()),
                        "qd", has(b.quoteDate()) ? PrSql.date(b.quoteDate(), "Tanggal penawaran").toString() : null,
                        "vu", has(b.validUntil()) ? PrSql.date(b.validUntil(), "Berlaku sampai").toString() : null,
                        "lead", b.leadDays(), "term", b.paymentTermDays(), "notes", blankToNull(b.notes()), "s", supplierId));
        return detail(id);
    }

    /** PUT /rfqs/:id/award — pemenang per baris (hanya pemasok yang memberi harga baris itu). */
    @ErpTx
    public Map<String, Object> award(String id, AwardInput b) {
        requireOpen(header(id, true));
        Map<String, Object> d = detail(id);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) d.get("items");
        Map<String, Map<String, Object>> byId = new HashMap<>();
        items.forEach(i -> byId.put((String) i.get("id"), i));
        Map<String, String> choice = new LinkedHashMap<>();
        if (Boolean.TRUE.equals(b.auto())) {
            for (Map<String, Object> it : items) {
                if (it.get("purchaseOrderId") == null && it.get("lowestSupplierId") != null) {
                    choice.put((String) it.get("id"), (String) it.get("lowestSupplierId"));
                }
            }
            if (choice.isEmpty()) {
                throw ErpException.business("Belum ada penawaran harga untuk ditentukan pemenangnya.");
            }
        } else {
            for (AwardLine a : b.awards()) {
                Map<String, Object> it = byId.get(a.rfqItemId());
                if (it == null) {
                    throw ErpException.business("Baris RFQ tidak ditemukan.");
                }
                if (it.get("purchaseOrderId") != null) {
                    throw ErpException.business(it.get("itemName") + " sudah dibuatkan PO.");
                }
                if (has(a.rfqSupplierId())) {
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> quotes = (List<Map<String, Object>>) it.get("quotes");
                    boolean quoted = quotes.stream().anyMatch(x -> a.rfqSupplierId().equals(x.get("rfqSupplierId")));
                    if (!quoted) {
                        throw ErpException.business("Pemenang " + it.get("itemName") + " harus pemasok yang memberi harga.");
                    }
                }
                choice.put(a.rfqItemId(), blankToNull(a.rfqSupplierId()));
            }
        }
        choice.forEach((itemId, supplierId) -> jdbc.update("UPDATE rfq_items SET awarded_supplier_id = :s WHERE id = :i",
                map("s", supplierId, "i", itemId)));
        return detail(id);
    }

    /** POST /rfqs/:id/purchase-orders — satu PO per pemasok pemenang, harga dari penawarannya. */
    @ErpTx
    public Map<String, Object> createPurchaseOrders(String id, RfqPoInput b, String userId) {
        Map<String, Object> q = header(id, true);
        requireOpen(q);
        if (q.get("requisitionId") == null) {
            throw ErpException.business("RFQ tidak tertaut ke SPP.");
        }
        Map<String, Object> pr = requisitions.header((String) q.get("requisitionId"), true);
        Map<String, Object> d = detail(id);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) d.get("items");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> suppliers = (List<Map<String, Object>>) d.get("suppliers");
        Map<String, Map<String, Object>> supplierById = new HashMap<>();
        suppliers.forEach(s -> supplierById.put((String) s.get("id"), s));
        Map<String, BigDecimal> remaining = new HashMap<>();
        requisitions.items((String) q.get("requisitionId")).forEach(it -> remaining.put((String) it.get("id"), num(it.get("remainingQty"))));

        Map<String, List<Map<String, Object>>> bySupplier = new LinkedHashMap<>();
        for (Map<String, Object> it : items) {
            if (it.get("purchaseOrderId") == null && it.get("awardedSupplierId") != null) {
                bySupplier.computeIfAbsent((String) it.get("awardedSupplierId"), k -> new ArrayList<>()).add(it);
            }
        }
        if (bySupplier.isEmpty()) {
            throw ErpException.business("Tentukan pemenang minimal satu baris dulu.");
        }
        LocalDate date = PrSql.date(b.date(), "Tanggal PO");
        LocalDate expected = has(b.expectedDeliveryDate()) ? PrSql.date(b.expectedDeliveryDate(), "Tanggal kirim")
                : pr.get("neededBy") == null ? null : LocalDate.parse((String) pr.get("neededBy"));
        List<Map<String, Object>> created = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : bySupplier.entrySet()) {
            Map<String, Object> sup = supplierById.get(e.getKey());
            List<PoLine> lines = new ArrayList<>();
            for (Map<String, Object> it : e.getValue()) {
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> quotes = (List<Map<String, Object>>) it.get("quotes");
                Map<String, Object> quote = quotes.stream().filter(x -> e.getKey().equals(x.get("rfqSupplierId"))).findFirst()
                        .orElseThrow(() -> ErpException.business("Penawaran pemenang " + it.get("itemName") + " tidak ditemukan."));
                String prItem = (String) it.get("requisitionItemId");
                BigDecimal left = remaining.getOrDefault(prItem, BigDecimal.ZERO);
                BigDecimal quantity = num(it.get("quantity")).min(left);
                if (quantity.signum() <= 0) {
                    throw ErpException.business(it.get("itemName") + " sudah dipesan penuh di SPP.");
                }
                remaining.put(prItem, left.subtract(quantity));
                lines.add(new PoLine(prItem, (String) it.get("inventoryItemId"), (String) it.get("itemName"), quantity, (String) it.get("unit"),
                        num(quote.get("unitPrice")), BigDecimal.ZERO, num(quote.get("taxPct")), q.get("rfqNumber") + " · " + pr.get("prNumber")));
            }
            Integer term = sup.get("paymentTermDays") == null ? null : ((Number) sup.get("paymentTermDays")).intValue();
            ObjectNode po = requisitions.createPurchaseOrder(pr, (String) sup.get("partyId"), date,
                    has(b.warehouseId()) ? b.warehouseId() : (String) pr.get("warehouseId"), expected,
                    term == null ? null : BigDecimal.valueOf(term), (String) sup.get("quoteRef"), b.saveAs(), lines, id, userId);
            String poId = po.get("id").asText();
            for (Map<String, Object> it : e.getValue()) {
                jdbc.update("UPDATE rfq_items SET purchase_order_id = :po WHERE id = :i", map("po", poId, "i", it.get("id")));
            }
            created.add(map("purchaseOrderId", poId, "poNumber", po.path("poNumber").asText(), "partyName", sup.get("partyName"),
                    "status", po.path("status").asText()));
        }
        jdbc.update("UPDATE rfqs SET status = 'Awarded', updated_at = " + PrSql.NOW_UTC + " WHERE id = :id", map("id", id));
        log.info("RFQ awarded id={} purchaseOrders={}", id, created.size());
        Map<String, Object> out = detail(id);
        out.put("createdPurchaseOrders", created);
        return out;
    }

    /** POST /rfqs/:id/cancel. */
    @ErpTx
    public Map<String, Object> cancel(String id) {
        requireOpen(header(id, true));
        jdbc.update("UPDATE rfqs SET status = 'Cancelled', updated_at = " + PrSql.NOW_UTC + " WHERE id = :id", map("id", id));
        return detail(id);
    }
}
