package id.neravoxa.erp.reservation;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;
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
 * Reservasi stok ({@code /api/erp/stock-reservations/**}) dan pick list ({@code /api/erp/pick-lists/**}).
 * ErpRouteGuard: reservasi = izin Stok &amp; Gudang, Sales Order, atau Produksi; pick list = Stok &amp; Gudang atau Surat Jalan.
 * Reservasi untuk SO butuh hak ubah Sales Order atau Stok; untuk SPK hak ubah Produksi atau Stok; pengaturan hak ubah Stok.
 */
@RestController
@RequestMapping("/api/erp")
@RequiredArgsConstructor
@Tag(name = "ERP - Reservasi Stok & Pick List", description = "Reservasi stok per baris SO / SPK, ketersediaan, dan daftar ambil gudang")
public class ErpReservationController {

    private final ErpAccess access;
    private final ErpReservationService reservations;
    private final ErpPickListService pickLists;

    private static String reason(JsonNode body) {
        return body == null || body.isNull() ? null : body.path("reason").asText(null);
    }

    private void requireSourceEdit(String type) {
        String module = RsSql.SO.equals(type) ? "sales_order" : RsSql.PO.equals(type) ? "production" : null;
        if (module == null) {
            throw ErpException.business("Jenis dokumen sumber harus SalesOrder atau ProductionOrder.");
        }
        access.requireAny(List.of("inventory", module), "edit");
    }

    @GetMapping("/stock-reservations/settings")
    public Map<String, Object> settings() {
        return reservations.settings();
    }

    @PutMapping("/stock-reservations/settings")
    public Map<String, Object> updateSettings(@RequestBody(required = false) JsonNode body) {
        access.requireCan("inventory", "edit");
        if (body == null || !body.path("isEnabled").isBoolean()) {
            throw ErpException.business("Status aktif wajib diisi.");
        }
        return reservations.updateSettings(body.path("isEnabled").asBoolean(), access.userId());
    }

    @GetMapping("/stock-reservations")
    public Map<String, Object> list(@RequestParam Map<String, String> query) {
        return reservations.list(query);
    }

    @GetMapping("/stock-reservations/availability")
    @Operation(summary = "Stok, ditahan QC, direservasi, dan tersedia per item × gudang")
    public Map<String, Object> availability(@RequestParam Map<String, String> query) {
        return reservations.availability(query);
    }

    @GetMapping("/stock-reservations/sources/{type}/{id}")
    public Map<String, Object> source(@PathVariable String type, @PathVariable String id, @RequestParam(required = false) String warehouseId) {
        return reservations.source(type, id, warehouseId);
    }

    @PostMapping("/stock-reservations/sources/{type}/{id}")
    @Operation(summary = "Reservasi baris dokumen (tanpa lines = semua sisa sebanyak tersedia)")
    public Map<String, Object> reserve(@PathVariable String type, @PathVariable String id, @RequestBody(required = false) JsonNode body) {
        requireSourceEdit(type);
        return reservations.reserve(type, id, ErpReservationService.ReserveInput.parse(body), access.userId());
    }

    @PostMapping("/stock-reservations/sources/{type}/{id}/release")
    public Map<String, Object> releaseSource(@PathVariable String type, @PathVariable String id, @RequestBody(required = false) JsonNode body) {
        requireSourceEdit(type);
        return reservations.releaseSource(type, id, reason(body), access.userId());
    }

    @PostMapping("/stock-reservations/{id}/release")
    public Map<String, Object> release(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireAny(List.of("inventory", "sales_order", "production"), "edit");
        return reservations.release(id, reason(body), access.userId());
    }

    // ───────────────────────────── pick list ─────────────────────────────

    @GetMapping("/pick-lists")
    public Map<String, Object> pickLists(@RequestParam Map<String, String> query) {
        return pickLists.list(query);
    }

    @GetMapping("/pick-lists/{id}")
    public Map<String, Object> pickList(@PathVariable String id) {
        return pickLists.get(id);
    }

    @PostMapping("/pick-lists")
    public ResponseEntity<Map<String, Object>> createPickList(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(pickLists.create(ErpPickListService.CreateInput.parse(body), access.userId()));
    }

    @PutMapping("/pick-lists/{id}/picked")
    public Map<String, Object> picked(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return pickLists.picked(id, ErpPickListService.PickedInput.parse(body), access.userId());
    }

    @PostMapping("/pick-lists/{id}/reopen")
    public Map<String, Object> reopen(@PathVariable String id) {
        return pickLists.reopen(id);
    }

    @PostMapping("/pick-lists/{id}/deliver")
    @Operation(summary = "Buat Surat Jalan dari kuantitas terambil (butuh hak ubah Surat Jalan)")
    public Map<String, Object> deliver(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCan("delivery_order", "edit");
        ErpPickListService.DeliverInput in = body == null || body.isNull() ? null : ErpJson.convert(body, ErpPickListService.DeliverInput.class);
        return pickLists.deliver(id, in, access.userId(), access.hasCap("inventory.negative_stock"));
    }

    @PostMapping("/pick-lists/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return pickLists.cancel(id, reason(body));
    }
}
