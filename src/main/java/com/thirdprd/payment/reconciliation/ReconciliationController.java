package com.thirdprd.payment.reconciliation;

import com.thirdprd.payment.common.dto.ApiResponse;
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
    public ResponseEntity<ApiResponse<Map<String, Object>>> getReconciliationSummary() {
        return ResponseEntity.ok(ApiResponse.success(Map.of(
                "status", "ACTIVE",
                "schedulerRunning", true,
                "lastHeartbeat", Instant.now().toString()
        )));
    }

    @PostMapping("/run")
    public ResponseEntity<ApiResponse<Map<String, Object>>> triggerManualReconciliation() {
        Map<String, Object> result = reconciliationScheduler.reconcileNow();
        return ResponseEntity.ok(ApiResponse.success(result));
    }

    @PostMapping("/settlements/run")
    public ResponseEntity<SettlementBatchApiResponse> triggerBatchSettlements() {
        List<Settlement> settlements = settlementService != null
                ? settlementService.runBatchSettlementForAllMerchants()
                : List.of();
        return ResponseEntity.ok(new SettlementBatchApiResponse(settlements.size()));
    }

    public static class SettlementBatchApiResponse extends ApiResponse<Map<String, Object>> {
        private final int processedCount;

        public SettlementBatchApiResponse(int processedCount) {
            super(true, Map.of(
                    "message", "Batch settlement job completed",
                    "processedCount", processedCount
            ), null, Instant.now());
            this.processedCount = processedCount;
        }

        public int getProcessedCount() {
            return processedCount;
        }
    }
}
