package id.neravoxa.erp.incentive;

import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Sales pada invoice penjualan — {@code /api/erp/sales/invoices/{id}/salesperson}; izin modul Invoice Penjualan
 * (ErpRouteGuard {@code sales/invoices}). Sales efektif = sales invoice → sales Sales Order asal → sales bawaan pelanggan.
 */
@RestController
@RequestMapping("/api/erp/sales/invoices")
@RequiredArgsConstructor
@Tag(name = "ERP - Rebate & Komisi Penjualan")
public class ErpInvoiceSalespersonController {

    private final ErpCommissionService commissions;

    @GetMapping("/{id}/salesperson")
    @Operation(summary = "Sales invoice (beserta sumbernya) dan perhitungan komisi yang sudah memuatnya")
    public Map<String, Object> salesperson(@PathVariable String id) {
        return commissions.invoiceSalesperson(id);
    }

    @PutMapping("/{id}/salesperson")
    @Operation(summary = "Ubah sales invoice (ditolak bila komisinya sudah dihitung)")
    public Map<String, Object> setSalesperson(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return commissions.setInvoiceSalesperson(id, body);
    }
}
