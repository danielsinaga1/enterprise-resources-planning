package id.neravoxa.erp.bonded;

import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

import static id.neravoxa.erp.bonded.KbSql.map;

/**
 * Penjaga integritas IT Inventory: dokumen barang (STT, surat jalan, gerakan stok manual) yang sudah tercatat di
 * dokumen pabean aktif tidak boleh dibatalkan sebelum dokumen pabeannya dibatalkan atau tautannya dilepas.
 * Dipanggil dari layanan pembatalan modul lain (tanpa ketergantungan balik ke layanan dokumen pabean).
 */
@Service
public class ErpKbGuard {

    public static final String GOODS_RECEIPT = KbSql.SRC_RECEIPT;
    public static final String DELIVERY_ORDER = KbSql.SRC_DELIVERY;
    public static final String STOCK_MOVEMENT = KbSql.SRC_MOVEMENT;

    private final NamedParameterJdbcTemplate jdbc;

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    public ErpKbGuard(@Qualifier("erpNamedJdbcTemplate") NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 400 bila {@code sourceType/sourceId} tertaut ke dokumen pabean aktif. {@code label} mis. "STT STT-202611-0001". */
    @ErpTx(readOnly = true)
    public void assertNotLinked(String sourceType, String sourceId, String label) {
        em.flush();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT t.code, d.registration_number FROM kb_document_links l "
                + "JOIN kb_documents d ON d.id = l.kb_document_id JOIN kb_document_types t ON t.id = d.doc_type_id "
                + "WHERE l.source_type = :st AND l.source_id = :sid AND d.status = 'Active' LIMIT 1",
                map("st", sourceType, "sid", sourceId));
        if (!rows.isEmpty()) {
            Map<String, Object> r = rows.get(0);
            throw ErpException.business(label + " sudah tercatat di dokumen pabean " + r.get("code") + " No. "
                    + r.get("registration_number") + ". Batalkan dokumen pabean itu atau lepaskan tautannya dulu (menu Kawasan Berikat).");
        }
    }
}
