package com.thirdprd.payment.provider.router;

import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.provider.MockPaymentProvider;
import com.thirdprd.payment.provider.MockPaymentProviderB;
import com.thirdprd.payment.provider.PaymentProvider;
import com.thirdprd.payment.provider.RazorpayProvider;
import com.thirdprd.payment.provider.UpiPaymentProvider;
import com.thirdprd.payment.provider.config.RazorpayConfig;
import com.thirdprd.payment.provider.dto.*;
import com.thirdprd.payment.provider.entity.ProviderHealth;
import com.thirdprd.payment.provider.entity.ProviderHealth.HealthStatus;
import com.thirdprd.payment.provider.event.ProviderFailoverEvent;
import com.thirdprd.payment.provider.health.ProviderHealthEngine;
import com.thirdprd.payment.provider.repository.ProviderHealthRepository;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;

/**
 * Fallback payment provider router with programmatic Resilience4j {@link CircuitBreaker}
 * and {@link Retry} protection.
 *
 * <p>Architectural note on Resilience4j registries: {@code ProviderRouter} maintains its own
 * execution {@link CircuitBreakerRegistry}, intentionally separate from {@link ProviderHealthEngine}'s
 * telemetry registry. Sharing the same {@code CircuitBreaker} instances would double-count every
 * provider call because {@code executeSupplier(...)} already records metrics while
 * {@link #recordHealthTelemetry} also forwards outcomes to {@code ProviderHealthEngine}. Moreover,
 * {@code PaymentOrchestrator} uses programmatic handling rather than declarative {@code @CircuitBreaker}
 * annotations so timeout/UNKNOWN payments are inquired before failing over cleanly.
 */
@Component
@Primary
public class ProviderRouter implements PaymentProvider {

    private static final Logger log = LoggerFactory.getLogger(ProviderRouter.class);

    private final MockPaymentProvider mockPrimaryProvider;
    private final MockPaymentProviderB mockSecondaryProvider;
    private final RazorpayProvider razorpayProvider;
    private final UpiPaymentProvider upiPaymentProvider;
    private final RazorpayConfig razorpayConfig;
    private final ProviderHealthRepository healthRepository;
    private final ApplicationEventPublisher eventPublisher;

    @Autowired(required = false)
    private ProviderHealthEngine healthEngine;

    @Autowired(required = false)
    private org.springframework.core.env.Environment environment;

    private com.thirdprd.payment.provider.CashfreeProvider cashfreeProvider;

    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final RetryRegistry retryRegistry;
    private final Map<String, CircuitBreaker> circuitBreakers = new HashMap<>();
    private final Map<String, Retry> retries = new HashMap<>();
    private final List<ProviderFailoverEvent> recordedFailoverEvents = new CopyOnWriteArrayList<>();

    public ProviderRouter(MockPaymentProvider mockPrimaryProvider,
                          MockPaymentProviderB mockSecondaryProvider,
                          RazorpayProvider razorpayProvider,
                          UpiPaymentProvider upiPaymentProvider,
                          RazorpayConfig razorpayConfig,
                          ProviderHealthRepository healthRepository,
                          ApplicationEventPublisher eventPublisher) {
        this.mockPrimaryProvider = mockPrimaryProvider;
        this.mockSecondaryProvider = mockSecondaryProvider;
        this.razorpayProvider = razorpayProvider;
        this.upiPaymentProvider = upiPaymentProvider;
        this.razorpayConfig = razorpayConfig;
        this.healthRepository = healthRepository;
        this.eventPublisher = eventPublisher;

        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .failureRateThreshold(50.0f)
                .slidingWindowSize(4)
                .minimumNumberOfCalls(2)
                .waitDurationInOpenState(Duration.ofSeconds(2))
                .permittedNumberOfCallsInHalfOpenState(2)
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .build();

        this.circuitBreakerRegistry = CircuitBreakerRegistry.of(config);
        circuitBreakers.put(mockPrimaryProvider.getProviderName(), this.circuitBreakerRegistry.circuitBreaker(mockPrimaryProvider.getProviderName()));
        circuitBreakers.put(mockSecondaryProvider.getProviderName(), this.circuitBreakerRegistry.circuitBreaker(mockSecondaryProvider.getProviderName()));
        circuitBreakers.put(razorpayProvider.getProviderName(), this.circuitBreakerRegistry.circuitBreaker(razorpayProvider.getProviderName()));
        circuitBreakers.put(upiPaymentProvider.getProviderName(), this.circuitBreakerRegistry.circuitBreaker(upiPaymentProvider.getProviderName()));

        RetryConfig retryConfig = RetryConfig.custom()
                .maxAttempts(2)
                .waitDuration(Duration.ofMillis(200))
                .ignoreExceptions(BusinessException.class)
                .build();
        this.retryRegistry = RetryRegistry.of(retryConfig);
        retries.put(mockPrimaryProvider.getProviderName(), this.retryRegistry.retry(mockPrimaryProvider.getProviderName()));
        retries.put(mockSecondaryProvider.getProviderName(), this.retryRegistry.retry(mockSecondaryProvider.getProviderName()));
        retries.put(razorpayProvider.getProviderName(), this.retryRegistry.retry(razorpayProvider.getProviderName()));
        retries.put(upiPaymentProvider.getProviderName(), this.retryRegistry.retry(upiPaymentProvider.getProviderName()));
    }

    @Autowired(required = false)
    public void setCashfreeProvider(com.thirdprd.payment.provider.CashfreeProvider cashfreeProvider) {
        this.cashfreeProvider = cashfreeProvider;
        if (cashfreeProvider != null) {
            circuitBreakers.putIfAbsent(cashfreeProvider.getProviderName(),
                    circuitBreakerRegistry.circuitBreaker(cashfreeProvider.getProviderName()));
            retries.putIfAbsent(cashfreeProvider.getProviderName(),
                    retryRegistry.retry(cashfreeProvider.getProviderName()));
        }
    }

    private PaymentProvider getActivePrimaryProvider() {
        String mode = razorpayConfig.getPaymentProvider();
        if (mode != null && (mode.equalsIgnoreCase("razorpay-test") || mode.equalsIgnoreCase("razorpay-live"))) {
            return razorpayProvider;
        }
        if (mode != null && (mode.equalsIgnoreCase("cashfree-sandbox") || mode.equalsIgnoreCase("cashfree-live")) && cashfreeProvider != null) {
            return cashfreeProvider;
        }
        return mockPrimaryProvider;
    }

    private PaymentProvider getActiveSecondaryProvider() {
        String mode = razorpayConfig.getPaymentProvider();
        if (com.thirdprd.payment.provider.MockProviderGuard.isMockEnabled(environment, mode)) {
            return mockSecondaryProvider;
        }
        if (cashfreeProvider != null && cashfreeProvider.isHealthy() && getActivePrimaryProvider() != cashfreeProvider) {
            return cashfreeProvider;
        }
        return null;
    }

    @Override
    public ProviderResponse createPayment(PaymentRequest request) {
        PaymentProvider selected;
        if (request != null && request.getMethod() != null && "UPI".equalsIgnoreCase(request.getMethod())) {
            selected = upiPaymentProvider;
        } else {
            selected = selectHealthyProvider();
        }

        if (selected == null) {
            throw new BusinessException(ErrorCode.PAYMENT_FAILED, "All payment providers are currently DOWN or Circuit Open");
        }

        CircuitBreaker cb = circuitBreakers.get(selected.getProviderName());
        Retry retry = retries.get(selected.getProviderName());

        long primaryStartMs = System.currentTimeMillis();
        try {
            ProviderResponse response;
            if (cb == null) {
                response = retry != null ? retry.executeSupplier(() -> selected.createPayment(request)) : selected.createPayment(request);
            } else {
                response = cb.executeSupplier(() -> retry != null ? retry.executeSupplier(() -> selected.createPayment(request)) : selected.createPayment(request));
            }
            recordHealthTelemetry(selected.getProviderName(), primaryStartMs, response != null && response.isSuccess(), false);
            return response;
        } catch (Exception e) {
            boolean timedOut = e.getMessage() != null && e.getMessage().toLowerCase().contains("timeout");
            recordHealthTelemetry(selected.getProviderName(), primaryStartMs, false, timedOut);
            log.warn("Primary provider {} call failed ({}), attempting failover...", selected.getProviderName(), e.getMessage());
            emitFailoverEvent(selected.getProviderName(), getFallbackProviderName(selected.getProviderName()), e.getMessage());

            PaymentProvider fallback = getFallbackProvider(selected.getProviderName());
            if (fallback != null && isProviderAvailable(fallback.getProviderName())) {
                CircuitBreaker fallbackCb = circuitBreakers.get(fallback.getProviderName());
                long fallbackStartMs = System.currentTimeMillis();
                try {
                    ProviderResponse fallbackResp = fallbackCb != null
                            ? fallbackCb.executeSupplier(() -> fallback.createPayment(request))
                            : fallback.createPayment(request);
                    recordHealthTelemetry(fallback.getProviderName(), fallbackStartMs, fallbackResp != null && fallbackResp.isSuccess(), false);
                    return fallbackResp;
                } catch (Exception fe) {
                    boolean fallbackTimedOut = fe.getMessage() != null && fe.getMessage().toLowerCase().contains("timeout");
                    recordHealthTelemetry(fallback.getProviderName(), fallbackStartMs, false, fallbackTimedOut);
                    throw new BusinessException(ErrorCode.PAYMENT_FAILED, "Provider call failed and fallback failed: " + fe.getMessage());
                }
            }
            throw new BusinessException(ErrorCode.PAYMENT_FAILED, "Provider call failed and fallback unavailable: " + e.getMessage());
        }
    }

    private void recordHealthTelemetry(String providerName, long startMs, boolean success, boolean timeout) {
        if (healthEngine == null || providerName == null) {
            return;
        }
        int latencyMs = (int) Math.max(0L, System.currentTimeMillis() - startMs);
        healthEngine.recordOutcome(providerName.toUpperCase(), latencyMs, success, timeout);
    }

    public PaymentProvider selectHealthyProvider() {
        PaymentProvider primary = getActivePrimaryProvider();
        PaymentProvider secondary = getActiveSecondaryProvider();

        if (isProviderAvailable(primary.getProviderName())) {
            return primary;
        }

        if (secondary == null) {
            log.warn("Primary provider {} is unavailable and no live secondary provider is configured.", primary.getProviderName());
            return null;
        }

        log.warn("Primary provider {} is unavailable (DOWN/Circuit Open). Failing over to secondary provider {}",
                primary.getProviderName(), secondary.getProviderName());
        emitFailoverEvent(primary.getProviderName(), secondary.getProviderName(), "Primary provider DOWN or Circuit Open");

        if (isProviderAvailable(secondary.getProviderName())) {
            return secondary;
        }

        return null;
    }

    public boolean isProviderAvailable(String providerName) {
        CircuitBreaker cb = circuitBreakers.get(providerName);
        if (cb != null && cb.getState() == CircuitBreaker.State.OPEN) {
            return false;
        }

        PaymentProvider providerObj = getProviderByName(providerName);
        if (providerObj != null && !providerObj.isHealthy()) {
            return false;
        }

        Optional<ProviderHealth> health = healthRepository.findByProvider(providerName);
        if (health.isPresent() && health.get().getStatus() == HealthStatus.DOWN) {
            return false;
        }

        return true;
    }

    private PaymentProvider getProviderByName(String name) {
        if (mockPrimaryProvider.getProviderName().equalsIgnoreCase(name)) return mockPrimaryProvider;
        if (mockSecondaryProvider.getProviderName().equalsIgnoreCase(name)) return mockSecondaryProvider;
        if (razorpayProvider.getProviderName().equalsIgnoreCase(name)) return razorpayProvider;
        if (upiPaymentProvider.getProviderName().equalsIgnoreCase(name)) return upiPaymentProvider;
        if (cashfreeProvider != null && cashfreeProvider.getProviderName().equalsIgnoreCase(name)) return cashfreeProvider;
        return null;
    }

    private String getFallbackProviderName(String primaryName) {
        PaymentProvider secondary = getActiveSecondaryProvider();
        if (secondary == null) {
            return "NONE";
        }
        PaymentProvider primary = getActivePrimaryProvider();
        return primary.getProviderName().equalsIgnoreCase(primaryName)
                ? secondary.getProviderName()
                : primary.getProviderName();
    }

    private PaymentProvider getFallbackProvider(String primaryName) {
        PaymentProvider primary = getActivePrimaryProvider();
        PaymentProvider secondary = getActiveSecondaryProvider();
        if (primary.getProviderName().equalsIgnoreCase(primaryName)) {
            return secondary;
        }
        return primary;
    }

    private void emitFailoverEvent(String primary, String fallback, String reason) {
        ProviderFailoverEvent event = new ProviderFailoverEvent(primary, fallback, reason);
        recordedFailoverEvents.add(event);
        log.info("EMITTED PROVIDER FAILOVER EVENT: {}", event);
        if (eventPublisher != null) {
            eventPublisher.publishEvent(event);
        }
    }

    public List<ProviderFailoverEvent> getRecordedFailoverEvents() {
        return Collections.unmodifiableList(recordedFailoverEvents);
    }

    public void clearRecordedFailoverEvents() {
        recordedFailoverEvents.clear();
    }

    public CircuitBreaker getCircuitBreaker(String providerName) {
        return circuitBreakers.get(providerName);
    }

    @Override
    public ProviderStatusResponse getStatus(String providerPaymentId) {
        PaymentProvider selected = selectHealthyProvider();
        if (selected == null) selected = getActivePrimaryProvider();
        return selected.getStatus(providerPaymentId);
    }

    @Override
    public ProviderRefundResponse refund(RefundRequest request) {
        PaymentProvider selected = selectHealthyProvider();
        if (selected == null) selected = getActivePrimaryProvider();
        return selected.refund(request);
    }

    @Override
    public boolean isHealthy() {
        PaymentProvider secondary = getActiveSecondaryProvider();
        return isProviderAvailable(getActivePrimaryProvider().getProviderName())
                || (secondary != null && isProviderAvailable(secondary.getProviderName()));
    }

    @Override
    public String getProviderName() {
        return "PROVIDER_ROUTER";
    }
}
