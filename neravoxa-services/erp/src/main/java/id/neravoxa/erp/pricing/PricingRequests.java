package id.neravoxa.erp.pricing;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Body request modul harga jual & batas kredit (validasi manual; pesan Bahasa Indonesia, error pertama → 400). */
public final class PricingRequests {

    private PricingRequests() {
    }

    static final List<String> MODES = List.of("Off", "Warn", "Block");
    static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999999.99");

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

    /** PUT /sales-pricing/settings. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SettingsInput(String mode, Boolean includeOpenOrders) {
        public static SettingsInput parse(JsonNode raw) {
            SettingsInput b = bind(raw, SettingsInput.class);
            if (!MODES.contains(b.mode())) {
                throw ErpException.business("Cara pemeriksaan batas kredit harus nonaktif, peringatan, atau tolak.");
            }
            return b;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PriceItemInput(String inventoryItemId, String serviceItemId, BigDecimal minQty, BigDecimal price, BigDecimal discountPct) {
        String targetKey() {
            return PricingSql.has(inventoryItemId) ? "i:" + inventoryItemId : "s:" + serviceItemId;
        }

        BigDecimal tier() {
            return minQty == null ? BigDecimal.ZERO : minQty;
        }
    }

    /** POST/PUT /sales-pricing/price-lists. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PriceListInput(String code, String name, String validFrom, String validTo, Boolean isActive, Boolean isDefault, String notes,
                                 List<PriceItemInput> items) {
        public static PriceListInput parse(JsonNode raw) {
            PriceListInput b = bind(raw, PriceListInput.class);
            if (!PricingSql.has(b.code())) {
                throw ErpException.business("Kode daftar harga wajib diisi.");
            }
            if (b.code().trim().length() > 30) {
                throw ErpException.business("Kode daftar harga maksimal 30 karakter.");
            }
            if (!PricingSql.has(b.name())) {
                throw ErpException.business("Nama daftar harga wajib diisi.");
            }
            LocalDate from = PricingSql.optionalDate(b.validFrom(), "Berlaku mulai");
            LocalDate to = PricingSql.optionalDate(b.validTo(), "Berlaku sampai");
            if (from != null && to != null && to.isBefore(from)) {
                throw ErpException.business("Tanggal berlaku sampai lebih awal dari tanggal berlaku mulai.");
            }
            List<PriceItemInput> items = b.items() == null ? List.of() : b.items();
            if (items.size() > 2000) {
                throw ErpException.business("Maksimal 2.000 baris harga per daftar.");
            }
            Set<String> seen = new HashSet<>();
            int n = 1;
            for (PriceItemInput it : items) {
                if (it == null || PricingSql.has(it.inventoryItemId()) == PricingSql.has(it.serviceItemId())) {
                    throw ErpException.business("Baris " + n + ": pilih satu barang atau satu jasa.");
                }
                if (it.price() == null || it.price().signum() < 0 || it.price().compareTo(MAX_AMOUNT) > 0) {
                    throw ErpException.business("Baris " + n + ": harga wajib diisi dan tidak boleh negatif.");
                }
                if (it.tier().signum() < 0) {
                    throw ErpException.business("Baris " + n + ": kuantitas minimum tidak boleh negatif.");
                }
                if (it.discountPct() != null && (it.discountPct().signum() < 0 || it.discountPct().compareTo(HUNDRED) > 0)) {
                    throw ErpException.business("Baris " + n + ": diskon harus antara 0 dan 100 persen.");
                }
                if (!seen.add(it.targetKey() + "|" + it.tier().stripTrailingZeros().toPlainString())) {
                    throw ErpException.business("Baris " + n + ": barang/jasa dengan kuantitas minimum yang sama sudah ada di daftar ini.");
                }
                n++;
            }
            return b;
        }
    }

    /**
     * PUT /sales-pricing/customers/:partyId. Field yang tidak dikirim tidak diubah ({@code *Present} menandai field
     * yang dikirim, termasuk yang sengaja dikosongkan dengan null).
     */
    public record TermsInput(boolean creditLimitPresent, BigDecimal creditLimit, Boolean isOnHold, boolean holdReasonPresent, String holdReason,
                             boolean priceListPresent, String priceListId, boolean customerGroupPresent, String customerGroupId,
                             boolean salespersonPresent, String salespersonId) {
        public static TermsInput parse(JsonNode raw) {
            if (raw == null || raw.isNull() || !raw.isObject()) {
                throw ErpException.business("Body request tidak valid.");
            }
            BigDecimal limit = null;
            JsonNode l = raw.get("creditLimit");
            if (l != null && !l.isNull() && !(l.isTextual() && l.asText().isBlank())) {
                try {
                    limit = new BigDecimal(l.asText().trim());
                } catch (NumberFormatException e) {
                    throw ErpException.business("Batas kredit harus berupa angka.");
                }
                if (limit.signum() < 0 || limit.compareTo(MAX_AMOUNT) > 0) {
                    throw ErpException.business("Batas kredit tidak boleh negatif.");
                }
            }
            JsonNode hold = raw.get("isOnHold");
            if (hold != null && !hold.isNull() && !hold.isBoolean()) {
                throw ErpException.business("Status penahanan kredit tidak valid.");
            }
            return new TermsInput(raw.has("creditLimit"), limit, hold == null || hold.isNull() ? null : hold.asBoolean(),
                    raw.has("holdReason"), text(raw.get("holdReason")), raw.has("priceListId"), text(raw.get("priceListId")),
                    raw.has("customerGroupId"), text(raw.get("customerGroupId")), raw.has("salespersonId"), text(raw.get("salespersonId")));
        }

        private static String text(JsonNode n) {
            return n == null || n.isNull() ? null : PricingSql.blankToNull(n.asText());
        }

        boolean touchesCredit() {
            return creditLimitPresent || isOnHold != null || holdReasonPresent;
        }
    }
}
