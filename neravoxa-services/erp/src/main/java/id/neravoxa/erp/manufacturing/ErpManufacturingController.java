package id.neravoxa.erp.manufacturing;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.security.ErpAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * BOM ({@code /api/erp/boms/**}) & Perintah Produksi ({@code /api/erp/production-orders/**}). Gerbang modul
 * {@code production} (GET = view, tulis = edit) dijalankan ErpRouteGuard; SPP dari kekurangan bahan juga butuh hak
 * edit Permintaan Pembelian.
 */
@RestController
@RequestMapping("/api/erp")
@RequiredArgsConstructor
@Tag(name = "ERP - BOM & Perintah Produksi", description = "Resep produk (BOM) per versi, SPK, kebutuhan & ketersediaan bahan, realisasi produksi")
public class ErpManufacturingController {

    private final ErpAccess access;
    private final ErpBomService boms;
    private final ErpProductionOrderService orders;
    private final ErpMrpService mrp;

    // ── BOM ──

    @GetMapping("/boms")
    public Map<String, Object> boms(@RequestParam Map<String, String> query) {
        return boms.list(query);
    }

    @GetMapping("/boms/options")
    public List<Map<String, Object>> bomOptions(@RequestParam String itemId) {
        return boms.options(itemId);
    }

    @GetMapping("/boms/{id}")
    public Map<String, Object> bom(@PathVariable String id) {
        return boms.get(id);
    }

    @PostMapping("/boms")
    public ResponseEntity<Map<String, Object>> createBom(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(boms.create(MfgRequests.BomInput.parse(body), access.userId()));
    }

    @PutMapping("/boms/{id}")
    public Map<String, Object> updateBom(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return boms.update(id, MfgRequests.BomInput.parse(body), access.userId());
    }

    @PostMapping("/boms/{id}/copy")
    @Operation(summary = "Salin BOM menjadi versi baru")
    public ResponseEntity<Map<String, Object>> copyBom(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(boms.copy(id, MfgRequests.CopyInput.parse(body).version(), access.userId()));
    }

    @GetMapping("/boms/{id}/explode")
    @Operation(summary = "Struktur BOM bertingkat untuk kuantitas hasil (komponen ber-BOM ikut dipecah)")
    public Map<String, Object> explodeBom(@PathVariable String id, @RequestParam(required = false) java.math.BigDecimal qty) {
        return mrp.explode(id, qty);
    }

    @PostMapping("/boms/{id}/default")
    public Map<String, Object> defaultBom(@PathVariable String id) {
        return boms.makeDefault(id);
    }

    @DeleteMapping("/boms/{id}")
    public Map<String, Object> deleteBom(@PathVariable String id) {
        boms.delete(id);
        return Map.of("message", "BOM dihapus.");
    }

    // ── Perintah Produksi ──

    @GetMapping("/production-orders")
    public Map<String, Object> orders(@RequestParam Map<String, String> query) {
        return orders.list(query);
    }

    @GetMapping("/production-orders/options")
    @Operation(summary = "SPK yang bisa dikerjakan (Released/InProgress) untuk form data produksi")
    public List<Map<String, Object>> orderOptions() {
        return orders.options();
    }

    @GetMapping("/production-orders/{id}")
    public Map<String, Object> order(@PathVariable String id) {
        return orders.get(id);
    }

    @PostMapping("/production-orders")
    public ResponseEntity<Map<String, Object>> createOrder(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(orders.create(MfgRequests.OrderInput.parse(body), access.userId()));
    }

    @PutMapping("/production-orders/{id}")
    public Map<String, Object> updateOrder(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return orders.update(id, MfgRequests.OrderInput.parse(body), access.userId());
    }

    @DeleteMapping("/production-orders/{id}")
    public Map<String, Object> deleteOrder(@PathVariable String id) {
        orders.delete(id);
        return Map.of("message", "Perintah produksi dihapus.");
    }

    @PostMapping("/production-orders/{id}/release")
    public Map<String, Object> release(@PathVariable String id) {
        return orders.release(id, access.userId());
    }

    @PostMapping("/production-orders/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return orders.cancel(id, MfgRequests.NoteInput.parse(body).note(), access.userId());
    }

    @PostMapping("/production-orders/{id}/complete")
    public Map<String, Object> complete(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return orders.complete(id, MfgRequests.NoteInput.parse(body).note(), access.userId());
    }

    @PostMapping("/production-orders/{id}/reopen")
    public Map<String, Object> reopen(@PathVariable String id) {
        return orders.reopen(id, access.userId());
    }

    @PostMapping("/production-orders/{id}/runs")
    @Operation(summary = "Buat draft data produksi dari SPK (bahan & produk samping proporsional)")
    public ResponseEntity<Map<String, Object>> createRun(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(orders.createRunDraft(id, MfgRequests.RunInput.parse(body), access.userId()));
    }

    @PostMapping("/production-orders/{id}/sub-orders")
    @Operation(summary = "SPK Draft untuk kekurangan bahan setengah jadi (punya BOM)")
    public ResponseEntity<Map<String, Object>> subOrders(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        boolean all = Boolean.TRUE.equals(MfgRequests.ShortageInput.parse(body).includeOtherOrders());
        return ResponseEntity.status(201).body(orders.createSubOrders(id, all, access.userId()));
    }

    @PostMapping("/production-orders/{id}/requisition")
    @Operation(summary = "Buat SPP (Draft) dari kekurangan bahan SPK")
    public ResponseEntity<Map<String, Object>> requisition(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCan("purchase_requisition", "edit");
        boolean all = Boolean.TRUE.equals(MfgRequests.ShortageInput.parse(body).includeOtherOrders());
        return ResponseEntity.status(201).body(orders.createRequisition(id, all, access.userId(), access.isSuperAdmin()));
    }

    // ── MRP ──

    @GetMapping("/mrp")
    @Operation(summary = "Perencanaan kebutuhan bahan bertingkat: saran produksi (SPK) & pembelian (SPP)")
    public Map<String, Object> mrp(@RequestParam(required = false, defaultValue = "false") boolean includeSales,
                                   @RequestParam(required = false, defaultValue = "false") boolean includeSafety) {
        return mrp.run(includeSales, includeSafety);
    }

    @GetMapping("/mrp/items/{itemId}")
    @Operation(summary = "Parameter perencanaan item: lead time beli/produksi, pesanan minimum, kelipatan")
    public Map<String, Object> mrpItem(@PathVariable String itemId) {
        return mrp.itemPlanning(itemId);
    }

    @PutMapping("/mrp/items/{itemId}")
    public Map<String, Object> updateMrpItem(@PathVariable String itemId, @RequestBody(required = false) JsonNode body) {
        return mrp.updateItemPlanning(itemId, MfgRequests.PlanningInput.parse(body));
    }

    @PostMapping("/mrp/orders")
    public ResponseEntity<Map<String, Object>> mrpOrders(@RequestBody(required = false) JsonNode body) {
        MfgRequests.MrpInput in = MfgRequests.MrpInput.parse(body);
        return ResponseEntity.status(201).body(mrp.createOrders(in.lines(), in.warehouseId(), in.plannedStart(), in.plannedEnd(), access.userId()));
    }

    @PostMapping("/mrp/requisition")
    public ResponseEntity<Map<String, Object>> mrpRequisition(@RequestBody(required = false) JsonNode body) {
        access.requireCan("purchase_requisition", "edit");
        MfgRequests.MrpInput in = MfgRequests.MrpInput.parse(body);
        return ResponseEntity.status(201).body(mrp.createRequisition(in.lines(), in.warehouseId(), in.neededBy(), access.userId(), access.isSuperAdmin()));
    }
}
