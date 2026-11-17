package id.neravoxa.erp.pricing;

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

import java.math.BigDecimal;
import java.util.Map;

/**
 * Harga jual & batas kredit pelanggan — {@code /api/erp/sales-pricing/**}. GET terbuka bagi pengguna ERP (mengisi form
 * penjualan); tulis butuh izin edit modul {@code sales_order} (ErpRouteGuard). Pengaturan batas kredit, batas per
 * pelanggan, dan penahanan butuh kapabilitas {@code sales.credit_manage}.
 */
@RestController
@RequestMapping("/api/erp/sales-pricing")
@RequiredArgsConstructor
@Tag(name = "ERP - Harga Jual & Batas Kredit", description = "Daftar harga, harga usulan per pelanggan, batas & penahanan kredit")
public class ErpSalesPricingController {

    private final ErpAccess access;
    private final ErpPriceListService priceLists;
    private final ErpCreditService credit;

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        Map<String, Object> out = credit.settings();
        out.put("canManageCredit", access.hasCap(ErpCreditService.MANAGE_CAP));
        return out;
    }

    @PutMapping("/settings")
    public Map<String, Object> updateSettings(@RequestBody(required = false) JsonNode body) {
        access.requireCap(ErpCreditService.MANAGE_CAP);
        Map<String, Object> out = credit.updateSettings(PricingRequests.SettingsInput.parse(body), access.userId());
        out.put("canManageCredit", true);
        return out;
    }

    @GetMapping("/price-lists")
    public Map<String, Object> priceLists(@RequestParam Map<String, String> query) {
        return priceLists.list(query);
    }

    @GetMapping("/price-lists/{id}")
    public Map<String, Object> priceList(@PathVariable String id) {
        return priceLists.get(id);
    }

    @PostMapping("/price-lists")
    public ResponseEntity<Map<String, Object>> createPriceList(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(priceLists.create(PricingRequests.PriceListInput.parse(body), access.userId()));
    }

    @PutMapping("/price-lists/{id}")
    public Map<String, Object> updatePriceList(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return priceLists.update(id, PricingRequests.PriceListInput.parse(body));
    }

    @DeleteMapping("/price-lists/{id}")
    public Map<String, Object> deletePriceList(@PathVariable String id) {
        priceLists.delete(id);
        return Map.of("message", "Daftar harga dihapus.");
    }

    @GetMapping("/price")
    @Operation(summary = "Harga usulan satu barang/jasa untuk pelanggan pada tanggal dokumen (daftar harga pelanggan, lalu daftar bawaan)")
    public Map<String, Object> price(@RequestParam(required = false) String partyId, @RequestParam(required = false) String inventoryItemId,
                                     @RequestParam(required = false) String serviceItemId, @RequestParam(required = false) BigDecimal quantity,
                                     @RequestParam(required = false) String date) {
        return priceLists.resolve(partyId, inventoryItemId, serviceItemId, quantity, date);
    }

    @GetMapping("/customers")
    public Map<String, Object> customers(@RequestParam Map<String, String> query) {
        return credit.customers(query);
    }

    @GetMapping("/customers/{partyId}")
    public Map<String, Object> customer(@PathVariable String partyId) {
        return credit.customer(partyId);
    }

    @PutMapping("/customers/{partyId}")
    public Map<String, Object> updateCustomer(@PathVariable String partyId, @RequestBody(required = false) JsonNode body) {
        return credit.updateTerms(partyId, PricingRequests.TermsInput.parse(body), access.hasCap(ErpCreditService.MANAGE_CAP), access.userId());
    }
}
