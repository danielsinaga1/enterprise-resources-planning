package id.neravoxa.erp.bonded;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;

import java.math.BigDecimal;
import java.util.List;

/** Body request modul Kawasan Berikat (validasi manual; pesan Bahasa Indonesia, error pertama → 400). */
public final class KbRequests {

    private KbRequests() {
    }

    static <T> T bind(JsonNode raw, Class<T> type) {
        if (raw == null || raw.isNull() || !raw.isObject()) {
            throw ErpException.business("Body request tidak valid.");
        }
        try {
            return ErpJson.convert(raw, type);
        } catch (IllegalArgumentException e) {
            throw ErpException.business("Format data tidak valid: periksa angka dan tanggal.");
        }
    }

    static void requireDirection(String v) {
        if (!KbSql.IN.equals(v) && !KbSql.OUT.equals(v)) {
            throw ErpException.business("Arah dokumen harus In (pemasukan) atau Out (pengeluaran).");
        }
    }

    /** PUT /bonded/settings. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SettingsInput(Boolean isEnabled, String operatorName, String licenseNumber, String licenseDate,
                                String customsOffice, String startDate, Boolean allWarehousesBonded,
                                List<String> warehouseIds) {
        public static SettingsInput parse(JsonNode raw) {
            SettingsInput b = bind(raw, SettingsInput.class);
            if (KbSql.has(b.licenseDate())) {
                KbSql.date(b.licenseDate(), "Tanggal izin");
            }
            if (KbSql.has(b.startDate())) {
                KbSql.date(b.startDate(), "Tanggal mulai pencatatan");
            }
            return b;
        }
    }

    /** POST/PUT /bonded/document-types. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DocTypeInput(String code, String direction, String name, Boolean isActive, Integer sortOrder) {
        public static DocTypeInput parse(JsonNode raw) {
            DocTypeInput b = bind(raw, DocTypeInput.class);
            if (!KbSql.has(b.code())) {
                throw ErpException.business("Kode dokumen wajib diisi.");
            }
            if (!KbSql.has(b.name())) {
                throw ErpException.business("Nama dokumen wajib diisi.");
            }
            requireDirection(b.direction());
            return b;
        }
    }

    /** PUT /bonded/items/:itemId — category kosong = item dikeluarkan dari laporan KB. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ItemInput(String category, String hsCode) {
        public static ItemInput parse(JsonNode raw) {
            ItemInput b = bind(raw, ItemInput.class);
            if (KbSql.has(b.category()) && !KbSql.CATEGORIES.contains(b.category())) {
                throw ErpException.business("Kelompok barang KB tidak dikenal.");
            }
            if (KbSql.has(b.hsCode()) && !b.hsCode().replaceAll("[.\\s]", "").matches("^\\d{4,10}$")) {
                throw ErpException.business("Pos tarif (HS) harus 4–10 digit.");
            }
            return b;
        }
    }

    /** POST /bonded/items/bulk — set kelompok untuk banyak item sekaligus. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BulkItemInput(List<String> itemIds, String category) {
        public static BulkItemInput parse(JsonNode raw) {
            BulkItemInput b = bind(raw, BulkItemInput.class);
            if (b.itemIds() == null || b.itemIds().isEmpty() || b.itemIds().stream().anyMatch(i -> !KbSql.has(i))) {
                throw ErpException.business("Pilih minimal satu item.");
            }
            if (b.itemIds().size() > 1000) {
                throw ErpException.business("Maksimal 1.000 item per proses.");
            }
            if (KbSql.has(b.category()) && !KbSql.CATEGORIES.contains(b.category())) {
                throw ErpException.business("Kelompok barang KB tidak dikenal.");
            }
            return b;
        }
    }

    /** Dokumen sumber yang ditautkan ke dokumen pabean. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SourceRef(String sourceType, String sourceId) {
    }

    /** POST/PUT /bonded/documents. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DocumentInput(String direction, String docTypeId, String ajuNumber, String registrationNumber,
                                String registrationDate, String partyId, String partyName, String countryCode,
                                String currency, BigDecimal exchangeRate, BigDecimal customsValue, String notes,
                                List<SourceRef> sources) {
        public static DocumentInput parse(JsonNode raw) {
            DocumentInput b = bind(raw, DocumentInput.class);
            requireDirection(b.direction());
            if (!KbSql.has(b.docTypeId())) {
                throw ErpException.business("Jenis dokumen pabean wajib dipilih.");
            }
            if (!KbSql.has(b.registrationNumber())) {
                throw ErpException.business("Nomor pendaftaran wajib diisi.");
            }
            KbSql.date(b.registrationDate(), "Tanggal pendaftaran");
            if (KbSql.has(b.currency()) && !b.currency().trim().matches("^[A-Za-z]{3}$")) {
                throw ErpException.business("Kode valuta harus 3 huruf (mis. USD).");
            }
            if (KbSql.has(b.countryCode()) && !b.countryCode().trim().matches("^[A-Za-z]{2}$")) {
                throw ErpException.business("Kode negara harus 2 huruf (mis. CN).");
            }
            if (b.exchangeRate() != null && b.exchangeRate().signum() <= 0) {
                throw ErpException.business("Kurs harus lebih dari 0.");
            }
            if (b.customsValue() != null && b.customsValue().signum() < 0) {
                throw ErpException.business("Nilai pabean tidak boleh negatif.");
            }
            if (b.sources() == null || b.sources().isEmpty()) {
                throw ErpException.business("Tautkan minimal satu dokumen barang (STT, surat jalan, atau gerakan stok).");
            }
            if (b.sources().size() > 200) {
                throw ErpException.business("Maksimal 200 dokumen barang per dokumen pabean.");
            }
            for (SourceRef s : b.sources()) {
                if (s == null || !KbSql.has(s.sourceId()) || !KbSql.SOURCE_TYPES.contains(s.sourceType())) {
                    throw ErpException.business("Dokumen barang tertaut tidak valid.");
                }
            }
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CancelInput(String reason) {
        public static CancelInput parse(JsonNode raw) {
            return raw == null || raw.isNull() ? new CancelInput(null) : bind(raw, CancelInput.class);
        }
    }
}
