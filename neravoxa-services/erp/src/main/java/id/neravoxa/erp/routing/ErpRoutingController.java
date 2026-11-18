package id.neravoxa.erp.routing;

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
 * Routing &amp; kapasitas — {@code /api/erp/routing/**}. ErpRouteGuard: baca dengan izin lihat Produksi, ubah dengan izin ubah
 * Produksi.
 */
@RestController
@RequestMapping("/api/erp/routing")
@RequiredArgsConstructor
@Tag(name = "ERP - Routing & Kapasitas", description = "Pusat kerja, kalender, routing BOM, operasi SPK, antrian kerja, beban kapasitas")
public class ErpRoutingController {

    private final ErpAccess access;
    private final ErpRoutingService routing;

    @GetMapping("/work-centers")
    public List<Map<String, Object>> workCenters(@RequestParam(required = false, defaultValue = "false") boolean active) {
        return routing.workCenters(active);
    }

    @PostMapping("/work-centers")
    public ResponseEntity<Map<String, Object>> createWorkCenter(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(routing.saveWorkCenter(null, body));
    }

    @PutMapping("/work-centers/{id}")
    public Map<String, Object> updateWorkCenter(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return routing.saveWorkCenter(id, body);
    }

    @DeleteMapping("/work-centers/{id}")
    public Map<String, Object> deleteWorkCenter(@PathVariable String id) {
        routing.deleteWorkCenter(id);
        return Map.of("message", "Pusat kerja dihapus.");
    }

    @GetMapping("/downtime")
    public List<Map<String, Object>> downtime(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return routing.downtime(from, to);
    }

    @PostMapping("/downtime")
    @Operation(summary = "Hari libur/perawatan: satu tanggal atau rentang; jadwal SPK yang belum dikerjakan dihitung ulang")
    public List<Map<String, Object>> saveDowntime(@RequestBody(required = false) JsonNode body) {
        return routing.saveDowntime(body, access.userId());
    }

    @DeleteMapping("/downtime/{id}")
    public Map<String, Object> deleteDowntime(@PathVariable String id) {
        routing.deleteDowntime(id);
        return Map.of("message", "Hari libur dihapus.");
    }

    @GetMapping("/boms/{bomId}")
    public Map<String, Object> bomRouting(@PathVariable String bomId) {
        return routing.bomRouting(bomId);
    }

    @PutMapping("/boms/{bomId}")
    @Operation(summary = "Ganti routing BOM; SPK Draft yang memakai BOM ini ikut diperbarui")
    public Map<String, Object> saveBomRouting(@PathVariable String bomId, @RequestBody(required = false) JsonNode body) {
        return routing.saveBomRouting(bomId, body);
    }

    @PostMapping("/production-orders/{id}/reschedule")
    public Map<String, Object> reschedule(@PathVariable String id) {
        return routing.reschedule(id);
    }

    @PostMapping("/operations/{id}/reports")
    @Operation(summary = "Laporan pengerjaan operasi (jam, hasil baik, reject); finish=true menutup operasi")
    public Map<String, Object> report(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return routing.report(id, body, access.userId());
    }

    @PostMapping("/operations/{id}/reopen")
    public Map<String, Object> reopen(@PathVariable String id) {
        return routing.reopen(id);
    }

    @DeleteMapping("/reports/{id}")
    public Map<String, Object> cancelReport(@PathVariable String id) {
        return routing.cancelReport(id);
    }

    @GetMapping("/queue")
    @Operation(summary = "Antrian kerja: operasi terbuka SPK yang berjalan, urut rencana mulai")
    public List<Map<String, Object>> queue(@RequestParam(required = false) String workCenterId) {
        return routing.queue(workCenterId);
    }

    @GetMapping("/capacity")
    @Operation(summary = "Beban vs kapasitas per pusat kerja per hari")
    public Map<String, Object> capacity(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                        @RequestParam(required = false) String workCenterId,
                                        @RequestParam(required = false, defaultValue = "false") boolean includeDraft) {
        return routing.capacity(from, to, workCenterId, includeDraft);
    }
}
