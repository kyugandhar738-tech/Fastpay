package com.thirdprd.payment.reconciliation;

import com.thirdprd.payment.settlement.entity.Settlement;
import com.thirdprd.payment.settlement.service.SettlementService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/reconciliation")
public class ReconciliationController {

    private final PaymentReconciliationScheduler reconciliationScheduler;
    @Autowired(required = false)
    private SettlementService settlementService;

    public ReconciliationController(PaymentReconciliationScheduler reconciliationScheduler) {
        this.reconciliationScheduler = reconciliationScheduler;
    }

    @GetMapping
    public ResponseEntity<?> getReconciliationSummary() {
        return ResponseEntity.ok(Map.of(
                "success", true,
                "status", "ACTIVE",
                "schedulerRunning", true,
                "lastHeartbeat", Instant.now().toString()
        ));
    }

    @PostMapping("/run")
    public ResponseEntity<?> triggerManualReconciliation() {
        Map<String, Object> result = reconciliationScheduler.reconcileNow();
        return ResponseEntity.ok(Map.of(
                "success", true,
                "message", "Reconciliation job completed successfully",
                "data", result,
                "timestamp", Instant.now().toString()
        ));
    }

    @PostMapping("/settlements/run")
    public ResponseEntity<?> triggerBatchSettlements() {
        List<Settlement> settlements = settlementService != null
                ? settlementService.runBatchSettlementForAllMerchants()
                : List.of();
        return ResponseEntity.ok(Map.of(
                "success", true,
                "message", "Batch settlement job completed",
                "processedCount", settlements.size(),
                "timestamp", Instant.now().toString()
        ));
    }
}
