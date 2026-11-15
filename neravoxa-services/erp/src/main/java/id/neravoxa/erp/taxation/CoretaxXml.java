package id.neravoxa.erp.taxation;

import java.math.BigDecimal;
import java.util.List;

/**
 * Pembuat berkas XML impor Coretax DJP (tanpa dependensi; urutan elemen mengikuti templat resmi DJP).
 *
 * <ul>
 *   <li>{@link #taxInvoiceBulk} — Faktur Pajak Keluaran ({@code TaxInvoiceBulk}, templat "Faktur PK").</li>
 *   <li>{@link #bpuBulk} — Bukti Potong PPh Unifikasi ({@code BpuBulk}, templat BPPU).</li>
 * </ul>
 * Nama elemen sengaja sama persis dengan templat DJP, termasuk ejaan {@code BuyerAdress}.
 */
final class CoretaxXml {

    private CoretaxXml() {
    }

    static final String NO_TIN = "0000000000000000";
    static final String NO_IDTKU = "000000";

    record InvoiceLine(String opt, String code, String name, String unitCode, BigDecimal price, BigDecimal qty,
                       BigDecimal totalDiscount, BigDecimal taxBase, BigDecimal otherTaxBase, BigDecimal vatRate,
                       BigDecimal vat, BigDecimal stlgRate, BigDecimal stlg) {
    }

    record Invoice(String date, String trxCode, String addInfo, String customDoc, String customDocMonthYear,
                   String refDesc, String facilityStamp, String sellerIdtku, String buyerTin, String buyerDocument,
                   String buyerCountry, String buyerDocumentNumber, String buyerName, String buyerAddress,
                   String buyerEmail, String buyerIdtku, List<InvoiceLine> lines) {
    }

    record Slip(int month, int year, String counterpartTin, String recipientIdtku, String taxObjectCode,
                BigDecimal taxBase, BigDecimal rate, String document, String documentNumber, String documentDate,
                String withholderIdtku, String withholdingDate) {
    }

    static String taxInvoiceBulk(String sellerTin, List<Invoice> invoices) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        sb.append("<TaxInvoiceBulk xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" "
                + "xsi:noNamespaceSchemaLocation=\"TaxInvoice.xsd\">\n");
        tag(sb, 1, "TIN", sellerTin);
        sb.append("  <ListOfTaxInvoice>\n");
        for (Invoice v : invoices) {
            boolean tin = "TIN".equals(v.buyerDocument());
            sb.append("    <TaxInvoice>\n");
            tag(sb, 3, "TaxInvoiceDate", v.date());
            tag(sb, 3, "TaxInvoiceOpt", "Normal");
            tag(sb, 3, "TrxCode", v.trxCode());
            tag(sb, 3, "AddInfo", v.addInfo());
            tag(sb, 3, "CustomDoc", v.customDoc());
            tag(sb, 3, "CustomDocMonthYear", v.customDocMonthYear());
            tag(sb, 3, "RefDesc", v.refDesc());
            tag(sb, 3, "FacilityStamp", v.facilityStamp());
            tag(sb, 3, "SellerIDTKU", v.sellerIdtku());
            tag(sb, 3, "BuyerTin", tin ? v.buyerTin() : NO_TIN);
            tag(sb, 3, "BuyerDocument", v.buyerDocument());
            tag(sb, 3, "BuyerCountry", v.buyerCountry());
            tag(sb, 3, "BuyerDocumentNumber", tin ? "-" : v.buyerDocumentNumber());
            tag(sb, 3, "BuyerName", v.buyerName());
            tag(sb, 3, "BuyerAdress", v.buyerAddress());
            tag(sb, 3, "BuyerEmail", v.buyerEmail());
            tag(sb, 3, "BuyerIDTKU", tin ? v.buyerIdtku() : NO_IDTKU);
            sb.append("      <ListOfGoodService>\n");
            for (InvoiceLine l : v.lines()) {
                sb.append("        <GoodService>\n");
                tag(sb, 5, "Opt", l.opt());
                tag(sb, 5, "Code", l.code());
                tag(sb, 5, "Name", l.name());
                tag(sb, 5, "Unit", l.unitCode());
                tag(sb, 5, "Price", TaxSql.xmlNum(l.price()));
                tag(sb, 5, "Qty", TaxSql.xmlQty(l.qty()));
                tag(sb, 5, "TotalDiscount", TaxSql.xmlNum(l.totalDiscount()));
                tag(sb, 5, "TaxBase", TaxSql.xmlNum(l.taxBase()));
                tag(sb, 5, "OtherTaxBase", TaxSql.xmlNum(l.otherTaxBase()));
                tag(sb, 5, "VATRate", TaxSql.xmlNum(l.vatRate()));
                tag(sb, 5, "VAT", TaxSql.xmlNum(l.vat()));
                tag(sb, 5, "STLGRate", TaxSql.xmlNum(l.stlgRate()));
                tag(sb, 5, "STLG", TaxSql.xmlNum(l.stlg()));
                sb.append("        </GoodService>\n");
            }
            sb.append("      </ListOfGoodService>\n");
            sb.append("    </TaxInvoice>\n");
        }
        sb.append("  </ListOfTaxInvoice>\n");
        sb.append("</TaxInvoiceBulk>\n");
        return sb.toString();
    }

    static String bpuBulk(String withholderTin, List<Slip> slips) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        sb.append("<BpuBulk xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">\n");
        tag(sb, 1, "TIN", withholderTin);
        sb.append("  <ListOfBpu>\n");
        for (Slip s : slips) {
            sb.append("    <Bpu>\n");
            tag(sb, 3, "TaxPeriodMonth", String.valueOf(s.month()));
            tag(sb, 3, "TaxPeriodYear", String.valueOf(s.year()));
            tag(sb, 3, "CounterpartTin", s.counterpartTin());
            tag(sb, 3, "IDPlaceOfBusinessActivityOfIncomeRecipient", s.recipientIdtku());
            tag(sb, 3, "TaxCertificate", "N/A");
            tag(sb, 3, "TaxObjectCode", s.taxObjectCode());
            tag(sb, 3, "TaxBase", TaxSql.xmlNum(s.taxBase()));
            tag(sb, 3, "Rate", TaxSql.xmlNum(s.rate()));
            tag(sb, 3, "Document", s.document());
            tag(sb, 3, "DocumentNumber", s.documentNumber());
            tag(sb, 3, "DocumentDate", s.documentDate());
            tag(sb, 3, "IDPlaceOfBusinessActivity", s.withholderIdtku());
            tag(sb, 3, "GovTreasurerOpt", "N/A");
            sb.append("      <SP2DNumber xsi:nil=\"true\"/>\n");
            tag(sb, 3, "WithholdingDate", s.withholdingDate());
            sb.append("    </Bpu>\n");
        }
        sb.append("  </ListOfBpu>\n");
        sb.append("</BpuBulk>\n");
        return sb.toString();
    }

    private static void tag(StringBuilder sb, int depth, String name, String value) {
        sb.append("  ".repeat(depth));
        if (value == null || value.isBlank()) {
            sb.append('<').append(name).append("/>\n");
        } else {
            sb.append('<').append(name).append('>').append(escape(value.trim())).append("</").append(name).append(">\n");
        }
    }

    static String escape(String s) {
        StringBuilder out = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> {
                    // Karakter kontrol tidak sah di XML 1.0 (selain tab/baris baru) dibuang.
                    if (c >= 0x20 || c == '\t' || c == '\n' || c == '\r') {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
