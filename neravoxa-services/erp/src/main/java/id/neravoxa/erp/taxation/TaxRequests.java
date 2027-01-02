package id.neravoxa.erp.taxation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpJson;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

/** Body request modul Pajak (validasi manual; pesan Bahasa Indonesia, error pertama → 400). */
public final class TaxRequests {

    private TaxRequests() {
    }

    static final Set<String> ID_TYPES = Set.of("TIN", "National ID", "Passport", "Other ID");
    static final Set<String> TRX_CODES = Set.of("01", "02", "03", "04", "05", "06", "07", "08", "09", "10");
    static final Set<String> ARTICLES = Set.of("PPh21", "PPh22", "PPh23", "PPh26", "PPh4(2)", "PPh15");
    static final Set<String> DOCUMENT_TYPES = Set.of("TaxInvoice", "Invoice", "Contract", "PaymentProof",
            "StatementLetter", "Others");
    static final Set<String> CREDIT_STATUSES = Set.of("Pending", "Credited", "NotCredited");
    static final Set<String> DIRECTIONS = Set.of("Out", "In");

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

    static void nonNegative(BigDecimal v, String label) {
        if (v != null && v.signum() < 0) {
            throw ErpException.business(label + " tidak boleh negatif.");
        }
    }

    static void oneOf(String v, Set<String> allowed, String label) {
        if (TaxSql.has(v) && !allowed.contains(v)) {
            throw ErpException.business(label + " tidak dikenal.");
        }
    }

    /** PUT /taxation/company. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CompanyInput(Boolean isPkp, String npwp, String nitku, String taxName, String taxAddress,
                               BigDecimal vatRate, Boolean separatePurchaseTax) {
        public static CompanyInput parse(JsonNode raw) {
            CompanyInput b = bind(raw, CompanyInput.class);
            if (b.vatRate() != null && (b.vatRate().signum() <= 0 || b.vatRate().compareTo(BigDecimal.valueOf(100)) > 0)) {
                throw ErpException.business("Tarif PPN harus di antara 0 dan 100.");
            }
            return b;
        }
    }

    /** PUT /taxation/parties/:id. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PartyInput(String npwp, String idType, String idNumber, String nitku, String taxName,
                             String taxAddress, String country, String email, String trxCode, String pphCodeId) {
        public static PartyInput parse(JsonNode raw) {
            PartyInput b = bind(raw, PartyInput.class);
            oneOf(b.idType(), ID_TYPES, "Jenis identitas");
            oneOf(b.trxCode(), TRX_CODES, "Kode transaksi");
            return b;
        }
    }

    /** POST/PUT /taxation/withholding-codes. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CodeInput(String code, String name, String article, BigDecimal rate, String payableAccountId,
                            Boolean isActive) {
        public static CodeInput parse(JsonNode raw) {
            CodeInput b = bind(raw, CodeInput.class);
            if (!TaxSql.has(b.code())) {
                throw ErpException.business("Kode objek pajak wajib diisi.");
            }
            if (!TaxSql.has(b.name())) {
                throw ErpException.business("Nama jenis PPh wajib diisi.");
            }
            if (!TaxSql.has(b.article()) || !ARTICLES.contains(b.article())) {
                throw ErpException.business("Pasal PPh tidak dikenal.");
            }
            if (b.rate() == null || b.rate().signum() < 0 || b.rate().compareTo(BigDecimal.valueOf(100)) > 0) {
                throw ErpException.business("Tarif PPh harus di antara 0 dan 100.");
            }
            return b;
        }
    }

    /** PUT /taxation/unit-codes. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UnitInput(String unit, String unitCode) {
        public static UnitInput parse(JsonNode raw) {
            UnitInput b = bind(raw, UnitInput.class);
            if (!TaxSql.has(b.unit())) {
                throw ErpException.business("Satuan wajib diisi.");
            }
            if (!TaxSql.has(b.unitCode()) || !b.unitCode().trim().matches("^UM\\.\\d{4}$")) {
                throw ErpException.business("Kode satuan Coretax harus berformat UM.0000.");
            }
            return b;
        }
    }

    /** PUT /taxation/items/:refType/:refId. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ItemInput(String goodsCode, String unitCode, String pphCodeId) {
        public static ItemInput parse(JsonNode raw) {
            ItemInput b = bind(raw, ItemInput.class);
            if (TaxSql.has(b.goodsCode()) && !b.goodsCode().trim().matches("^\\d{6}$")) {
                throw ErpException.business("Kode barang/jasa Coretax harus 6 digit.");
            }
            if (TaxSql.has(b.unitCode()) && !b.unitCode().trim().matches("^UM\\.\\d{4}$")) {
                throw ErpException.business("Kode satuan Coretax harus berformat UM.0000.");
            }
            return b;
        }
    }

    /** Daftar id dokumen (generate / ekspor). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record IdsInput(List<String> ids, String date, String direction) {
        public static IdsInput parse(JsonNode raw) {
            IdsInput b = bind(raw, IdsInput.class);
            if (b.ids() == null || b.ids().isEmpty() || b.ids().stream().anyMatch(i -> !TaxSql.has(i))) {
                throw ErpException.business("Pilih minimal satu dokumen.");
            }
            if (b.ids().size() > 1000) {
                throw ErpException.business("Maksimal 1.000 dokumen per proses.");
            }
            oneOf(b.direction(), DIRECTIONS, "Arah pemotongan");
            return b;
        }
    }

    /** PUT /taxation/invoices-out/:id. Field null = tidak diubah. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FakturOutUpdate(String fakturDate, String trxCode, String addInfo, String facilityStamp,
                                  String customDoc, String customDocMonthYear, String buyerDocType, String buyerTin,
                                  String buyerDocNumber, String buyerCountry, String buyerName, String buyerAddress,
                                  String buyerEmail, String buyerIdtku, String notes) {
        public static FakturOutUpdate parse(JsonNode raw) {
            FakturOutUpdate b = bind(raw, FakturOutUpdate.class);
            oneOf(b.trxCode(), TRX_CODES, "Kode transaksi");
            oneOf(b.buyerDocType(), ID_TYPES, "Jenis identitas pembeli");
            return b;
        }
    }

    /** Nomor dokumen dari DJP/pelanggan: nomor faktur pajak atau nomor bukti potong. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record NumberInput(String number) {
        public static NumberInput parse(JsonNode raw) {
            NumberInput b = bind(raw, NumberInput.class);
            if (!TaxSql.has(b.number())) {
                throw ErpException.business("Nomor wajib diisi.");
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

    /** POST/PUT /taxation/invoices-in. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FakturInInput(String purchaseInvoiceId, String partyId, String sellerTin, String sellerName,
                                String fakturNumber, String fakturDate, BigDecimal dpp, BigDecimal vat,
                                String creditStatus, String creditPeriod, String notes) {
        public static FakturInInput parse(JsonNode raw) {
            FakturInInput b = bind(raw, FakturInInput.class);
            if (!TaxSql.has(b.purchaseInvoiceId()) && !TaxSql.has(b.partyId())) {
                throw ErpException.business("Pilih invoice pembelian atau pemasok.");
            }
            String number = TaxSql.digits(b.fakturNumber());
            if (number == null || (number.length() != 16 && number.length() != 17)) {
                throw ErpException.business("Nomor faktur pajak harus 16 atau 17 digit.");
            }
            TaxSql.date(b.fakturDate(), "Tanggal faktur");
            if (b.dpp() == null || b.dpp().signum() <= 0) {
                throw ErpException.business("DPP harus lebih dari 0.");
            }
            if (b.vat() == null || b.vat().signum() < 0) {
                throw ErpException.business("PPN tidak boleh negatif.");
            }
            oneOf(b.creditStatus(), CREDIT_STATUSES, "Status pengkreditan");
            return b;
        }
    }

    /** POST /taxation/invoices-in/:id/credit. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CreditInput(String status, String period) {
        public static CreditInput parse(JsonNode raw) {
            CreditInput b = bind(raw, CreditInput.class);
            if (!TaxSql.has(b.status()) || !CREDIT_STATUSES.contains(b.status())) {
                throw ErpException.business("Status pengkreditan tidak dikenal.");
            }
            return b;
        }
    }

    /** POST/PUT /taxation/withholdings (manual / koreksi). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WithholdingInput(String direction, String partyId, String codeId, String taxObjectCode,
                                   String article, String docDate, String withholdingDate, BigDecimal taxBase,
                                   BigDecimal rate, BigDecimal amount, String documentType, String documentNumber,
                                   String slipNumber, String notes) {
        public static WithholdingInput parse(JsonNode raw) {
            WithholdingInput b = bind(raw, WithholdingInput.class);
            oneOf(b.direction(), DIRECTIONS, "Arah pemotongan");
            oneOf(b.article(), ARTICLES, "Pasal PPh");
            oneOf(b.documentType(), DOCUMENT_TYPES, "Jenis dokumen");
            nonNegative(b.taxBase(), "DPP");
            nonNegative(b.rate(), "Tarif");
            nonNegative(b.amount(), "PPh");
            return b;
        }
    }

    /** POST /taxation/vat-settlements. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SettlementInput(String period, String journalDate, String notes) {
        public static SettlementInput parse(JsonNode raw) {
            SettlementInput b = bind(raw, SettlementInput.class);
            TaxSql.period(b.period());
            return b;
        }
    }
}
