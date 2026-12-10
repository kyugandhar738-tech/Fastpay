package com.thirdprd.payment.refund.service;

import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.common.exception.ResourceNotFoundException;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.provider.PaymentProvider;
import com.thirdprd.payment.provider.dto.ProviderRefundResponse;
import com.thirdprd.payment.provider.dto.RefundRequest;
import com.thirdprd.payment.refund.dto.CreateRefundRequest;
import com.thirdprd.payment.refund.dto.RefundResponse;
import com.thirdprd.payment.refund.entity.Refund;
import com.thirdprd.payment.refund.entity.RefundAttempt;
import com.thirdprd.payment.refund.repository.RefundRepository;
import com.thirdprd.payment.statemachine.PaymentStateMachine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);

    private final PaymentRepository paymentRepository;
    private final RefundRepository refundRepository;
    private final PaymentProvider paymentProvider;
    private final PaymentStateMachine stateMachine;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thirdprd.payment.refund.repository.RefundAttemptRepository attemptRepository;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thirdprd.payment.idempotency.service.IdempotencyLockService lockService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private List<PaymentProvider> allProviders;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thirdprd.payment.ledger.service.LedgerService ledgerService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TransactionTemplate transactionTemplate;

    public RefundService(PaymentRepository paymentRepository,
            RefundRepository refundRepository,
            PaymentProvider paymentProvider,
            PaymentStateMachine stateMachine) {
        this.paymentRepository = paymentRepository;
        this.refundRepository = refundRepository;
        this.paymentProvider = paymentProvider;
        this.stateMachine = stateMachine;
    }

    private static final class RefundInitResult {
        final Refund refund;
        final RefundAttempt attempt;
        final Payment payment;
        final long currentRefundedTotal;
        final boolean alreadyExists;

        RefundInitResult(Refund refund, RefundAttempt attempt, Payment payment, long currentRefundedTotal,
                boolean alreadyExists) {
            this.refund = refund;
            this.attempt = attempt;
            this.payment = payment;
            this.currentRefundedTotal = currentRefundedTotal;
            this.alreadyExists = alreadyExists;
        }
    }

    public RefundResponse createRefund(UUID merchantId, UUID paymentId, String idempotencyKey,
            CreateRefundRequest request) {
        // Validation: amount must be > 0
        if (request.getAmount() == null || request.getAmount() <= 0) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Refund amount must be greater than 0");
        }

        // Fast idempotency check before locking
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<Refund> existing = refundRepository.findByMerchantIdAndIdempotencyKey(merchantId, idempotencyKey);
            if (existing.isPresent()) {
                log.info("Returning cached refund response for idempotencyKey: {}", idempotencyKey);
                return mapToResponse(existing.get());
            }
        }

        // Serialize concurrent refund requests on the same payment (regardless of
        // idempotency key)
        String lockKey = "refund:lock:" + paymentId;
        String lockToken = (lockService != null) ? lockService.acquireLockWithToken(lockKey, 30) : null;
        if (lockToken == null && lockService != null) {
            for (int i = 0; i < 30; i++) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                    Optional<Refund> existing = refundRepository.findByMerchantIdAndIdempotencyKey(merchantId,
                            idempotencyKey);
                    if (existing.isPresent()) {
                        return mapToResponse(existing.get());
                    }
                }
            }
            lockToken = lockService.acquireLockWithToken(lockKey, 30);
            if (lockToken == null) {
                throw new BusinessException(ErrorCode.BAD_REQUEST,
                        "Concurrent refund already in progress for payment: " + paymentId);
            }
        }

        try {
            // Transaction Phase 1: Lock Payment FOR UPDATE, validate refundable balance,
            // persist REFUND_PENDING
            RefundInitResult initResult = executeInTx(
                    () -> initializeRefundInTx(merchantId, paymentId, idempotencyKey, request));
            if (initResult.alreadyExists) {
                return mapToResponse(initResult.refund);
            }

            Refund refund = initResult.refund;
            Payment payment = initResult.payment;
            RefundAttempt attempt = initResult.attempt;

            String refForRefund = (payment.getProviderPaymentId() != null && !payment.getProviderPaymentId().isBlank())
                    ? payment.getProviderPaymentId()
                    : payment.getRazorpayOrderId();

            // External PSP Network Phase: No database transaction or HikariCP connection
            // held open
            RefundRequest providerRequest = RefundRequest.builder()
                    .refundId(refund.getId())
                    .providerPaymentId(refForRefund)
                    .amount(request.getAmount())
                    .reason(request.getReason())
                    .build();

            long startMs = System.currentTimeMillis();
            ProviderRefundResponse providerResponse;
            boolean isTimeout = false;
            try {
                PaymentProvider targetProvider = resolveTargetProvider(payment.getProvider());
                providerResponse = targetProvider.refund(providerRequest);
                if (providerResponse != null && !providerResponse.isSuccess()
                        && !"PENDING".equalsIgnoreCase(providerResponse.getErrorCode())
                        && !"REFUND_PENDING".equalsIgnoreCase(providerResponse.getErrorCode())
                        && providerResponse
                                .getErrorCategory() == com.thirdprd.payment.provider.dto.ProviderErrorCategory.RETRYABLE_TIMEOUT) {
                    isTimeout = true;
                }
            } catch (Exception e) {
                log.error("Provider refund call failed for paymentId {}: {}", paymentId, e.getMessage(), e);
                isTimeout = com.thirdprd.payment.provider.ProviderErrorNormalizer.normalizeException(
                        e) == com.thirdprd.payment.provider.dto.ProviderErrorCategory.RETRYABLE_TIMEOUT
                        || (e.getMessage() != null && e.getMessage().toUpperCase().contains("TIMEOUT"));
                providerResponse = ProviderRefundResponse.builder()
                        .success(false)
                        .errorCode(isTimeout ? "REFUND_TIMEOUT" : "PROVIDER_REFUND_ERROR")
                        .errorDescription(e.getMessage())
                        .build();
            }

            int latency = (int) (System.currentTimeMillis() - startMs);
            final ProviderRefundResponse finalProviderResponse = providerResponse;
            final boolean finalIsTimeout = isTimeout;

            // Transaction Phase 2: Persist attempt outcome, refund status, atomic ledger
            // debit, and Payment transition
            Refund finalizedRefund = executeInTx(() -> finalizeRefundInTx(
                    merchantId, paymentId, refund, attempt, initResult.currentRefundedTotal,
                    request.getAmount(), finalProviderResponse, finalIsTimeout, latency));

            return mapToResponse(finalizedRefund);
        } finally {
            if (lockToken != null && lockService != null) {
                lockService.releaseLockWithToken(lockKey, lockToken);
            }
        }
    }

    private RefundInitResult initializeRefundInTx(UUID merchantId, UUID paymentId, String idempotencyKey,
            CreateRefundRequest request) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<Refund> existing = refundRepository.findByMerchantIdAndIdempotencyKey(merchantId, idempotencyKey);
            if (existing.isPresent()) {
                return new RefundInitResult(existing.get(), null, null, 0L, true);
            }
        }

        // Acquire database row-level pessimistic lock on Payment
        Payment payment = paymentRepository.findByIdAndMerchantIdForUpdate(paymentId, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", paymentId));

        if ((payment.getProviderPaymentId() == null || payment.getProviderPaymentId().isBlank())
                && (payment.getRazorpayOrderId() == null || payment.getRazorpayOrderId().isBlank())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Payment has no provider reference for refund");
        }

        if (payment.getStatus() != PaymentStatus.SUCCESS
                && payment.getStatus() != PaymentStatus.PARTIALLY_REFUNDED
                && payment.getStatus() != PaymentStatus.REFUND_FAILED) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "Payment cannot be refunded in current status: " + payment.getStatus());
        }

        // Running-total check (includes pending and UNKNOWN refunds so
        // concurrent/timed-out refunds cannot over-refund)
        Long currentRefundedTotal = refundRepository.sumSuccessfulRefundAmountByPaymentId(paymentId);
        if (currentRefundedTotal == null)
            currentRefundedTotal = 0L;

        long remainingBalance = payment.getAmount() - currentRefundedTotal;
        if (request.getAmount() > remainingBalance) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    String.format("Refund amount (%d paise) exceeds remaining refundable balance (%d paise)",
                            request.getAmount(), remainingBalance));
        }

        // Save initial Refund record in REFUND_PENDING state
        Refund refund = Refund.builder()
                .paymentId(paymentId)
                .merchantId(merchantId)
                .amount(request.getAmount())
                .currency(payment.getCurrency())
                .status(PaymentStatus.REFUND_PENDING)
                .idempotencyKey(idempotencyKey)
                .reason(request.getReason())
                .build();

        try {
            refund = refundRepository.save(refund);
        } catch (DataIntegrityViolationException e) {
            if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                Optional<Refund> existing = refundRepository.findByMerchantIdAndIdempotencyKey(merchantId,
                        idempotencyKey);
                if (existing.isPresent()) {
                    return new RefundInitResult(existing.get(), null, null, 0L, true);
                }
            }
            throw e;
        }

        // Transition Payment -> REFUND_PENDING
        stateMachine.validateTransition(payment.getStatus(), PaymentStatus.REFUND_PENDING);
        payment.setStatus(PaymentStatus.REFUND_PENDING);
        payment.setUpdatedAt(Instant.now());
        paymentRepository.save(payment);

        // Record Refund Attempt
        String attemptId = "ref_att_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        RefundAttempt attempt = RefundAttempt.builder()
                .attemptId(attemptId)
                .refundId(refund.getId())
                .provider(payment.getProvider())
                .status("INITIATED")
                .amount(request.getAmount())
                .startedAt(Instant.now())
                .build();
        if (attemptRepository != null) {
            attempt = attemptRepository.save(attempt);
        }

        return new RefundInitResult(refund, attempt, payment, currentRefundedTotal, false);
    }

    private Refund finalizeRefundInTx(UUID merchantId, UUID paymentId, Refund refund, RefundAttempt attempt,
            long currentRefundedTotal, long requestedAmount,
            ProviderRefundResponse providerResponse, boolean isTimeout, int latency) {
        if (attempt != null && attemptRepository != null) {
            attempt.setLatencyMs(latency);
            attempt.setCompletedAt(Instant.now());
            attempt.setStatus(providerResponse.isSuccess() ? "SUCCESS" : isTimeout ? "TIMEOUT" : "FAILED");
            attempt.setErrorCode(providerResponse.getErrorCode());
            attempt.setErrorDescription(providerResponse.getErrorDescription());
            attempt.setProviderReference(providerResponse.getProviderRefundId());
            attemptRepository.save(attempt);
        }

        Payment payment = paymentRepository.findByIdAndMerchantIdForUpdate(paymentId, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", paymentId));

        PaymentStatus refundTargetStatus;
        if (providerResponse.isSuccess()) {
            refundTargetStatus = (currentRefundedTotal + requestedAmount >= payment.getAmount())
                    ? PaymentStatus.REFUNDED
                    : PaymentStatus.PARTIALLY_REFUNDED;
            refund.setStatus(PaymentStatus.SUCCESS);
            refund.setProviderRefundId(providerResponse.getProviderRefundId());
        } else if (isTimeout || "FORCE_TIMEOUT".equalsIgnoreCase(providerResponse.getErrorCode())) {
            refundTargetStatus = PaymentStatus.REFUND_PENDING;
            refund.setStatus(PaymentStatus.UNKNOWN);
            refund.setErrorCode("REFUND_UNKNOWN");
            refund.setErrorDescription("Refund submitted to gateway, timed out awaiting confirmation");
        } else if ("PENDING".equalsIgnoreCase(providerResponse.getErrorCode())
                || "REFUND_PENDING".equalsIgnoreCase(providerResponse.getErrorCode())) {
            refundTargetStatus = PaymentStatus.REFUND_PENDING;
            refund.setStatus(PaymentStatus.REFUND_PENDING);
            refund.setErrorCode("REFUND_PENDING");
            refund.setErrorDescription("Refund submitted to gateway, awaiting processing confirmation");
        } else {
            refundTargetStatus = PaymentStatus.REFUND_FAILED;
            refund.setStatus(PaymentStatus.REFUND_FAILED);
            refund.setErrorCode(
                    providerResponse.getErrorCode() != null ? providerResponse.getErrorCode() : "REFUND_FAILED");
            refund.setErrorDescription(providerResponse.getErrorDescription() != null
                    ? providerResponse.getErrorDescription()
                    : "Refund declined by gateway provider");
        }

        refund.setUpdatedAt(Instant.now());
        refund = refundRepository.save(refund);

        // Atomic ledger posting: do NOT swallow failures inside Tx 2
        if (refund.getStatus() == PaymentStatus.SUCCESS && ledgerService != null) {
            ledgerService.recordRefund(refund);
        }

        PaymentStatus oldPaymentStatus = payment.getStatus();
        if (refundTargetStatus != oldPaymentStatus) {
            stateMachine.validateTransition(oldPaymentStatus, refundTargetStatus);
            payment.setStatus(refundTargetStatus);
            payment.setUpdatedAt(Instant.now());
            paymentRepository.save(payment);
            log.info("PaymentId {} status transitioned from {} to {}", paymentId, oldPaymentStatus, refundTargetStatus);
        }

        return refund;
    }

    private PaymentProvider resolveTargetProvider(String paymentProviderName) {
        if (paymentProviderName != null && allProviders != null) {
            for (PaymentProvider p : allProviders) {
                String pName = p.getProviderName();
                if (paymentProviderName.equalsIgnoreCase(pName)
                        || paymentProviderName.replace("-", "_").equalsIgnoreCase(pName.replace("-", "_"))) {
                    return p;
                }
            }
        }
        return paymentProvider;
    }

    /**
     * Updates an async REFUND_PENDING or UNKNOWN refund via provider webhook
     * confirmation.
     */
    @Transactional
    public Optional<RefundResponse> processRefundStatusUpdate(String refundLookupRef, PaymentStatus targetStatus,
            String errorCode, String errorDescription) {
        if (refundLookupRef == null || refundLookupRef.isBlank() || targetStatus == null) {
            return Optional.empty();
        }
        Optional<Refund> opt = refundRepository.findByProviderRefundId(refundLookupRef);
        if (opt.isEmpty()) {
            try {
                opt = refundRepository.findById(UUID.fromString(refundLookupRef));
            } catch (Exception ignored) {
            }
        }
        if (opt.isEmpty()) {
            return Optional.empty();
        }
        Refund refund = opt.get();
        if (refund.getStatus() == PaymentStatus.SUCCESS || refund.getStatus() == PaymentStatus.REFUND_FAILED) {
            return Optional.of(mapToResponse(refund));
        }

        final UUID resolvedPaymentId = refund.getPaymentId();
        Payment payment = paymentRepository.findByIdAndMerchantIdForUpdate(resolvedPaymentId, refund.getMerchantId())
                .orElseThrow(() -> new ResourceNotFoundException("Payment", resolvedPaymentId));

        if (targetStatus == PaymentStatus.SUCCESS) {
            refund.setStatus(PaymentStatus.SUCCESS);
            refund.setErrorCode(null);
            refund.setErrorDescription(null);
            refund.setUpdatedAt(Instant.now());
            refund = refundRepository.save(refund);

            if (ledgerService != null) {
                ledgerService.recordRefund(refund);
            }

            Long totalRefunded = refundRepository.sumSuccessfulRefundAmountByPaymentId(payment.getId());
            long total = totalRefunded != null ? totalRefunded : refund.getAmount();
            PaymentStatus nextPaymentStatus = total >= payment.getAmount()
                    ? PaymentStatus.REFUNDED
                    : PaymentStatus.PARTIALLY_REFUNDED;
            if (payment.getStatus() != nextPaymentStatus) {
                stateMachine.validateTransition(payment.getStatus(), nextPaymentStatus);
                payment.setStatus(nextPaymentStatus);
                payment.setUpdatedAt(Instant.now());
                paymentRepository.save(payment);
            }
        } else if (targetStatus == PaymentStatus.FAILED || targetStatus == PaymentStatus.REFUND_FAILED) {
            refund.setStatus(PaymentStatus.REFUND_FAILED);
            refund.setErrorCode(errorCode != null ? errorCode : "REFUND_FAILED");
            refund.setErrorDescription(errorDescription != null ? errorDescription : "Refund failed at provider");
            refund.setUpdatedAt(Instant.now());
            refund = refundRepository.save(refund);

            if (payment.getStatus() != PaymentStatus.REFUND_FAILED) {
                stateMachine.validateTransition(payment.getStatus(), PaymentStatus.REFUND_FAILED);
                payment.setStatus(PaymentStatus.REFUND_FAILED);
                payment.setUpdatedAt(Instant.now());
                paymentRepository.save(payment);
            }
        }
        return Optional.of(mapToResponse(refund));
    }

    @Transactional(readOnly = true)
    public Optional<RefundResponse> findByIdempotencyKey(UUID merchantId, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        return refundRepository.findByMerchantIdAndIdempotencyKey(merchantId, idempotencyKey)
                .map(this::mapToResponse);
    }

    private <T> T executeInTx(java.util.function.Supplier<T> action) {
        if (transactionTemplate != null) {
            return transactionTemplate.execute(status -> action.get());
        }
        return action.get();
    }

    @Transactional(readOnly = true)
    public List<RefundResponse> getRefundsForPayment(UUID merchantId, UUID paymentId) {
        Payment payment = paymentRepository.findByIdAndMerchantId(paymentId, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", paymentId));
        return refundRepository.findByPaymentId(payment.getId()).stream()
                .map(this::mapToResponse)
                .collect(Collectors.toList());
    }

    public RefundResponse mapToResponse(Refund refund) {
        return RefundResponse.builder()
                .id(refund.getId())
                .paymentId(refund.getPaymentId())
                .merchantId(refund.getMerchantId())
                .amount(refund.getAmount())
                .currency(refund.getCurrency())
                .status(refund.getStatus())
                .providerRefundId(refund.getProviderRefundId())
                .reason(refund.getReason())
                .errorCode(refund.getErrorCode())
                .errorDescription(refund.getErrorDescription())
                .createdAt(refund.getCreatedAt())
                .updatedAt(refund.getUpdatedAt())
                .build();
    }
}
