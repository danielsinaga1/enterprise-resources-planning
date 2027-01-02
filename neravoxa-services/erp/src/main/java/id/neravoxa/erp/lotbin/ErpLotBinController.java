package id.neravoxa.erp.lotbin;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.security.ErpAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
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
 * Lot & Rak — {@code /api/erp/lot-bin/**}. Gerbang modul {@code inventory} (GET = view, tulis = edit) dijalankan
 * ErpRouteGuard.
 */
@RestController
@RequestMapping("/api/erp/lot-bin")
@RequiredArgsConstructor
@Tag(name = "ERP - Lot & Rak", description = "Rak gudang, lot & kedaluwarsa, alokasi penyimpanan/pengambilan (FEFO), pelacakan lot")
public class ErpLotBinController {

    private final ErpAccess access;
    private final ErpLotBinMasterService master;
    private final ErpLotBinAllocationService allocations;
    private final ErpLotBinReportService reports;

    // ── Pengaturan & master ──

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        return master.settings();
    }

    @PutMapping("/settings")
    public Map<String, Object> updateSettings(@RequestBody(required = false) JsonNode body) {
        return master.updateSettings(LbRequests.SettingsInput.parse(body), access.userId());
    }

    @GetMapping("/bins")
    public List<Map<String, Object>> bins(@RequestParam(required = false) String warehouseId,
                                          @RequestParam(required = false, defaultValue = "false") boolean active) {
        return master.bins(warehouseId, active);
    }

    @PostMapping("/bins")
    public ResponseEntity<Map<String, Object>> createBin(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(master.createBin(LbRequests.BinInput.parse(body)));
    }

    @PutMapping("/bins/{id}")
    public Map<String, Object> updateBin(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return master.updateBin(id, LbRequests.BinInput.parse(body));
    }

    @GetMapping("/items")
    public Map<String, Object> items(@RequestParam Map<String, String> query) {
        return master.items(query);
    }

    @PutMapping("/items/{itemId}")
    public Map<String, Object> updateItem(@PathVariable String itemId, @RequestBody(required = false) JsonNode body) {
        return master.updateItem(itemId, LbRequests.ItemSettingInput.parse(body));
    }

    @GetMapping("/lots")
    public Map<String, Object> lots(@RequestParam Map<String, String> query) {
        return master.lots(query);
    }

    @PostMapping("/lots")
    public ResponseEntity<Map<String, Object>> createLot(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(master.createLot(LbRequests.LotInput.parse(body), access.userId()));
    }

    @PutMapping("/lots/{id}")
    public Map<String, Object> updateLot(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return master.updateLot(id, LbRequests.LotInput.parse(body));
    }

    @GetMapping("/lots/{id}/trace")
    @Operation(summary = "Pelacakan lot: saldo per lokasi, penerimaan, pemakaian produksi, pengiriman")
    public Map<String, Object> trace(@PathVariable String id) {
        return reports.trace(id);
    }

    // ── Alokasi ──

    @GetMapping("/pending")
    @Operation(summary = "Gerakan stok yang perlu dialokasikan (direction=In: penyimpanan, Out: pengambilan)")
    public Map<String, Object> pending(@RequestParam Map<String, String> query) {
        return allocations.pending(query);
    }

    @GetMapping("/movements/{id}")
    public Map<String, Object> movement(@PathVariable String id) {
        return allocations.movement(id);
    }

    @PutMapping("/movements/{id}/allocations")
    public Map<String, Object> saveAllocations(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return allocations.saveAllocations(id, LbRequests.AllocationInput.parse(body), access.userId());
    }

    @PostMapping("/movements/{id}/allocations")
    @Operation(summary = "Tambah alokasi tanpa mengganti yang sudah ada (pemindaian bertahap)")
    public Map<String, Object> addAllocations(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return allocations.addAllocations(id, LbRequests.AllocationInput.parse(body), access.userId());
    }

    @PostMapping("/movements/{id}/auto")
    @Operation(summary = "Pengambilan otomatis FEFO untuk sisa gerakan keluar")
    public Map<String, Object> autoPick(@PathVariable String id) {
        return allocations.autoPick(id, access.userId());
    }

    @PostMapping("/auto-pick")
    @Operation(summary = "FEFO untuk semua gerakan keluar yang belum teralokasi")
    public Map<String, Object> autoPickAll(@RequestParam(required = false) String warehouseId) {
        return allocations.autoPickAll(warehouseId, access.userId());
    }

    @GetMapping("/opening")
    public Map<String, Object> opening(@RequestParam String itemId, @RequestParam String warehouseId) {
        return allocations.opening(itemId, warehouseId);
    }

    @PostMapping("/opening")
    public Map<String, Object> saveOpening(@RequestBody(required = false) JsonNode body) {
        return allocations.saveOpening(LbRequests.OpeningInput.parse(body), access.userId());
    }

    @PostMapping("/opening/{allocationId}/cancel")
    public Map<String, Object> cancelOpening(@PathVariable String allocationId) {
        return allocations.cancelOpening(allocationId);
    }

    @GetMapping("/bin-transfers")
    public List<Map<String, Object>> binTransfers(@RequestParam(required = false) String warehouseId) {
        return allocations.binTransfers(warehouseId);
    }

    @PostMapping("/bin-transfers")
    public ResponseEntity<Map<String, Object>> createBinTransfer(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(allocations.createBinTransfer(LbRequests.BinTransferInput.parse(body), access.userId()));
    }

    @PostMapping("/bin-transfers/{id}/cancel")
    public Map<String, Object> cancelBinTransfer(@PathVariable String id) {
        access.requireCap("doc.cancel");
        return allocations.cancelBinTransfer(id);
    }

    // ── Laporan ──

    @GetMapping("/stock")
    public Map<String, Object> stock(@RequestParam Map<String, String> query) {
        return reports.stock(query);
    }

    @GetMapping("/expiry")
    public Map<String, Object> expiry(@RequestParam(required = false) Integer days) {
        return reports.expiry(days);
    }
}
