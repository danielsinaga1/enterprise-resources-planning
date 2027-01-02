package id.neravoxa.erp.deliveryplan;

import id.neravoxa.erp.deliveryplan.ScheduleMath.Plan;
import id.neravoxa.erp.deliveryplan.ScheduleMath.Shipment;
import id.neravoxa.erp.deliveryplan.ScheduleMath.Slot;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Alokasi FIFO jadwal kirim, status per tanggal, dan penyesuaian jadwal ke kuantitas baru. */
class ScheduleMathTest {

    private static final LocalDate D = LocalDate.of(2026, 3, 10);

    private static BigDecimal q(String v) {
        return new BigDecimal(v);
    }

    private static Plan plan(int day, String qty) {
        return new Plan(null, day < 0 ? null : D.plusDays(day), q(qty), null);
    }

    @Test
    void allocates_deliveries_fifo_by_planned_date_and_records_completion() {
        List<Slot> slots = ScheduleMath.allocate(
                List.of(plan(10, "30"), plan(0, "40"), plan(-1, "30")),
                List.of(new Shipment(D.plusDays(3), "SJ-2", q("20")), new Shipment(D.plusDays(1), "SJ-1", q("25")),
                        new Shipment(D.plusDays(12), "SJ-3", q("100"))));
        // Urutan: tanggal rencana, tanpa tanggal paling akhir.
        assertEquals(D, slots.get(0).date());
        assertNull(slots.get(2).date());
        // 40 tercapai pada SJ-2 (25 + 20); 30 berikutnya lengkap oleh SJ-3; lebih kirim tidak dialokasikan.
        assertEquals(D.plusDays(3), slots.get(0).completedOn());
        assertEquals("SJ-2", slots.get(0).completedBy());
        assertEquals(D.plusDays(12), slots.get(1).completedOn());
        assertTrue(slots.get(2).complete());
        assertEquals(0, slots.get(2).delivered().compareTo(q("30")));
        assertEquals("Delivered", ScheduleMath.status(slots.get(0), D));
        assertEquals(3, ScheduleMath.daysLate(slots.get(0), D.plusDays(30)));
    }

    @Test
    void status_and_days_late_follow_today() {
        List<Slot> slots = ScheduleMath.allocate(List.of(plan(0, "10"), plan(1, "10"), plan(5, "10"), plan(9, "10"), plan(-1, "5")),
                List.of(new Shipment(D, "SJ", q("4"))));
        LocalDate today = D.plusDays(1);
        assertEquals("Overdue", ScheduleMath.status(slots.get(0), today));
        assertTrue(slots.get(0).partial());
        assertEquals(0, slots.get(0).remaining().compareTo(q("6")));
        assertEquals(1, ScheduleMath.daysLate(slots.get(0), today));
        assertEquals("DueToday", ScheduleMath.status(slots.get(1), today));
        assertFalse(slots.get(1).partial());
        assertEquals("Soon", ScheduleMath.status(slots.get(2), today));
        assertEquals("Upcoming", ScheduleMath.status(slots.get(3), today));
        assertEquals("Unscheduled", ScheduleMath.status(slots.get(4), today));
        assertEquals(0, ScheduleMath.daysLate(slots.get(4), today));
    }

    @Test
    void fit_to_extends_last_or_trims_from_the_end() {
        List<Plan> base = List.of(plan(0, "40"), plan(5, "30"), plan(9, "30"));
        List<Plan> more = ScheduleMath.fitTo(base, q("110"));
        assertEquals(0, more.get(2).quantity().compareTo(q("40")));
        List<Plan> less = ScheduleMath.fitTo(base, q("55"));
        assertEquals(2, less.size());
        assertEquals(0, less.get(0).quantity().compareTo(q("40")));
        assertEquals(0, less.get(1).quantity().compareTo(q("15")));
        assertTrue(ScheduleMath.fitTo(base, q("100")).equals(List.copyOf(base)));
        assertEquals(1, ScheduleMath.fitTo(base, q("40")).size());
    }
}
