package id.neravoxa.erp.manufacturing;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Body request modul BOM & Perintah Produksi (validasi manual; pesan Bahasa Indonesia, error pertama → 400). */
public final class MfgRequests {

    private MfgRequests() {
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

    // ───────────────────────────── BOM ─────────────────────────────

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BomLineInput(String lineType, String itemId, BigDecimal quantity, BigDecimal scrapPct, BigDecimal unitValue, String notes) {
    }

    /** POST/PUT /boms. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BomInput(String itemId, String version, String name, BigDecimal outputQty, Boolean isActive, Boolean isDefault, String notes,
                           List<BomLineInput> lines, List<String> processIds) {
        public static BomInput parse(JsonNode raw) {
            BomInput b = bind(raw, BomInput.class);
            if (!MfgSql.has(b.itemId())) {
                throw ErpException.business("Produk wajib dipilih.");
            }
            if (!MfgSql.has(b.version())) {
                throw ErpException.business("Versi BOM wajib diisi.");
            }
            if (b.version().trim().length() > 40) {
                throw ErpException.business("Versi BOM maksimal 40 karakter.");
            }
            positive(b.outputQty(), "Kuantitas dasar hasil");
            if (b.lines() == null || b.lines().stream().noneMatch(l -> l != null && "Input".equals(l.lineType()))) {
                throw ErpException.business("BOM wajib punya minimal satu bahan.");
            }
            if (b.lines().size() > 200) {
                throw ErpException.business("Maksimal 200 baris per BOM.");
            }
            Set<String> seen = new HashSet<>();
            int n = 1;
            for (BomLineInput l : b.lines()) {
                if (l == null) {
                    throw ErpException.business("Baris " + n + " tidak valid.");
                }
                if (!"Input".equals(l.lineType()) && !"ByProduct".equals(l.lineType())) {
                    throw ErpException.business("Baris " + n + ": jenis harus bahan atau produk samping.");
                }
                if (!MfgSql.has(l.itemId())) {
                    throw ErpException.business("Baris " + n + ": item wajib dipilih.");
                }
                if (l.itemId().equals(b.itemId())) {
                    throw ErpException.business("Baris " + n + ": produk tidak boleh menjadi bahan atau produk samping dirinya sendiri.");
                }
                if (!seen.add(l.lineType() + "|" + l.itemId())) {
                    throw ErpException.business("Baris " + n + ": item yang sama sudah ada di BOM; gabungkan kuantitasnya.");
                }
                positive(l.quantity(), "Baris " + n + ": kuantitas");
                if (l.scrapPct() != null && (l.scrapPct().signum() < 0 || l.scrapPct().compareTo(BigDecimal.valueOf(100)) >= 0)) {
                    throw ErpException.business("Baris " + n + ": toleransi susut harus 0–99,99%.");
                }
                if (l.unitValue() != null && l.unitValue().signum() < 0) {
                    throw ErpException.business("Baris " + n + ": nilai produk samping tidak boleh negatif.");
                }
                n++;
            }
            return b;
        }
    }

    /** POST /boms/:id/copy — versi baru dari BOM yang ada. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CopyInput(String version) {
        public static CopyInput parse(JsonNode raw) {
            CopyInput b = bind(raw, CopyInput.class);
            if (!MfgSql.has(b.version())) {
                throw ErpException.business("Versi BOM baru wajib diisi.");
            }
            return b;
        }
    }

    // ───────────────────────────── SPK ─────────────────────────────

    /** POST/PUT /production-orders. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record OrderInput(String date, String itemId, String bomId, BigDecimal plannedQty, String warehouseId, String plannedStart,
                             String plannedEnd, String salesOrderId, String notes) {
        public static OrderInput parse(JsonNode raw) {
            OrderInput b = bind(raw, OrderInput.class);
            MfgSql.date(b.date(), "Tanggal");
            if (!MfgSql.has(b.itemId())) {
                throw ErpException.business("Produk wajib dipilih.");
            }
            positive(b.plannedQty(), "Kuantitas rencana");
            if (!MfgSql.has(b.warehouseId())) {
                throw ErpException.business("Gudang produksi wajib dipilih.");
            }
            var start = MfgSql.optionalDate(b.plannedStart(), "Rencana mulai");
            var end = MfgSql.optionalDate(b.plannedEnd(), "Rencana selesai");
            if (start != null && end != null && end.isBefore(start)) {
                throw ErpException.business("Rencana selesai tidak boleh sebelum rencana mulai.");
            }
            return b;
        }
    }

    /** POST /production-orders/:id/runs — draft data produksi untuk sebagian / sisa kuantitas. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RunInput(BigDecimal quantity, String date) {
        public static RunInput parse(JsonNode raw) {
            RunInput b = bind(raw, RunInput.class);
            positive(b.quantity(), "Kuantitas yang diproduksi");
            MfgSql.optionalDate(b.date(), "Tanggal");
            return b;
        }
    }

    /** Catatan penyelesaian / alasan batal. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record NoteInput(String note) {
        public static NoteInput parse(JsonNode raw) {
            return raw == null || raw.isNull() ? new NoteInput(null) : bind(raw, NoteInput.class);
        }
    }

    // ───────────────────────────── MRP ─────────────────────────────

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MrpLine(String itemId, BigDecimal quantity, String bomId, String plannedStart, String plannedEnd) {
    }

    /** PUT /mrp/items/:itemId — parameter perencanaan item. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PlanningInput(Integer purchaseLeadDays, Integer productionLeadDays, BigDecimal minOrderQty, BigDecimal orderMultiple) {
        public static PlanningInput parse(JsonNode raw) {
            PlanningInput b = bind(raw, PlanningInput.class);
            for (Integer d : new Integer[]{b.purchaseLeadDays(), b.productionLeadDays()}) {
                if (d != null && (d < 0 || d > 3650)) {
                    throw ErpException.business("Lead time harus 0–3650 hari.");
                }
            }
            if (b.minOrderQty() != null && b.minOrderQty().signum() < 0) {
                throw ErpException.business("Pesanan minimum tidak boleh negatif.");
            }
            if (b.orderMultiple() != null && b.orderMultiple().signum() <= 0) {
                throw ErpException.business("Kelipatan pesanan harus lebih dari 0 (kosongkan bila tidak ada).");
            }
            return b;
        }
    }

    /** POST /mrp/orders & /mrp/requisition — saran MRP terpilih yang ditindaklanjuti. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MrpInput(List<MrpLine> lines, String warehouseId, String plannedStart, String plannedEnd, String neededBy) {
        public static MrpInput parse(JsonNode raw) {
            MrpInput b = bind(raw, MrpInput.class);
            if (b.lines() == null || b.lines().isEmpty()) {
                throw ErpException.business("Pilih minimal satu saran.");
            }
            if (b.lines().size() > 200) {
                throw ErpException.business("Maksimal 200 baris sekaligus.");
            }
            int n = 1;
            for (MrpLine l : b.lines()) {
                if (l == null || !MfgSql.has(l.itemId())) {
                    throw ErpException.business("Baris " + n + ": item wajib dipilih.");
                }
                positive(l.quantity(), "Baris " + n + ": kuantitas");
                MfgSql.optionalDate(l.plannedStart(), "Baris " + n + ": rencana mulai");
                MfgSql.optionalDate(l.plannedEnd(), "Baris " + n + ": rencana selesai");
                n++;
            }
            var start = MfgSql.optionalDate(b.plannedStart(), "Rencana mulai");
            var end = MfgSql.optionalDate(b.plannedEnd(), "Rencana selesai");
            if (start != null && end != null && end.isBefore(start)) {
                throw ErpException.business("Rencana selesai tidak boleh sebelum rencana mulai.");
            }
            MfgSql.optionalDate(b.neededBy(), "Tanggal dibutuhkan");
            return b;
        }
    }

    /** POST /production-orders/:id/requisition — SPP dari kekurangan bahan. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ShortageInput(Boolean includeOtherOrders) {
        public static ShortageInput parse(JsonNode raw) {
            return raw == null || raw.isNull() ? new ShortageInput(false) : bind(raw, ShortageInput.class);
        }
    }
}
