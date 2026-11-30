package id.neravoxa.erp.project;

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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Akuntansi proyek — {@code /api/erp/projects/**}. Baca butuh izin lihat modul Proyek, tulis butuh izin ubah
 * (ErpRouteGuard; {@code /projects/options} cukup hak lihat Proyek, Purchase Order, atau Jurnal). Aktifkan/selesai/buka/
 * tutup/batal dan tagih termin butuh kapabilitas {@code project.manage}; tagih termin juga butuh hak ubah Invoice Penjualan.
 */
@RestController
@RequestMapping("/api/erp/projects")
@RequiredArgsConstructor
@Tag(name = "ERP - Proyek", description = "Proyek, WBS & anggaran, biaya/pendapatan per baris jurnal, termin penagihan, metrik EV/POC")
public class ErpProjectController {

    private final ErpAccess access;
    private final ErpProjectService projects;
    private final ErpProjectLedgerService ledger;
    private final ErpProjectBillingService billing;

    private void manage() {
        access.requireCap(ErpProjectService.MANAGE_CAP);
    }

    @GetMapping
    public Map<String, Object> list(@RequestParam Map<String, String> query) {
        return projects.list(query);
    }

    @GetMapping("/options")
    public List<Map<String, Object>> options() {
        return projects.options();
    }

    @GetMapping("/lines")
    @Operation(summary = "Baris jurnal pendapatan/beban (+ tanda proyek) untuk penandaan & rincian biaya proyek")
    public Map<String, Object> lines(@RequestParam Map<String, String> query) {
        return ledger.lines(query);
    }

    @PostMapping("/lines/assign")
    public Map<String, Object> assign(@RequestBody(required = false) JsonNode body) {
        return ledger.assign(body, access.userId());
    }

    @GetMapping("/category-rules")
    public List<Map<String, Object>> categoryRules() {
        return ledger.categoryRules();
    }

    @PutMapping("/category-rules/{accountId}")
    public List<Map<String, Object>> setCategoryRule(@PathVariable String accountId, @RequestBody(required = false) JsonNode body) {
        return ledger.setCategoryRule(accountId, body, access.userId());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Proyek lengkap: metrik, aktivitas (anggaran/realisasi/terikat), kategori, tren bulanan, subkontrak, termin")
    public Map<String, Object> get(@PathVariable String id) {
        Map<String, Object> out = new LinkedHashMap<>(projects.get(id));
        out.put("milestones", billing.list(id));
        out.put("canManage", access.hasCap(ErpProjectService.MANAGE_CAP));
        out.put("canInvoice", access.hasCap(ErpProjectService.MANAGE_CAP) && access.can("sales_invoice", "edit"));
        return out;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(projects.create(body, access.userId()));
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return projects.update(id, body);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        projects.delete(id);
        return Map.of("message", "Proyek dihapus.");
    }

    @PutMapping("/{id}/plan")
    @Operation(summary = "Simpan WBS (aktivitas) dan anggaran biaya per aktivitas × kategori")
    public Map<String, Object> savePlan(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return projects.savePlan(id, body);
    }

    @PutMapping("/{id}/progress")
    public Map<String, Object> progress(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return projects.updateProgress(id, body, access.userId());
    }

    @PostMapping("/{id}/activate")
    public Map<String, Object> activate(@PathVariable String id) {
        manage();
        return projects.activate(id, access.userId());
    }

    @PostMapping("/{id}/complete")
    public Map<String, Object> complete(@PathVariable String id) {
        manage();
        return projects.complete(id, access.userId());
    }

    @PostMapping("/{id}/reopen")
    public Map<String, Object> reopen(@PathVariable String id) {
        manage();
        return projects.reopen(id);
    }

    @PostMapping("/{id}/close")
    public Map<String, Object> close(@PathVariable String id) {
        manage();
        return projects.close(id, access.userId());
    }

    @PostMapping("/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        manage();
        return projects.cancel(id, body, access.userId());
    }

    @PostMapping("/{id}/milestones")
    public ResponseEntity<List<Map<String, Object>>> createMilestone(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(billing.create(id, body));
    }

    @PutMapping("/{id}/milestones/{milestoneId}")
    public List<Map<String, Object>> updateMilestone(@PathVariable String id, @PathVariable String milestoneId,
                                                     @RequestBody(required = false) JsonNode body) {
        return billing.update(id, milestoneId, body);
    }

    @DeleteMapping("/{id}/milestones/{milestoneId}")
    public List<Map<String, Object>> deleteMilestone(@PathVariable String id, @PathVariable String milestoneId) {
        return billing.delete(id, milestoneId);
    }

    @PostMapping("/{id}/milestones/{milestoneId}/invoice")
    @Operation(summary = "Tagih termin → invoice penjualan (baris pendapatan otomatis bertanda proyek)")
    public ResponseEntity<Map<String, Object>> invoice(@PathVariable String id, @PathVariable String milestoneId,
                                                       @RequestBody(required = false) JsonNode body) {
        manage();
        access.requireCan("sales_invoice", "edit");
        return ResponseEntity.status(201).body(billing.invoice(id, milestoneId, body, access.userId()));
    }
}
