package id.neravoxa.erp.document;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.security.ErpAccess;
import id.neravoxa.erp.core.storage.ErpFileStorage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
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
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dokumen terkendali — {@code /api/erp/documents/**}. Baca butuh izin lihat modul Dokumen Terkendali, tulis butuh izin
 * ubah (ErpRouteGuard). Keputusan pemeriksa ({@code /documents/reviews/**}) cukup untuk pemeriksa yang ditugaskan. Rilis
 * revisi dan menyatakan dokumen usang butuh kapabilitas {@code document.release}.
 */
@RestController
@RequestMapping("/api/erp/documents")
@RequiredArgsConstructor
@Tag(name = "ERP - Dokumen Terkendali", description = "Dokumen terkendali, revisi, review & persetujuan, rilis, objek terkait")
public class ErpDocumentControlController {

    private final ErpAccess access;
    private final ErpDocumentControlService documents;

    @GetMapping
    public Map<String, Object> list(@RequestParam Map<String, String> query) {
        return documents.list(query, access.userId());
    }

    @GetMapping("/reviewer-options")
    public List<Map<String, Object>> reviewerOptions() {
        return documents.reviewerOptions();
    }

    @GetMapping("/link-options")
    public List<Map<String, Object>> linkOptions(@RequestParam(required = false) String objectType, @RequestParam(required = false) String search) {
        return documents.linkOptions(objectType, search);
    }

    @GetMapping("/for-object")
    public List<Map<String, Object>> forObject(@RequestParam(required = false) String objectType, @RequestParam(required = false) String objectId) {
        return documents.forObject(objectType, objectId);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Dokumen: revisi (berkas, pemeriksa), objek terkait, hak rilis")
    public Map<String, Object> get(@PathVariable String id) {
        Map<String, Object> out = new LinkedHashMap<>(documents.get(id, access.userId()));
        out.put("canRelease", access.hasCap(ErpDocumentControlService.RELEASE_CAP));
        out.put("canEdit", access.can("document_control", "edit"));
        out.put("me", access.userId());
        return out;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(documents.create(body, access.userId()));
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return documents.update(id, body, access.userId());
    }

    @DeleteMapping("/{id}")
    public Map<String, Object> delete(@PathVariable String id) {
        documents.delete(id);
        return Map.of("message", "Dokumen dihapus.");
    }

    @PostMapping("/{id}/obsolete")
    public Map<String, Object> obsolete(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        access.requireCap(ErpDocumentControlService.RELEASE_CAP);
        return documents.obsolete(id, body, access.userId());
    }

    @PostMapping("/{id}/periodic-review")
    public Map<String, Object> periodicReview(@PathVariable String id) {
        return documents.confirmReview(id, access.userId());
    }

    @PostMapping("/{id}/revisions")
    public ResponseEntity<Map<String, Object>> createRevision(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(documents.createRevision(id, body, access.userId()));
    }

    @PutMapping("/{id}/revisions/{rid}")
    public Map<String, Object> updateRevision(@PathVariable String id, @PathVariable String rid, @RequestBody(required = false) JsonNode body) {
        return documents.updateRevision(id, rid, body, access.userId());
    }

    @DeleteMapping("/{id}/revisions/{rid}")
    public Map<String, Object> deleteRevision(@PathVariable String id, @PathVariable String rid) {
        return documents.deleteRevision(id, rid, access.userId());
    }

    @PostMapping("/{id}/revisions/{rid}/files")
    public ResponseEntity<Map<String, Object>> uploadFile(@PathVariable String id, @PathVariable String rid,
                                                          @RequestParam(value = "file", required = false) MultipartFile file) throws IOException {
        return ResponseEntity.status(201).body(documents.addFile(id, rid, file == null ? null : file.getBytes(),
                file == null ? null : file.getOriginalFilename(), access.userId()));
    }

    @DeleteMapping("/{id}/revisions/{rid}/files/{fid}")
    public Map<String, Object> deleteFile(@PathVariable String id, @PathVariable String rid, @PathVariable String fid) {
        return documents.deleteFile(id, rid, fid, access.userId());
    }

    @GetMapping("/{id}/revisions/{rid}/files/{fid}")
    public ResponseEntity<Resource> download(@PathVariable String id, @PathVariable String rid, @PathVariable String fid,
                                             @RequestParam(value = "inline", required = false) Boolean inline) {
        ErpDocumentControlService.Download d = documents.file(id, rid, fid);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, d.mimeType())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, ErpFileStorage.contentDisposition(d.fileName(), Boolean.TRUE.equals(inline)))
                .body(new FileSystemResource(d.path()));
    }

    @PostMapping("/{id}/revisions/{rid}/submit")
    @Operation(summary = "Ajukan revisi Draft ke pemeriksa (semua harus menyetujui)")
    public Map<String, Object> submit(@PathVariable String id, @PathVariable String rid, @RequestBody(required = false) JsonNode body) {
        return documents.submit(id, rid, body, access.userId());
    }

    @PostMapping("/{id}/revisions/{rid}/withdraw")
    public Map<String, Object> withdraw(@PathVariable String id, @PathVariable String rid) {
        return documents.withdraw(id, rid, access.userId());
    }

    @PostMapping("/{id}/revisions/{rid}/release")
    @Operation(summary = "Rilis revisi yang disetujui; revisi berlaku sebelumnya menjadi Superseded")
    public Map<String, Object> release(@PathVariable String id, @PathVariable String rid, @RequestBody(required = false) JsonNode body) {
        access.requireCap(ErpDocumentControlService.RELEASE_CAP);
        return documents.release(id, rid, body, access.userId());
    }

    @PostMapping("/reviews/{rid}")
    @Operation(summary = "Keputusan pemeriksa yang ditugaskan: Approved | Rejected (catatan wajib saat menolak)")
    public Map<String, Object> decide(@PathVariable String rid, @RequestBody(required = false) JsonNode body) {
        return documents.decide(rid, body, access.userId());
    }

    @PostMapping("/{id}/links")
    public Map<String, Object> addLink(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return documents.addLink(id, body, access.userId());
    }

    @DeleteMapping("/{id}/links/{linkId}")
    public Map<String, Object> deleteLink(@PathVariable String id, @PathVariable String linkId) {
        return documents.deleteLink(id, linkId, access.userId());
    }
}
