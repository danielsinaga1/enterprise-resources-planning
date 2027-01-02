package id.neravoxa.erp.taxation;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * PPh default baris faktur pembelian — {@code /api/erp/purchase/invoices/pph-defaults}. Di bawah jalur faktur pembelian agar
 * pengguna dengan izin Faktur Pembelian (tanpa izin modul Pajak) tetap mendapat PPh otomatis; gerbang ErpRouteGuard
 * {@code purchase/invoices}.
 */
@RestController
@RequestMapping("/api/erp/purchase/invoices")
@RequiredArgsConstructor
@Tag(name = "ERP - Pajak", description = "PPh otomatis per pemasok × barang untuk faktur pembelian")
public class ErpPurchasePphController {

    private final ErpPphRuleService pphRules;

    @GetMapping("/pph-defaults")
    @Operation(summary = "PPh per barang untuk pemasok (aturan pemasok × barang → barang) + default pemasok untuk baris jasa")
    public Map<String, Object> pphDefaults(@RequestParam(required = false) String partyId, @RequestParam(required = false) String itemIds) {
        return pphRules.defaults(partyId, ErpPphRuleService.splitIds(itemIds));
    }
}
