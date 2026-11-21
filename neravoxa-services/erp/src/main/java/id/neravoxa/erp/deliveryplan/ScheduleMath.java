package id.neravoxa.erp.deliveryplan;

import id.neravoxa.erp.core.Money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Perhitungan jadwal kirim tanpa akses data: alokasi FIFO kuantitas terkirim ke jadwal, status jadwal, dan penyesuaian
 * jadwal saat kuantitas baris berubah.
 */
final class ScheduleMath {

    private ScheduleMath() {
    }

    /** Toleransi pembulatan kuantitas (NUMERIC(15,3)). */
    static final BigDecimal EPS = new BigDecimal("0.0005");

    /** Jumlah hari ke depan yang dihitung "segera" (setelah hari ini). */
    static final int SOON_DAYS = 7;

    /** Rencana kirim: tanggal (null = tanpa tanggal) × kuantitas. {@code id} null untuk jadwal bawaan. */
    record Plan(String id, LocalDate date, BigDecimal quantity, String notes) {
    }

    /** Pengiriman (baris Surat Jalan non-batal) untuk satu baris SO. */
    record Shipment(LocalDate date, String number, BigDecimal quantity) {
    }

    /** Jadwal setelah alokasi FIFO. */
    record Slot(String id, LocalDate date, BigDecimal quantity, String notes, BigDecimal delivered, LocalDate completedOn,
                String completedBy) {

        BigDecimal remaining() {
            return quantity.subtract(delivered).max(BigDecimal.ZERO);
        }

        boolean complete() {
            return delivered.compareTo(quantity.subtract(EPS)) >= 0;
        }

        boolean partial() {
            return !complete() && delivered.signum() > 0;
        }
    }

    static final Comparator<Plan> PLAN_ORDER = Comparator.comparing(Plan::date, Comparator.nullsLast(Comparator.naturalOrder()));

    /**
     * Alokasikan kuantitas terkirim ke jadwal menurut urutan tanggal rencana (tanpa tanggal paling akhir). Tanggal selesai
     * jadwal = tanggal pengiriman yang membuat kumulatif terkirim mencapai akhir jadwal itu. Lebih kirim tidak dialokasikan.
     */
    static List<Slot> allocate(List<Plan> plans, List<Shipment> shipments) {
        List<Plan> ordered = new ArrayList<>(plans);
        ordered.sort(PLAN_ORDER);
        List<Shipment> ships = new ArrayList<>(shipments);
        ships.sort(Comparator.comparing(Shipment::date, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(Shipment::number, Comparator.nullsLast(Comparator.naturalOrder())));
        BigDecimal shipped = ships.stream().map(Shipment::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        List<Slot> out = new ArrayList<>();
        BigDecimal start = BigDecimal.ZERO;
        for (Plan p : ordered) {
            BigDecimal end = start.add(p.quantity());
            BigDecimal delivered = shipped.subtract(start).max(BigDecimal.ZERO).min(p.quantity());
            LocalDate completedOn = null;
            String completedBy = null;
            if (delivered.compareTo(p.quantity().subtract(EPS)) >= 0) {
                BigDecimal cum = BigDecimal.ZERO;
                for (Shipment s : ships) {
                    cum = cum.add(s.quantity());
                    if (cum.compareTo(end.subtract(EPS)) >= 0) {
                        completedOn = s.date();
                        completedBy = s.number();
                        break;
                    }
                }
            }
            out.add(new Slot(p.id(), p.date(), p.quantity(), p.notes(), delivered, completedOn, completedBy));
            start = end;
        }
        return out;
    }

    /**
     * Status jadwal per tanggal {@code today}: Delivered | Overdue | DueToday | Soon (1–7 hari lagi) | Upcoming |
     * Unscheduled (belum terkirim, tanpa tanggal).
     */
    static String status(Slot s, LocalDate today) {
        if (s.complete()) {
            return "Delivered";
        }
        if (s.date() == null) {
            return "Unscheduled";
        }
        int cmp = s.date().compareTo(today);
        if (cmp < 0) {
            return "Overdue";
        }
        if (cmp == 0) {
            return "DueToday";
        }
        return s.date().isAfter(today.plusDays(SOON_DAYS)) ? "Upcoming" : "Soon";
    }

    /** Hari terlambat: selesai → tanggal selesai − rencana; belum selesai & lewat → hari ini − rencana; selain itu 0. */
    static long daysLate(Slot s, LocalDate today) {
        if (s.date() == null) {
            return 0;
        }
        LocalDate ref = s.complete() ? s.completedOn() : today;
        if (ref == null) {
            return 0;
        }
        return Math.max(0, ChronoUnit.DAYS.between(s.date(), ref));
    }

    /**
     * Sesuaikan jadwal ke kuantitas baris yang baru (SO Draft diedit): selisih positif ditambahkan ke jadwal terakhir,
     * selisih negatif dikurangi dari jadwal paling akhir (jadwal yang habis dibuang).
     */
    static List<Plan> fitTo(List<Plan> plans, BigDecimal quantity) {
        List<Plan> ordered = new ArrayList<>(plans);
        ordered.sort(PLAN_ORDER);
        if (ordered.isEmpty()) {
            return ordered;
        }
        BigDecimal total = ordered.stream().map(Plan::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal diff = quantity.subtract(total);
        if (diff.abs().compareTo(EPS) <= 0) {
            return ordered;
        }
        if (diff.signum() > 0) {
            Plan last = ordered.get(ordered.size() - 1);
            ordered.set(ordered.size() - 1, new Plan(last.id(), last.date(), Money.round(last.quantity().add(diff), 3), last.notes()));
            return ordered;
        }
        BigDecimal cut = diff.negate();
        for (int i = ordered.size() - 1; i >= 0 && cut.signum() > 0; i--) {
            Plan p = ordered.get(i);
            if (p.quantity().compareTo(cut.add(EPS)) <= 0) {
                cut = cut.subtract(p.quantity());
                ordered.remove(i);
            } else {
                ordered.set(i, new Plan(p.id(), p.date(), Money.round(p.quantity().subtract(cut), 3), p.notes()));
                cut = BigDecimal.ZERO;
            }
        }
        return ordered;
    }
}
