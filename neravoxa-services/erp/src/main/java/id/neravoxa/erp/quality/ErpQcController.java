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

import java.util.Map;

/**
 * Mutu (QC) — {@code /api/erp/quality/**}. Gerbang modul {@code quality} (GET = view, tulis = edit) dijalankan
 * ErpRouteGuard; pembatalan pemeriksaan butuh kapabilitas {@code doc.cancel}.
 */
@RestController
@RequestMapping("/api/erp/quality")
@RequiredArgsConstructor
@Tag(name = "ERP - Mutu (QC)", description = "Rencana pemeriksaan, pemeriksaan penerimaan & hasil produksi, tindak lanjut, laporan mutu")
public class ErpQcController {

    private final ErpAccess access;
    private final ErpQcService qc;

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        return qc.settings();
    }

    @PutMapping("/settings")
    public Map<String, Object> updateSettings(@RequestBody(required = false) JsonNode body) {
        return qc.updateSettings(QcRequests.SettingsInput.parse(body), access.userId());
    }

    @GetMapping("/plans")
    public Map<String, Object> plans(@RequestParam Map<String, String> query) {
        return qc.plans(query);
    }

    @GetMapping("/plans/{id}")
    public Map<String, Object> plan(@PathVariable String id) {
        return qc.plan(id);
    }

    @PostMapping("/plans")
    public ResponseEntity<Map<String, Object>> createPlan(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(qc.createPlan(QcRequests.PlanInput.parse(body), access.userId()));
    }

    @PutMapping("/plans/{id}")
    public Map<String, Object> updatePlan(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return qc.updatePlan(id, QcRequests.PlanInput.parse(body));
    }

    @DeleteMapping("/plans/{id}")
    public Map<String, Object> deletePlan(@PathVariable String id) {
        qc.deletePlan(id);
        return Map.of("message", "Rencana pemeriksaan dihapus.");
    }

    @GetMapping("/pending")
    @Operation(summary = "Penerimaan & hasil produksi yang menunggu pemeriksaan (stage=Receipt|Production)")
    public Map<String, Object> pending(@RequestParam Map<String, String> query) {
        return qc.pending(query);
    }

    @GetMapping("/movements/{id}/form")
    public Map<String, Object> form(@PathVariable String id) {
        return qc.form(id);
    }

    @GetMapping("/inspections")
    public Map<String, Object> inspections(@RequestParam Map<String, String> query) {
        return qc.inspections(query);
    }

    @GetMapping("/inspections/{id}")
    public Map<String, Object> inspection(@PathVariable String id) {
        return qc.inspection(id);
    }

    @PostMapping("/inspections")
    public ResponseEntity<Map<String, Object>> createInspection(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(qc.createInspection(QcRequests.InspectionInput.parse(body), access.userId()));
    }

    @PutMapping("/inspections/{id}/disposition")
    public Map<String, Object> disposition(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        QcRequests.DispositionInput in = QcRequests.DispositionInput.parse(body);
        return qc.disposition(id, in.disposition(), in.note());
    }

    @PostMapping("/inspections/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCap("doc.cancel");
        return qc.cancel(id, QcRequests.ReasonInput.parse(body).reason());
    }

    @GetMapping("/holds")
    @Operation(summary = "Stok yang ditahan QC per item × gudang (menunggu pemeriksaan + ditolak tanpa tindak lanjut)")
    public Map<String, Object> holds() {
        return qc.holds();
    }

    @GetMapping("/reports/summary")
    public Map<String, Object> summary(@RequestParam Map<String, String> query) {
        return qc.summary(query);
    }

    @GetMapping("/reports/trend")
    public Map<String, Object> trend(@RequestParam(required = false) String itemId, @RequestParam(required = false) String param) {
        return qc.trend(itemId, param);
    }
}
