package com.thirdprd.payment.payment;

import com.thirdprd.payment.common.enums.OrderStatus;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.order.dto.CreateOrderRequest;
import com.thirdprd.payment.order.dto.OrderResponse;
import com.thirdprd.payment.order.entity.Order;
import com.thirdprd.payment.order.repository.OrderRepository;
import com.thirdprd.payment.order.service.OrderService;
import com.thirdprd.payment.payment.dto.CreatePaymentRequest;
import com.thirdprd.payment.payment.dto.PaymentResponse;
import com.thirdprd.payment.payment.repository.PaymentAttemptRepository;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.payment.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class PaymentLifecycleValidationIntegrationTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private PaymentAttemptRepository attemptRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    private UUID merchantId;

    @BeforeEach
    void setUp() {
        Merchant merchant = merchantRepository.findByEmail("lifecycle_test@fastpay.io")
                .orElseGet(() -> merchantRepository.save(Merchant.builder()
                        .name("Lifecycle Validation Store")
                        .email("lifecycle_test@fastpay.io")
                        .status("ACTIVE")
                        .build()));
        merchantId = merchant.getId();
    }

    @Test
    void testUnsupportedCurrencyRejectedOnOrderCreation() {
        CreateOrderRequest req = CreateOrderRequest.builder()
                .amount(50000L)
                .currency("USD")
                .receipt("rcpt_usd_" + UUID.randomUUID())
                .build();

        assertThrows(BusinessException.class, () -> orderService.createOrder(merchantId, req));
    }

    @Test
    void testCurrencyMismatchRejectedOnPaymentCreation() {
        OrderResponse order = orderService.createOrder(merchantId, CreateOrderRequest.builder()
                .amount(50000L)
                .currency("INR")
                .receipt("rcpt_curr_" + UUID.randomUUID())
                .build());

        CreatePaymentRequest badCurrencyReq = CreatePaymentRequest.builder()
                .orderId(order.getId())
                .method("CARD")
                .currency("EUR")
                .build();

        assertThrows(BusinessException.class, () ->
                paymentService.createPayment(merchantId, "idem-curr-" + UUID.randomUUID(), badCurrencyReq));
    }

    @Test
    void testExpiredOrderRejectedOnPaymentCreation() {
        Order expiredByTimestamp = orderRepository.save(Order.builder()
                .merchantId(merchantId)
                .amount(50000L)
                .currency("INR")
                .status(OrderStatus.CREATED)
                .receipt("rcpt_exp_ts_" + UUID.randomUUID())
                .expiresAt(Instant.now().minus(5, ChronoUnit.MINUTES))
                .build());

        CreatePaymentRequest req1 = CreatePaymentRequest.builder()
                .orderId(expiredByTimestamp.getId())
                .method("CARD")
                .build();
        assertThrows(BusinessException.class, () ->
                paymentService.createPayment(merchantId, "idem-exp1-" + UUID.randomUUID(), req1));

        Order expiredByStatus = orderRepository.save(Order.builder()
                .merchantId(merchantId)
                .amount(50000L)
                .currency("INR")
                .status(OrderStatus.EXPIRED)
                .receipt("rcpt_exp_st_" + UUID.randomUUID())
                .expiresAt(Instant.now().plus(15, ChronoUnit.MINUTES))
                .build());

        CreatePaymentRequest req2 = CreatePaymentRequest.builder()
                .orderId(expiredByStatus.getId())
                .method("CARD")
                .build();
        assertThrows(BusinessException.class, () ->
                paymentService.createPayment(merchantId, "idem-exp2-" + UUID.randomUUID(), req2));
    }

    @Test
    void testConcurrentDistinctKeysOnSameOrderAllowOnlySinglePayment() throws Exception {
        OrderResponse order = orderService.createOrder(merchantId, CreateOrderRequest.builder()
                .amount(75000L)
                .currency("INR")
                .receipt("rcpt_race_" + UUID.randomUUID())
                .build());

        int threads = 12;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        List<PaymentResponse> successes = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger rejections = new AtomicInteger(0);

        for (int i = 0; i < threads; i++) {
            final String uniqueKey = "race-key-" + i + "-" + UUID.randomUUID();
            executor.submit(() -> {
                try {
                    ready.await();
                    PaymentResponse resp = paymentService.createPayment(merchantId, uniqueKey, CreatePaymentRequest.builder()
                            .orderId(order.getId())
                            .method("CARD")
                            .currency("INR")
                            .build());
                    successes.add(resp);
                } catch (Exception e) {
                    errors.add(e);
                    rejections.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        ready.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS));
        executor.shutdown();

        Order reloadedOrder = orderRepository.findById(order.getId()).orElse(null);
        assertEquals(1, successes.size(),
                "Expected 1 winner but order=" + (reloadedOrder != null ? reloadedOrder.getStatus() + ", expiresAt=" + reloadedOrder.getExpiresAt() + ", now=" + Instant.now() : "null")
                        + ", errors=" + errors.stream().map(Throwable::getMessage).toList());
        assertEquals(threads - 1, rejections.get(), "All competing attempts on the same Order must be rejected");
        assertEquals(PaymentStatus.SUCCESS, successes.get(0).getStatus());
        assertEquals(1, attemptRepository.findByPaymentIdOrderByStartedAtAsc(successes.get(0).getId()).size());
    }
}
