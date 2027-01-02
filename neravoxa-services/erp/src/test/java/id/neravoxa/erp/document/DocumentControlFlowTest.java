package id.neravoxa.erp.document;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.security.ErpPermissionService;
import id.neravoxa.erp.support.ErpIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Dokumen terkendali (31_document_control.sql): revisi Draft → review (semua pemeriksa) → setuju → rilis → revisi berikut
 * menggantikan; tolak dengan catatan; tarik; berkas PDF; tinjauan berkala; usang; objek terkait; hak akses.
 */
class DocumentControlFlowTest extends ErpIntegrationTest {

    private static final String D = "/api/erp/documents";
    private static final byte[] PDF = "%PDF-1.4\n1 0 obj<<>>endobj\ntrailer<<>>\n%%EOF".getBytes(StandardCharsets.US_ASCII);

    @Autowired
    ErpPermissionService permissions;

    private static String uid() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private void expect(int status, String message, MockHttpServletRequestBuilder req) throws Exception {
        Result r = call(req);
        assertEquals(status, r.status(), String.valueOf(r.body()));
        if (message != null) {
            assertEquals(message, r.error());
        }
    }

    private MockHttpServletRequestBuilder upload(String docId, String revId, byte[] bytes, String name) {
        return MockMvcRequestBuilders.multipart(D + "/" + docId + "/revisions/" + revId + "/files")
                .file(new MockMultipartFile("file", name, "application/octet-stream", bytes));
    }

    /** Unduh berkas (bukan JSON): "status content-type". */
    private String download(String url) throws Exception {
        var res = mvc.perform(get(url).with(r -> {
            r.setUserPrincipal(org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication());
            return r;
        })).andReturn().getResponse();
        return res.getStatus() + " " + res.getContentType();
    }

    private String role(Map<String, String> modules) {
        String key = "TEST_DOC_" + uid();
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO roles (id, key, name, is_system, is_super_admin, is_active, created_at, updated_at) "
                + "VALUES (?, ?, ?, false, false, true, now(), now())", id, key, key);
        modules.forEach((module, action) -> jdbc.update(
                "INSERT INTO role_permissions (id, role_id, module, can_view, can_edit) VALUES (?, ?, ?, true, ?)",
                UUID.randomUUID().toString(), id, module, "edit".equals(action)));
        permissions.invalidate();
        return key;
    }

    /** Login lalu pastikan snapshot user ada; kembalikan id user ERP. */
    private String user(String email, String role) throws Exception {
        asUser(email, role);
        ok(get("/api/erp/me"));
        return jdbc.queryForObject("SELECT id FROM users WHERE lower(email) = lower(?)", String.class, email);
    }

    private String admin() throws Exception {
        return user("erp.admin@test.local", "SUPER_ADMIN");
    }

    private static JsonNode rev(JsonNode doc, String label) {
        for (JsonNode r : doc.get("revisions")) {
            if (label.equals(r.get("revision").asText())) {
                return r;
            }
        }
        throw new AssertionError("revisi " + label + " tidak ada");
    }

    @Test
    void revision_review_release_supersede_obsolete_and_links() throws Exception {
        String u = uid();
        String viewer = role(Map.of("document_control", "view"));
        String r1 = user("pemeriksa1." + u.toLowerCase() + "@test.local", viewer);
        String r2 = user("pemeriksa2." + u.toLowerCase() + "@test.local", viewer);
        String outsiderRole = role(Map.of("sales_order", "view"));
        String outsider = user("luar." + u.toLowerCase() + "@test.local", outsiderRole);
        String adminId = admin();

        // ── Buat dokumen (revisi A Draft) ──
        expect(400, "Judul dokumen wajib diisi.", post(D, map("title", " ")));
        expect(400, "Jenis dokumen tidak dikenal.", post(D, map("title", "X", "docClass", "Memo")));
        expect(400, "Interval tinjauan harus 1 sampai 120 bulan.", post(D, map("title", "X", "reviewIntervalMonths", 0)));
        Result created = call(post(D, map("title", "SOP Penerimaan Gabah " + u, "docClass", "SOP", "department", "Gudang",
                "reviewIntervalMonths", 12)));
        assertEquals(201, created.status(), String.valueOf(created.body()));
        JsonNode doc = created.data();
        String id = doc.get("id").asText();
        String no = doc.get("docNumber").asText();
        assertTrue(no.startsWith("DOK-"), no);
        assertNull(doc.get("releasedRevision").textValue());
        assertEquals("A", doc.get("openRevision").asText());
        assertEquals("Draft", doc.get("openStatus").asText());
        assertEquals(adminId, doc.get("ownerUserId").asText());
        expect(400, "Nomor dokumen " + no + " sudah dipakai.", post(D, map("title", "Y", "docNumber", no)));
        String a = rev(doc, "A").get("id").asText();

        // ── Berkas & pengajuan ──
        expect(400, "Unggah minimal satu berkas sebelum mengajukan revisi.", post(D + "/" + id + "/revisions/" + a + "/submit",
                map("reviewerIds", List.of(r1))));
        expect(400, "Berkas harus PDF atau gambar (JPG, PNG, WebP).", upload(id, a, "bukan pdf".getBytes(StandardCharsets.UTF_8), "catatan.txt"));
        doc = ok(upload(id, a, PDF, "SOP-gabah.pdf"));
        String fileId = rev(doc, "A").get("files").get(0).get("id").asText();
        assertEquals("SOP-gabah.pdf", rev(doc, "A").get("files").get(0).get("fileName").asText());
        assertEquals("200 application/pdf", download(D + "/" + id + "/revisions/" + a + "/files/" + fileId));

        expect(400, "Pilih minimal satu pemeriksa.", post(D + "/" + id + "/revisions/" + a + "/submit", map("reviewerIds", List.of())));
        expect(400, "Pengaju tidak boleh memeriksa revisinya sendiri.", post(D + "/" + id + "/revisions/" + a + "/submit",
                map("reviewerIds", List.of(adminId))));
        expect(400, "Pemeriksa harus pengguna aktif yang punya akses Dokumen Terkendali.", post(D + "/" + id + "/revisions/" + a + "/submit",
                map("reviewerIds", List.of(outsider))));
        assertTrue(ok(get(D + "/reviewer-options")).toString().contains(r1));
        doc = ok(post(D + "/" + id + "/revisions/" + a + "/submit", map("reviewerIds", List.of(r1, r2))));
        assertEquals("InReview", doc.get("openStatus").asText());
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM notifications WHERE user_id = ? AND type = 'document_review'", Integer.class, r1));
        expect(400, "Hanya revisi Draft yang bisa diubah.", upload(id, a, PDF, "lain.pdf"));

        // ── Pemeriksa (hanya hak lihat): tolak dengan catatan → Draft ──
        user("pemeriksa1." + u.toLowerCase() + "@test.local", viewer);
        assertEquals(1, ok(get(D + "?status=AwaitingMe&search=" + u)).get("total").asInt());
        expect(400, "Catatan wajib diisi saat menolak revisi.", post(D + "/reviews/" + a, map("decision", "Rejected")));
        doc = ok(post(D + "/reviews/" + a, map("decision", "Rejected", "note", "Langkah sampling belum ada.")));
        assertEquals("Draft", doc.get("openStatus").asText());
        assertTrue(jdbc.queryForObject("SELECT count(*) FROM notifications WHERE user_id = ? AND type = 'document_rejected'", Integer.class, adminId) >= 1);
        assertEquals(403, call(post(D + "/" + id + "/revisions/" + a + "/submit", map("reviewerIds", List.of(r2)))).status());

        // ── Putaran 2: semua setuju → Approved; bukan pemeriksa → 403 ──
        admin();
        ok(post(D + "/" + id + "/revisions/" + a + "/submit", map("reviewerIds", List.of(r1, r2))));
        user("pemeriksa1." + u.toLowerCase() + "@test.local", viewer);
        doc = ok(post(D + "/reviews/" + a, map("decision", "Approved")));
        assertEquals("InReview", doc.get("openStatus").asText());
        expect(400, "Anda sudah memberi keputusan untuk revisi ini.", post(D + "/reviews/" + a, map("decision", "Approved")));
        user("luar." + u.toLowerCase() + "@test.local", outsiderRole);
        assertEquals(403, call(post(D + "/reviews/" + a, map("decision", "Approved"))).status());
        user("pemeriksa2." + u.toLowerCase() + "@test.local", viewer);
        doc = ok(post(D + "/reviews/" + a, map("decision", "Approved", "note", "OK")));
        assertEquals("Approved", doc.get("openStatus").asText());

        // ── Rilis (kapabilitas) ──
        admin();
        String today = LocalDate.now().toString();
        doc = ok(post(D + "/" + id + "/revisions/" + a + "/release", map("effectiveDate", today)));
        assertEquals("A", doc.get("releasedRevision").asText());
        assertNull(doc.get("openRevision").textValue());
        assertEquals(LocalDate.parse(today).plusMonths(12).toString(), doc.get("nextReviewDate").asText());
        assertEquals(1, ok(get(D + "?status=Released&search=" + u)).get("total").asInt());

        // ── Revisi B menggantikan A ──
        doc = ok(post(D + "/" + id + "/revisions", map("copyFiles", true)));
        String b = rev(doc, "B").get("id").asText();
        assertEquals(1, rev(doc, "B").get("files").size());
        expect(400, "Masih ada revisi yang sedang dikerjakan untuk dokumen ini.", post(D + "/" + id + "/revisions", map()));
        expect(400, "Isi ringkasan perubahan revisi B dulu.", post(D + "/" + id + "/revisions/" + b + "/submit", map("reviewerIds", List.of(r1))));
        ok(put(D + "/" + id + "/revisions/" + b, map("changeSummary", "Tambah langkah sampling kadar air")));
        ok(post(D + "/" + id + "/revisions/" + b + "/submit", map("reviewerIds", List.of(r1))));
        // Tarik lalu ajukan ulang.
        doc = ok(post(D + "/" + id + "/revisions/" + b + "/withdraw", map()));
        assertEquals("Draft", doc.get("openStatus").asText());
        ok(post(D + "/" + id + "/revisions/" + b + "/submit", map("reviewerIds", List.of(r1))));
        user("pemeriksa1." + u.toLowerCase() + "@test.local", viewer);
        ok(post(D + "/reviews/" + b, map("decision", "Approved")));
        admin();
        doc = ok(post(D + "/" + id + "/revisions/" + b + "/release", map()));
        assertEquals("B", doc.get("releasedRevision").asText());
        assertEquals("Superseded", rev(doc, "A").get("status").asText());
        assertEquals("Released", rev(doc, "B").get("status").asText());
        // Berkas yang disalin tetap bisa diunduh dari kedua revisi.
        assertEquals("200 application/pdf", download(D + "/" + id + "/revisions/" + a + "/files/" + fileId));

        // ── Tinjauan berkala ──
        jdbc.update("UPDATE controlled_documents SET next_review_date = CURRENT_DATE - 1 WHERE id = ?", id);
        assertEquals(1, ok(get(D + "?status=ReviewDue&search=" + u)).get("total").asInt());
        doc = ok(post(D + "/" + id + "/periodic-review", map()));
        assertFalse(doc.get("reviewDue").asBoolean());
        assertFalse(doc.get("lastReviewedByName").isNull());

        // ── Objek terkait ──
        String itemId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO inventory_items (id, code, name, unit) VALUES (?, ?, ?, 'kg')", itemId, "GBH-" + u, "Gabah " + u);
        assertTrue(ok(get(D + "/link-options?objectType=InventoryItem&search=gbh-" + u.toLowerCase())).toString().contains(itemId));
        expect(400, "Jenis objek tidak dikenal.", post(D + "/" + id + "/links", map("objectType", "Mobil", "objectId", itemId)));
        doc = ok(post(D + "/" + id + "/links", map("objectType", "InventoryItem", "objectId", itemId)));
        assertEquals("GBH-" + u, doc.get("links").get(0).get("objectCode").asText());
        expect(400, "Objek ini sudah ditautkan ke dokumen.", post(D + "/" + id + "/links", map("objectType", "InventoryItem", "objectId", itemId)));
        JsonNode where = ok(get(D + "/for-object?objectType=InventoryItem&objectId=" + itemId));
        assertEquals("B", where.get(0).get("releasedRevision").asText());

        // ── Usang ──
        doc = ok(post(D + "/" + id + "/revisions", map()));
        String c = rev(doc, "C").get("id").asText();
        expect(400, "Masih ada revisi yang sedang dikerjakan; selesaikan atau hapus revisinya dulu.", post(D + "/" + id + "/obsolete", map("reason", "x")));
        ok(delete(D + "/" + id + "/revisions/" + c));
        expect(400, "Alasan dokumen usang wajib diisi.", post(D + "/" + id + "/obsolete", map()));
        expect(400, "Dokumen yang sudah pernah dirilis tidak bisa dihapus; nyatakan usang.", delete(D + "/" + id));
        doc = ok(post(D + "/" + id + "/obsolete", map("reason", "Diganti SOP gabungan")));
        assertEquals("Obsolete", doc.get("status").asText());
        assertEquals("Obsolete", rev(doc, "B").get("status").asText());
        expect(400, "Dokumen sudah usang dan tidak bisa diubah.", put(D + "/" + id, map("title", "X")));
    }

    @Test
    void numbering_scheme_delete_and_permissions() throws Exception {
        String u = uid();
        admin();
        JsonNode doc = ok(post(D, map("title", "Gambar pondasi " + u, "docClass", "Drawing", "revisionScheme", "Number", "docNumber", "DWG-" + u)));
        assertEquals("DWG-" + u, doc.get("docNumber").asText());
        assertEquals("0", doc.get("openRevision").asText());
        String first = doc.get("revisions").get(0).get("id").asText();
        expect(400, "Revisi pertama tidak bisa dihapus; hapus dokumennya bila tidak dipakai.", delete(D + "/" + doc.get("id").asText() + "/revisions/" + first));
        assertEquals("Dokumen dihapus.", ok(delete(D + "/" + doc.get("id").asText())).get("message").asText());
        assertEquals(404, call(get(D + "/" + doc.get("id").asText())).status());
        assertEquals("AA", ErpDocumentControlService.revisionLabel("Letter", 27));
        assertEquals("Z", ErpDocumentControlService.revisionLabel("Letter", 26));

        String id = ok(post(D, map("title", "Formulir QC " + u, "docClass", "Form"))).get("id").asText();
        user("editor." + u.toLowerCase() + "@test.local", role(Map.of("document_control", "edit")));
        JsonNode d = ok(get(D + "/" + id));
        assertFalse(d.get("canRelease").asBoolean());
        assertTrue(d.get("canEdit").asBoolean());
        assertEquals(403, call(post(D + "/" + id + "/obsolete", map("reason", "x"))).status());
        user("pengamat." + u.toLowerCase() + "@test.local", role(Map.of("document_control", "view")));
        assertEquals(200, call(get(D + "?search=" + u)).status());
        assertEquals(403, call(post(D, map("title", "X"))).status());
        user("lain." + u.toLowerCase() + "@test.local", role(Map.of("sales_order", "view")));
        assertEquals(403, call(get(D)).status());
    }
}
