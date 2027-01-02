package id.neravoxa.erp.contract;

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
 * Kontrak pembelian & subkontrak — {@code /api/erp/purchase-contracts/**}. Baca butuh izin lihat Purchase Order, tulis butuh
 * izin ubah (ErpRouteGuard). Aktifkan/tutup/akhiri, adendum, sahkan/batalkan sertifikat, lepas retensi, dan pengaturan akun
 * butuh kapabilitas {@code purchase.contract_manage}.
 */
@RestController
@RequestMapping("/api/erp/purchase-contracts")
@RequiredArgsConstructor
@Tag(name = "ERP - Kontrak & Subkontrak", description = "Kontrak payung pemasok, PO call-off, subkontrak BOQ, sertifikat progres, retensi, adendum")
public class ErpPurchaseContractController {

    private final ErpAccess access;
    private final ErpPurchaseContractService contracts;
    private final ErpContractCallOffService callOffs;
    private final ErpContractCertificateService certificates;

    private void manage() {
        access.requireCap(ErpPurchaseContractService.MANAGE_CAP);
    }

    @GetMapping
    public Map<String, Object> list(@RequestParam Map<String, String> query) {
        return contracts.list(query);
    }

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        Map<String, Object> out = new LinkedHashMap<>(contracts.settings());
        out.put("canManage", access.hasCap(ErpPurchaseContractService.MANAGE_CAP));
        return out;
    }

    @PutMapping("/settings")
    public Map<String, Object> updateSettings(@RequestBody(required = false) JsonNode body) {
        manage();
        return contracts.updateSettings(body, access.userId());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Kontrak lengkap: baris + pemakaian PO / progres BOQ, PO call-off, sertifikat, retensi, adendum")
    public Map<String, Object> get(@PathVariable String id) {
        Map<String, Object> out = new LinkedHashMap<>(contracts.get(id));
        if ("Work".equals(out.get("kind"))) {
            out.put("certificates", certificates.list(id));
            out.put("retentionReleases", certificates.releases(id));
        } else {
            out.put("certificates", List.of());
            out.put("retentionReleases", List.of());
        }
        return out;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(contracts.create(body, access.userId()));
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return contracts.update(id, body);
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        contracts.delete(id);
        return Map.of("message", "Kontrak dihapus.");
    }

    @PostMapping("/{id}/activate")
    public Map<String, Object> activate(@PathVariable String id) {
        manage();
        return contracts.activate(id, access.userId());
    }

    @PostMapping("/{id}/close")
    public Map<String, Object> close(@PathVariable String id) {
        manage();
        return contracts.close(id, access.userId());
    }

    @PostMapping("/{id}/terminate")
    public Map<String, Object> terminate(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        manage();
        return contracts.terminate(id, body, access.userId());
    }

    @PostMapping("/{id}/amend")
    @Operation(summary = "Adendum kontrak aktif: baris, harga, masa berlaku, plafon (dengan alasan)")
    public Map<String, Object> amend(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        manage();
        return contracts.amend(id, body, access.userId());
    }

    @PostMapping("/{id}/purchase-orders")
    @Operation(summary = "Buat PO call-off dari kontrak pasokan (harga & sisa komitmen kontrak)")
    public ResponseEntity<Object> callOff(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(callOffs.callOff(id, body, access.userId()));
    }

    @GetMapping("/{id}/certificates/{certId}")
    public Map<String, Object> certificate(@PathVariable String id, @PathVariable String certId) {
        return certificates.get(id, certId);
    }

    @PostMapping("/{id}/certificates")
    public ResponseEntity<Map<String, Object>> createCertificate(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(certificates.create(id, body, access.userId()));
    }

    @PutMapping("/{id}/certificates/{certId}")
    public Map<String, Object> updateCertificate(@PathVariable String id, @PathVariable String certId, @RequestBody(required = false) JsonNode body) {
        return certificates.update(id, certId, body);
    }

    @DeleteMapping("/{id}/certificates/{certId}")
    public Map<String, Object> deleteCertificate(@PathVariable String id, @PathVariable String certId) {
        certificates.delete(id, certId);
        return Map.of("message", "Draft sertifikat dihapus.");
    }

    @PostMapping("/{id}/certificates/{certId}/certify")
    @Operation(summary = "Sahkan sertifikat progres → invoice pembelian (nilai periode, PPN/PPh kontrak, retensi)")
    public Map<String, Object> certify(@PathVariable String id, @PathVariable String certId) {
        manage();
        return certificates.certify(id, certId, access.userId());
    }

    @PostMapping("/{id}/certificates/{certId}/cancel")
    public Map<String, Object> cancelCertificate(@PathVariable String id, @PathVariable String certId, @RequestBody(required = false) JsonNode body) {
        manage();
        return certificates.cancel(id, certId, body, access.userId());
    }

    @PostMapping("/{id}/retention-releases")
    @Operation(summary = "Lepas retensi → invoice pembelian (Hutang Retensi → Hutang Usaha)")
    public ResponseEntity<Map<String, Object>> release(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        manage();
        return ResponseEntity.status(201).body(certificates.release(id, body, access.userId()));
    }

    @PostMapping("/{id}/retention-releases/{releaseId}/cancel")
    public Map<String, Object> cancelRelease(@PathVariable String id, @PathVariable String releaseId) {
        manage();
        return certificates.cancelRelease(id, releaseId, access.userId());
    }
}
