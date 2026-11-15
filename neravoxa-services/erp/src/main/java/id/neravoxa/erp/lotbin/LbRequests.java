package id.neravoxa.erp.lotbin;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;

import java.math.BigDecimal;
import java.util.List;

/** Body request modul Lot & Rak (validasi manual; pesan Bahasa Indonesia, error pertama → 400). */
public final class LbRequests {

    private LbRequests() {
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

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SettingsInput(Boolean isEnabled, String startDate, Integer expiryWarningDays) {
        public static SettingsInput parse(JsonNode raw) {
            SettingsInput b = bind(raw, SettingsInput.class);
            if (Boolean.TRUE.equals(b.isEnabled())) {
                LbSql.date(b.startDate(), "Tanggal mulai pencatatan");
            }
            if (b.expiryWarningDays() != null && (b.expiryWarningDays() < 1 || b.expiryWarningDays() > 3650)) {
                throw ErpException.business("Batas peringatan kedaluwarsa harus 1–3650 hari.");
            }
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BinInput(String warehouseId, String code, String name, String zone, Boolean isActive, Integer sortOrder) {
        public static BinInput parse(JsonNode raw) {
            BinInput b = bind(raw, BinInput.class);
            if (!LbSql.has(b.warehouseId())) {
                throw ErpException.business("Gudang wajib dipilih.");
            }
            if (!LbSql.has(b.code())) {
                throw ErpException.business("Kode rak wajib diisi.");
            }
            if (!b.code().trim().matches("^[A-Za-z0-9._/-]{1,40}$")) {
                throw ErpException.business("Kode rak hanya huruf, angka, titik, garis miring, atau tanda hubung (maks. 40).");
            }
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ItemSettingInput(Boolean trackLots, Boolean trackExpiry, Integer shelfLifeDays) {
        public static ItemSettingInput parse(JsonNode raw) {
            ItemSettingInput b = bind(raw, ItemSettingInput.class);
            if (b.shelfLifeDays() != null && (b.shelfLifeDays() < 1 || b.shelfLifeDays() > 36500)) {
                throw ErpException.business("Umur simpan harus 1–36500 hari.");
            }
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LotInput(String itemId, String lotNumber, String mfgDate, String expiryDate, String notes) {
        public static LotInput parse(JsonNode raw) {
            LotInput b = bind(raw, LotInput.class);
            if (!LbSql.has(b.itemId())) {
                throw ErpException.business("Item wajib dipilih.");
            }
            if (!LbSql.has(b.lotNumber())) {
                throw ErpException.business("Nomor lot wajib diisi.");
            }
            LbSql.optionalDate(b.mfgDate(), "Tanggal produksi");
            LbSql.optionalDate(b.expiryDate(), "Tanggal kedaluwarsa");
            return b;
        }
    }

    /** Satu baris alokasi: rak, lot (id lot yang ada, atau nomor lot baru untuk barang masuk), kuantitas. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AllocLine(String binId, String lotId, String lotNumber, String mfgDate, String expiryDate, BigDecimal quantity) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AllocationInput(List<AllocLine> lines) {
        public static AllocationInput parse(JsonNode raw) {
            AllocationInput b = bind(raw, AllocationInput.class);
            List<AllocLine> lines = b.lines() == null ? List.of() : b.lines();
            if (lines.size() > 200) {
                throw ErpException.business("Maksimal 200 baris alokasi.");
            }
            for (AllocLine l : lines) {
                validate(l);
            }
            return new AllocationInput(lines);
        }
    }

    static void validate(AllocLine l) {
        if (l == null) {
            throw ErpException.business("Baris alokasi tidak valid.");
        }
        if (l.quantity() == null || l.quantity().signum() <= 0) {
            throw ErpException.business("Kuantitas alokasi harus lebih dari 0.");
        }
        LbSql.optionalDate(l.mfgDate(), "Tanggal produksi");
        LbSql.optionalDate(l.expiryDate(), "Tanggal kedaluwarsa");
    }

    /** POST /lot-bin/opening — alokasi stok sebelum tanggal mulai ke rak/lot. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OpeningInput(String itemId, String warehouseId, List<AllocLine> lines) {
        public static OpeningInput parse(JsonNode raw) {
            OpeningInput b = bind(raw, OpeningInput.class);
            if (!LbSql.has(b.itemId()) || !LbSql.has(b.warehouseId())) {
                throw ErpException.business("Item dan gudang wajib dipilih.");
            }
            if (b.lines() == null || b.lines().isEmpty()) {
                throw ErpException.business("Isi minimal satu baris alokasi.");
            }
            b.lines().forEach(LbRequests::validate);
            return b;
        }
    }

    /** POST /lot-bin/bin-transfers — pindah rak dalam satu gudang. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BinTransferInput(String date, String itemId, String warehouseId, String fromBinId, String toBinId, String lotId,
                                   BigDecimal quantity, String notes) {
        public static BinTransferInput parse(JsonNode raw) {
            BinTransferInput b = bind(raw, BinTransferInput.class);
            LbSql.date(b.date(), "Tanggal");
            if (!LbSql.has(b.itemId()) || !LbSql.has(b.warehouseId())) {
                throw ErpException.business("Item dan gudang wajib dipilih.");
            }
            if (!LbSql.has(b.fromBinId()) || !LbSql.has(b.toBinId())) {
                throw ErpException.business("Rak asal dan rak tujuan wajib dipilih.");
            }
            if (b.fromBinId().equals(b.toBinId())) {
                throw ErpException.business("Rak tujuan harus berbeda dari rak asal.");
            }
            if (b.quantity() == null || b.quantity().signum() <= 0) {
                throw ErpException.business("Kuantitas harus lebih dari 0.");
            }
            return b;
        }
    }
}
