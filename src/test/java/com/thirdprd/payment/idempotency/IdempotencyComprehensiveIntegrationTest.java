package com.thirdprd.payment.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.enums.OrderStatus;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.common.exception.ServiceUnavailableException;
import com.thirdprd.payment.idempotency.entity.IdempotencyKey;
import com.thirdprd.payment.idempotency.repository.IdempotencyKeyRepository;
import com.thirdprd.payment.idempotency.service.IdempotencyService;
import com.thirdprd.payment.idempotency.service.RedisIdempotencyLockService;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.entity.MerchantApiKey;
import com.thirdprd.payment.merchant.repository.MerchantApiKeyRepository;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.order.dto.CreateOrderRequest;
import com.thirdprd.payment.order.entity.Order;
import com.thirdprd.payment.order.repository.OrderRepository;
import com.thirdprd.payment.payment.dto.CreatePaymentRequest;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.refund.dto.CreateRefundRequest;
import com.thirdprd.payment.refund.entity.Refund;
import com.thirdprd.payment.refund.repository.RefundRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class IdempotencyComprehensiveIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private IdempotencyService idempotencyService;

    @Autowired
    private IdempotencyKeyRepository idempotencyKeyRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private MerchantApiKeyRepository apiKeyRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private ObjectMapper objectMapper;

    private String apiKey;
    private UUID merchantId;

    @BeforeEach
    void setUp() {
        refundRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        idempotencyKeyRepository.deleteAll();
        apiKeyRepository.deleteAll();
        merchantRepository.deleteAll();

        Merchant merchant = merchantRepository.save(Merchant.builder()
                .name("Idempotency Suite Merchant")
                .email("idem_suite_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());
        merchantId = merchant.getId();

        apiKey = "rzp_test_idem_" + UUID.randomUUID().toString().replace("-", "");
        apiKeyRepository.save(MerchantApiKey.builder()
                .merchantId(merchantId)
                .keyId(apiKey)
                .keySecretHash("secret_hash")
                .isTestMode(true)
                .build());
    }

    @Test
    void testRedisUnavailableStrictAndFallbackModes() {
        StringRedisTemplate brokenRedis = Mockito.mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = Mockito.mock(ValueOperations.class);
        when(brokenRedis.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any()))
                .thenThrow(new RedisConnectionFailureException("Redis offline"));

        RedisIdempotencyLockService lockService = new RedisIdempotencyLockService(brokenRedis);

        // 1. Strict mode rejects lock acquisition with ServiceUnavailableException
        lockService.setLocalLockFallbackAllowed(false);
        assertThrows(ServiceUnavailableException.class, () ->
                lockService.acquireLockWithToken("lock:test:strict", 15));

        // 2. Fallback mode falls back to local ReentrantLock safely
        lockService.setLocalLockFallbackAllowed(true);
        String token = lockService.acquireLockWithToken("lock:test:fallback", 15);
        assertNotNull(token);
        assertFalse(lockService.releaseLockWithToken("lock:test:fallback", "wrong-token"));
        assertTrue(lockService.releaseLockWithToken("lock:test:fallback", token));
    }

    @Test
    void testSameKeyDifferentPayloadThrows409AcrossEndpoints() throws Exception {
        String orderKey = "idem-ord-conflict-" + UUID.randomUUID();
        CreateOrderRequest orderReq1 = CreateOrderRequest.builder().amount(10000L).currency("INR").receipt("rcpt_1").build();
        CreateOrderRequest orderReq2 = CreateOrderRequest.builder().amount(20000L).currency("INR").receipt("rcpt_2").build();

        MvcResult ordRes = mockMvc.perform(post("/api/v1/orders")
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Idempotency-Key", orderKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(orderReq1)))
                .andExpect(status().isCreated())
                .andReturn();

        mockMvc.perform(post("/api/v1/orders")
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Idempotency-Key", orderKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(orderReq2)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code", is("IDEMPOTENCY_CONFLICT")));

        UUID orderId = UUID.fromString(objectMapper.readTree(ordRes.getResponse().getContentAsString()).path("data").path("id").asText());

        String payKey = "idem-pay-conflict-" + UUID.randomUUID();
        CreatePaymentRequest payReq1 = CreatePaymentRequest.builder().orderId(orderId).method("CARD").build();
        CreatePaymentRequest payReq2 = CreatePaymentRequest.builder().orderId(orderId).method("UPI").build();

        mockMvc.perform(post("/api/v1/payments")
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Idempotency-Key", payKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payReq1)))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/payments")
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Idempotency-Key", payKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payReq2)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code", is("IDEMPOTENCY_CONFLICT")));
    }

    @Test
    void testConcurrentDifferentKeysCreateDistinctOrdersAndPayments() throws Exception {
        int count = 5;
        ExecutorService pool = Executors.newFixedThreadPool(count);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<UUID>> futures = new ArrayList<>();

        for (int i = 0; i < count; i++) {
            final int idx = i;
            futures.add(pool.submit(() -> {
                start.await();
                CreateOrderRequest req = CreateOrderRequest.builder()
                        .amount(15000L + idx * 100L)
                        .currency("INR")
                        .receipt("rcpt_diff_" + idx)
                        .build();
                MvcResult res = mockMvc.perform(post("/api/v1/orders")
                                .header("Authorization", "Bearer " + apiKey)
                                .header("Idempotency-Key", "diff-key-" + idx + "-" + UUID.randomUUID())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(req)))
                        .andExpect(status().isCreated())
                        .andReturn();
                return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("id").asText());
            }));
        }

        start.countDown();
        java.util.Set<UUID> orderIds = new java.util.HashSet<>();
        for (Future<UUID> f : futures) {
            orderIds.add(f.get(15, TimeUnit.SECONDS));
        }
        pool.shutdown();

        assertEquals(count, orderIds.size(), "Each distinct idempotency key must produce a distinct Order");
    }

    @Test
    void testCrashRecoveryAfterDbCommitWithoutLockTokenForPaymentAndRefund() throws Exception {
        // Setup Order & Payment committed BEFORE idempotency record completed (responseBody == null)
        Order order = orderRepository.save(Order.builder()
                .merchantId(merchantId)
                .amount(50000L)
                .currency("INR")
                .status(OrderStatus.PAID)
                .receipt("rcpt_crash_" + UUID.randomUUID())
                .build());

        String payCrashKey = "crash-pay-" + UUID.randomUUID();
        Payment committedPayment = paymentRepository.save(Payment.builder()
                .orderId(order.getId())
                .merchantId(merchantId)
                .amount(50000L)
                .currency("INR")
                .status(PaymentStatus.SUCCESS)
                .method("CARD")
                .idempotencyKey(payCrashKey)
                .provider("MOCK_PROVIDER")
                .providerPaymentId("pay_crash_123")
                .build());

        CreatePaymentRequest payReq = CreatePaymentRequest.builder()
                .orderId(order.getId())
                .method("CARD")
                .build();
        String payHash = idempotencyService.computeHash(objectMapper.writeValueAsString(payReq));
        idempotencyKeyRepository.save(IdempotencyKey.builder()
                .merchantId(merchantId)
                .idempotencyKey(payCrashKey)
                .requestHash(payHash)
                .responseBody(null)
                .statusCode(null)
                .build());

        // Hold lock from a SEPARATE thread so local ReentrantLock fallback is genuinely contested (lockToken == null in caller)
        ExecutorService lockHolder = Executors.newSingleThreadExecutor();
        CountDownLatch lockAcquired = new CountDownLatch(1);
        CountDownLatch releaseLock = new CountDownLatch(1);
        Future<?> payLockFuture = lockHolder.submit(() -> {
            String token = idempotencyService.acquireIdempotencyLockWithToken(merchantId, payCrashKey, 30);
            assertNotNull(token);
            lockAcquired.countDown();
            try {
                releaseLock.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            } finally {
                idempotencyService.releaseIdempotencyLockWithToken(merchantId, payCrashKey, token);
            }
        });
        assertTrue(lockAcquired.await(5, TimeUnit.SECONDS));
        try {
            mockMvc.perform(post("/api/v1/payments")
                            .header("Authorization", "Bearer " + apiKey)
                            .header("Idempotency-Key", payCrashKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(payReq)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.data.id", is(committedPayment.getId().toString())))
                    .andExpect(jsonPath("$.data.status", is("SUCCESS")));
        } finally {
            releaseLock.countDown();
            payLockFuture.get(5, TimeUnit.SECONDS);
        }

        // Same crash recovery check for Refund when IdempotencyKey remained unfinished after Refund DB commit
        String refCrashKey = "crash-ref-" + UUID.randomUUID();
        Refund committedRefund = refundRepository.save(Refund.builder()
                .paymentId(committedPayment.getId())
                .merchantId(merchantId)
                .amount(10000L)
                .reason("crash recovery")
                .status(PaymentStatus.SUCCESS)
                .idempotencyKey(refCrashKey)
                .build());

        CreateRefundRequest refReq = new CreateRefundRequest(10000L, "crash recovery");
        java.util.Map<String, Object> hashEnvelope = new java.util.LinkedHashMap<>();
        hashEnvelope.put("paymentId", committedPayment.getId());
        hashEnvelope.put("request", refReq);
        String refHash = idempotencyService.computeHash(objectMapper.writeValueAsString(hashEnvelope));
        idempotencyKeyRepository.save(IdempotencyKey.builder()
                .merchantId(merchantId)
                .idempotencyKey(refCrashKey)
                .requestHash(refHash)
                .responseBody(null)
                .statusCode(null)
                .build());

        CountDownLatch refLockAcquired = new CountDownLatch(1);
        CountDownLatch releaseRefLock = new CountDownLatch(1);
        Future<?> refLockFuture = lockHolder.submit(() -> {
            String token = idempotencyService.acquireIdempotencyLockWithToken(merchantId, refCrashKey, 30);
            assertNotNull(token);
            refLockAcquired.countDown();
            try {
                releaseRefLock.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            } finally {
                idempotencyService.releaseIdempotencyLockWithToken(merchantId, refCrashKey, token);
            }
        });
        assertTrue(refLockAcquired.await(5, TimeUnit.SECONDS));
        try {
            mockMvc.perform(post("/api/v1/payments/" + committedPayment.getId() + "/refunds")
                            .header("Authorization", "Bearer " + apiKey)
                            .header("Idempotency-Key", refCrashKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(refReq)))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.data.id", is(committedRefund.getId().toString())))
                    .andExpect(jsonPath("$.data.status", is("SUCCESS")));
        } finally {
            releaseRefLock.countDown();
            refLockFuture.get(5, TimeUnit.SECONDS);
            lockHolder.shutdown();
        }
    }
}
