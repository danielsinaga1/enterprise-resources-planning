package id.neravoxa.erp.supplier;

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

import java.util.Map;

/** Pemasok Disetujui (ASL) — {@code /api/erp/approved-suppliers/**}; gerbang modul Pesanan Pembelian (ErpRouteGuard). */
@RestController
@RequestMapping("/api/erp/approved-suppliers")
@RequiredArgsConstructor
@Tag(name = "ERP - Pemasok Disetujui (ASL)", description = "Pemasok per barang, status & masa berlaku, pemeriksaan saat PO diajukan")
public class ErpSupplierApprovalController {

    private final ErpAccess access;
    private final ErpSupplierApprovalService asl;

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        return asl.settings();
    }

    @PutMapping("/settings")
    public Map<String, Object> updateSettings(@RequestBody(required = false) JsonNode body) {
        return asl.updateSettings(body, access.userId());
    }

    @GetMapping
    public Map<String, Object> list(@RequestParam Map<String, String> query) {
        return asl.list(query);
    }

    @GetMapping("/check")
    @Operation(summary = "Status ASL barang-barang untuk pemasok pada tanggal (form PO)")
    public Map<String, Object> check(@RequestParam(required = false) String partyId, @RequestParam Map<String, String> query,
                                     @RequestParam(required = false) String date) {
        return asl.check(partyId, ListQuery.csv(query, "itemIds"), date);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(asl.create(ErpSupplierApprovalService.EntryInput.parse(body), access.userId()));
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return asl.update(id, ErpSupplierApprovalService.EntryInput.parse(body), access.userId());
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        asl.delete(id);
        return Map.of("message", "Pemasok dihapus dari daftar.");
    }
}
