package id.neravoxa.erp.serial;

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
 * Nomor seri — {@code /api/erp/serial-numbers/**}. ErpRouteGuard: baca dengan izin lihat Persediaan, ubah dengan izin ubah
 * Persediaan.
 */
@RestController
@RequestMapping("/api/erp/serial-numbers")
@RequiredArgsConstructor
@Tag(name = "ERP - Nomor Seri", description = "Pelacakan per unit: nomor seri barang masuk/keluar, saldo awal, posisi, garansi, riwayat")
public class ErpSerialController {

    private final ErpAccess access;
    private final ErpSerialService serials;

    @GetMapping
    @Operation(summary = "Katalog nomor seri beserta posisi & garansi")
    public Map<String, Object> list(@RequestParam Map<String, String> query) {
        return serials.list(query);
    }

    @GetMapping("/pending")
    @Operation(summary = "Gerakan stok yang nomor serinya belum lengkap")
    public Map<String, Object> pending(@RequestParam Map<String, String> query) {
        return serials.pending(query);
    }

    @GetMapping("/items")
    public List<Map<String, Object>> items(@RequestParam(required = false) String search) {
        return serials.items(search);
    }

    @PutMapping("/items/{itemId}")
    public Map<String, Object> saveItem(@PathVariable String itemId, @RequestBody(required = false) JsonNode body) {
        return serials.saveItem(itemId, body, access.userId());
    }

    @GetMapping("/movements/{id}")
    public Map<String, Object> movement(@PathVariable String id) {
        return serials.movement(id);
    }

    @PutMapping("/movements/{id}/serials")
    @Operation(summary = "Tambah nomor seri ke gerakan stok")
    public Map<String, Object> assign(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return serials.assign(id, body, access.userId());
    }

    @PostMapping("/movements/{id}/auto")
    @Operation(summary = "Gerakan keluar: pilih nomor seri FIFO sebanyak sisa")
    public Map<String, Object> autoPick(@PathVariable String id) {
        return serials.autoPick(id, access.userId());
    }

    @DeleteMapping("/events/{eventId}")
    public Map<String, Object> unassign(@PathVariable String eventId) {
        serials.unassign(eventId);
        return Map.of("message", "Nomor seri dilepas.");
    }

    @GetMapping("/opening")
    public Map<String, Object> opening(@RequestParam(required = false) String itemId, @RequestParam(required = false) String warehouseId) {
        return serials.opening(itemId, warehouseId);
    }

    @PostMapping("/opening")
    public ResponseEntity<Map<String, Object>> saveOpening(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(serials.saveOpening(body, access.userId()));
    }

    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable String id) {
        return serials.detail(id);
    }
}
