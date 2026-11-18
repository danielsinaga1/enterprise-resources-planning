package id.neravoxa.erp.cyclecount;

import com.fasterxml.jackson.databind.JsonNode;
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

import java.util.Map;

/** Hitung siklus — {@code /api/erp/cycle-counts/**}; gerbang modul Stok Opname (ErpRouteGuard). */
@RestController
@RequestMapping("/api/erp/cycle-counts")
@RequiredArgsConstructor
@Tag(name = "ERP - Hitung Siklus", description = "Kelas ABC, jadwal hitung per gudang, lembar hitung buta → stok opname, akurasi")
public class ErpCycleCountController {

    private final ErpAccess access;
    private final ErpCycleCountService counts;

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        return counts.settings();
    }

    @PutMapping("/settings")
    public Map<String, Object> updateSettings(@RequestBody(required = false) JsonNode body) {
        return counts.updateSettings(body, access.userId());
    }

    @GetMapping("/classes")
    public Map<String, Object> classes(@RequestParam Map<String, String> query) {
        return counts.classes(query);
    }

    @PutMapping("/classes/{itemId}")
    public Map<String, Object> setClass(@PathVariable String itemId, @RequestBody(required = false) JsonNode body) {
        return counts.setClass(itemId, body == null ? null : body.path("abcClass").asText(null), access.userId());
    }

    @GetMapping("/due")
    @Operation(summary = "Barang bersaldo di gudang: terakhir & berikutnya dihitung menurut kelas ABC")
    public Map<String, Object> due(@RequestParam Map<String, String> query) {
        return counts.due(query);
    }

    @GetMapping("/accuracy")
    public Map<String, Object> accuracy(@RequestParam Map<String, String> query) {
        return counts.accuracy(query);
    }

    @GetMapping
    public Map<String, Object> list(@RequestParam Map<String, String> query) {
        return counts.list(query);
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable String id) {
        return counts.get(id);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(counts.create(body, access.userId()));
    }

    @PutMapping("/{id}/counts")
    public Map<String, Object> saveCounts(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return counts.saveCounts(id, body);
    }

    @PostMapping("/{id}/submit")
    public Map<String, Object> submit(@PathVariable String id) {
        return counts.submit(id, access.userId());
    }

    @PostMapping("/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return counts.cancel(id, body == null ? null : body.path("reason").asText(null));
    }
}
