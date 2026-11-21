package id.neravoxa.erp.deliveryplan;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.security.ErpAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Jadwal kirim Sales Order. {@code /api/erp/delivery-schedule/**} (baca) terbuka untuk izin lihat Sales Order atau Surat
 * Jalan; {@code /api/erp/sales-orders/{id}/schedule} mengikuti modul Sales Order (ubah butuh izin edit) — ErpRouteGuard.
 */
@RestController
@RequestMapping("/api/erp")
@RequiredArgsConstructor
@Tag(name = "ERP - Jadwal Kirim", description = "Jadwal kirim baris Sales Order, rencana kirim, dan ketepatan kirim")
public class ErpDeliveryScheduleController {

    private final ErpAccess access;
    private final ErpDeliveryScheduleService schedules;
    private final ErpDeliveryPlanService plans;

    @GetMapping("/delivery-schedule")
    @Operation(summary = "Rencana kirim terbuka lintas Sales Order: status per hari ini dan kekurangan stok")
    public Map<String, Object> plan(@RequestParam Map<String, String> query) {
        return plans.plan(query);
    }

    @GetMapping("/delivery-schedule/performance")
    @Operation(summary = "Ketepatan kirim per periode tanggal rencana: total, per pelanggan, per bulan, jadwal terlambat")
    public Map<String, Object> performance(@RequestParam Map<String, String> query) {
        return plans.performance(query);
    }

    @GetMapping("/sales-orders/{id}/schedule")
    @Operation(summary = "Jadwal kirim per baris barang Sales Order dengan alokasi terkirim dan riwayat perubahan")
    public Map<String, Object> schedule(@PathVariable String id) {
        return schedules.get(id);
    }

    @PutMapping("/sales-orders/{id}/schedule")
    @Operation(summary = "Ubah jadwal kirim baris Sales Order (alasan wajib setelah submit)")
    public Map<String, Object> replan(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return schedules.replan(id, body, access.userId());
    }
}
