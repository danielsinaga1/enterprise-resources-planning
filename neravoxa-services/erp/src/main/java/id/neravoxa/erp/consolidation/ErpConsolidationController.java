package id.neravoxa.erp.consolidation;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.security.ErpAccess;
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
 * Konsolidasi grup — {@code /api/erp/consolidation/**}. ErpRouteGuard: baca dengan izin Jurnal atau Laporan; ubah dicek di sini
 * (hak ubah Jurnal).
 */
@RestController
@RequestMapping("/api/erp/consolidation")
@RequiredArgsConstructor
@Tag(name = "ERP - Konsolidasi", description = "Entitas grup, impor neraca saldo, kurs penjabaran, eliminasi, lembar kerja konsolidasi")
public class ErpConsolidationController {

    private final ErpAccess access;
    private final ErpConsolidationService consolidation;
    private final ErpConsolidationWorksheetService worksheets;

    private void requireEdit() {
        access.requireCan("journal", "edit");
    }

    @GetMapping("/entities")
    public List<Map<String, Object>> entities() {
        return consolidation.entities();
    }

    @PostMapping("/entities")
    public Map<String, Object> createEntity(@RequestBody(required = false) JsonNode body) {
        requireEdit();
        return consolidation.createEntity(body, access.userId());
    }

    @PutMapping("/entities/{id}")
    public Map<String, Object> updateEntity(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        requireEdit();
        return consolidation.updateEntity(id, body);
    }

    @DeleteMapping("/entities/{id}")
    public ResponseEntity<Void> deleteEntity(@PathVariable String id) {
        requireEdit();
        consolidation.deleteEntity(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/entities/{id}/maps")
    public Map<String, Object> maps(@PathVariable String id) {
        return consolidation.maps(id);
    }

    @PutMapping("/entities/{id}/maps")
    public Map<String, Object> saveMaps(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        requireEdit();
        return consolidation.saveMaps(id, body, access.userId());
    }

    @PostMapping("/entities/{id}/maps/auto")
    public Map<String, Object> autoMap(@PathVariable String id) {
        requireEdit();
        return consolidation.autoMap(id, access.userId());
    }

    @GetMapping("/imports")
    public Map<String, Object> imports(@RequestParam(required = false) String period) {
        return consolidation.imports(period);
    }

    @GetMapping("/imports/{entityId}/{period}")
    public Map<String, Object> importDetail(@PathVariable String entityId, @PathVariable String period) {
        return consolidation.importDetail(entityId, period);
    }

    @PutMapping("/imports/{entityId}/{period}")
    public Map<String, Object> saveImport(@PathVariable String entityId, @PathVariable String period,
                                          @RequestBody(required = false) JsonNode body) {
        requireEdit();
        return consolidation.saveImport(entityId, period, body, access.userId());
    }

    @DeleteMapping("/imports/{entityId}/{period}")
    public ResponseEntity<Void> deleteImport(@PathVariable String entityId, @PathVariable String period) {
        requireEdit();
        consolidation.deleteImport(entityId, period);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/rates")
    public Map<String, Object> rates(@RequestParam(required = false) String period) {
        return consolidation.rates(period);
    }

    @PutMapping("/rates")
    public Map<String, Object> saveRate(@RequestBody(required = false) JsonNode body) {
        requireEdit();
        return consolidation.saveRate(body, access.userId());
    }

    @GetMapping("/adjustments")
    public Map<String, Object> adjustments(@RequestParam(required = false) String period) {
        return consolidation.adjustments(period);
    }

    @PostMapping("/adjustments")
    public Map<String, Object> createAdjustment(@RequestBody(required = false) JsonNode body) {
        requireEdit();
        return consolidation.createAdjustment(body, access.userId());
    }

    @DeleteMapping("/adjustments/{id}")
    public ResponseEntity<Void> deleteAdjustment(@PathVariable String id) {
        requireEdit();
        consolidation.deleteAdjustment(id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/periods")
    public List<Map<String, Object>> periods() {
        return consolidation.periods();
    }

    @GetMapping("/worksheet")
    public Map<String, Object> worksheet(@RequestParam(required = false) String period) {
        return worksheets.worksheet(period);
    }

    @PostMapping("/periods/{period}/finalize")
    public Map<String, Object> finalizePeriod(@PathVariable String period) {
        requireEdit();
        return worksheets.finalizePeriod(period, access.userId());
    }

    @PostMapping("/periods/{period}/reopen")
    public Map<String, Object> reopen(@PathVariable String period, @RequestBody(required = false) JsonNode body) {
        requireEdit();
        return worksheets.reopen(period, body, access.userId());
    }
}
