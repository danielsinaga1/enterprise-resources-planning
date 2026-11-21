package id.neravoxa.erp.bonded;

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

import java.util.List;
import java.util.Map;

/**
 * Kawasan Berikat (IT Inventory) — {@code /api/erp/bonded/**}. Gerbang modul {@code bonded_zone} (GET = view,
 * tulis = edit) dijalankan ErpRouteGuard; pembatalan dokumen pabean butuh {@code doc.cancel}. Pemeriksa Bea Cukai
 * cukup diberi role dengan hak lihat modul ini saja.
 */
@RestController
@RequestMapping("/api/erp/bonded")
@RequiredArgsConstructor
@Tag(name = "ERP - Kawasan Berikat", description = "Dokumen pabean, laporan pemasukan/pengeluaran, mutasi IT Inventory, konversi produksi")
public class ErpKbController {

    private final ErpAccess access;
    private final ErpKbMasterService master;
    private final ErpKbDocumentService documents;
    private final ErpKbReportService reports;
    private final ErpKbScrapService scrap;

    // ── Master ──

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        return master.settings();
    }

    @PutMapping("/settings")
    public Map<String, Object> updateSettings(@RequestBody(required = false) JsonNode body) {
        return master.updateSettings(KbRequests.SettingsInput.parse(body), access.userId());
    }

    @GetMapping("/document-types")
    public List<Map<String, Object>> docTypes(@RequestParam(required = false, defaultValue = "false") boolean active) {
        return master.docTypes(active);
    }

    @PostMapping("/document-types")
    public ResponseEntity<Map<String, Object>> createDocType(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(master.createDocType(KbRequests.DocTypeInput.parse(body)));
    }

    @PutMapping("/document-types/{id}")
    public Map<String, Object> updateDocType(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return master.updateDocType(id, KbRequests.DocTypeInput.parse(body));
    }

    @GetMapping("/items")
    @Operation(summary = "Item persediaan + kelompok barang KB & pos tarif (HS) → { data, total, page, limit }")
    public Map<String, Object> items(@RequestParam Map<String, String> query) {
        return master.items(query);
    }

    @PutMapping("/items/{itemId}")
    public Map<String, Object> updateItem(@PathVariable String itemId, @RequestBody(required = false) JsonNode body) {
        return master.updateItem(itemId, KbRequests.ItemInput.parse(body));
    }

    @PostMapping("/items/bulk")
    public Map<String, Object> bulkItems(@RequestBody(required = false) JsonNode body) {
        return master.bulkItems(KbRequests.BulkItemInput.parse(body));
    }

    // ── Dokumen pabean ──

    @GetMapping("/documents")
    public Map<String, Object> listDocuments(@RequestParam Map<String, String> query) {
        return documents.list(query);
    }

    @GetMapping("/documents/candidates")
    @Operation(summary = "STT / surat jalan / gerakan manual searah yang belum tercatat di dokumen pabean aktif")
    public List<Map<String, Object>> candidates(@RequestParam Map<String, String> query) {
        return documents.candidates(query);
    }

    @GetMapping("/documents/{id}")
    public Map<String, Object> detail(@PathVariable String id) {
        return documents.detail(id);
    }

    @PostMapping("/documents")
    public ResponseEntity<Map<String, Object>> create(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(documents.create(KbRequests.DocumentInput.parse(body), access.userId()));
    }

    @PutMapping("/documents/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return documents.update(id, KbRequests.DocumentInput.parse(body));
    }

    @PostMapping("/documents/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCap("doc.cancel");
        return documents.cancel(id, KbRequests.CancelInput.parse(body).reason());
    }

    // ── Scrap ──

    @GetMapping("/scrap")
    @Operation(summary = "Dokumen scrap (?kind=Generate|Dispose, status, source, startDate, endDate, search) → { data, total, page, limit }")
    public Map<String, Object> scrapList(@RequestParam Map<String, String> query) {
        return scrap.list(query);
    }

    @GetMapping("/scrap/summary")
    @Operation(summary = "Asal & tujuan scrap per barang Sisa & Scrap di gudang berikat")
    public Map<String, Object> scrapSummary(@RequestParam(required = false) String startDate, @RequestParam(required = false) String endDate) {
        return scrap.summary(startDate, endDate);
    }

    @GetMapping("/scrap/{id}")
    public Map<String, Object> scrapDetail(@PathVariable String id) {
        return scrap.detail(id);
    }

    @PostMapping("/scrap")
    public Map<String, Object> scrapCreate(@RequestBody(required = false) JsonNode body) {
        return scrap.create(body, access.userId());
    }

    @PostMapping("/scrap/{id}/cancel")
    public Map<String, Object> scrapCancel(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCap("doc.cancel");
        return scrap.cancel(id, KbRequests.CancelInput.parse(body).reason(), access.userId());
    }

    // ── Laporan ──

    @GetMapping("/reports/inbound")
    @Operation(summary = "Laporan pemasukan barang per dokumen pabean")
    public Map<String, Object> inbound(@RequestParam(required = false) String startDate, @RequestParam(required = false) String endDate) {
        return reports.movementsByDocument(KbSql.IN, startDate, endDate);
    }

    @GetMapping("/reports/outbound")
    @Operation(summary = "Laporan pengeluaran barang per dokumen pabean")
    public Map<String, Object> outbound(@RequestParam(required = false) String startDate, @RequestParam(required = false) String endDate) {
        return reports.movementsByDocument(KbSql.OUT, startDate, endDate);
    }

    @GetMapping("/reports/mutation")
    @Operation(summary = "Laporan pertanggungjawaban mutasi (group=material|finished|scrap|equipment)")
    public Map<String, Object> mutation(@RequestParam(required = false) String group, @RequestParam(required = false) String startDate,
                                        @RequestParam(required = false) String endDate) {
        return reports.mutation(group, startDate, endDate);
    }

    @GetMapping("/reports/production")
    @Operation(summary = "Konversi produksi: pemakaian bahan dan hasil per data produksi")
    public Map<String, Object> production(@RequestParam(required = false) String startDate, @RequestParam(required = false) String endDate) {
        return reports.production(startDate, endDate);
    }

    @GetMapping("/reports/check")
    @Operation(summary = "Pemeriksaan kelengkapan dokumen pabean & kelompok barang")
    public Map<String, Object> check(@RequestParam(required = false) String since) {
        return reports.check(since);
    }
}
