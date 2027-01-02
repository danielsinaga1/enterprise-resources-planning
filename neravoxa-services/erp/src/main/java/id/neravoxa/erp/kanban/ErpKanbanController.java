package id.neravoxa.erp.kanban;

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
 * Kanban — {@code /api/erp/kanban/**}. ErpRouteGuard: baca dengan izin lihat Persediaan, ubah dengan izin ubah Persediaan;
 * membuat pengisian juga butuh hak ubah dokumen tujuannya (Produksi / SPP / Transfer Stok).
 */
@RestController
@RequestMapping("/api/erp/kanban")
@RequiredArgsConstructor
@Tag(name = "ERP - Kanban", description = "Sirkuit & kartu kanban, sinyal kosong, pengisian ulang (SPK/SPP/transfer), saran jumlah kartu")
public class ErpKanbanController {

    private final ErpAccess access;
    private final ErpKanbanService kanban;

    @GetMapping("/circuits")
    public Map<String, Object> board(@RequestParam Map<String, String> query) {
        return kanban.board(query);
    }

    @GetMapping("/circuits/{id}")
    public Map<String, Object> circuit(@PathVariable String id) {
        return kanban.circuit(id);
    }

    @PostMapping("/circuits")
    public ResponseEntity<Map<String, Object>> create(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(kanban.saveCircuit(null, body, access.userId()));
    }

    @PutMapping("/circuits/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return kanban.saveCircuit(id, body, access.userId());
    }

    @DeleteMapping("/circuits/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        kanban.deleteCircuit(id);
        return Map.of("message", "Sirkuit kanban dihapus.");
    }

    @GetMapping("/suggest")
    @Operation(summary = "Saran jumlah kartu dari pemakaian 90 hari dan lead time")
    public Map<String, Object> suggest(@RequestParam(required = false) String itemId, @RequestParam(required = false) String warehouseId,
                                       @RequestParam(required = false) BigDecimal containerQty, @RequestParam(required = false) Integer leadTimeDays) {
        return kanban.suggest(itemId, warehouseId, containerQty, leadTimeDays);
    }

    @PostMapping("/circuits/{id}/replenish")
    @Operation(summary = "Buat dokumen pengisian untuk semua kartu kosong sirkuit")
    public Map<String, Object> replenish(@PathVariable String id) {
        return kanban.replenish(id, access.userId());
    }

    @PostMapping("/cards/{id}/empty")
    public Map<String, Object> empty(@PathVariable String id) {
        return kanban.emptyCard(id, access.userId());
    }

    @PostMapping("/cards/{id}/fill")
    public Map<String, Object> fill(@PathVariable String id) {
        return kanban.fillCard(id, access.userId());
    }

    @PostMapping("/scan")
    @Operation(summary = "Pindai kode kartu: action=empty (dipakai habis) atau fill (terisi kembali)")
    public Map<String, Object> scan(@RequestBody(required = false) JsonNode body) {
        return kanban.scan(body, access.userId());
    }

    @GetMapping("/replenishments")
    public Map<String, Object> replenishments(@RequestParam Map<String, String> query) {
        return kanban.replenishments(query);
    }

    @PostMapping("/replenishments/{id}/receive")
    public Map<String, Object> receive(@PathVariable String id) {
        return kanban.receive(id, access.userId());
    }

    @PostMapping("/replenishments/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id) {
        return kanban.cancelReplenishment(id, access.userId());
    }
}
