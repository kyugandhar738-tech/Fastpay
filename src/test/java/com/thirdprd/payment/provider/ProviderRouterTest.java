package com.thirdprd.payment.provider;

import com.thirdprd.payment.provider.config.RazorpayConfig;
import com.thirdprd.payment.provider.dto.PaymentRequest;
import com.thirdprd.payment.provider.dto.ProviderResponse;
import com.thirdprd.payment.provider.entity.ProviderHealth;
import com.thirdprd.payment.provider.entity.ProviderHealth.HealthStatus;
import com.thirdprd.payment.provider.event.ProviderFailoverEvent;
import com.thirdprd.payment.provider.health.ProviderHealthEngine;
import com.thirdprd.payment.provider.repository.ProviderHealthRepository;
import com.thirdprd.payment.provider.router.ProviderRouter;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class ProviderRouterTest {

    private MockPaymentProvider primaryProvider;
    private MockPaymentProviderB secondaryProvider;
    private ProviderHealthRepository healthRepository;
    private ApplicationEventPublisher eventPublisher;
    private ProviderRouter router;

    @BeforeEach
    void setUp() {
        primaryProvider = new MockPaymentProvider();
        secondaryProvider = new MockPaymentProviderB();
        healthRepository = Mockito.mock(ProviderHealthRepository.class);
        eventPublisher = Mockito.mock(ApplicationEventPublisher.class);

        RazorpayConfig razorpayConfig = Mockito.mock(RazorpayConfig.class);
        when(razorpayConfig.getPaymentProvider()).thenReturn("mock");
        RazorpayProvider razorpayProvider = new RazorpayProvider(razorpayConfig);
        UpiPaymentProvider upiPaymentProvider = new UpiPaymentProvider(0, "merchant@fastpay", "FastPay Store");

        when(healthRepository.findByProvider(primaryProvider.getProviderName()))
                .thenReturn(Optional.of(ProviderHealth.builder().provider(primaryProvider.getProviderName()).status(HealthStatus.HEALTHY).build()));
        when(healthRepository.findByProvider(secondaryProvider.getProviderName()))
                .thenReturn(Optional.of(ProviderHealth.builder().provider(secondaryProvider.getProviderName()).status(HealthStatus.HEALTHY).build()));

        router = new ProviderRouter(primaryProvider, secondaryProvider, razorpayProvider, upiPaymentProvider, razorpayConfig, healthRepository, eventPublisher);
    }

    @Test
    void testSelectsHealthyPrimaryProviderByDefault() {
        PaymentProvider selected = router.selectHealthyProvider();
        assertNotNull(selected);
        assertEquals(MockPaymentProvider.MOCK_PROVIDER_NAME, selected.getProviderName());
    }

    @Test
    void testSelectsSecondaryProviderWhenPrimaryIsDown() {
        primaryProvider.setHealthy(false);
        when(healthRepository.findByProvider(primaryProvider.getProviderName()))
                .thenReturn(Optional.of(ProviderHealth.builder().provider(primaryProvider.getProviderName()).status(HealthStatus.DOWN).build()));

        PaymentProvider selected = router.selectHealthyProvider();
        assertNotNull(selected);
        assertEquals(MockPaymentProviderB.MOCK_PROVIDER_B_NAME, selected.getProviderName());

        List<ProviderFailoverEvent> failovers = router.getRecordedFailoverEvents();
        assertFalse(failovers.isEmpty());
        assertEquals(MockPaymentProvider.MOCK_PROVIDER_NAME, failovers.get(0).getPrimaryProvider());
        assertEquals(MockPaymentProviderB.MOCK_PROVIDER_B_NAME, failovers.get(0).getFallbackProvider());
    }

    @Test
    void testCircuitBreakerOpensAndRoutesToFallback() {
        // Force primary provider calls to fail to trigger circuit breaker threshold
        MockPaymentProvider spyPrimary = Mockito.spy(primaryProvider);
        Mockito.doThrow(new RuntimeException("Gateway connection reset")).when(spyPrimary).createPayment(any());

        RazorpayConfig razorpayConfig = Mockito.mock(RazorpayConfig.class);
        when(razorpayConfig.getPaymentProvider()).thenReturn("mock");
        RazorpayProvider razorpayProvider = new RazorpayProvider(razorpayConfig);
        UpiPaymentProvider upiPaymentProvider = new UpiPaymentProvider(0, "merchant@fastpay", "FastPay Store");

        ProviderRouter spyRouter = new ProviderRouter(spyPrimary, secondaryProvider, razorpayProvider, upiPaymentProvider, razorpayConfig, healthRepository, eventPublisher);

        PaymentRequest request = PaymentRequest.builder()
                .paymentId(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .merchantId(UUID.randomUUID())
                .amount(1000L)
                .currency("INR")
                .method("CARD")
                .build();

        // 1st call fails primary -> triggers failover to secondary
        ProviderResponse resp1 = spyRouter.createPayment(request);
        assertTrue(resp1.isSuccess());

        // 2nd call fails primary -> triggers failover
        ProviderResponse resp2 = spyRouter.createPayment(request);
        assertTrue(resp2.isSuccess());

        CircuitBreaker cb = spyRouter.getCircuitBreaker(primaryProvider.getProviderName());
        assertNotNull(cb);

        List<ProviderFailoverEvent> failovers = spyRouter.getRecordedFailoverEvents();
        assertTrue(failovers.size() >= 2);
    }

    @Test
    void testCircuitBreakerTransitionsClosedOpenHalfOpenAndClosedAcrossFailuresAndRecovery() throws Exception {
        AtomicBoolean failPrimary = new AtomicBoolean(true);
        MockPaymentProvider togglePrimary = new MockPaymentProvider() {
            @Override
            public ProviderResponse createPayment(PaymentRequest request) {
                if (failPrimary.get()) {
                    throw new RuntimeException("Simulated upstream 503");
                }
                return super.createPayment(request);
            }
        };

        RazorpayConfig razorpayConfig = Mockito.mock(RazorpayConfig.class);
        when(razorpayConfig.getPaymentProvider()).thenReturn("mock");
        RazorpayProvider razorpayProvider = new RazorpayProvider(razorpayConfig);
        UpiPaymentProvider upiPaymentProvider = new UpiPaymentProvider(0, "merchant@fastpay", "FastPay Store");

        ProviderRouter lifecycleRouter = new ProviderRouter(
                togglePrimary, secondaryProvider, razorpayProvider, upiPaymentProvider,
                razorpayConfig, healthRepository, eventPublisher);

        CircuitBreaker cb = lifecycleRouter.getCircuitBreaker(togglePrimary.getProviderName());
        assertEquals(CircuitBreaker.State.CLOSED, cb.getState());

        PaymentRequest req = PaymentRequest.builder()
                .paymentId(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .merchantId(UUID.randomUUID())
                .amount(15000L)
                .currency("INR")
                .method("CARD")
                .build();

        // 2 primary failures trip the circuit (minimumNumberOfCalls=2, failureRateThreshold=50%)
        assertEquals(MockPaymentProviderB.MOCK_PROVIDER_B_NAME, lifecycleRouter.createPayment(req).getProviderName());
        assertEquals(MockPaymentProviderB.MOCK_PROVIDER_B_NAME, lifecycleRouter.createPayment(req).getProviderName());
        assertEquals(CircuitBreaker.State.OPEN, cb.getState());
        assertFalse(lifecycleRouter.isProviderAvailable(togglePrimary.getProviderName()));

        // Wait past waitDurationInOpenState (2s) with automatic transition enabled -> HALF_OPEN
        Thread.sleep(2200L);
        assertEquals(CircuitBreaker.State.HALF_OPEN, cb.getState());
        assertTrue(lifecycleRouter.isProviderAvailable(togglePrimary.getProviderName()));

        // Primary recovers -> 2 permitted calls in HALF_OPEN succeed -> transitions back to CLOSED
        failPrimary.set(false);
        assertEquals(MockPaymentProvider.MOCK_PROVIDER_NAME, lifecycleRouter.createPayment(req).getProviderName());
        assertEquals(CircuitBreaker.State.HALF_OPEN, cb.getState());
        assertEquals(MockPaymentProvider.MOCK_PROVIDER_NAME, lifecycleRouter.createPayment(req).getProviderName());
        assertEquals(CircuitBreaker.State.CLOSED, cb.getState());
    }

    @Test
    void testProviderHealthEngineTransitionsClosedOpenHalfOpenAndClosedWithOutcomeMetrics() {
        ProviderHealthEngine engine = new ProviderHealthEngine(healthRepository);
        CircuitBreaker cb = engine.getOrCreateCircuitBreaker("PSP_A");
        assertEquals(CircuitBreaker.State.CLOSED, cb.getState());

        engine.recordOutcome("PSP_A", 1200, false, true);
        engine.recordOutcome("PSP_A", 1400, false, false);
        assertEquals(CircuitBreaker.State.OPEN, cb.getState());
        assertEquals("OPEN", engine.getTelemetry("PSP_A").getCircuitBreakerState());

        engine.transitionCircuitBreakerToHalfOpen("PSP_A");
        assertEquals(CircuitBreaker.State.HALF_OPEN, cb.getState());
        assertEquals("HALF_OPEN", engine.getTelemetry("PSP_A").getCircuitBreakerState());

        engine.recordOutcome("PSP_A", 95, true, false);
        engine.recordOutcome("PSP_A", 85, true, false);
        assertEquals(CircuitBreaker.State.CLOSED, cb.getState());
        assertEquals("CLOSED", engine.getTelemetry("PSP_A").getCircuitBreakerState());
    }
}
