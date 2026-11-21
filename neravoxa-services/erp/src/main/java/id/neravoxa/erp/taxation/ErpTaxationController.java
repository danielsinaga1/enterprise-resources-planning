package id.neravoxa.erp.taxation;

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
 * Pajak Indonesia — {@code /api/erp/taxation/**}. Gerbang modul {@code tax} (GET = view, tulis = edit) dijalankan
 * ErpRouteGuard; pembatalan dokumen pajak dan posting/batal penyelesaian PPN butuh {@code doc.cancel}.
 */
@RestController
@RequestMapping("/api/erp/taxation")
@RequiredArgsConstructor
@Tag(name = "ERP - Pajak", description = "Faktur pajak keluaran/masukan, bukti potong PPh, ekspor XML Coretax, penyelesaian PPN masa")
public class ErpTaxationController {

    private final ErpAccess access;
    private final ErpTaxProfileService profiles;
    private final ErpTaxInvoiceOutService invoicesOut;
    private final ErpTaxInvoiceInService invoicesIn;
    private final ErpTaxWithholdingService withholdings;
    private final ErpVatSettlementService settlements;
    private final ErpPphRuleService pphRules;

    // ── Master ──

    @GetMapping("/company")
    public Map<String, Object> company() {
        return profiles.company();
    }

    @PutMapping("/company")
    public Map<String, Object> updateCompany(@RequestBody(required = false) JsonNode body) {
        return profiles.updateCompany(TaxRequests.CompanyInput.parse(body), access.userId());
    }

    @GetMapping("/parties")
    @Operation(summary = "Mitra aktif + identitas pajak → { data, total, page, limit }")
    public Map<String, Object> parties(@RequestParam Map<String, String> query) {
        return profiles.parties(query);
    }

    @PutMapping("/parties/{partyId}")
    public Map<String, Object> updateParty(@PathVariable String partyId, @RequestBody(required = false) JsonNode body) {
        return profiles.updateParty(partyId, TaxRequests.PartyInput.parse(body));
    }

    @GetMapping("/withholding-codes")
    public List<Map<String, Object>> codes(@RequestParam(required = false, defaultValue = "false") boolean active) {
        return profiles.codes(active);
    }

    @PostMapping("/withholding-codes")
    public ResponseEntity<Map<String, Object>> createCode(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(profiles.createCode(TaxRequests.CodeInput.parse(body)));
    }

    @PutMapping("/withholding-codes/{id}")
    public Map<String, Object> updateCode(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return profiles.updateCode(id, TaxRequests.CodeInput.parse(body));
    }

    @DeleteMapping("/withholding-codes/{id}")
    public Map<String, Object> deleteCode(@PathVariable String id) {
        return profiles.deleteCode(id);
    }

    @GetMapping("/unit-codes")
    public Map<String, Object> units() {
        return profiles.units();
    }

    @PutMapping("/unit-codes")
    public Map<String, Object> saveUnit(@RequestBody(required = false) JsonNode body) {
        return profiles.saveUnit(TaxRequests.UnitInput.parse(body));
    }

    @DeleteMapping("/unit-codes")
    public Map<String, Object> deleteUnit(@RequestParam String unit) {
        return profiles.deleteUnit(unit);
    }

    @GetMapping("/items")
    public Map<String, Object> items(@RequestParam Map<String, String> query) {
        return profiles.items(query);
    }

    @PutMapping("/items/{refType}/{refId}")
    public Map<String, Object> updateItem(@PathVariable String refType, @PathVariable String refId,
                                          @RequestBody(required = false) JsonNode body) {
        return profiles.updateItem(refType, refId, TaxRequests.ItemInput.parse(body));
    }

    @GetMapping("/pph-rules")
    @Operation(summary = "Aturan PPh pemasok × barang → { data, total, page, limit }")
    public Map<String, Object> pphRules(@RequestParam Map<String, String> query) {
        return pphRules.list(query);
    }

    @PutMapping("/pph-rules")
    public Map<String, Object> savePphRule(@RequestBody(required = false) JsonNode body) {
        return pphRules.save(body, access.userId());
    }

    @DeleteMapping("/pph-rules/{id}")
    public ResponseEntity<Void> deletePphRule(@PathVariable String id) {
        pphRules.delete(id);
        return ResponseEntity.noContent().build();
    }

    // ── Faktur Pajak Keluaran ──

    @GetMapping("/invoices-out")
    public Map<String, Object> listOut(@RequestParam Map<String, String> query) {
        return invoicesOut.list(query);
    }

    @GetMapping("/invoices-out/candidates")
    @Operation(summary = "Invoice penjualan ber-PPN yang belum punya faktur pajak")
    public List<Map<String, Object>> candidatesOut(@RequestParam Map<String, String> query) {
        return invoicesOut.candidates(query);
    }

    @PostMapping("/invoices-out/generate")
    public Map<String, Object> generateOut(@RequestBody(required = false) JsonNode body) {
        return invoicesOut.generate(TaxRequests.IdsInput.parse(body), access.userId());
    }

    @PostMapping("/invoices-out/export")
    @Operation(summary = "Ekspor XML impor Coretax (TaxInvoiceBulk) → { fileName, xml, count }")
    public Map<String, Object> exportOut(@RequestBody(required = false) JsonNode body) {
        return invoicesOut.export(TaxRequests.IdsInput.parse(body), access.userId());
    }

    @GetMapping("/invoices-out/{id}")
    public Map<String, Object> detailOut(@PathVariable String id) {
        return invoicesOut.detail(id);
    }

    @PutMapping("/invoices-out/{id}")
    public Map<String, Object> updateOut(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return invoicesOut.update(id, TaxRequests.FakturOutUpdate.parse(body));
    }

    @PostMapping("/invoices-out/{id}/refresh")
    public Map<String, Object> refreshOut(@PathVariable String id) {
        return invoicesOut.refresh(id);
    }

    @PostMapping("/invoices-out/{id}/approve")
    @Operation(summary = "Catat nomor faktur pajak dari Coretax (status Approved)")
    public Map<String, Object> approveOut(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return invoicesOut.approve(id, TaxRequests.NumberInput.parse(body).number());
    }

    @PostMapping("/invoices-out/{id}/cancel")
    public Map<String, Object> cancelOut(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCap("doc.cancel");
        return invoicesOut.cancel(id, TaxRequests.CancelInput.parse(body).reason());
    }

    // ── Faktur Pajak Masukan ──

    @GetMapping("/invoices-in")
    public Map<String, Object> listIn(@RequestParam Map<String, String> query) {
        return invoicesIn.list(query);
    }

    @GetMapping("/invoices-in/candidates")
    @Operation(summary = "Invoice pembelian ber-PPN yang faktur pajaknya belum dicatat")
    public List<Map<String, Object>> candidatesIn(@RequestParam Map<String, String> query) {
        return invoicesIn.candidates(query);
    }

    @PostMapping("/invoices-in")
    public ResponseEntity<Map<String, Object>> createIn(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(invoicesIn.create(TaxRequests.FakturInInput.parse(body), access.userId()));
    }

    @GetMapping("/invoices-in/{id}")
    public Map<String, Object> detailIn(@PathVariable String id) {
        return invoicesIn.detail(id);
    }

    @PutMapping("/invoices-in/{id}")
    public Map<String, Object> updateIn(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return invoicesIn.update(id, TaxRequests.FakturInInput.parse(body));
    }

    @PostMapping("/invoices-in/{id}/credit")
    @Operation(summary = "Kreditkan pada masa tertentu / tidak dikreditkan / kembalikan ke Pending")
    public Map<String, Object> creditIn(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return invoicesIn.setCredit(id, TaxRequests.CreditInput.parse(body));
    }

    @PostMapping("/invoices-in/{id}/cancel")
    public Map<String, Object> cancelIn(@PathVariable String id) {
        access.requireCap("doc.cancel");
        return invoicesIn.cancel(id);
    }

    // ── Bukti Potong PPh ──

    @GetMapping("/withholdings")
    public Map<String, Object> listWithholdings(@RequestParam Map<String, String> query) {
        return withholdings.list(query);
    }

    @GetMapping("/withholdings/candidates")
    public List<Map<String, Object>> withholdingCandidates(@RequestParam Map<String, String> query) {
        return withholdings.candidates(query);
    }

    @PostMapping("/withholdings/generate")
    public Map<String, Object> generateWithholdings(@RequestBody(required = false) JsonNode body) {
        return withholdings.generate(TaxRequests.IdsInput.parse(body), access.userId());
    }

    @PostMapping("/withholdings/export")
    @Operation(summary = "Ekspor XML impor Coretax (BpuBulk) → { fileName, xml, count }")
    public Map<String, Object> exportWithholdings(@RequestBody(required = false) JsonNode body) {
        return withholdings.export(TaxRequests.IdsInput.parse(body), access.userId());
    }

    @PostMapping("/withholdings")
    public ResponseEntity<Map<String, Object>> createWithholding(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(withholdings.create(TaxRequests.WithholdingInput.parse(body), access.userId()));
    }

    @PutMapping("/withholdings/{id}")
    public Map<String, Object> updateWithholding(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return withholdings.update(id, TaxRequests.WithholdingInput.parse(body));
    }

    @PostMapping("/withholdings/{id}/issue")
    @Operation(summary = "Catat nomor bukti potong (Out → Issued, In → Received)")
    public Map<String, Object> issueWithholding(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return withholdings.issue(id, TaxRequests.NumberInput.parse(body).number());
    }

    @PostMapping("/withholdings/{id}/cancel")
    public Map<String, Object> cancelWithholding(@PathVariable String id) {
        access.requireCap("doc.cancel");
        return withholdings.cancel(id);
    }

    // ── Masa PPN & rekap ──

    @GetMapping("/vat-settlements")
    public List<Map<String, Object>> listSettlements() {
        return settlements.list();
    }

    @GetMapping("/vat-settlements/preview")
    public Map<String, Object> previewSettlement(@RequestParam String period) {
        return settlements.preview(period);
    }

    @PostMapping("/vat-settlements")
    @Operation(summary = "Posting jurnal penyelesaian PPN masa (PPN Keluaran vs Masukan)")
    public ResponseEntity<Map<String, Object>> postSettlement(@RequestBody(required = false) JsonNode body) {
        access.requireCap("doc.cancel");
        return ResponseEntity.status(201).body(settlements.post(TaxRequests.SettlementInput.parse(body), access.userId()));
    }

    @PostMapping("/vat-settlements/{id}/cancel")
    public Map<String, Object> cancelSettlement(@PathVariable String id) {
        access.requireCap("doc.cancel");
        return settlements.cancel(id);
    }

    @GetMapping("/recap")
    @Operation(summary = "Rekap masa: faktur keluaran, faktur masukan dikreditkan, bukti potong")
    public Map<String, Object> recap(@RequestParam String period) {
        return settlements.recap(period);
    }
}
