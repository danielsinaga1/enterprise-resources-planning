package id.neravoxa.erp.barcode;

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

import java.util.Map;

/**
 * Barcode gudang — {@code /api/erp/barcodes/**}. Gerbang modul {@code inventory} (GET = view, tulis = edit); khusus
 * {@code /resolve} juga terbuka untuk penerima barang, pengirim, dan petugas opname (lihat ErpRouteGuard).
 */
@RestController
@RequestMapping("/api/erp/barcodes")
@RequiredArgsConstructor
@Tag(name = "ERP - Barcode Gudang", description = "Barcode barang & kemasan, pengenalan kode hasil pindai, data label")
public class ErpBarcodeController {

    private final ErpAccess access;
    private final ErpBarcodeService barcodes;

    @GetMapping("/resolve")
    @Operation(summary = "Kenali kode hasil pindai: label ERP, barcode/kode barang, rak, lot, nomor seri, pick list, lembar hitung")
    public Map<String, Object> resolve(@RequestParam(required = false) String code, @RequestParam(required = false) String warehouseId) {
        return barcodes.resolve(code, warehouseId);
    }

    @GetMapping("/stock")
    @Operation(summary = "Stok per gudang dan per rak/lot untuk barang, rak, lot, atau nomor seri hasil pindai")
    public Map<String, Object> stock(@RequestParam String type, @RequestParam String id) {
        return barcodes.stock(type, id);
    }

    @GetMapping("/labels")
    @Operation(summary = "Data label siap cetak (?type=item|bin|lot|serial)")
    public Map<String, Object> labels(@RequestParam Map<String, String> query) {
        return barcodes.labels(query);
    }

    @GetMapping("/items")
    public Map<String, Object> list(@RequestParam Map<String, String> query) {
        return barcodes.list(query);
    }

    @PostMapping("/items")
    public ResponseEntity<Map<String, Object>> create(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(barcodes.create(ErpBarcodeService.BarcodeInput.parse(body), access.userId()));
    }

    @PutMapping("/items/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return barcodes.update(id, ErpBarcodeService.BarcodeInput.parse(body));
    }

    @DeleteMapping("/items/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        barcodes.delete(id);
        return Map.of("message", "Barcode dihapus.");
    }
}
