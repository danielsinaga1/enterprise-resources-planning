package id.neravoxa.erp.fx;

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
 * Valas &amp; kurs — {@code /api/erp/fx/**}. ErpRouteGuard: baca dengan izin Jurnal atau Laporan; ubah dicek di sini (hak ubah
 * Jurnal; pelunasan juga butuh hak ubah Transaksi Bank/Kas).
 */
@RestController
@RequestMapping("/api/erp/fx")
@RequiredArgsConstructor
@Tag(name = "ERP - Valas & Kurs", description = "Mata uang, kurs, dokumen valas, pelunasan dengan selisih kurs, revaluasi akhir bulan")
public class ErpFxController {

    private final ErpAccess access;
    private final ErpFxService fx;

    private void requireEdit() {
        access.requireCan("journal", "edit");
    }

    @GetMapping("/currencies")
    public List<Map<String, Object>> currencies() {
        return fx.currencies();
    }

    @PutMapping("/currencies")
    public List<Map<String, Object>> saveCurrency(@RequestBody(required = false) JsonNode body) {
        requireEdit();
        return fx.saveCurrency(body);
    }

    @GetMapping("/rates")
    public Map<String, Object> rates(@RequestParam Map<String, String> query) {
        return fx.rates(query);
    }

    @PostMapping("/rates")
    public Map<String, Object> saveRate(@RequestBody(required = false) JsonNode body) {
        requireEdit();
        return fx.saveRate(body, access.userId());
    }

    @DeleteMapping("/rates/{id}")
    public Map<String, Object> deleteRate(@PathVariable String id) {
        requireEdit();
        fx.deleteRate(id);
        return Map.of("message", "Kurs dihapus.");
    }

    @GetMapping("/rate")
    @Operation(summary = "Kurs terakhir sampai tanggal tertentu")
    public Map<String, Object> rate(@RequestParam(required = false) String currency, @RequestParam(required = false) String date) {
        return fx.rateOn(currency, date);
    }

    @GetMapping("/documents")
    public Map<String, Object> documents(@RequestParam Map<String, String> query) {
        return fx.documents(query);
    }

    @GetMapping("/documents/candidates")
    public List<Map<String, Object>> candidates(@RequestParam(required = false) String docType, @RequestParam(required = false) String search) {
        return fx.candidates(docType, search);
    }

    @GetMapping("/documents/{id}")
    public Map<String, Object> document(@PathVariable String id) {
        return fx.document(id);
    }

    @PostMapping("/documents")
    public ResponseEntity<Map<String, Object>> register(@RequestBody(required = false) JsonNode body) {
        requireEdit();
        return ResponseEntity.status(201).body(fx.register(body, access.userId()));
    }

    @DeleteMapping("/documents/{id}")
    public Map<String, Object> unregister(@PathVariable String id) {
        requireEdit();
        fx.unregister(id);
        return Map.of("message", "Tanda valas dihapus.");
    }

    @PostMapping("/documents/{id}/settle")
    public Map<String, Object> settle(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        requireEdit();
        access.requireCan("payment", "edit");
        return fx.settle(id, body, access.userId());
    }

    @GetMapping("/revaluations")
    public List<Map<String, Object>> revaluations() {
        return fx.revaluations();
    }

    @GetMapping("/revaluations/preview")
    public Map<String, Object> preview(@RequestParam(required = false) String period) {
        return fx.preview(period);
    }

    @PostMapping("/revaluations")
    public Map<String, Object> revalue(@RequestBody(required = false) JsonNode body) {
        requireEdit();
        return fx.revalue(body == null ? null : body.path("period").asText(null), access.userId());
    }
}
