package id.neravoxa.erp.incentive;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.security.ErpAccess;
import id.neravoxa.erp.pricing.ErpSalesIncentiveSettingsService;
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
 * Rebate & komisi penjualan — {@code /api/erp/sales-incentives/**}. Baca butuh izin lihat modul {@code sales_order}, tulis
 * butuh izin edit (ErpRouteGuard). Posting penyelesaian rebate & perhitungan komisi butuh kapabilitas
 * {@code sales.incentive_post}; pembatalannya juga butuh {@code doc.cancel}.
 */
@RestController
@RequestMapping("/api/erp/sales-incentives")
@RequiredArgsConstructor
@Tag(name = "ERP - Rebate & Komisi Penjualan", description = "Perjanjian & penyelesaian rebate, aturan & perhitungan komisi")
public class ErpSalesIncentiveController {

    private final ErpAccess access;
    private final ErpRebateService rebates;
    private final ErpCommissionService commissions;

    private static String reason(JsonNode body) {
        return body == null ? null : body.path("reason").asText(null);
    }

    // ───────────────────────────── rebate ─────────────────────────────

    @GetMapping("/rebates")
    public Map<String, Object> rebates(@RequestParam Map<String, String> query) {
        return rebates.list(query);
    }

    @GetMapping("/rebates/{id}")
    public Map<String, Object> rebate(@PathVariable String id) {
        return rebates.get(id);
    }

    @PostMapping("/rebates")
    public ResponseEntity<Map<String, Object>> createRebate(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(rebates.create(body, access.userId()));
    }

    @PutMapping("/rebates/{id}")
    public Map<String, Object> updateRebate(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return rebates.update(id, body);
    }

    @DeleteMapping("/rebates/{id}")
    public Map<String, Object> deleteRebate(@PathVariable String id) {
        rebates.delete(id);
        return Map.of("message", "Perjanjian rebate dihapus.");
    }

    @GetMapping("/rebates/{id}/statement")
    @Operation(summary = "Rebate berjalan per pelanggan s.d. tanggal: volume, tingkat tercapai, hak rebate, yang sudah & yang perlu diselesaikan")
    public Map<String, Object> statement(@PathVariable String id, @RequestParam(required = false) String date) {
        return rebates.statement(id, date);
    }

    @PostMapping("/rebates/{id}/settle")
    @Operation(summary = "Selesaikan rebate s.d. tanggal: jurnal rebate + kredit (uang muka) pelanggan")
    public ResponseEntity<Map<String, Object>> settle(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCap(ErpSalesIncentiveSettingsService.POST_CAP);
        return ResponseEntity.status(201).body(rebates.settle(id, body, access.userId()));
    }

    @GetMapping("/rebate-settlements")
    public Map<String, Object> settlements(@RequestParam Map<String, String> query) {
        return rebates.settlements(query);
    }

    @GetMapping("/rebate-settlements/{id}")
    public Map<String, Object> settlement(@PathVariable String id) {
        return rebates.settlement(id);
    }

    @PostMapping("/rebate-settlements/{id}/cancel")
    public Map<String, Object> cancelSettlement(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCap(ErpSalesIncentiveSettingsService.POST_CAP);
        access.requireCap("doc.cancel");
        return rebates.cancel(id, reason(body), access.userId());
    }

    // ───────────────────────────── komisi ─────────────────────────────

    @GetMapping("/commission-rules")
    public Map<String, Object> commissionRules(@RequestParam Map<String, String> query) {
        return commissions.rules(query);
    }

    @PostMapping("/commission-rules")
    public ResponseEntity<Map<String, Object>> createCommissionRule(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(commissions.createRule(body, access.userId()));
    }

    @PutMapping("/commission-rules/{id}")
    public Map<String, Object> updateCommissionRule(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return commissions.updateRule(id, body);
    }

    @DeleteMapping("/commission-rules/{id}")
    public Map<String, Object> deleteCommissionRule(@PathVariable String id) {
        commissions.deleteRule(id);
        return Map.of("message", "Aturan komisi dihapus.");
    }

    @GetMapping("/commission/preview")
    @Operation(summary = "Pratinjau komisi s.d. tanggal: komisi baru per baris invoice dan koreksi retur/pembatalan")
    public Map<String, Object> preview(@RequestParam(required = false) String date, @RequestParam(required = false) String salespersonId) {
        return commissions.preview(date, salespersonId);
    }

    @GetMapping("/commission-runs")
    public Map<String, Object> runs(@RequestParam Map<String, String> query) {
        return commissions.runs(query);
    }

    @GetMapping("/commission-runs/{id}")
    public Map<String, Object> run(@PathVariable String id) {
        return commissions.runDetail(id);
    }

    @PostMapping("/commission-runs")
    @Operation(summary = "Posting komisi s.d. tanggal: jurnal beban komisi / utang komisi per sales")
    public ResponseEntity<Map<String, Object>> createRun(@RequestBody(required = false) JsonNode body) {
        access.requireCap(ErpSalesIncentiveSettingsService.POST_CAP);
        return ResponseEntity.status(201).body(commissions.run(body, access.userId()));
    }

    @PostMapping("/commission-runs/{id}/cancel")
    public Map<String, Object> cancelRun(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCap(ErpSalesIncentiveSettingsService.POST_CAP);
        access.requireCap("doc.cancel");
        return commissions.cancel(id, reason(body), access.userId());
    }
}
