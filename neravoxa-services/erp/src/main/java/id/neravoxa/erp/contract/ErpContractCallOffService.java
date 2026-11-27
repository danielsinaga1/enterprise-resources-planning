package id.neravoxa.erp.contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.core.Money;
import id.neravoxa.erp.purchase.ErpPurchaseOrderService;
import id.neravoxa.erp.purchase.PurchaseRequests;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static id.neravoxa.erp.contract.ContractSql.EPS;
import static id.neravoxa.erp.contract.ContractSql.HUNDRED;
import static id.neravoxa.erp.contract.ContractSql.day;
import static id.neravoxa.erp.contract.ContractSql.dmy;
import static id.neravoxa.erp.contract.ContractSql.money;
import static id.neravoxa.erp.contract.ContractSql.num;
import static id.neravoxa.erp.contract.ContractSql.number;
import static id.neravoxa.erp.contract.ContractSql.p;
import static id.neravoxa.erp.contract.ContractSql.parseDay;
import static id.neravoxa.erp.contract.ContractSql.text;

/**
 * PO "call-off" dari kontrak pasokan: baris PO memakai harga, satuan, dan barang baris kontrak dan menautkan contract_line_id,
 * sehingga validasi kontrak (sisa komitmen, plafon, masa berlaku) dijalankan Purchase Order sendiri.
 */
@Service
public class ErpContractCallOffService {

    private final NamedParameterJdbcTemplate jdbc;
    private final ErpPurchaseOrderService orders;

    public ErpContractCallOffService(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc, ErpPurchaseOrderService orders) {
        this.jdbc = jdbc;
        this.orders = orders;
    }

    /**
     * POST /purchase-contracts/{id}/purchase-orders — body {@code { date, expectedDeliveryDate?, warehouseId?, notes?, taxPct?,
     * saveAs: draft|submit, items: [{ contractLineId, quantity }] }} → PO yang dibuat (seperti POST /purchase-orders).
     */
    @ErpTx
    public ObjectNode callOff(String contractId, JsonNode body, String userId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, contract_number, kind, status, party_id, reference_no, payment_term_days, tax_pct, "
                + day("start_date") + " AS start_date, " + day("end_date") + " AS end_date FROM purchase_contracts WHERE id = :id FOR UPDATE",
                p("id", contractId));
        if (rows.isEmpty()) {
            throw ErpException.notFound("Kontrak tidak ditemukan.");
        }
        Map<String, Object> c = rows.get(0);
        if (!"Supply".equals(c.get("kind"))) {
            throw ErpException.business("PO hanya bisa dibuat dari kontrak pasokan; subkontrak ditagih lewat sertifikat progres.");
        }
        if (!"Active".equals(c.get("status"))) {
            throw ErpException.business("Kontrak belum aktif atau sudah selesai.");
        }
        LocalDate date = ContractSql.date(body, "date", "Tanggal PO");
        if (date == null) {
            throw ErpException.business("Tanggal PO wajib diisi.");
        }
        LocalDate start = parseDay(c.get("start_date"));
        LocalDate end = parseDay(c.get("end_date"));
        if (date.isBefore(start) || date.isAfter(end)) {
            throw ErpException.business("Tanggal PO di luar masa berlaku kontrak (" + dmy(start) + " – " + dmy(end) + ").");
        }
        BigDecimal taxPct = number(body, "taxPct", "PPN");
        if (taxPct == null) {
            taxPct = num(c.get("tax_pct"));
        }
        if (taxPct.signum() < 0 || taxPct.compareTo(HUNDRED) > 0) {
            throw ErpException.business("PPN harus 0 sampai 100 persen.");
        }
        String saveAs = text(body, "saveAs", 10, "Simpan sebagai");
        if (saveAs == null) {
            saveAs = "draft";
        }
        if (!List.of("draft", "submit").contains(saveAs)) {
            throw ErpException.business("Simpan sebagai harus draft atau submit.");
        }
        JsonNode arr = body == null ? null : body.get("items");
        if (arr == null || !arr.isArray() || arr.isEmpty()) {
            throw ErpException.business("Pilih minimal satu baris kontrak untuk dipesan.");
        }
        Map<String, Map<String, Object>> lines = new LinkedHashMap<>();
        for (Map<String, Object> l : jdbc.queryForList("SELECT id, line_no, inventory_item_id, description, unit, rate FROM purchase_contract_lines "
                + "WHERE contract_id = :c ORDER BY line_no", p("c", contractId))) {
            lines.put((String) l.get("id"), l);
        }
        List<PurchaseRequests.PurchaseOrderItemInput> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JsonNode it : arr) {
            String lineId = text(it, "contractLineId", 64, "Baris kontrak");
            Map<String, Object> l = lineId == null ? null : lines.get(lineId);
            if (l == null) {
                throw ErpException.business("Baris kontrak tidak ditemukan di kontrak ini.");
            }
            if (!seen.add(lineId)) {
                throw ErpException.business("Baris " + l.get("description") + " dipilih dua kali.");
            }
            BigDecimal quantity = number(it, "quantity", "Kuantitas " + l.get("description"));
            if (quantity == null || quantity.compareTo(EPS) < 0) {
                throw ErpException.business("Kuantitas " + l.get("description") + " harus lebih dari 0.");
            }
            items.add(new PurchaseRequests.PurchaseOrderItemInput((String) l.get("inventory_item_id"), (String) l.get("description"),
                    Money.round(quantity, 3), (String) l.get("unit"), money(l.get("rate")), BigDecimal.ZERO, Money.round2(taxPct),
                    "Kontrak " + c.get("contract_number") + " baris " + l.get("line_no"), lineId));
        }
        Integer term = c.get("payment_term_days") == null ? null : ((Number) c.get("payment_term_days")).intValue();
        String ref = c.get("reference_no") == null ? (String) c.get("contract_number")
                : c.get("contract_number") + " / " + c.get("reference_no");
        PurchaseRequests.CreatePurchaseOrderRequest req = new PurchaseRequests.CreatePurchaseOrderRequest(date.toString(),
                (String) c.get("party_id"), text(body, "expectedDeliveryDate", 40, "Tanggal kirim"),
                text(body, "notes", 2000, "Catatan") != null ? text(body, "notes", 2000, "Catatan") : "Call-off kontrak " + c.get("contract_number"),
                null, term == null ? null : BigDecimal.valueOf(term), text(body, "warehouseId", 64, "Gudang"),
                ref.length() > 100 ? ref.substring(0, 100) : ref, BigDecimal.ZERO, null, saveAs, items);
        return orders.create(req, userId);
    }
}
