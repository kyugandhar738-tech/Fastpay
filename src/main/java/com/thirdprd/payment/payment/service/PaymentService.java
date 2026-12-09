package com.thirdprd.payment.payment.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.enums.OrderStatus;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.common.exception.ResourceNotFoundException;
import com.thirdprd.payment.order.entity.Order;
import com.thirdprd.payment.order.repository.OrderRepository;
import com.thirdprd.payment.order.service.OrderService;
import com.thirdprd.payment.payment.dto.CreatePaymentRequest;
import com.thirdprd.payment.payment.dto.PaymentResponse;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.entity.PaymentEvent;
import com.thirdprd.payment.payment.repository.PaymentEventRepository;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.provider.PaymentProvider;
import com.thirdprd.payment.provider.dto.PaymentRequest;
import com.thirdprd.payment.provider.dto.ProviderResponse;
import com.thirdprd.payment.statemachine.PaymentStateMachine;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.thirdprd.payment.payment.event.PaymentCreatedEvent;
import com.thirdprd.payment.payment.event.PaymentEventPublisher;
import com.thirdprd.payment.payment.event.PaymentFailedEvent;
import com.thirdprd.payment.payment.event.PaymentSucceededEvent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Service
public class PaymentService {

    private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

    private final OrderService orderService;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentEventRepository paymentEventRepository;
    private final PaymentProvider paymentProvider;
    private final PaymentStateMachine stateMachine;
    private final ObjectMapper objectMapper;
    private final PaymentEventPublisher eventPublisher;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thirdprd.payment.payment.orchestrator.PaymentOrchestrator orchestrator;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thirdprd.payment.idempotency.service.IdempotencyLockService lockService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thirdprd.payment.ledger.service.LedgerService ledgerService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private TransactionTemplate transactionTemplate;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thirdprd.payment.provider.UpiValidationService upiValidationService;

    public PaymentService(OrderService orderService,
                          OrderRepository orderRepository,
                          PaymentRepository paymentRepository,
                          PaymentEventRepository paymentEventRepository,
                          PaymentProvider paymentProvider,
                          PaymentStateMachine stateMachine,
                          ObjectMapper objectMapper,
                          PaymentEventPublisher eventPublisher) {
        this.orderService = orderService;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.paymentEventRepository = paymentEventRepository;
        this.paymentProvider = paymentProvider;
        this.stateMachine = stateMachine;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
    }

    private static final List<PaymentStatus> ACTIVE_OR_COMPLETED_PAYMENT_STATUSES = List.of(
            PaymentStatus.PROCESSING,
            PaymentStatus.PENDING,
            PaymentStatus.SUCCESS,
            PaymentStatus.UNKNOWN,
            PaymentStatus.SETTLEMENT_PENDING,
            PaymentStatus.SETTLED
    );

    private static final class PaymentInitResult {
        final Payment payment;
        final Order order;
        final Map<String, Object> notesMap;
        final boolean alreadyExists;

        PaymentInitResult(Payment payment, Order order, Map<String, Object> notesMap, boolean alreadyExists) {
            this.payment = payment;
            this.order = order;
            this.notesMap = notesMap;
            this.alreadyExists = alreadyExists;
        }
    }

    public PaymentResponse createPayment(UUID merchantId, String idempotencyKey, CreatePaymentRequest request) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<Payment> existingPayment = paymentRepository.findByMerchantIdAndIdempotencyKey(merchantId, idempotencyKey);
            if (existingPayment.isPresent()) {
                Payment existing = existingPayment.get();
                validateIdempotencyAmountMatch(merchantId, idempotencyKey, request, existing);
                return mapToResponse(awaitSettledOrLatestPayment(merchantId, idempotencyKey, existing, 5000L));
            }
        }

        String lockKey = (idempotencyKey != null && !idempotencyKey.isBlank())
                ? "lock:payment:create:" + merchantId + ":" + idempotencyKey
                : null;
        String lockToken = null;

        if (lockKey != null && lockService != null) {
            lockToken = lockService.acquireLockWithToken(lockKey, 30);
            if (lockToken == null) {
                Payment latestObserved = null;
                for (int i = 0; i < 100; i++) {
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    Optional<Payment> existing = paymentRepository.findByMerchantIdAndIdempotencyKey(merchantId, idempotencyKey);
                    if (existing.isPresent()) {
                        latestObserved = existing.get();
                        validateIdempotencyAmountMatch(merchantId, idempotencyKey, request, latestObserved);
                        if (latestObserved.getStatus() != PaymentStatus.PROCESSING) {
                            return mapToResponse(latestObserved);
                        }
                    }
                }
                lockToken = lockService.acquireLockWithToken(lockKey, 30);
                if (lockToken == null && latestObserved != null) {
                    return mapToResponse(latestObserved);
                }
            } else {
                Optional<Payment> existingAfterLock = paymentRepository.findByMerchantIdAndIdempotencyKey(merchantId, idempotencyKey);
                if (existingAfterLock.isPresent()) {
                    lockService.releaseLockWithToken(lockKey, lockToken);
                    lockToken = null;
                    Payment ex = existingAfterLock.get();
                    validateIdempotencyAmountMatch(merchantId, idempotencyKey, request, ex);
                    return mapToResponse(awaitSettledOrLatestPayment(merchantId, idempotencyKey, ex, 5000L));
                }
            }
        }

        try {
            // Transaction Phase 1: Lock Order FOR UPDATE, validate no duplicate/active payment, commit PROCESSING row
            PaymentInitResult initResult = executeInTx(() -> initializePaymentInTx(merchantId, idempotencyKey, request));
            if (initResult.alreadyExists) {
                return mapToResponse(awaitSettledOrLatestPayment(merchantId, idempotencyKey, initResult.payment, 5000L));
            }

            Payment payment = initResult.payment;

            PaymentRequest providerRequest = PaymentRequest.builder()
                    .paymentId(payment.getId())
                    .orderId(initResult.order.getId())
                    .merchantId(merchantId)
                    .amount(payment.getAmount())
                    .currency(payment.getCurrency())
                    .method(payment.getMethod())
                    .vpa(request.getVpa())
                    .upiFlow(request.getUpiFlow())
                    .notes(initResult.notesMap)
                    .build();

            // External PSP Network Phase: No database transaction or HikariCP connection held open
            ProviderResponse providerResponse;
            if (orchestrator != null) {
                providerResponse = orchestrator.orchestratePayment(payment, providerRequest);
            } else {
                long providerStart = System.currentTimeMillis();
                providerResponse = paymentProvider.createPayment(providerRequest);
                long providerLatency = System.currentTimeMillis() - providerStart;

                log.info("[PERF_TIMING] paymentId={} | hop=T2_provider_call | latencyMs={}", payment.getId(), providerLatency);

                // Transaction Phase 2 (fallback when orchestrator is absent): Persist provider outcome + order + ledger
                final ProviderResponse finalResp = providerResponse;
                final UUID payId = payment.getId();
                final UUID ordId = initResult.order.getId();
                payment = executeInTx(() -> applyDirectProviderOutcomeInTx(payId, ordId, finalResp));
            }

            Payment reloadedPayment = paymentRepository.findById(payment.getId()).orElse(payment);
            PaymentResponse response = mapToResponse(reloadedPayment);
            if (providerResponse != null && providerResponse.getIntentUri() != null) response.setIntentUri(providerResponse.getIntentUri());
            if (providerResponse != null && providerResponse.getQrCodeBase64() != null) response.setQrCodeBase64(providerResponse.getQrCodeBase64());
            return response;
        } finally {
            if (lockToken != null && lockKey != null && lockService != null) {
                lockService.releaseLockWithToken(lockKey, lockToken);
            }
        }
    }

    private PaymentInitResult initializePaymentInTx(UUID merchantId, String idempotencyKey, CreatePaymentRequest request) {
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<Payment> existing = paymentRepository.findByMerchantIdAndIdempotencyKey(merchantId, idempotencyKey);
            if (existing.isPresent()) {
                validateIdempotencyAmountMatch(merchantId, idempotencyKey, request, existing.get());
                return new PaymentInitResult(existing.get(), null, null, true);
            }
        }

        Order order = orderService.getOrderEntityForUpdate(merchantId, request.getOrderId());

        if (order.getStatus() == OrderStatus.EXPIRED
                || (order.getExpiresAt() != null && order.getExpiresAt().isBefore(Instant.now()))) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Order has expired");
        }

        if (order.getStatus() == OrderStatus.PAID) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Order has already been paid");
        }

        if (request.getAmount() != null && !request.getAmount().equals(order.getAmount())) {
            throw new BusinessException(ErrorCode.BAD_REQUEST,
                    "Payment amount (" + request.getAmount() + ") does not match order amount (" + order.getAmount() + ")");
        }

        String orderCurrency = order.getCurrency() != null ? order.getCurrency().trim().toUpperCase() : "INR";
        if (!OrderService.SUPPORTED_CURRENCIES.contains(orderCurrency)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Unsupported order currency: " + orderCurrency);
        }
        if (request.getCurrency() != null && !request.getCurrency().isBlank()) {
            String requestCurrency = request.getCurrency().trim().toUpperCase();
            if (!OrderService.SUPPORTED_CURRENCIES.contains(requestCurrency)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, "Unsupported currency: " + requestCurrency);
            }
            if (!orderCurrency.equals(requestCurrency)) {
                throw new BusinessException(ErrorCode.BAD_REQUEST,
                        "Payment currency (" + requestCurrency + ") does not match order currency (" + orderCurrency + ")");
            }
        }

        if (paymentRepository.existsByOrderIdAndStatusIn(order.getId(), ACTIVE_OR_COMPLETED_PAYMENT_STATUSES)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Order already has an active or completed payment");
        }

        boolean isUpiMethod = request.getMethod() != null
                && ("UPI".equalsIgnoreCase(request.getMethod().trim()) || "UPI_QR".equalsIgnoreCase(request.getMethod().trim()));
        boolean hasVpa = request.getVpa() != null && !request.getVpa().isBlank();
        boolean isCollectFlow = "collect".equalsIgnoreCase(request.getUpiFlow());
        if (isUpiMethod && (hasVpa || isCollectFlow)) {
            com.thirdprd.payment.provider.UpiValidationService validator =
                    upiValidationService != null ? upiValidationService : new com.thirdprd.payment.provider.UpiValidationService();
            com.thirdprd.payment.provider.UpiValidationService.VpaVerificationResult vpaResult = validator.verifyVpa(request.getVpa());
            if (!vpaResult.isValid()) {
                throw new BusinessException(ErrorCode.BAD_REQUEST, vpaResult.getMessage());
            }
        }

        order.setStatus(OrderStatus.ATTEMPTED);
        orderRepository.save(order);

        Payment payment = Payment.builder()
                .orderId(order.getId())
                .merchantId(merchantId)
                .amount(order.getAmount())
                .currency(orderCurrency)
                .status(PaymentStatus.CREATED)
                .method(request.getMethod())
                .idempotencyKey(idempotencyKey)
                .provider(paymentProvider.getProviderName())
                .build();
        try {
            payment = paymentRepository.save(payment);
        } catch (DataIntegrityViolationException e) {
            if (idempotencyKey != null && !idempotencyKey.isBlank()) {
                Optional<Payment> existing = paymentRepository.findByMerchantIdAndIdempotencyKey(merchantId, idempotencyKey);
                if (existing.isPresent()) {
                    return new PaymentInitResult(existing.get(), order, null, true);
                }
            }
            throw e;
        }
        recordEvent(payment, null, PaymentStatus.CREATED, "Payment record initialized");

        transitionPaymentStatus(payment, PaymentStatus.PROCESSING, "Initiating payment with gateway provider");
        payment = paymentRepository.save(payment);

        Map<String, Object> notesMap = request.getNotes();
        if (notesMap == null && order.getNotes() != null && !order.getNotes().isBlank()) {
            try {
                notesMap = objectMapper.readValue(order.getNotes(), new TypeReference<Map<String, Object>>() {});
            } catch (Exception ignored) {
            }
        }

        return new PaymentInitResult(payment, order, notesMap, false);
    }

    private Payment applyDirectProviderOutcomeInTx(UUID paymentId, UUID orderId, ProviderResponse providerResponse) {
        Payment payment = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", paymentId));

        payment.setProviderPaymentId(providerResponse.getProviderPaymentId());
        if (providerResponse.getProviderName() != null) {
            payment.setProvider(providerResponse.getProviderName());
        }
        if (providerResponse.getUpiReferenceId() != null) {
            payment.setUpiReferenceId(providerResponse.getUpiReferenceId());
        }
        if (providerResponse.getVpa() != null) {
            payment.setVpa(providerResponse.getVpa());
        }

        if (providerResponse.getStatus() == PaymentStatus.PENDING) {
            transitionPaymentStatus(payment, PaymentStatus.PENDING, "Payment pending provider completion");
        } else if (providerResponse.isSuccess()) {
            transitionPaymentStatus(payment, PaymentStatus.SUCCESS, "Payment authorized by provider");
            Order order = orderRepository.findById(orderId).orElse(null);
            if (order != null && order.getStatus() != OrderStatus.PAID) {
                order.setStatus(OrderStatus.PAID);
                orderRepository.save(order);
            }
            if (ledgerService != null) {
                ledgerService.recordPaymentSuccess(payment, null);
            }
        } else {
            payment.setErrorCode(providerResponse.getErrorCode());
            payment.setErrorDescription(providerResponse.getErrorDescription());
            transitionPaymentStatus(payment, PaymentStatus.FAILED, "Payment declined or failed at provider");
        }

        payment.setUpdatedAt(Instant.now());
        return paymentRepository.save(payment);
    }

    private void validateIdempotencyAmountMatch(UUID merchantId, String idempotencyKey, CreatePaymentRequest request, Payment existing) {
        if (request != null && request.getAmount() != null && !request.getAmount().equals(existing.getAmount())) {
            throw new com.thirdprd.payment.common.exception.IdempotencyConflictException(idempotencyKey);
        }
        if (request != null && request.getOrderId() != null) {
            try {
                Order order = orderService.getOrderEntity(merchantId, request.getOrderId());
                if (order != null && !existing.getAmount().equals(order.getAmount())) {
                    throw new com.thirdprd.payment.common.exception.IdempotencyConflictException(idempotencyKey);
                }
            } catch (com.thirdprd.payment.common.exception.IdempotencyConflictException ice) {
                throw ice;
            } catch (Exception ignored) {
            }
        }
    }

    @Transactional(readOnly = true)
    public Optional<PaymentResponse> findByIdempotencyKey(UUID merchantId, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        return paymentRepository.findByMerchantIdAndIdempotencyKey(merchantId, idempotencyKey)
                .map(this::mapToResponse);
    }

    private <T> T executeInTx(java.util.function.Supplier<T> action) {
        if (transactionTemplate != null) {
            return transactionTemplate.execute(status -> action.get());
        }
        return action.get();
    }

    @Transactional(readOnly = true)
    public PaymentResponse getPayment(UUID merchantId, UUID paymentId) {
        Payment payment = paymentRepository.findByIdAndMerchantId(paymentId, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", paymentId));
        return mapToResponse(payment);
    }

    @Transactional(readOnly = true)
    public List<PaymentResponse> getPaymentsForMerchant(UUID merchantId) {
        return paymentRepository.findByMerchantIdOrderByCreatedAtDesc(merchantId).stream()
                .map(this::mapToResponse)
                .toList();
    }

    @Transactional
    public Payment processProviderStatusUpdate(String providerPaymentId, PaymentStatus targetStatus, String errorCode, String errorDescription, String reason) {
        return processProviderStatusUpdate(providerPaymentId, targetStatus, errorCode, errorDescription, reason, null, null);
    }

    @Transactional
    public Payment processProviderStatusUpdate(String providerPaymentId, PaymentStatus targetStatus, String errorCode, String errorDescription, String reason, Long payloadAmount) {
        return processProviderStatusUpdate(providerPaymentId, targetStatus, errorCode, errorDescription, reason, payloadAmount, null);
    }

    @Transactional
    public Payment processProviderStatusUpdate(String providerPaymentId, PaymentStatus targetStatus, String errorCode, String errorDescription, String reason, Long payloadAmount, String payloadCurrency) {
        Payment resolvedPayment = paymentRepository.findByProviderPaymentId(providerPaymentId)
                .or(() -> paymentRepository.findByUpiReferenceId(providerPaymentId))
                .or(() -> paymentRepository.findByRazorpayOrderId(providerPaymentId))
                .or(() -> {
                    try {
                        return paymentRepository.findById(UUID.fromString(providerPaymentId));
                    } catch (Exception e) {
                        return Optional.empty();
                    }
                })
                .orElseThrow(() -> new ResourceNotFoundException("Payment with identifier", providerPaymentId));

        Payment payment = paymentRepository.findByIdForUpdate(resolvedPayment.getId())
                .orElse(resolvedPayment);

        PaymentStatus effectiveTargetStatus = targetStatus;
        String effectiveErrorCode = errorCode;
        String effectiveErrorDescription = errorDescription;

        if (targetStatus == PaymentStatus.SUCCESS) {
            boolean amountMismatch = (payloadAmount != null && payment.getAmount() != null && !payment.getAmount().equals(payloadAmount));
            boolean currencyMismatch = (payloadCurrency != null && payment.getCurrency() != null && !payment.getCurrency().equalsIgnoreCase(payloadCurrency.trim()));

            if (amountMismatch || currencyMismatch) {
                log.error("[SECURITY_ALERT] Webhook payload verification failed for payment {}: expected amount={} currency={}, payload amount={} currency={}",
                        payment.getId(), payment.getAmount(), payment.getCurrency(), payloadAmount, payloadCurrency);

                effectiveTargetStatus = PaymentStatus.FAILED;
                effectiveErrorCode = "AMOUNT_MISMATCH";
                effectiveErrorDescription = String.format("Payment verification failed: security amount/currency mismatch (expected %d %s, got %s %s)",
                        payment.getAmount(), payment.getCurrency(), payloadAmount, payloadCurrency);
            }
        }

        if (payment.getStatus() == effectiveTargetStatus) {
            return payment;
        }

        PaymentStatus oldStatus = payment.getStatus();
        stateMachine.validateTransition(oldStatus, effectiveTargetStatus);

        payment.setStatus(effectiveTargetStatus);
        if (effectiveErrorCode != null) payment.setErrorCode(effectiveErrorCode);
        if (effectiveErrorDescription != null) payment.setErrorDescription(effectiveErrorDescription);
        payment.setUpdatedAt(Instant.now());

        Payment savedPayment = paymentRepository.save(payment);
        recordEvent(payment.getId(), oldStatus, effectiveTargetStatus, reason);

        if (effectiveTargetStatus == PaymentStatus.SUCCESS) {
            Order order = orderRepository.findById(payment.getOrderId()).orElse(null);
            if (order != null && order.getStatus() != OrderStatus.PAID) {
                order.setStatus(OrderStatus.PAID);
                orderRepository.save(order);
            }
            if (ledgerService != null) {
                ledgerService.recordPaymentSuccess(savedPayment, null);
            }
        }

        return savedPayment;
    }

    @Transactional
    public List<Payment> findStuckPaymentsForUpdate(List<PaymentStatus> statuses, Instant updatedBefore) {
        List<String> statusStrings = statuses.stream().map(Enum::name).toList();
        return paymentRepository.findStuckPaymentsForUpdate(statusStrings, updatedBefore);
    }

    @Transactional
    public List<Payment> findEligibleStuckPaymentsForUpdate(List<PaymentStatus> statuses, Instant updatedBefore, int maxAttempts, Instant now) {
        List<String> statusStrings = statuses.stream().map(Enum::name).toList();
        return paymentRepository.findEligibleStuckPaymentsForUpdate(statusStrings, updatedBefore, maxAttempts, now);
    }

    @Transactional(readOnly = true)
    public List<Payment> findStuckPayments(List<PaymentStatus> statuses, Instant updatedBefore) {
        return paymentRepository.findByStatusIn(statuses).stream()
                .filter(p -> p.getUpdatedAt() != null && p.getUpdatedAt().isBefore(updatedBefore))
                .toList();
    }

    private void transitionPaymentStatus(Payment payment, PaymentStatus targetStatus, String reason) {
        PaymentStatus currentStatus = payment.getStatus();
        stateMachine.validateTransition(currentStatus, targetStatus);
        payment.setStatus(targetStatus);
        recordEvent(payment, currentStatus, targetStatus, reason);
    }

    private void recordEvent(UUID paymentId, PaymentStatus fromStatus, PaymentStatus toStatus, String reason) {
        Payment payment = paymentId != null ? paymentRepository.findById(paymentId).orElse(null) : null;
        recordEvent(payment, paymentId, fromStatus, toStatus, reason);
    }

    private void recordEvent(Payment payment, PaymentStatus fromStatus, PaymentStatus toStatus, String reason) {
        recordEvent(payment, payment != null ? payment.getId() : null, fromStatus, toStatus, reason);
    }

    private void recordEvent(Payment payment, UUID paymentId, PaymentStatus fromStatus, PaymentStatus toStatus, String reason) {
        PaymentEvent event = PaymentEvent.builder()
                .paymentId(paymentId)
                .fromStatus(fromStatus)
                .toStatus(toStatus)
                .reason(reason)
                .build();
        paymentEventRepository.save(event);

        if (eventPublisher != null && payment != null) {
            if (toStatus == PaymentStatus.CREATED) {
                eventPublisher.publishPaymentCreated(new PaymentCreatedEvent(
                        payment.getId(), payment.getOrderId(), payment.getMerchantId(), payment.getAmount(), payment.getCurrency()));
            } else if (toStatus == PaymentStatus.SUCCESS) {
                eventPublisher.publishPaymentSucceeded(new PaymentSucceededEvent(
                        payment.getId(), payment.getOrderId(), payment.getMerchantId(), payment.getProviderPaymentId()));
            } else if (toStatus == PaymentStatus.FAILED) {
                eventPublisher.publishPaymentFailed(new PaymentFailedEvent(
                        payment.getId(), payment.getOrderId(), payment.getMerchantId(), payment.getErrorCode(), payment.getErrorDescription()));
            }
        }
    }

    /**
     * Waits briefly for an in-flight PROCESSING idempotent payment to transition to a settled/post-PSP state
     * before returning to concurrent callers.
     */
    public Payment awaitSettledOrLatestPayment(UUID merchantId, String idempotencyKey, Payment current, long timeoutMs) {
        if (current == null || current.getStatus() != PaymentStatus.PROCESSING
                || merchantId == null || idempotencyKey == null || idempotencyKey.isBlank()) {
            return current;
        }
        long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        Payment latest = current;
        while (System.currentTimeMillis() < deadline && latest.getStatus() == PaymentStatus.PROCESSING) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            Optional<Payment> refreshed = paymentRepository.findByMerchantIdAndIdempotencyKey(merchantId, idempotencyKey);
            if (refreshed.isPresent()) {
                latest = refreshed.get();
            }
        }
        return latest;
    }

    public PaymentResponse mapToResponse(Payment payment) {
        return PaymentResponse.builder()
                .id(payment.getId())
                .orderId(payment.getOrderId())
                .merchantId(payment.getMerchantId())
                .amount(payment.getAmount())
                .currency(payment.getCurrency())
                .status(payment.getStatus())
                .provider(payment.getProvider())
                .providerPaymentId(payment.getProviderPaymentId())
                .method(payment.getMethod())
                .errorCode(payment.getErrorCode())
                .errorDescription(payment.getErrorDescription())
                .upiReferenceId(payment.getUpiReferenceId())
                .vpa(payment.getVpa())
                .createdAt(payment.getCreatedAt())
                .updatedAt(payment.getUpdatedAt())
                .build();
    }
}
