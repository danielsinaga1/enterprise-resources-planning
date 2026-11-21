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
import java.util.List;
import java.util.Map;

/**
 * Harga jual, diskon & batas kredit pelanggan — {@code /api/erp/sales-pricing/**}. GET terbuka bagi pengguna ERP (mengisi
 * form penjualan); tulis butuh izin edit modul {@code sales_order} (ErpRouteGuard). Pengaturan batas kredit, batas per
 * pelanggan, dan penahanan butuh kapabilitas {@code sales.credit_manage}; dasar komisi & akun rebate/komisi butuh
 * {@code sales.incentive_post}.
 */
@RestController
@RequestMapping("/api/erp/sales-pricing")
@RequiredArgsConstructor
@Tag(name = "ERP - Harga Jual & Batas Kredit", description = "Daftar harga, grup & aturan diskon, sales, harga usulan per pelanggan, batas & penahanan kredit")
public class ErpSalesPricingController {

    private final ErpAccess access;
    private final ErpPriceListService priceLists;
    private final ErpCreditService credit;
    private final ErpSalesGroupService groups;
    private final ErpDiscountRuleService discountRules;
    private final ErpSalespersonService salespeople;
    private final ErpSalesIncentiveSettingsService incentiveSettings;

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
    @Operation(summary = "Harga & diskon usulan satu barang/jasa untuk pelanggan pada tanggal dokumen (daftar harga pelanggan, lalu daftar "
            + "bawaan; digabung aturan diskon)")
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

    // ───────────────────────────── grup pelanggan & grup barang ─────────────────────────────

    @GetMapping("/customer-groups")
    public Map<String, Object> customerGroups(@RequestParam Map<String, String> query) {
        return groups.customerGroups(query);
    }

    @GetMapping("/customer-groups/members")
    public List<Map<String, Object>> customerMemberships() {
        return groups.customerMemberships();
    }

    @GetMapping("/customer-groups/{id}")
    public Map<String, Object> customerGroup(@PathVariable String id) {
        return groups.customerGroup(id);
    }

    @PostMapping("/customer-groups")
    public ResponseEntity<Map<String, Object>> createCustomerGroup(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(groups.createCustomerGroup(body, access.userId()));
    }

    @PutMapping("/customer-groups/{id}")
    public Map<String, Object> updateCustomerGroup(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return groups.updateCustomerGroup(id, body, access.userId());
    }

    @DeleteMapping("/customer-groups/{id}")
    public Map<String, Object> deleteCustomerGroup(@PathVariable String id) {
        groups.deleteCustomerGroup(id);
        return Map.of("message", "Grup pelanggan dihapus.");
    }

    @GetMapping("/item-groups")
    public Map<String, Object> itemGroups(@RequestParam Map<String, String> query) {
        return groups.itemGroups(query);
    }

    @GetMapping("/item-groups/members")
    public List<Map<String, Object>> itemMemberships() {
        return groups.itemMemberships();
    }

    @GetMapping("/item-groups/{id}")
    public Map<String, Object> itemGroup(@PathVariable String id) {
        return groups.itemGroup(id);
    }

    @PostMapping("/item-groups")
    public ResponseEntity<Map<String, Object>> createItemGroup(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(groups.createItemGroup(body, access.userId()));
    }

    @PutMapping("/item-groups/{id}")
    public Map<String, Object> updateItemGroup(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return groups.updateItemGroup(id, body);
    }

    @DeleteMapping("/item-groups/{id}")
    public Map<String, Object> deleteItemGroup(@PathVariable String id) {
        groups.deleteItemGroup(id);
        return Map.of("message", "Grup barang dihapus.");
    }

    // ───────────────────────────── aturan diskon ─────────────────────────────

    @GetMapping("/discount-rules")
    public Map<String, Object> discountRules(@RequestParam Map<String, String> query) {
        return discountRules.list(query);
    }

    @GetMapping("/discount-rules/{id}")
    public Map<String, Object> discountRule(@PathVariable String id) {
        return discountRules.get(id);
    }

    @PostMapping("/discount-rules")
    public ResponseEntity<Map<String, Object>> createDiscountRule(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(discountRules.create(body, access.userId()));
    }

    @PutMapping("/discount-rules/{id}")
    public Map<String, Object> updateDiscountRule(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return discountRules.update(id, body);
    }

    @DeleteMapping("/discount-rules/{id}")
    public Map<String, Object> deleteDiscountRule(@PathVariable String id) {
        discountRules.delete(id);
        return Map.of("message", "Aturan diskon dihapus.");
    }

    // ───────────────────────────── sales ─────────────────────────────

    @GetMapping("/salespeople")
    public Map<String, Object> salespeople(@RequestParam Map<String, String> query) {
        return salespeople.list(query);
    }

    @GetMapping("/salespeople/{id}")
    public Map<String, Object> salesperson(@PathVariable String id) {
        return salespeople.get(id);
    }

    @PostMapping("/salespeople")
    public ResponseEntity<Map<String, Object>> createSalesperson(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(salespeople.create(body, access.userId()));
    }

    @PutMapping("/salespeople/{id}")
    public Map<String, Object> updateSalesperson(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return salespeople.update(id, body);
    }

    @DeleteMapping("/salespeople/{id}")
    public Map<String, Object> deleteSalesperson(@PathVariable String id) {
        salespeople.delete(id);
        return Map.of("message", "Sales dihapus.");
    }

    // ───────────────────────────── pengaturan diskon, rebate & komisi ─────────────────────────────

    @GetMapping("/incentive-settings")
    public Map<String, Object> incentiveSettings() {
        Map<String, Object> out = incentiveSettings.get();
        out.put("canPost", access.hasCap(ErpSalesIncentiveSettingsService.POST_CAP));
        return out;
    }

    @PutMapping("/incentive-settings")
    public Map<String, Object> updateIncentiveSettings(@RequestBody(required = false) JsonNode body) {
        boolean canPost = access.hasCap(ErpSalesIncentiveSettingsService.POST_CAP);
        Map<String, Object> out = incentiveSettings.update(body, canPost, access.userId());
        out.put("canPost", canPost);
        return out;
    }
}
