package id.neravoxa.erp.costing;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ListQuery;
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
 * Pusat biaya &amp; anggaran — {@code /api/erp/cost-accounting/**}. ErpRouteGuard: baca dengan izin Jurnal atau Laporan; ubah
 * butuh hak ubah Jurnal (dicek di sini). Menyetujui / membuka kembali anggaran butuh kapabilitas {@code approval.decide}.
 */
@RestController
@RequestMapping("/api/erp/cost-accounting")
@RequiredArgsConstructor
@Tag(name = "ERP - Pusat Biaya & Anggaran", description = "Pusat biaya per baris jurnal, laba rugi per pusat biaya, anggaran vs realisasi")
public class ErpCostingController {

    private final ErpAccess access;
    private final ErpCostCenterService costCenters;
    private final ErpBudgetService budgets;

    private void requireEdit() {
        access.requireCan("journal", "edit");
    }

    @GetMapping("/cost-centers")
    public List<Map<String, Object>> costCenters(@RequestParam Map<String, String> query) {
        return costCenters.costCenters(ListQuery.bool(query, "activeOnly"));
    }

    @GetMapping("/branches")
    public List<Map<String, Object>> branches() {
        return costCenters.branches();
    }

    @PostMapping("/cost-centers")
    public ResponseEntity<Map<String, Object>> createCostCenter(@RequestBody(required = false) JsonNode body) {
        requireEdit();
        return ResponseEntity.status(201).body(costCenters.createCostCenter(ErpCostCenterService.CostCenterInput.parse(body)));
    }

    @PutMapping("/cost-centers/{id}")
    public Map<String, Object> updateCostCenter(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        requireEdit();
        return costCenters.updateCostCenter(id, ErpCostCenterService.CostCenterInput.parse(body));
    }

    @GetMapping("/rules")
    public List<Map<String, Object>> rules() {
        return costCenters.rules();
    }

    @PutMapping("/rules/{accountId}")
    @Operation(summary = "Pusat biaya bawaan akun (null = hapus aturan); berlaku untuk baris jurnal baru")
    public List<Map<String, Object>> setRule(@PathVariable String accountId, @RequestBody(required = false) JsonNode body) {
        requireEdit();
        return costCenters.setRule(accountId, body == null ? null : body.path("costCenterId").asText(null), access.userId());
    }

    @GetMapping("/lines")
    public Map<String, Object> lines(@RequestParam Map<String, String> query) {
        return costCenters.lines(query);
    }

    @PostMapping("/lines/assign")
    public Map<String, Object> assign(@RequestBody(required = false) JsonNode body) {
        requireEdit();
        return costCenters.assign(ErpCostCenterService.AssignInput.parse(body), access.userId());
    }

    @GetMapping("/reports/profit-loss")
    public Map<String, Object> profitLoss(@RequestParam Map<String, String> query) {
        return costCenters.profitLoss(query);
    }

    @GetMapping("/budgets")
    public List<Map<String, Object>> budgets() {
        return budgets.list();
    }

    @GetMapping("/budgets/{id}")
    public Map<String, Object> budget(@PathVariable String id) {
        return budgets.get(id);
    }

    @PostMapping("/budgets")
    public ResponseEntity<Map<String, Object>> createBudget(@RequestBody(required = false) JsonNode body) {
        requireEdit();
        return ResponseEntity.status(201).body(budgets.create(ErpBudgetService.HeaderInput.parse(body), access.userId()));
    }

    @PutMapping("/budgets/{id}")
    public Map<String, Object> saveBudget(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        requireEdit();
        return budgets.save(id, ErpBudgetService.LinesInput.parse(body));
    }

    @PostMapping("/budgets/{id}/approve")
    public Map<String, Object> approve(@PathVariable String id) {
        access.requireCap("approval.decide");
        return budgets.setStatus(id, true, access.userId());
    }

    @PostMapping("/budgets/{id}/reopen")
    public Map<String, Object> reopen(@PathVariable String id) {
        access.requireCap("approval.decide");
        return budgets.setStatus(id, false, access.userId());
    }

    @DeleteMapping("/budgets/{id}")
    public Map<String, Object> deleteBudget(@PathVariable String id) {
        requireEdit();
        budgets.delete(id);
        return Map.of("message", "Anggaran dihapus.");
    }

    @GetMapping("/budgets/{id}/vs-actual")
    public Map<String, Object> vsActual(@PathVariable String id, @RequestParam(required = false) String upTo) {
        return budgets.vsActual(id, upTo);
    }
}
