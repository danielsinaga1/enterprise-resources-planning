package id.neravoxa.erp.contract;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static id.neravoxa.erp.contract.ContractSql.EPS;
import static id.neravoxa.erp.contract.ContractSql.day;
import static id.neravoxa.erp.contract.ContractSql.dmy;
import static id.neravoxa.erp.contract.ContractSql.money;
import static id.neravoxa.erp.contract.ContractSql.num;
import static id.neravoxa.erp.contract.ContractSql.p;
import static id.neravoxa.erp.contract.ContractSql.parseDay;
import static id.neravoxa.erp.contract.ContractSql.plain;
import static id.neravoxa.erp.contract.ContractSql.rupiah;

/**
 * Tautan baris PO ke baris kontrak payung (purchase_order_items.contract_line_id) dan validasinya. Dipanggil Purchase Order
 * saat dibuat/diubah (tanpa ketergantungan balik ke service PO).
 *
 * <pre>
 *   Pemakaian baris kontrak = kuantitas baris PO non-batal; PO yang ditutup dihitung sebesar kuantitas diterima.
 *   Syarat baris PO tertaut: kontrak jenis pasokan & Active, tanggal PO dalam masa berlaku, pemasok PO = pemasok kontrak,
 *   barang & satuan = baris kontrak, harga ≤ harga kontrak, total pemakaian ≤ kuantitas komitmen, total nilai PO kontrak ≤ plafon.
 * </pre>
 */
@Service
public class ErpContractPoGuard {

    /** Ekspresi pemakaian kuantitas & nilai (sebelum PPN) baris PO; alias poi/po. */
    static final String USED_QTY = "CASE WHEN po.closed_at IS NOT NULL THEN poi.qty_received ELSE poi.quantity END";
    /** Nilai sebelum PPN (estimated_amount baris PO sudah termasuk PPN). */
    static final String USED_VALUE = "round((" + USED_QTY + ") * poi.estimated_rate * (1 - poi.discount / 100), 2)";

    private final NamedParameterJdbcTemplate jdbc;

    public ErpContractPoGuard(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Pasang contract_line_id pada baris PO yang baru dibuat (urutan sama dengan input) lalu validasi seluruh baris tertaut
     * PO itu. {@code contractLineIds} boleh berisi null (baris tanpa kontrak).
     */
    public void applyLinks(String poId, List<String> itemIds, List<String> contractLineIds) {
        boolean any = false;
        for (int i = 0; i < itemIds.size() && i < contractLineIds.size(); i++) {
            String lineId = contractLineIds.get(i);
            if (lineId != null && !lineId.isBlank()) {
                jdbc.update("UPDATE purchase_order_items SET contract_line_id = :c WHERE id = :id", p("c", lineId, "id", itemIds.get(i)));
                any = true;
            }
        }
        if (any) {
            validatePurchaseOrder(poId);
        }
    }

    /** Validasi semua baris PO yang tertaut kontrak (dipanggil setelah baris tersimpan). */
    public void validatePurchaseOrder(String poId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT poi.id, poi.item_name, poi.estimated_rate, poi.contract_line_id, "
                + "poi.inventory_item_id AS po_item, poi.unit AS po_unit, l.inventory_item_id AS contract_item, "
                + day("po.date") + " AS po_date, po.party_id AS po_party, po.status AS po_status, l.contract_id, l.rate AS contract_rate, "
                + "l.quantity AS committed, l.unit, l.description, c.contract_number, c.kind, c.status, c.party_id, c.value_cap, "
                + day("c.start_date") + " AS start_date, " + day("c.end_date") + " AS end_date "
                + "FROM purchase_order_items poi JOIN purchase_orders po ON po.id = poi.purchase_order_id "
                + "JOIN purchase_contract_lines l ON l.id = poi.contract_line_id JOIN purchase_contracts c ON c.id = l.contract_id "
                + "WHERE poi.purchase_order_id = :po", p("po", poId));
        if (rows.isEmpty() || "Cancelled".equals(rows.get(0).get("po_status"))) {
            return;
        }
        Set<String> lineIds = new LinkedHashSet<>();
        Set<String> contractIds = new LinkedHashSet<>();
        for (Map<String, Object> r : rows) {
            String where = "Baris PO " + r.get("item_name") + ": ";
            String no = (String) r.get("contract_number");
            if (!"Supply".equals(r.get("kind"))) {
                throw ErpException.business(where + "kontrak " + no + " adalah subkontrak pekerjaan, bukan kontrak pasokan.");
            }
            if (!"Active".equals(r.get("status"))) {
                throw ErpException.business(where + "kontrak " + no + " tidak aktif.");
            }
            LocalDate poDate = parseDay(r.get("po_date"));
            LocalDate start = parseDay(r.get("start_date"));
            LocalDate end = parseDay(r.get("end_date"));
            if (poDate.isBefore(start) || poDate.isAfter(end)) {
                throw ErpException.business(where + "tanggal PO di luar masa berlaku kontrak " + no + " (" + dmy(start) + " – " + dmy(end) + ").");
            }
            if (!Objects.equals(r.get("po_party"), r.get("party_id"))) {
                throw ErpException.business(where + "pemasok PO berbeda dengan pemasok kontrak " + no + ".");
            }
            if (r.get("contract_item") != null && !Objects.equals(r.get("contract_item"), r.get("po_item"))) {
                throw ErpException.business(where + "barang harus sama dengan baris kontrak " + no + " (" + r.get("description") + ").");
            }
            if (!String.valueOf(r.get("unit")).trim().equalsIgnoreCase(String.valueOf(r.get("po_unit")).trim())) {
                throw ErpException.business(where + "satuan harus sama dengan kontrak " + no + " (" + r.get("unit") + ").");
            }
            BigDecimal rate = num(r.get("estimated_rate"));
            BigDecimal contractRate = num(r.get("contract_rate"));
            if (rate.subtract(contractRate).compareTo(new BigDecimal("0.005")) > 0) {
                throw ErpException.business(where + "harga " + rupiah(rate) + " melebihi harga kontrak " + no + " " + rupiah(contractRate) + ".");
            }
            lineIds.add((String) r.get("contract_line_id"));
            contractIds.add((String) r.get("contract_id"));
        }
        Map<String, BigDecimal[]> usage = lineUsage(lineIds);
        for (Map<String, Object> r : rows) {
            if (r.get("committed") == null) {
                continue;
            }
            BigDecimal committed = num(r.get("committed"));
            BigDecimal used = usage.getOrDefault((String) r.get("contract_line_id"), new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO})[0];
            if (used.subtract(committed).compareTo(EPS) > 0) {
                BigDecimal thisPo = jdbc.queryForObject("SELECT COALESCE(SUM(poi.quantity), 0) FROM purchase_order_items poi "
                        + "WHERE poi.purchase_order_id = :po AND poi.contract_line_id = :l", p("po", poId, "l", r.get("contract_line_id")), BigDecimal.class);
                BigDecimal remaining = committed.subtract(used.subtract(num(thisPo))).max(BigDecimal.ZERO);
                throw ErpException.business("Baris PO " + r.get("item_name") + ": kuantitas melebihi sisa kontrak " + r.get("contract_number")
                        + " — sisa " + plain(remaining) + " " + r.get("unit") + ".");
            }
        }
        for (String contractId : contractIds) {
            Map<String, Object> c = rows.stream().filter(r -> contractId.equals(r.get("contract_id"))).findFirst().orElseThrow();
            if (c.get("value_cap") == null) {
                continue;
            }
            BigDecimal cap = num(c.get("value_cap"));
            BigDecimal used = contractUsedValue(contractId);
            if (used.subtract(cap).compareTo(new BigDecimal("0.005")) > 0) {
                BigDecimal thisPo = jdbc.queryForObject("SELECT COALESCE(SUM(round(poi.quantity * poi.estimated_rate * (1 - poi.discount / 100), 2)), 0) "
                        + "FROM purchase_order_items poi JOIN purchase_contract_lines l ON l.id = poi.contract_line_id "
                        + "WHERE poi.purchase_order_id = :po AND l.contract_id = :c",
                        p("po", poId, "c", contractId), BigDecimal.class);
                throw ErpException.business("Nilai PO dari kontrak " + c.get("contract_number") + " melebihi plafon kontrak — sisa plafon "
                        + rupiah(cap.subtract(used.subtract(num(thisPo))).max(BigDecimal.ZERO)) + ".");
            }
        }
    }

    /** Pemakaian per baris kontrak: [kuantitas, nilai sebelum PPN] dari PO non-batal. */
    Map<String, BigDecimal[]> lineUsage(Collection<String> lineIds) {
        Map<String, BigDecimal[]> out = new HashMap<>();
        if (lineIds.isEmpty()) {
            return out;
        }
        for (Map<String, Object> r : jdbc.queryForList("SELECT poi.contract_line_id AS line_id, COALESCE(SUM(" + USED_QTY + "), 0) AS qty, "
                + "COALESCE(SUM(" + USED_VALUE + "), 0) AS value FROM purchase_order_items poi JOIN purchase_orders po ON po.id = poi.purchase_order_id "
                + "WHERE poi.contract_line_id IN (:ids) AND po.status <> 'Cancelled' GROUP BY poi.contract_line_id", p("ids", lineIds))) {
            out.put((String) r.get("line_id"), new BigDecimal[]{num(r.get("qty")), money(r.get("value"))});
        }
        return out;
    }

    BigDecimal contractUsedValue(String contractId) {
        return money(jdbc.queryForObject("SELECT COALESCE(SUM(" + USED_VALUE + "), 0) FROM purchase_order_items poi "
                + "JOIN purchase_orders po ON po.id = poi.purchase_order_id JOIN purchase_contract_lines l ON l.id = poi.contract_line_id "
                + "WHERE l.contract_id = :c AND po.status <> 'Cancelled'", p("c", contractId), BigDecimal.class));
    }

    /** Tautan kontrak baris PO (untuk detail PO): itemId → {contractLineId, contractId, contractNumber}. */
    public Map<String, Map<String, Object>> itemLinks(Collection<String> itemIds) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (itemIds.isEmpty()) {
            return out;
        }
        for (Map<String, Object> r : jdbc.queryForList("SELECT poi.id, poi.contract_line_id, l.contract_id, c.contract_number FROM purchase_order_items poi "
                + "JOIN purchase_contract_lines l ON l.id = poi.contract_line_id JOIN purchase_contracts c ON c.id = l.contract_id "
                + "WHERE poi.id IN (:ids)", p("ids", itemIds))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("contractLineId", r.get("contract_line_id"));
            m.put("contractId", r.get("contract_id"));
            m.put("contractNumber", r.get("contract_number"));
            out.put((String) r.get("id"), m);
        }
        return out;
    }

    /** Daftar id baris kontrak dari input PO yang tidak dikenal (untuk pesan galat yang jelas). */
    public void assertLinesExist(List<String> contractLineIds) {
        List<String> ids = new ArrayList<>(contractLineIds.stream().filter(s -> s != null && !s.isBlank()).distinct().toList());
        if (ids.isEmpty()) {
            return;
        }
        List<String> found = jdbc.queryForList("SELECT id FROM purchase_contract_lines WHERE id IN (:ids)", p("ids", ids), String.class);
        if (found.size() != ids.size()) {
            throw ErpException.business("Baris kontrak pada PO tidak ditemukan.");
        }
    }

    /** Hari ini (zona bisnis) — dipakai service kontrak lain di paket ini. */
    static LocalDate today() {
        return ErpDates.businessToday();
    }
}
