package id.neravoxa.erp.requisition;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;

import java.math.BigDecimal;
import java.util.List;

/** Body request modul SPP / RFQ / matriks otorisasi (validasi manual; pesan Bahasa Indonesia, error pertama → 400). */
public final class PrRequests {

    private PrRequests() {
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

    static void positive(BigDecimal v, String label) {
        if (v == null || v.signum() <= 0) {
            throw ErpException.business(label + " harus lebih dari 0.");
        }
    }

    static void nonNegative(BigDecimal v, String label) {
        if (v != null && v.signum() < 0) {
            throw ErpException.business(label + " tidak boleh negatif.");
        }
    }

    static void pct(BigDecimal v, String label) {
        if (v != null && (v.signum() < 0 || v.compareTo(BigDecimal.valueOf(100)) > 0)) {
            throw ErpException.business(label + " harus di antara 0 dan 100.");
        }
    }

    static void requireSaveAs(String v) {
        if (PrSql.has(v) && !"draft".equals(v) && !"submit".equals(v)) {
            throw ErpException.business("saveAs harus draft atau submit.");
        }
    }

    // ───────────────────────────── SPP ─────────────────────────────

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ItemInput(String inventoryItemId, String itemName, BigDecimal quantity, String unit, BigDecimal estimatedRate,
                            String suggestedPartyId, String notes) {
    }

    /** POST/PUT /purchase-requisitions. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RequisitionInput(String date, String department, String neededBy, String warehouseId, String purpose,
                                   String notes, List<ItemInput> items) {
        public static RequisitionInput parse(JsonNode raw) {
            RequisitionInput b = bind(raw, RequisitionInput.class);
            PrSql.date(b.date(), "Tanggal");
            PrSql.optionalDate(b.neededBy(), "Tanggal dibutuhkan");
            if (b.items() == null || b.items().isEmpty()) {
                throw ErpException.business("Minimal satu barang/jasa.");
            }
            if (b.items().size() > 200) {
                throw ErpException.business("Maksimal 200 baris per SPP.");
            }
            int n = 1;
            for (ItemInput it : b.items()) {
                if (it == null) {
                    throw ErpException.business("Baris " + n + " tidak valid.");
                }
                if (!PrSql.has(it.inventoryItemId()) && !PrSql.has(it.itemName())) {
                    throw ErpException.business("Baris " + n + ": nama barang/jasa wajib diisi.");
                }
                positive(it.quantity(), "Baris " + n + ": jumlah");
                nonNegative(it.estimatedRate(), "Baris " + n + ": perkiraan harga");
                n++;
            }
            return b;
        }
    }

    /** Catatan keputusan (setuju / tolak / minta revisi) atau alasan tutup/batal. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record NoteInput(String note) {
        public static NoteInput parse(JsonNode raw) {
            return raw == null || raw.isNull() ? new NoteInput(null) : bind(raw, NoteInput.class);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ToPoLine(String requisitionItemId, BigDecimal quantity, BigDecimal rate, BigDecimal taxPct, BigDecimal discount) {
    }

    /** POST /purchase-requisitions/:id/purchase-orders — PO langsung dari SPP (tanpa RFQ). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ToPoInput(String partyId, String date, String warehouseId, String expectedDeliveryDate, BigDecimal paymentTermDays,
                            String supplierQuoteRef, String saveAs, List<ToPoLine> lines) {
        public static ToPoInput parse(JsonNode raw) {
            ToPoInput b = bind(raw, ToPoInput.class);
            if (!PrSql.has(b.partyId())) {
                throw ErpException.business("Pemasok wajib dipilih.");
            }
            PrSql.date(b.date(), "Tanggal PO");
            PrSql.optionalDate(b.expectedDeliveryDate(), "Tanggal kirim");
            requireSaveAs(b.saveAs());
            if (b.paymentTermDays() != null && (b.paymentTermDays().signum() < 0 || b.paymentTermDays().compareTo(BigDecimal.valueOf(365)) > 0)) {
                throw ErpException.business("Termin harus 0–365 hari.");
            }
            if (b.lines() == null || b.lines().isEmpty()) {
                throw ErpException.business("Pilih minimal satu baris SPP.");
            }
            for (ToPoLine l : b.lines()) {
                if (l == null || !PrSql.has(l.requisitionItemId())) {
                    throw ErpException.business("Baris SPP tidak valid.");
                }
                positive(l.quantity(), "Jumlah dipesan");
                nonNegative(l.rate(), "Harga");
                pct(l.taxPct(), "PPN");
                pct(l.discount(), "Diskon");
            }
            return b;
        }
    }

    // ───────────────────────────── matriks otorisasi ─────────────────────────────

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PositionInput(String code, String name, Boolean isActive) {
        public static PositionInput parse(JsonNode raw) {
            PositionInput b = bind(raw, PositionInput.class);
            if (!PrSql.has(b.code())) {
                throw ErpException.business("Kode jabatan wajib diisi.");
            }
            if (!PrSql.has(b.name())) {
                throw ErpException.business("Nama jabatan wajib diisi.");
            }
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MembersInput(List<String> userIds) {
        public static MembersInput parse(JsonNode raw) {
            MembersInput b = bind(raw, MembersInput.class);
            if (b.userIds() == null) {
                return new MembersInput(List.of());
            }
            if (b.userIds().stream().anyMatch(id -> !PrSql.has(id))) {
                throw ErpException.business("User tidak valid.");
            }
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LevelInput(Integer levelNo, String positionId, BigDecimal minAmount, Boolean isActive) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record LevelsInput(List<LevelInput> levels) {
        public static LevelsInput parse(JsonNode raw) {
            LevelsInput b = bind(raw, LevelsInput.class);
            if (b.levels() == null) {
                return new LevelsInput(List.of());
            }
            for (LevelInput l : b.levels()) {
                if (l == null || l.levelNo() == null || l.levelNo() < 1 || l.levelNo() > 20) {
                    throw ErpException.business("Nomor level harus 1–20.");
                }
                if (!PrSql.has(l.positionId())) {
                    throw ErpException.business("Jabatan level " + l.levelNo() + " wajib dipilih.");
                }
                nonNegative(l.minAmount(), "Batas nilai level " + l.levelNo());
            }
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record DelegationInput(String fromUserId, String toUserId, String startDate, String endDate, String reason) {
        public static DelegationInput parse(JsonNode raw) {
            DelegationInput b = bind(raw, DelegationInput.class);
            if (!PrSql.has(b.toUserId())) {
                throw ErpException.business("Pengganti wajib dipilih.");
            }
            PrSql.date(b.startDate(), "Tanggal mulai");
            PrSql.date(b.endDate(), "Tanggal selesai");
            return b;
        }
    }

    // ───────────────────────────── RFQ ─────────────────────────────

    /** POST /rfqs — dari SPP yang sudah disetujui. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RfqInput(String requisitionId, String date, String dueDate, String notes, List<String> requisitionItemIds,
                           List<String> supplierIds) {
        public static RfqInput parse(JsonNode raw) {
            RfqInput b = bind(raw, RfqInput.class);
            if (!PrSql.has(b.requisitionId())) {
                throw ErpException.business("SPP wajib dipilih.");
            }
            PrSql.date(b.date(), "Tanggal RFQ");
            PrSql.optionalDate(b.dueDate(), "Batas penawaran");
            if (b.supplierIds() == null || b.supplierIds().isEmpty() || b.supplierIds().stream().anyMatch(id -> !PrSql.has(id))) {
                throw ErpException.business("Pilih minimal satu pemasok.");
            }
            if (b.supplierIds().size() > 20) {
                throw ErpException.business("Maksimal 20 pemasok per RFQ.");
            }
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PriceInput(String rfqItemId, BigDecimal unitPrice, BigDecimal taxPct, String notes) {
    }

    /** PUT /rfqs/:id/suppliers/:supplierId — catat penawaran pemasok (atau tandai menolak). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record QuoteInput(String quoteRef, String quoteDate, String validUntil, Integer leadDays, Integer paymentTermDays,
                             String notes, Boolean declined, List<PriceInput> prices) {
        public static QuoteInput parse(JsonNode raw) {
            QuoteInput b = bind(raw, QuoteInput.class);
            PrSql.optionalDate(b.quoteDate(), "Tanggal penawaran");
            PrSql.optionalDate(b.validUntil(), "Berlaku sampai");
            if (b.leadDays() != null && (b.leadDays() < 0 || b.leadDays() > 3650)) {
                throw ErpException.business("Waktu kirim tidak valid.");
            }
            if (b.paymentTermDays() != null && (b.paymentTermDays() < 0 || b.paymentTermDays() > 365)) {
                throw ErpException.business("Termin harus 0–365 hari.");
            }
            if (b.prices() != null) {
                for (PriceInput p : b.prices()) {
                    if (p == null || !PrSql.has(p.rfqItemId())) {
                        throw ErpException.business("Baris harga tidak valid.");
                    }
                    nonNegative(p.unitPrice(), "Harga");
                    pct(p.taxPct(), "PPN");
                }
            }
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AwardLine(String rfqItemId, String rfqSupplierId) {
    }

    /** PUT /rfqs/:id/award — {@code auto=true} memilih harga terendah per baris. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AwardInput(Boolean auto, List<AwardLine> awards) {
        public static AwardInput parse(JsonNode raw) {
            AwardInput b = bind(raw, AwardInput.class);
            if (!Boolean.TRUE.equals(b.auto()) && (b.awards() == null || b.awards().isEmpty())) {
                throw ErpException.business("Pilih pemenang minimal satu baris.");
            }
            return b;
        }
    }

    /** POST /rfqs/:id/purchase-orders. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RfqPoInput(String date, String warehouseId, String expectedDeliveryDate, String saveAs) {
        public static RfqPoInput parse(JsonNode raw) {
            RfqPoInput b = bind(raw, RfqPoInput.class);
            PrSql.date(b.date(), "Tanggal PO");
            PrSql.optionalDate(b.expectedDeliveryDate(), "Tanggal kirim");
            requireSaveAs(b.saveAs());
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AddSupplierInput(String partyId) {
        public static AddSupplierInput parse(JsonNode raw) {
            AddSupplierInput b = bind(raw, AddSupplierInput.class);
            if (!PrSql.has(b.partyId())) {
                throw ErpException.business("Pemasok wajib dipilih.");
            }
            return b;
        }
    }
}
