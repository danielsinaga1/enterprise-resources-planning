package id.neravoxa.erp.paymentrun;

import com.fasterxml.jackson.databind.JsonNode;
import id.neravoxa.erp.core.security.ErpAccess;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Usulan pembayaran massal — {@code /api/erp/payment-runs/**}; gerbang modul Transaksi Bank/Kas (ErpRouteGuard).
 * Menyetujui / membuka kembali butuh kapabilitas {@code approval.decide}.
 */
@RestController
@RequestMapping("/api/erp/payment-runs")
@RequiredArgsConstructor
@Tag(name = "ERP - Usulan Pembayaran", description = "Pembayaran massal ke pemasok yang jatuh tempo, rekening bank pihak, file transfer bank")
public class ErpPaymentRunController {

    private final ErpAccess access;
    private final ErpPaymentRunService runs;

    @GetMapping("/party-banks/{partyId}")
    public List<Map<String, Object>> banks(@PathVariable String partyId) {
        return runs.banks(partyId);
    }

    @PutMapping("/party-banks/{partyId}")
    public List<Map<String, Object>> saveBank(@PathVariable String partyId, @RequestBody(required = false) JsonNode body) {
        return runs.saveBank(partyId, ErpPaymentRunService.BankInput.parse(body));
    }

    @DeleteMapping("/party-banks/{partyId}/{id}")
    public List<Map<String, Object>> deleteBank(@PathVariable String partyId, @PathVariable String id) {
        return runs.deleteBank(partyId, id);
    }

    @GetMapping("/candidates")
    @Operation(summary = "Pemasok dengan tagihan jatuh tempo sampai tanggal tertentu")
    public List<Map<String, Object>> candidates(@RequestParam(required = false) String dueUntil) {
        return runs.candidates(dueUntil);
    }

    @GetMapping
    public Map<String, Object> list(@RequestParam Map<String, String> query) {
        return runs.list(query);
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable String id) {
        return runs.get(id);
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> create(@RequestBody(required = false) JsonNode body) {
        return ResponseEntity.status(201).body(runs.create(ErpPaymentRunService.RunInput.parse(body), access.userId()));
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return runs.update(id, ErpPaymentRunService.RunInput.parse(body));
    }

    @PostMapping("/{id}/approve")
    public Map<String, Object> approve(@PathVariable String id) {
        access.requireCap("approval.decide");
        return runs.approve(id, access.userId(), access.isSuperAdmin());
    }

    @PostMapping("/{id}/reopen")
    public Map<String, Object> reopen(@PathVariable String id) {
        access.requireCap("approval.decide");
        return runs.reopen(id);
    }

    @PostMapping("/{id}/pay")
    public Map<String, Object> pay(@PathVariable String id) {
        return runs.pay(id, access.userId());
    }

    @PostMapping("/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable String id, @RequestBody(required = false) JsonNode body) {
        return runs.cancel(id, body == null ? null : body.path("reason").asText(null));
    }

    @GetMapping("/{id}/bank-file")
    @Operation(summary = "CSV transfer massal (kolom umum; sesuaikan dengan templat bank bila perlu)")
    public ResponseEntity<byte[]> bankFile(@PathVariable String id) {
        Map<String, Object> run = runs.get(id);
        byte[] body = ("﻿" + runs.bankFile(id)).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + run.get("runNumber") + ".csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(body);
    }
}
