package id.neravoxa.erp.requisition;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.security.ErpAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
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
 * Permintaan Pembelian, RFQ, keputusan persetujuan, dan matriks otorisasi.
 * <ul>
 *   <li>{@code /api/erp/purchase-requisitions/**} dan {@code /api/erp/rfqs/**}: modul {@code purchase_requisition}
 *       (ErpRouteGuard). Membuat PO butuh juga izin edit {@code purchase_order}.</li>
 *   <li>{@code /api/erp/pr-approvals/**}: terbuka untuk user login; hak memutuskan dicek per jabatan/pengganti.</li>
 *   <li>{@code /api/erp/approval-matrix/**}: lihat terbuka, ubah butuh edit {@code settings}.</li>
 * </ul>
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "ERP - Permintaan Pembelian", description = "SPP, otorisasi bertingkat per jabatan, RFQ, PO dari SPP")
public class ErpRequisitionController {

    private final ErpAccess access;
    private final ErpRequisitionService requisitions;
    private final ErpRfqService rfqs;
    private final ErpApprovalMatrixService matrix;

    private boolean superAdmin() {
        return access.isSuperAdmin();
    }

    // ── SPP ──

    @GetMapping("/api/erp/purchase-requisitions")
    @Operation(summary = "Daftar SPP → { data, total, page, limit } (mine=true: SPP saya)")
    public Map<String, Object> list(@RequestParam Map<String, String> query) {
        return requisitions.list(query, access.userId());
    }

    @GetMapping("/api/erp/purchase-requisitions/{id}")
    public Map<String, Object> detail(@PathVariable String id) {
        return requisitions.detail(id, access.userId(), superAdmin());
    }

    @PostMapping("/api/erp/purchase-requisitions")
    public ResponseEntity<Map<String, Object>> create(@RequestBody(required = false) JsonNode body,
                                                      @RequestParam(required = false, defaultValue = "false") boolean submit) {
        return ResponseEntity.status(201).body(requisitions.create(PrRequests.RequisitionInput.parse(body), access.userId(), submit, superAdmin()));
    }

    @PutMapping("/api/erp/purchase-requisitions/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return requisitions.update(id, PrRequests.RequisitionInput.parse(body), access.userId(), superAdmin());
    }

    @PostMapping("/api/erp/purchase-requisitions/{id}/submit")
    public Map<String, Object> submit(@PathVariable String id) {
        return requisitions.submit(id, access.userId(), superAdmin());
    }

    @PostMapping("/api/erp/purchase-requisitions/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return requisitions.cancel(id, PrRequests.NoteInput.parse(body).note(), access.userId(), superAdmin());
    }

    @PostMapping("/api/erp/purchase-requisitions/{id}/close")
    public Map<String, Object> close(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return requisitions.close(id, PrRequests.NoteInput.parse(body).note(), access.userId(), superAdmin());
    }

    @PostMapping("/api/erp/purchase-requisitions/{id}/purchase-orders")
    @Operation(summary = "Buat PO langsung dari baris SPP yang disetujui (satu pemasok)")
    public ResponseEntity<Map<String, Object>> toPurchaseOrder(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCan("purchase_order", "edit");
        return ResponseEntity.status(201).body(requisitions.toPurchaseOrder(id, PrRequests.ToPoInput.parse(body), access.userId()));
    }

    // ── RFQ ──

    @GetMapping("/api/erp/rfqs")
    public Map<String, Object> listRfqs(@RequestParam Map<String, String> query) {
        return rfqs.list(query);
    }

    @GetMapping("/api/erp/rfqs/{id}")
    public Map<String, Object> rfq(@PathVariable String id) {
        return rfqs.detail(id);
    }

    @PostMapping("/api/erp/rfqs")
    public ResponseEntity<Map<String, Object>> createRfq(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(rfqs.create(PrRequests.RfqInput.parse(body), access.userId()));
    }

    @PostMapping("/api/erp/rfqs/{id}/suppliers")
    public Map<String, Object> addSupplier(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return rfqs.addSupplier(id, PrRequests.AddSupplierInput.parse(body).partyId());
    }

    @PutMapping("/api/erp/rfqs/{id}/suppliers/{supplierId}")
    @Operation(summary = "Catat penawaran pemasok (harga per baris) atau tandai menolak")
    public Map<String, Object> saveQuote(@PathVariable String id, @PathVariable String supplierId, @RequestBody(required = false) JsonNode body) {
        return rfqs.saveQuote(id, supplierId, PrRequests.QuoteInput.parse(body));
    }

    @PutMapping("/api/erp/rfqs/{id}/award")
    public Map<String, Object> award(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return rfqs.award(id, PrRequests.AwardInput.parse(body));
    }

    @PostMapping("/api/erp/rfqs/{id}/purchase-orders")
    @Operation(summary = "Buat PO per pemasok pemenang")
    public ResponseEntity<Map<String, Object>> rfqPurchaseOrders(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCan("purchase_order", "edit");
        return ResponseEntity.status(201).body(rfqs.createPurchaseOrders(id, PrRequests.RfqPoInput.parse(body), access.userId()));
    }

    @PostMapping("/api/erp/rfqs/{id}/cancel")
    public Map<String, Object> cancelRfq(@PathVariable String id) {
        return rfqs.cancel(id);
    }

    // ── Persetujuan (terbuka; hak dicek per jabatan) ──

    @GetMapping("/api/erp/pr-approvals/inbox")
    @Operation(summary = "SPP yang menunggu keputusan saya (pemegang jabatan atau pengganti)")
    public List<Map<String, Object>> inbox() {
        return requisitions.inbox(access.userId());
    }

    @GetMapping("/api/erp/pr-approvals/requisitions/{id}")
    @Operation(summary = "Detail SPP untuk penyetuju (tanpa perlu hak modul SPP)")
    public Map<String, Object> approvalDetail(@PathVariable String id) {
        Map<String, Object> d = requisitions.detail(id, access.userId(), superAdmin());
        boolean allowed = access.can("purchase_requisition", "view") || Boolean.TRUE.equals(d.get("canDecide"))
                || access.userId().equals(d.get("requesterId"))
                || ((List<?>) d.get("steps")).stream().anyMatch(s -> access.userId().equals(((Map<?, ?>) s).get("decidedById")));
        if (!allowed) {
            throw ErpException.forbidden();
        }
        return d;
    }

    @PostMapping("/api/erp/pr-approvals/{id}/{decision}")
    @Operation(summary = "Putuskan langkah yang berjalan: approve | reject | revise (catatan wajib untuk reject/revise)")
    public Map<String, Object> decide(@PathVariable String id, @PathVariable String decision, @RequestBody(required = false) JsonNode body) {
        if (!List.of("approve", "reject", "revise").contains(decision)) {
            throw ErpException.notFound("Keputusan tidak dikenal.");
        }
        return requisitions.decide(id, decision, PrRequests.NoteInput.parse(body).note(), access.userId(), superAdmin());
    }

    @GetMapping("/api/erp/pr-approvals/users")
    public List<Map<String, Object>> users() {
        return matrix.users();
    }

    @GetMapping("/api/erp/pr-approvals/delegations")
    public List<Map<String, Object>> delegations(@RequestParam(required = false, defaultValue = "false") boolean all) {
        return matrix.delegations(access.userId(), all && access.can("settings", "edit"));
    }

    @PostMapping("/api/erp/pr-approvals/delegations")
    public ResponseEntity<Map<String, Object>> createDelegation(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(matrix.createDelegation(PrRequests.DelegationInput.parse(body), access.userId(),
                access.can("settings", "edit")));
    }

    @PostMapping("/api/erp/pr-approvals/delegations/{id}/cancel")
    public Map<String, Object> cancelDelegation(@PathVariable String id) {
        return matrix.cancelDelegation(id, access.userId(), access.can("settings", "edit"));
    }

    // ── Matriks otorisasi (ubah: edit settings) ──

    @GetMapping("/api/erp/approval-matrix/positions")
    public List<Map<String, Object>> positions() {
        return matrix.positions();
    }

    @PostMapping("/api/erp/approval-matrix/positions")
    public ResponseEntity<Map<String, Object>> createPosition(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(matrix.createPosition(PrRequests.PositionInput.parse(body)));
    }

    @PutMapping("/api/erp/approval-matrix/positions/{id}")
    public Map<String, Object> updatePosition(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return matrix.updatePosition(id, PrRequests.PositionInput.parse(body));
    }

    @PutMapping("/api/erp/approval-matrix/positions/{id}/members")
    public Map<String, Object> setMembers(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return matrix.setMembers(id, PrRequests.MembersInput.parse(body));
    }

    @GetMapping("/api/erp/approval-matrix/levels")
    public List<Map<String, Object>> levels() {
        return matrix.levels();
    }

    @PutMapping("/api/erp/approval-matrix/levels")
    @Operation(summary = "Ganti seluruh matriks otorisasi SPP (berlaku untuk pengajuan berikutnya)")
    public List<Map<String, Object>> saveLevels(@RequestBody(required = false) JsonNode body) {
        return matrix.saveLevels(PrRequests.LevelsInput.parse(body));
    }
}
