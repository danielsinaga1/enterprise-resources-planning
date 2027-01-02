package id.neravoxa.erp.quality;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Body request modul Mutu (QC) (validasi manual; pesan Bahasa Indonesia, error pertama → 400). */
public final class QcRequests {

    private QcRequests() {
    }

    static final List<String> STAGES = List.of(QcSql.RECEIPT, QcSql.PRODUCTION);
    static final List<String> KINDS = List.of("Numeric", "PassFail", "Text");
    static final List<String> RESULTS = List.of("Passed", "Failed", "Conditional");
    static final List<String> DISPOSITIONS = List.of("ReturnToSupplier", "Rework", "Scrap", "UseAsIs");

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

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SettingsInput(Boolean isEnabled, String startDate, Boolean holdEnabled) {
        public static SettingsInput parse(JsonNode raw) {
            SettingsInput b = bind(raw, SettingsInput.class);
            if (Boolean.TRUE.equals(b.isEnabled())) {
                QcSql.date(b.startDate(), "Tanggal mulai pemeriksaan");
            } else {
                QcSql.optionalDate(b.startDate(), "Tanggal mulai pemeriksaan");
            }
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ParamInput(String name, String kind, BigDecimal minValue, BigDecimal maxValue, String unit, Boolean isRequired) {
    }

    /** POST/PUT /quality/plans. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PlanInput(String itemId, String stage, String name, String sampleNote, Boolean isActive, List<ParamInput> params) {
        public static PlanInput parse(JsonNode raw) {
            PlanInput b = bind(raw, PlanInput.class);
            if (!QcSql.has(b.itemId())) {
                throw ErpException.business("Item wajib dipilih.");
            }
            if (!STAGES.contains(b.stage())) {
                throw ErpException.business("Tahap pemeriksaan harus penerimaan barang atau hasil produksi.");
            }
            if (b.params() == null || b.params().isEmpty()) {
                throw ErpException.business("Isi minimal satu parameter pemeriksaan.");
            }
            if (b.params().size() > 50) {
                throw ErpException.business("Maksimal 50 parameter per rencana.");
            }
            Set<String> names = new HashSet<>();
            int n = 1;
            for (ParamInput p : b.params()) {
                if (p == null || !QcSql.has(p.name())) {
                    throw ErpException.business("Parameter " + n + ": nama wajib diisi.");
                }
                if (!names.add(p.name().trim().toLowerCase())) {
                    throw ErpException.business("Parameter " + p.name().trim() + " ganda.");
                }
                if (!KINDS.contains(p.kind())) {
                    throw ErpException.business("Parameter " + p.name().trim() + ": jenis harus angka, lolos/gagal, atau teks.");
                }
                if ("Numeric".equals(p.kind()) && p.minValue() != null && p.maxValue() != null && p.maxValue().compareTo(p.minValue()) < 0) {
                    throw ErpException.business("Parameter " + p.name().trim() + ": batas maksimal lebih kecil dari batas minimal.");
                }
                n++;
            }
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ValueInput(String paramId, BigDecimal valueNumeric, Boolean valuePass, String valueText) {
    }

    /** POST /quality/inspections. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record InspectionInput(String stockMovementId, String lotId, BigDecimal sampleQty, BigDecimal acceptedQty, BigDecimal rejectedQty,
                                  String result, String notes, List<ValueInput> values) {
        public static InspectionInput parse(JsonNode raw) {
            InspectionInput b = bind(raw, InspectionInput.class);
            if (!QcSql.has(b.stockMovementId())) {
                throw ErpException.business("Gerakan stok yang diperiksa wajib dipilih.");
            }
            if (b.result() != null && !RESULTS.contains(b.result())) {
                throw ErpException.business("Hasil pemeriksaan tidak dikenal.");
            }
            for (BigDecimal v : new BigDecimal[]{b.sampleQty(), b.acceptedQty(), b.rejectedQty()}) {
                if (v != null && v.signum() < 0) {
                    throw ErpException.business("Kuantitas tidak boleh negatif.");
                }
            }
            return b;
        }
    }

    /** PUT /quality/inspections/:id/disposition. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DispositionInput(String disposition, String note) {
        public static DispositionInput parse(JsonNode raw) {
            DispositionInput b = bind(raw, DispositionInput.class);
            if (!DISPOSITIONS.contains(b.disposition())) {
                throw ErpException.business("Tindak lanjut harus retur ke pemasok, pengerjaan ulang, dimusnahkan, atau dipakai apa adanya.");
            }
            return b;
        }
    }

    /** POST /quality/inspections/:id/cancel. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ReasonInput(String reason) {
        public static ReasonInput parse(JsonNode raw) {
            ReasonInput b = raw == null || raw.isNull() ? new ReasonInput(null) : bind(raw, ReasonInput.class);
            if (!QcSql.has(b.reason()) || b.reason().trim().length() < 3) {
                throw ErpException.business("Alasan pembatalan wajib diisi.");
            }
            return b;
        }
    }
}
