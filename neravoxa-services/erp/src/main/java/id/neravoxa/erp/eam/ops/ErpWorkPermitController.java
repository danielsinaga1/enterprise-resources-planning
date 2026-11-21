package id.neravoxa.erp.eam.ops;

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
 * Izin kerja (PTW + LOTO) dan pemantauan kondisi — {@code /api/erp/ga/maintenance/permits/**} dan
 * {@code /api/erp/ga/maintenance/condition/**}. Baca butuh izin lihat Pemeliharaan, tulis butuh izin ubah (ErpRouteGuard).
 * Terbit, lanjut, perpanjang, tutup, dan batal izin yang sudah terbit butuh kapabilitas {@code maintenance.permit_issue}.
 */
@RestController
@RequestMapping("/api/erp/ga/maintenance")
@RequiredArgsConstructor
@Tag(name = "ERP - Izin Kerja & Kondisi Mesin", description = "Izin kerja dengan isolasi energi & uji gas, pemantauan kondisi mesin")
public class ErpWorkPermitController {

    private final ErpAccess access;
    private final ErpWorkPermitService permits;
    private final ErpConditionService condition;

    // ───────────────────────────── izin kerja ─────────────────────────────

    @GetMapping("/permits")
    public Map<String, Object> list(@RequestParam Map<String, String> query) {
        return permits.list(query);
    }

    @GetMapping("/permits/{id}")
    public Map<String, Object> get(@PathVariable String id) {
        return permits.get(id);
    }

    @GetMapping("/permits/work-orders/{woId}")
    @Operation(summary = "Izin kerja sebuah work order, status wajib izin, dan apakah WO boleh dimulai")
    public Map<String, Object> forWorkOrder(@PathVariable String woId) {
        return permits.forWorkOrder(woId);
    }

    @PutMapping("/permits/work-orders/{woId}/requirement")
    public Map<String, Object> setRequired(@PathVariable String woId, @RequestBody(required = false) JsonNode body) {
        return permits.setRequired(woId, body);
    }

    @PostMapping("/permits")
    public ResponseEntity<Map<String, Object>> create(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(permits.create(body, access.userId()));
    }

    @PutMapping("/permits/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return permits.update(id, body, access.userId());
    }

    @PostMapping("/permits/{id}/checks/{checkId}")
    public Map<String, Object> confirmCheck(@PathVariable String id, @PathVariable String checkId, @RequestBody(required = false) JsonNode body) {
        return permits.confirmCheck(id, checkId, body, access.userId());
    }

    @PostMapping("/permits/{id}/isolations/{isoId}/isolate")
    public Map<String, Object> isolate(@PathVariable String id, @PathVariable String isoId, @RequestBody(required = false) JsonNode body) {
        return permits.isolate(id, isoId, body, access.userId());
    }

    @PostMapping("/permits/{id}/isolations/{isoId}/verify")
    public Map<String, Object> verify(@PathVariable String id, @PathVariable String isoId) {
        return permits.verify(id, isoId, access.userId());
    }

    @PostMapping("/permits/{id}/isolations/{isoId}/remove")
    public Map<String, Object> removeIsolation(@PathVariable String id, @PathVariable String isoId) {
        return permits.removeIsolation(id, isoId, access.userId());
    }

    @PostMapping("/permits/{id}/gas-tests")
    @Operation(summary = "Catat uji gas (O2, LEL, H2S, CO); gagal saat izin terbit → izin otomatis ditangguhkan")
    public Map<String, Object> gasTest(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return permits.gasTest(id, body, access.userId());
    }

    @PostMapping("/permits/{id}/issue")
    public Map<String, Object> issue(@PathVariable String id) {
        access.requireCap(ErpWorkPermitService.ISSUE_CAP);
        return permits.issue(id, access.userId());
    }

    @PostMapping("/permits/{id}/suspend")
    public Map<String, Object> suspend(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return permits.suspend(id, body, access.userId());
    }

    @PostMapping("/permits/{id}/resume")
    public Map<String, Object> resume(@PathVariable String id) {
        access.requireCap(ErpWorkPermitService.ISSUE_CAP);
        return permits.resume(id, access.userId());
    }

    @PostMapping("/permits/{id}/extend")
    public Map<String, Object> extend(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCap(ErpWorkPermitService.ISSUE_CAP);
        return permits.extend(id, body, access.userId());
    }

    @PostMapping("/permits/{id}/hand-back")
    public Map<String, Object> handBack(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return permits.handBack(id, body, access.userId());
    }

    @PostMapping("/permits/{id}/close")
    public Map<String, Object> close(@PathVariable String id) {
        access.requireCap(ErpWorkPermitService.ISSUE_CAP);
        return permits.close(id, access.userId());
    }

    @PostMapping("/permits/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return permits.cancel(id, body, access.hasCap(ErpWorkPermitService.ISSUE_CAP), access.userId());
    }

    // ───────────────────────────── pemantauan kondisi ─────────────────────────────

    @GetMapping("/condition/points")
    public Map<String, Object> points(@RequestParam Map<String, String> query) {
        return condition.list(query);
    }

    @GetMapping("/condition/points/{id}")
    public Map<String, Object> point(@PathVariable String id) {
        return condition.get(id);
    }

    @PostMapping("/condition/points")
    public ResponseEntity<Map<String, Object>> createPoint(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(condition.create(body, access.userId()));
    }

    @PutMapping("/condition/points/{id}")
    public Map<String, Object> updatePoint(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return condition.update(id, body);
    }

    @DeleteMapping("/condition/points/{id}")
    public Map<String, Object> deletePoint(@PathVariable String id) {
        condition.delete(id);
        return Map.of("message", "Titik pemantauan dihapus.");
    }

    @PostMapping("/condition/points/{id}/readings")
    @Operation(summary = "Catat pembacaan; alarm → WO korektif otomatis (bila diaktifkan) dan notifikasi")
    public ResponseEntity<Map<String, Object>> addReading(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(condition.addReading(id, body, access.userId()));
    }

    @DeleteMapping("/condition/readings/{id}")
    public Map<String, Object> deleteReading(@PathVariable String id) {
        condition.deleteReading(id);
        return Map.of("message", "Pembacaan dihapus.");
    }
}
