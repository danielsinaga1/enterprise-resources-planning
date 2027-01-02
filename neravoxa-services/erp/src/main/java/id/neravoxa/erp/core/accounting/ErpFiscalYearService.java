package id.neravoxa.erp.core.accounting;

import id.neravoxa.erp.core.ErpDates;
import id.neravoxa.erp.core.ErpException;
import id.neravoxa.erp.core.ErpTx;
import id.neravoxa.erp.entity.FiscalYear;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Tahun fiskal terbuka untuk sebuah tanggal — port {@code utils/fiscalYear.ts}.
 *
 * <p>Tanggal mulai dan akhir disimpan sebagai tengah malam UTC (mis. 31 Des 00:00) dan berlaku untuk seluruh hari itu.
 * Karena itu yang dibandingkan adalah tanggal kalender transaksi di zona bisnis (sama dengan filter laporan), bukan
 * jamnya: 31 Desember sore masih tahun lama, sedangkan jurnal berulang pukul 02.00 WIB tanggal 1 Januari sudah
 * tahun baru walaupun di UTC masih 31 Desember.
 */
@Service
public class ErpFiscalYearService {

    @PersistenceContext(unitName = "erp")
    private EntityManager em;

    /** Tahun fiskal terbuka yang memuat {@code date}; 400 bila tidak ada / sudah ditutup. */
    @ErpTx
    public FiscalYear getOpenFiscalYear(Instant date) {
        return findOpen(date).orElseThrow(() ->
                ErpException.business("Tahun fiskal tidak ditemukan atau sudah ditutup untuk tanggal ini."));
    }

    @ErpTx(readOnly = true)
    public Optional<FiscalYear> findOpen(Instant date) {
        List<FiscalYear> rows = em.createQuery(
                        "select f from FiscalYear f where f.startDate <= :d and f.endDate >= :d and f.isClosed = false "
                                + "order by f.startDate", FiscalYear.class)
                .setParameter("d", calendarDay(date))
                .setMaxResults(1)
                .getResultList();
        return rows.stream().findFirst();
    }

    /** Tahun fiskal (terbuka/tertutup) yang memuat tanggal. */
    @ErpTx(readOnly = true)
    public Optional<FiscalYear> findContaining(Instant date) {
        List<FiscalYear> rows = em.createQuery(
                        "select f from FiscalYear f where f.startDate <= :d and f.endDate >= :d order by f.startDate",
                        FiscalYear.class)
                .setParameter("d", calendarDay(date))
                .setMaxResults(1)
                .getResultList();
        return rows.stream().findFirst();
    }

    /** Apakah {@code date} jatuh di dalam tahun fiskal ini, termasuk sepanjang hari terakhirnya. */
    public static boolean contains(FiscalYear year, Instant date) {
        Instant day = calendarDay(date);
        return !year.getStartDate().isAfter(day) && !day.isAfter(year.getEndDate());
    }

    /** Tanggal kalender di zona bisnis, dalam bentuk penyimpanan tahun fiskal (tengah malam UTC); null tetap null. */
    private static Instant calendarDay(Instant date) {
        return ErpDates.utcStartOfDay(ErpDates.businessDate(date));
    }
}
