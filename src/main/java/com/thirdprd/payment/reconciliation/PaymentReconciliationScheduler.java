package com.thirdprd.payment.reconciliation;

import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.service.PaymentService;
import com.thirdprd.payment.provider.PaymentProvider;
import com.thirdprd.payment.provider.dto.ProviderStatusResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class PaymentReconciliationScheduler {

    private static final Logger log = LoggerFactory.getLogger(PaymentReconciliationScheduler.class);
    private static final List<PaymentStatus> TARGET_STATUSES = List.of(
            PaymentStatus.PROCESSING, PaymentStatus.PENDING, PaymentStatus.UNKNOWN
    );

    private final PaymentService paymentService;
    private final PaymentProvider defaultPaymentProvider;
    private final java.util.Map<String, PaymentProvider> providerMap = new java.util.concurrent.ConcurrentHashMap<>();
    private final long timeoutMinutes;

    @Value("${payment.reconciliation.max-attempts:5}")
    private int maxAttempts = 5;

    @Value("${payment.reconciliation.stale-fail-minutes:15}")
    private long staleFailMinutes = 15;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thirdprd.payment.idempotency.service.IdempotencyLockService lockService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thirdprd.payment.payment.repository.PaymentRepository paymentRepository;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TransactionTemplate transactionTemplate;

    public PaymentReconciliationScheduler(
            PaymentService paymentService,
            PaymentProvider paymentProvider,
            List<PaymentProvider> providerList,
            @Value("${payment.reconciliation.timeout-minutes:2}") long timeoutMinutes) {
        this.paymentService = paymentService;
        this.defaultPaymentProvider = paymentProvider;
        this.timeoutMinutes = timeoutMinutes;

        if (providerList != null) {
            for (PaymentProvider p : providerList) {
                this.providerMap.put(p.getProviderName().toUpperCase(), p);
            }
        }
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public void setStaleFailMinutes(long staleFailMinutes) {
        this.staleFailMinutes = staleFailMinutes;
    }

    @Scheduled(fixedDelayString = "${payment.reconciliation.interval-ms:30000}")
    public void reconcileStuckPayments() {
        reconcileNow();
    }

    /**
     * Phase 1 (short TX): claims eligible stuck payment IDs with a 60s lease and releases DB locks immediately.
     * Phase 2 (no TX): queries external PSP status APIs per payment and writes updates in short transactions.
     */
    public Map<String, Object> reconcileNow() {
        String batchCorrelationId = "recon_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        Instant cutoffTime = Instant.now().minus(timeoutMinutes, ChronoUnit.MINUTES);

        List<UUID> claimedIds = claimStuckPaymentIds(cutoffTime);
        if (claimedIds.isEmpty()) {
            return Map.of("checked", 0, "updated", 0, "mismatches", 0);
        }

        MDC.put("correlationId", batchCorrelationId);
        try {
            log.info("[RECONCILIATION] Claimed {} stuck payments older than {}m for out-of-tx reconciliation",
                    claimedIds.size(), timeoutMinutes);

            int updatedCount = 0;
            int mismatchCount = 0;

            for (UUID paymentId : claimedIds) {
                boolean updated = reconcileSinglePayment(paymentId);
                if (updated) {
                    updatedCount++;
                    mismatchCount++;
                }
            }
            return Map.of("checked", claimedIds.size(), "updated", updatedCount, "mismatches", mismatchCount);
        } finally {
            MDC.remove("correlationId");
        }
    }

    private List<UUID> claimStuckPaymentIds(Instant cutoffTime) {
        Instant now = Instant.now();
        if (transactionTemplate != null && paymentRepository != null) {
            List<UUID> ids = transactionTemplate.execute(status -> {
                List<Payment> batch = paymentService.findEligibleStuckPaymentsForUpdate(TARGET_STATUSES, cutoffTime, maxAttempts, now);
                Instant leaseUntil = now.plusSeconds(60);
                List<UUID> claimed = new ArrayList<>(batch.size());
                for (Payment payment : batch) {
                    payment.setNextRetryAt(leaseUntil);
                    paymentRepository.save(payment);
                    claimed.add(payment.getId());
                }
                return claimed;
            });
            return ids != null ? ids : List.of();
        }

        return paymentService.findStuckPaymentsForUpdate(TARGET_STATUSES, cutoffTime).stream()
                .filter(p -> p.getReconciliationAttempts() < maxAttempts)
                .map(Payment::getId)
                .toList();
    }

    public boolean reconcileSinglePayment(UUID paymentId) {
        String lockKey = "reconciliation:lock:" + paymentId;
        String lockToken = (lockService != null) ? lockService.acquireLockWithToken(lockKey, 15) : "LOCAL_TOKEN";

        if (lockToken == null) {
            log.info("[RECONCILIATION] Payment {} lock already held by another reconciliation worker, skipping.", paymentId);
            return false;
        }

        String previousCorrelation = MDC.get("correlationId");
        if (previousCorrelation == null) {
            MDC.put("correlationId", "recon_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
        }
        MDC.put("paymentId", String.valueOf(paymentId));

        try {
            Payment payment = (paymentRepository != null)
                    ? paymentRepository.findById(paymentId).orElse(null)
                    : null;
            if (payment == null) {
                return false;
            }

            if (payment.getStatus() == PaymentStatus.SUCCESS || payment.getStatus() == PaymentStatus.FAILED) {
                log.info("[RECONCILIATION] Payment {} already transitioned to terminal status {}, skipping.", paymentId, payment.getStatus());
                return false;
            }

            if (payment.getReconciliationAttempts() >= maxAttempts) {
                log.warn("[RECONCILIATION_EXHAUSTED] Payment {} reached max attempts ({}); awaiting manual intervention.",
                        paymentId, maxAttempts);
                return false;
            }

            String lookupRef = resolveProviderReference(payment);
            if (lookupRef == null) {
                Instant staleThreshold = Instant.now().minus(staleFailMinutes, ChronoUnit.MINUTES);
                boolean isStaleExpired = payment.getUpdatedAt() != null && payment.getUpdatedAt().isBefore(staleThreshold);
                if (isStaleExpired || payment.getReconciliationAttempts() + 1 >= maxAttempts) {
                    log.warn("[RECONCILIATION] Payment {} has no providerPaymentId or razorpayOrderId past stale threshold; marking FAILED.",
                            paymentId);
                    paymentService.processProviderStatusUpdate(
                            paymentId.toString(),
                            PaymentStatus.FAILED,
                            "RECONCILIATION_STALE_NO_PROVIDER_REF",
                            "Payment remained stuck without provider reference past reconciliation threshold",
                            "Reconciled stale payment without provider reference"
                    );
                    return true;
                }
                log.warn("[RECONCILIATION] Payment {} has no provider reference yet; scheduling bounded retry.", paymentId);
                recordRetryAttemptInTx(paymentId);
                return false;
            }

            String pCode = payment.getProvider() != null ? payment.getProvider().toUpperCase() : "";
            PaymentProvider activeProvider = providerMap.getOrDefault(pCode, defaultPaymentProvider);
            MDC.put("providerId", pCode);

            log.info("[RECONCILIATION] Querying provider={} ref={} (attempt={}/{})",
                    pCode, lookupRef, payment.getReconciliationAttempts() + 1, maxAttempts);

            // External PSP inquiry runs strictly OUTSIDE any open DB transaction
            ProviderStatusResponse providerStatus = activeProvider.getStatus(lookupRef);
            if (providerStatus != null && providerStatus.getStatus() != null) {
                PaymentStatus resolvedStatus = providerStatus.getStatus();

                if (resolvedStatus != payment.getStatus() && resolvedStatus != PaymentStatus.UNKNOWN) {
                    paymentService.processProviderStatusUpdate(
                            lookupRef,
                            resolvedStatus,
                            providerStatus.getErrorCode(),
                            providerStatus.getErrorDescription(),
                            "Reconciled via background scheduler job"
                    );
                    clearRetryMetadataInTx(paymentId);
                    log.info("[RECONCILIATION] Resolved payment {} from {} to {}",
                            paymentId, payment.getStatus(), resolvedStatus);
                    return true;
                }
                log.info("[RECONCILIATION] Payment {} provider status remains {}", paymentId, resolvedStatus);
            }
            recordRetryAttemptInTx(paymentId);
        } catch (Exception e) {
            log.error("[RECONCILIATION] Failed to reconcile payment ID {}: {}", paymentId, e.getMessage(), e);
            recordRetryAttemptInTx(paymentId);
        } finally {
            MDC.remove("paymentId");
            MDC.remove("providerId");
            if (previousCorrelation == null) {
                MDC.remove("correlationId");
            }
            if (lockToken != null && lockService != null) {
                lockService.releaseLockWithToken(lockKey, lockToken);
            }
        }
        return false;
    }

    private String resolveProviderReference(Payment payment) {
        if (payment.getProviderPaymentId() != null && !payment.getProviderPaymentId().isBlank()) {
            return payment.getProviderPaymentId();
        }
        if (payment.getRazorpayOrderId() != null && !payment.getRazorpayOrderId().isBlank()) {
            return payment.getRazorpayOrderId();
        }
        return null;
    }

    private void recordRetryAttemptInTx(UUID paymentId) {
        if (paymentRepository == null) {
            return;
        }
        Runnable updater = () -> paymentRepository.findById(paymentId).ifPresent(p -> {
            int nextCount = p.getReconciliationAttempts() + 1;
            p.setReconciliationAttempts(nextCount);
            if (nextCount >= maxAttempts) {
                p.setNextRetryAt(null);
                log.warn("[RECONCILIATION_EXHAUSTED] Payment {} hit max reconciliation attempts ({})", paymentId, maxAttempts);
            } else {
                long backoffSeconds = Math.min(900L, 30L * (1L << Math.min(nextCount - 1, 5)));
                p.setNextRetryAt(Instant.now().plusSeconds(backoffSeconds));
            }
            paymentRepository.save(p);
        });
        if (transactionTemplate != null) {
            transactionTemplate.executeWithoutResult(status -> updater.run());
        } else {
            updater.run();
        }
    }

    private void clearRetryMetadataInTx(UUID paymentId) {
        if (paymentRepository == null) {
            return;
        }
        Runnable updater = () -> paymentRepository.findById(paymentId).ifPresent(p -> {
            p.setNextRetryAt(null);
            paymentRepository.save(p);
        });
        if (transactionTemplate != null) {
            transactionTemplate.executeWithoutResult(status -> updater.run());
        } else {
            updater.run();
        }
    }
}
