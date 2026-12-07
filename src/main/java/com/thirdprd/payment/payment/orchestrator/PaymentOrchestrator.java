package com.thirdprd.payment.payment.orchestrator;

import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.enums.OrderStatus;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.order.entity.Order;
import com.thirdprd.payment.order.repository.OrderRepository;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.entity.PaymentAttempt;
import com.thirdprd.payment.payment.entity.PaymentEvent;
import com.thirdprd.payment.payment.event.PaymentEventPublisher;
import com.thirdprd.payment.payment.event.PaymentFailedEvent;
import com.thirdprd.payment.payment.event.PaymentSucceededEvent;
import com.thirdprd.payment.payment.repository.PaymentAttemptRepository;
import com.thirdprd.payment.payment.repository.PaymentEventRepository;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.provider.PaymentProvider;
import com.thirdprd.payment.provider.dto.PaymentRequest;
import com.thirdprd.payment.provider.dto.ProviderResponse;
import com.thirdprd.payment.provider.dto.ProviderStatusResponse;
import com.thirdprd.payment.provider.health.ProviderHealthEngine;
import com.thirdprd.payment.routing.SmartRoutingEngine;
import com.thirdprd.payment.routing.dto.RoutingResult;
import com.thirdprd.payment.statemachine.PaymentStateMachine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class PaymentOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(PaymentOrchestrator.class);

    private final SmartRoutingEngine routingEngine;
    private final ProviderHealthEngine healthEngine;
    private final PaymentRepository paymentRepository;
    private final PaymentAttemptRepository attemptRepository;
    private final PaymentEventRepository eventRepository;
    private final OrderRepository orderRepository;
    private final PaymentStateMachine stateMachine;
    private final PaymentEventPublisher eventPublisher;
    @Autowired(required = false)
    private com.thirdprd.payment.idempotency.service.IdempotencyLockService lockService;
    @Autowired(required = false)
    private com.thirdprd.payment.ledger.service.LedgerService ledgerService;
    @Autowired(required = false)
    private TransactionTemplate transactionTemplate;

    private final Map<String, PaymentProvider> providers = new ConcurrentHashMap<>();

    public PaymentOrchestrator(SmartRoutingEngine routingEngine,
                               ProviderHealthEngine healthEngine,
                               PaymentRepository paymentRepository,
                               PaymentAttemptRepository attemptRepository,
                               PaymentEventRepository eventRepository,
                               OrderRepository orderRepository,
                               PaymentStateMachine stateMachine,
                               PaymentEventPublisher eventPublisher,
                               List<PaymentProvider> providerList) {
        this.routingEngine = routingEngine;
        this.healthEngine = healthEngine;
        this.paymentRepository = paymentRepository;
        this.attemptRepository = attemptRepository;
        this.eventRepository = eventRepository;
        this.orderRepository = orderRepository;
        this.stateMachine = stateMachine;
        this.eventPublisher = eventPublisher;

        for (PaymentProvider p : providerList) {
            String key = p.getProviderName().toUpperCase();
            this.providers.put(key, p);
            if ("UPI".equals(key)) {
                this.providers.putIfAbsent("UPI_QR", p);
            }
        }
    }

    public ProviderResponse orchestratePayment(Payment payment, PaymentRequest request) {
        String lockKey = "payment:lock:" + payment.getId();
        String lockToken = null;

        String correlationId = "corr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String requestId = "req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);

        MDC.put("correlationId", correlationId);
        MDC.put("requestId", requestId);
        MDC.put("paymentId", String.valueOf(payment.getId()));
        MDC.put("merchantId", String.valueOf(payment.getMerchantId()));

        try {
            if (lockService != null) {
                lockToken = lockService.acquireLockWithToken(lockKey, 15);
                if (lockToken == null) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST, "Concurrent processing lock in effect for payment: " + payment.getId());
                }
            }

            // Step 1: Routing Decision
            RoutingResult routing = routingEngine.routePayment(
                    payment.getId(), payment.getMerchantId(), payment.getMethod(), payment.getAmount(), payment.getCurrency());

            String primaryProviderCode = routing.getSelectedProvider();
            List<String> fallbackCodes = routing.getFallbackProviders();

            MDC.put("routingDecisionId", routing.getDecisionId());
            MDC.put("providerId", primaryProviderCode);

            log.info("[ORCHESTRATOR] Payment {} routed to Primary: {}, Fallbacks: {} (decisionId={})",
                    payment.getId(), primaryProviderCode, fallbackCodes, routing.getDecisionId());

            // Step 2: Attempt with Primary Provider
            int attemptNum = 1;
            ProviderResponse response = executeAttempt(payment, request, primaryProviderCode, attemptNum, false);

            if (response != null && response.isSuccess()) {
                applyProviderSuccessOrPending(payment, response);
                return response;
            }

            // Step 3: Handle Failure / Timeout with Safe Failover
            boolean isTimeoutOrUnknown = (response != null && response.getStatus() == PaymentStatus.UNKNOWN);
            boolean safeToFailover = false;

            if (isTimeoutOrUnknown) {
                log.warn("[ORCHESTRATOR] Payment {} timed out / UNKNOWN on {}. Inquiring upstream status before deciding failover...",
                        payment.getId(), primaryProviderCode);
                executeInTxVoid(() -> transitionPaymentById(payment, PaymentStatus.UNKNOWN, "Upstream timeout on " + primaryProviderCode));

                PaymentProvider primaryPsp = providers.get(primaryProviderCode.toUpperCase());
                if (primaryPsp != null) {
                    String queryRef = (response != null && response.getProviderPaymentId() != null)
                            ? response.getProviderPaymentId()
                            : payment.getId().toString();

                    ProviderStatusResponse statusCheck = null;
                    try {
                        statusCheck = primaryPsp.getStatus(queryRef);
                    } catch (Exception inquiryEx) {
                        log.error("[ORCHESTRATOR] Failed to query status from {} for payment {}: {}",
                                primaryProviderCode, payment.getId(), inquiryEx.getMessage());
                        safeToFailover = false;
                    }

                    if (statusCheck != null && statusCheck.getStatus() == PaymentStatus.SUCCESS) {
                        log.info("[ORCHESTRATOR] Inquiry confirmed payment {} was SUCCESS on {}. Halting failover.",
                                payment.getId(), primaryProviderCode);
                        response.setSuccess(true);
                        response.setStatus(PaymentStatus.SUCCESS);
                        if (response.getProviderPaymentId() == null && statusCheck.getProviderPaymentId() != null) {
                            response.setProviderPaymentId(statusCheck.getProviderPaymentId());
                        }
                        handleSuccess(payment, response);
                        return response;
                    } else if (statusCheck != null && statusCheck.getStatus() == PaymentStatus.FAILED) {
                        log.info("[ORCHESTRATOR] Inquiry confirmed payment {} was FAILED on {}. Controlled failover authorized.",
                                payment.getId(), primaryProviderCode);
                        safeToFailover = true;
                    } else if (statusCheck != null) {
                        log.warn("[ORCHESTRATOR] Inquiry status for payment {} on {} is indeterminate ({}). Halting to prevent double charge.",
                                payment.getId(), primaryProviderCode, statusCheck.getStatus());
                        safeToFailover = false;
                    }
                }

                if (!safeToFailover) {
                    // NEVER blindly retry an UNKNOWN payment
                    log.warn("[ORCHESTRATOR] Safe failover denied for payment {}: upstream status remains UNKNOWN. Leaving in UNKNOWN state.",
                            payment.getId());
                    handleFinalFailure(payment, response);
                    return response;
                }
            } else {
                // Regular failure (e.g. 5xx or provider decline where transaction definitely did not capture funds)
                safeToFailover = true;
            }

            // Step 4: Controlled failover to fallback providers
            if (safeToFailover && fallbackCodes != null) {
                for (String fallbackCode : fallbackCodes) {
                    attemptNum++;
                    MDC.put("providerId", fallbackCode);
                    log.info("[ORCHESTRATOR] Triggering SAFE FAILOVER for payment {} -> Attempt #{} on {}",
                            payment.getId(), attemptNum, fallbackCode);

                    if (payment.getStatus() == PaymentStatus.UNKNOWN) {
                        executeInTxVoid(() -> transitionPaymentById(payment, PaymentStatus.PROCESSING, "Controlled failover to " + fallbackCode));
                    }

                    ProviderResponse fallbackResp = executeAttempt(payment, request, fallbackCode, attemptNum, true);
                    if (fallbackResp != null && fallbackResp.isSuccess()) {
                        applyProviderSuccessOrPending(payment, fallbackResp);
                        return fallbackResp;
                    }
                }
            }

            // All attempts exhausted
            handleFinalFailure(payment, response);
            return response != null ? response : ProviderResponse.builder()
                    .success(false)
                    .providerName(primaryProviderCode)
                    .status(PaymentStatus.FAILED)
                    .errorCode("ALL_PROVIDERS_FAILED")
                    .errorDescription("Payment failed across primary and failover providers")
                    .build();

        } finally {
            if (lockToken != null && lockService != null) {
                try {
                    lockService.releaseLockWithToken(lockKey, lockToken);
                } catch (Exception ignored) {
                }
            }
            MDC.clear();
        }
    }

    private ProviderResponse executeAttempt(Payment payment, PaymentRequest request,
                                            String providerCode, int attemptNum, boolean isFailover) {
        PaymentProvider provider = providers.get(providerCode.toUpperCase());
        if (provider == null) {
            log.error("[ORCHESTRATOR] Provider {} not found in active providers registry", providerCode);
            return null;
        }

        String attemptId = "att_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        Instant startTime = Instant.now();

        PaymentAttempt attempt = executeInTx(() -> attemptRepository.save(PaymentAttempt.builder()
                .attemptId(attemptId)
                .paymentId(payment.getId())
                .method(payment.getMethod() != null ? payment.getMethod() : "CARD")
                .provider(providerCode)
                .status("INITIATED")
                .amount(payment.getAmount())
                .attemptNumber(attemptNum)
                .isSafeFailover(isFailover)
                .startedAt(startTime)
                .build()));

        long startMs = System.currentTimeMillis();
        ProviderResponse response = null;
        boolean timeout = false;

        PaymentRequest attemptRequest = buildAttemptRequest(request, payment.getId(), attemptNum);

        try {
            response = provider.createPayment(attemptRequest);
            int latency = (int) (System.currentTimeMillis() - startMs);

            attempt.setLatencyMs(latency);
            attempt.setCompletedAt(Instant.now());
            attempt.setProviderReference(response.getProviderPaymentId());

            if (response.isSuccess()) {
                attempt.setStatus("SUCCESS");
                healthEngine.recordOutcome(providerCode, latency, true, false);
            } else if (response.getStatus() == PaymentStatus.UNKNOWN) {
                attempt.setStatus("UNKNOWN");
                attempt.setFailureCode(response.getErrorCode());
                attempt.setFailureReason(response.getErrorDescription());
                healthEngine.recordOutcome(providerCode, latency, false, true);
            } else {
                attempt.setStatus("FAILED");
                attempt.setFailureCode(response.getErrorCode());
                attempt.setFailureReason(response.getErrorDescription());
                healthEngine.recordOutcome(providerCode, latency, false, false);
            }
        } catch (Exception e) {
            int latency = (int) (System.currentTimeMillis() - startMs);
            timeout = e.getMessage() != null && e.getMessage().contains("TIMEOUT");

            attempt.setLatencyMs(latency);
            attempt.setCompletedAt(Instant.now());
            attempt.setStatus(timeout ? "TIMEOUT" : "FAILED");
            attempt.setFailureCode(timeout ? "GATEWAY_TIMEOUT" : "EXCEPTION");
            attempt.setFailureReason(e.getMessage());

            healthEngine.recordOutcome(providerCode, latency, false, timeout);

            response = ProviderResponse.builder()
                    .success(false)
                    .providerName(providerCode)
                    .status(timeout ? PaymentStatus.UNKNOWN : PaymentStatus.FAILED)
                    .errorCode(timeout ? "GATEWAY_TIMEOUT" : "PROVIDER_CALL_EXCEPTION")
                    .errorDescription(e.getMessage())
                    .build();
        }

        final PaymentAttempt finalizedAttempt = attempt;
        executeInTxVoid(() -> attemptRepository.save(finalizedAttempt));
        return response;
    }

    private PaymentRequest buildAttemptRequest(PaymentRequest source, UUID paymentId, int attemptNum) {
        if (source == null) {
            return null;
        }
        return PaymentRequest.builder()
                .paymentId(source.getPaymentId())
                .orderId(source.getOrderId())
                .merchantId(source.getMerchantId())
                .amount(source.getAmount())
                .currency(source.getCurrency())
                .method(source.getMethod())
                .vpa(source.getVpa())
                .upiFlow(source.getUpiFlow())
                .providerIdempotencyKey(paymentId + "_att_" + attemptNum)
                .notes(source.getNotes())
                .build();
    }

    private void applyProviderSuccessOrPending(Payment payment, ProviderResponse response) {
        if (response.getStatus() == PaymentStatus.PENDING) {
            handlePending(payment, response);
        } else {
            handleSuccess(payment, response);
        }
    }

    private void handleSuccess(Payment payment, ProviderResponse response) {
        executeInTxVoid(() -> {
            Payment target = lockAndLoadLatest(payment);
            if (isTerminalStatus(target.getStatus())) {
                log.warn("[ORCHESTRATOR] Payment {} already in terminal state {}; skipping handleSuccess", target.getId(), target.getStatus());
                syncCallerPayment(payment, target);
                return;
            }

            target.setProvider(response.getProviderName());
            target.setProviderPaymentId(response.getProviderPaymentId());
            if (response.getUpiReferenceId() != null) target.setUpiReferenceId(response.getUpiReferenceId());
            if (response.getVpa() != null) target.setVpa(response.getVpa());

            transitionPayment(target, PaymentStatus.SUCCESS, "Payment authorized by provider " + response.getProviderName());

            Order order = orderRepository.findById(target.getOrderId()).orElse(null);
            if (order != null && order.getStatus() != OrderStatus.PAID) {
                order.setStatus(OrderStatus.PAID);
                orderRepository.save(order);
            }

            target.setUpdatedAt(Instant.now());
            Payment saved = paymentRepository.save(target);
            syncCallerPayment(payment, saved);

            if (ledgerService != null) {
                ledgerService.recordPaymentSuccess(saved, null);
            }

            if (eventPublisher != null) {
                eventPublisher.publishPaymentSucceeded(new PaymentSucceededEvent(
                        saved.getId(), saved.getOrderId(), saved.getMerchantId(), saved.getProviderPaymentId()));
            }
        });
    }

    private void handlePending(Payment payment, ProviderResponse response) {
        executeInTxVoid(() -> {
            Payment target = lockAndLoadLatest(payment);
            if (isTerminalStatus(target.getStatus())) {
                log.warn("[ORCHESTRATOR] Payment {} already in terminal state {}; skipping handlePending", target.getId(), target.getStatus());
                syncCallerPayment(payment, target);
                return;
            }

            target.setProvider(response.getProviderName());
            target.setProviderPaymentId(response.getProviderPaymentId());
            if (response.getUpiReferenceId() != null) target.setUpiReferenceId(response.getUpiReferenceId());
            if (response.getVpa() != null) target.setVpa(response.getVpa());

            transitionPayment(target, PaymentStatus.PENDING, "Payment pending provider authorization via " + response.getProviderName());

            target.setUpdatedAt(Instant.now());
            Payment saved = paymentRepository.save(target);
            syncCallerPayment(payment, saved);
        });
    }

    private void handleFinalFailure(Payment payment, ProviderResponse response) {
        executeInTxVoid(() -> {
            Payment target = lockAndLoadLatest(payment);
            if (isTerminalStatus(target.getStatus())) {
                log.warn("[ORCHESTRATOR] Payment {} already in terminal state {}; skipping handleFinalFailure", target.getId(), target.getStatus());
                syncCallerPayment(payment, target);
                return;
            }

            if (response != null) {
                target.setErrorCode(response.getErrorCode());
                target.setErrorDescription(response.getErrorDescription());
                target.setProvider(response.getProviderName());
            }

            PaymentStatus finalStatus = (response != null && response.getStatus() == PaymentStatus.UNKNOWN) ?
                    PaymentStatus.UNKNOWN : PaymentStatus.FAILED;

            transitionPayment(target, finalStatus, "Payment processing terminated with status " + finalStatus);

            target.setUpdatedAt(Instant.now());
            Payment saved = paymentRepository.save(target);
            syncCallerPayment(payment, saved);

            if (eventPublisher != null && finalStatus == PaymentStatus.FAILED) {
                eventPublisher.publishPaymentFailed(new PaymentFailedEvent(
                        saved.getId(), saved.getOrderId(), saved.getMerchantId(),
                        saved.getErrorCode(), saved.getErrorDescription()));
            }
        });
    }

    private void transitionPaymentById(Payment payment, PaymentStatus targetStatus, String reason) {
        Payment target = lockAndLoadLatest(payment);
        if (isTerminalStatus(target.getStatus())) {
            syncCallerPayment(payment, target);
            return;
        }
        transitionPayment(target, targetStatus, reason);
        target.setUpdatedAt(Instant.now());
        Payment saved = paymentRepository.save(target);
        syncCallerPayment(payment, saved);
    }

    private Payment lockAndLoadLatest(Payment payment) {
        if (payment == null || payment.getId() == null) {
            return payment;
        }
        return paymentRepository.findByIdForUpdate(payment.getId()).orElse(payment);
    }

    private boolean isTerminalStatus(PaymentStatus status) {
        return status == PaymentStatus.SUCCESS
                || status == PaymentStatus.FAILED
                || status == PaymentStatus.CANCELLED
                || status == PaymentStatus.EXPIRED
                || status == PaymentStatus.SETTLED
                || status == PaymentStatus.REFUNDED
                || status == PaymentStatus.PARTIALLY_REFUNDED
                || status == PaymentStatus.DISPUTED;
    }

    private void syncCallerPayment(Payment caller, Payment source) {
        if (caller == null || source == null || caller == source) {
            return;
        }
        caller.setStatus(source.getStatus());
        caller.setProvider(source.getProvider());
        caller.setProviderPaymentId(source.getProviderPaymentId());
        caller.setUpiReferenceId(source.getUpiReferenceId());
        caller.setVpa(source.getVpa());
        caller.setErrorCode(source.getErrorCode());
        caller.setErrorDescription(source.getErrorDescription());
        caller.setUpdatedAt(source.getUpdatedAt());
    }

    private <T> T executeInTx(java.util.function.Supplier<T> action) {
        if (transactionTemplate != null) {
            return transactionTemplate.execute(status -> action.get());
        }
        return action.get();
    }

    private void executeInTxVoid(Runnable action) {
        if (transactionTemplate != null) {
            transactionTemplate.executeWithoutResult(status -> action.run());
        } else {
            action.run();
        }
    }

    private void transitionPayment(Payment payment, PaymentStatus targetStatus, String reason) {
        PaymentStatus currentStatus = payment.getStatus();
        stateMachine.validateTransition(currentStatus, targetStatus);
        payment.setStatus(targetStatus);

        PaymentEvent event = PaymentEvent.builder()
                .paymentId(payment.getId())
                .fromStatus(currentStatus)
                .toStatus(targetStatus)
                .reason(reason)
                .build();
        eventRepository.save(event);
    }
}
