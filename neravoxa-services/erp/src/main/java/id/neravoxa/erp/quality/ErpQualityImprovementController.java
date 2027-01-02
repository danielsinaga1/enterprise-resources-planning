package id.neravoxa.erp.quality;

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
 * Peningkatan mutu — {@code /api/erp/quality-improvement/**}: NCR &amp; MRB, FMEA, inspeksi artikel pertama. ErpRouteGuard:
 * baca dengan izin lihat Mutu (QC), ubah dengan izin ubah Mutu.
 */
@RestController
@RequestMapping("/api/erp/quality-improvement")
@RequiredArgsConstructor
@Tag(name = "ERP - Peningkatan Mutu", description = "Laporan ketidaksesuaian & MRB, FMEA, inspeksi artikel pertama (FAI)")
public class ErpQualityImprovementController {

    private final ErpAccess access;
    private final ErpNcrService ncr;
    private final ErpFmeaFaiService fmeaFai;

    // ── NCR & MRB ──

    @GetMapping("/ncr")
    public Map<String, Object> ncrList(@RequestParam Map<String, String> query) {
        return ncr.list(query);
    }

    @GetMapping("/ncr/candidates")
    @Operation(summary = "Pemeriksaan QC gagal/bersyarat yang belum punya NCR atau tindak lanjut")
    public List<Map<String, Object>> candidates() {
        return ncr.candidates();
    }

    @GetMapping("/ncr/{id}")
    public Map<String, Object> ncr(@PathVariable String id) {
        return ncr.detail(id);
    }

    @PostMapping("/ncr")
    public ResponseEntity<Map<String, Object>> createNcr(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(ncr.create(body, access.userId()));
    }

    @PutMapping("/ncr/{id}")
    public Map<String, Object> updateNcr(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return ncr.update(id, body);
    }

    @PostMapping("/ncr/{id}/reviews")
    public Map<String, Object> review(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return ncr.review(id, body, access.userId());
    }

    @PostMapping("/ncr/{id}/decide")
    public Map<String, Object> decide(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return ncr.decide(id, body, access.userId());
    }

    @PutMapping("/ncr/{id}/actions")
    public Map<String, Object> actions(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return ncr.actions(id, body);
    }

    @PostMapping("/ncr/{id}/close")
    public Map<String, Object> close(@PathVariable String id) {
        return ncr.close(id, access.userId());
    }

    @PostMapping("/ncr/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return ncr.cancel(id, body == null ? null : body.path("reason").asText(null));
    }

    // ── FMEA ──

    @GetMapping("/fmea")
    public Map<String, Object> fmeaList(@RequestParam Map<String, String> query) {
        return fmeaFai.fmeaList(query);
    }

    @GetMapping("/fmea/{id}")
    public Map<String, Object> fmea(@PathVariable String id) {
        return fmeaFai.fmea(id);
    }

    @PostMapping("/fmea")
    public ResponseEntity<Map<String, Object>> createFmea(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(fmeaFai.saveFmea(null, body, access.userId()));
    }

    @PutMapping("/fmea/{id}")
    public Map<String, Object> updateFmea(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return fmeaFai.saveFmea(id, body, access.userId());
    }

    @DeleteMapping("/fmea/{id}")
    public Map<String, Object> deleteFmea(@PathVariable String id) {
        fmeaFai.deleteFmea(id);
        return Map.of("message", "FMEA dihapus.");
    }

    // ── FAI ──

    @GetMapping("/fai")
    public Map<String, Object> faiList(@RequestParam Map<String, String> query) {
        return fmeaFai.faiList(query);
    }

    @GetMapping("/fai/status")
    public Map<String, Object> faiStatus(@RequestParam(required = false) String itemId, @RequestParam(required = false) String partyId) {
        return fmeaFai.faiStatus(itemId, partyId);
    }

    @GetMapping("/fai/{id}")
    public Map<String, Object> fai(@PathVariable String id) {
        return fmeaFai.fai(id);
    }

    @PostMapping("/fai")
    public ResponseEntity<Map<String, Object>> createFai(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(fmeaFai.saveFai(null, body, access.userId()));
    }

    @PutMapping("/fai/{id}")
    public Map<String, Object> updateFai(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return fmeaFai.saveFai(id, body, access.userId());
    }

    @PostMapping("/fai/{id}/decide")
    public Map<String, Object> decideFai(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return fmeaFai.decideFai(id, body, access.userId());
    }

    @PostMapping("/fai/{id}/reopen")
    public Map<String, Object> reopenFai(@PathVariable String id) {
        return fmeaFai.reopenFai(id);
    }
}
