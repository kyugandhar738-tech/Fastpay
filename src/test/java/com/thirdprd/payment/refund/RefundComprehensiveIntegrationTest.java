package com.thirdprd.payment.refund;

import com.thirdprd.payment.common.enums.OrderStatus;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.ledger.service.LedgerService;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.order.entity.Order;
import com.thirdprd.payment.order.repository.OrderRepository;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.provider.PaymentProvider;
import com.thirdprd.payment.provider.dto.*;
import com.thirdprd.payment.refund.dto.CreateRefundRequest;
import com.thirdprd.payment.refund.dto.RefundResponse;
import com.thirdprd.payment.refund.entity.Refund;
import com.thirdprd.payment.refund.repository.RefundRepository;
import com.thirdprd.payment.refund.service.RefundService;
import com.thirdprd.payment.statemachine.PaymentStateMachine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class RefundComprehensiveIntegrationTest {

    @Autowired
    private RefundService refundService;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private PaymentStateMachine stateMachine;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private UUID merchantId;

    @BeforeEach
    void setUp() {
        refundRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();

        Merchant merchant = merchantRepository.findByEmail("refund_phase6@fastpay.io")
                .orElseGet(() -> merchantRepository.save(Merchant.builder()
                        .name("Refund Phase6 Store")
                        .email("refund_phase6@fastpay.io")
                        .status("ACTIVE")
                        .build()));
        merchantId = merchant.getId();
    }

    @Test
    void testConcurrentPartialRefundsNeverExceedPaymentAmount() throws Exception {
        Order order = orderRepository.save(Order.builder()
                .merchantId(merchantId)
                .amount(50000L)
                .currency("INR")
                .status(OrderStatus.PAID)
                .receipt("rcpt_conc_ref_" + UUID.randomUUID())
                .build());

        Payment payment = paymentRepository.save(Payment.builder()
                .orderId(order.getId())
                .merchantId(merchantId)
                .amount(50000L)
                .currency("INR")
                .status(PaymentStatus.SUCCESS)
                .method("CARD")
                .provider("MOCK_PROVIDER")
                .providerPaymentId("pay_mock_conc_ref")
                .build());

        int callers = 5;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(callers);
        List<RefundResponse> successes = Collections.synchronizedList(new ArrayList<>());
        List<Throwable> rejections = Collections.synchronizedList(new ArrayList<>());

        // Each thread tries to refund 20,000 out of 50,000 (at most 2 can fit = 40,000)
        for (int i = 0; i < callers; i++) {
            final String key = "conc-partial-ref-" + i + "-" + UUID.randomUUID();
            pool.submit(() -> {
                try {
                    ready.await();
                    RefundResponse resp = refundService.createRefund(merchantId, payment.getId(), key,
                            CreateRefundRequest.builder().amount(20000L).reason("Partial refund race").build());
                    successes.add(resp);
                } catch (Exception e) {
                    rejections.add(e);
                } finally {
                    done.countDown();
                }
            });
        }

        ready.countDown();
        assertTrue(done.await(20, TimeUnit.SECONDS));
        pool.shutdown();

        assertEquals(2, successes.size(), "At most two 20k refunds can fit inside 50k payment");
        Long totalRefunded = refundRepository.sumSuccessfulRefundAmountByPaymentId(payment.getId());
        assertEquals(40000L, totalRefunded);
    }

    @Test
    void testFailureWithoutErrorCodeTransitionsToRefundFailedAndRetrySucceedsOutsideTx() {
        AtomicBoolean txActiveDuringPspRefund = new AtomicBoolean(true);
        AtomicBoolean shouldFail = new AtomicBoolean(true);

        PaymentProvider customProvider = new PaymentProvider() {
            @Override
            public ProviderResponse createPayment(PaymentRequest request) {
                return null;
            }

            @Override
            public ProviderStatusResponse getStatus(String providerPaymentId) {
                return null;
            }

            @Override
            public ProviderRefundResponse refund(RefundRequest request) {
                txActiveDuringPspRefund.set(TransactionSynchronizationManager.isActualTransactionActive());
                if (shouldFail.get()) {
                    return ProviderRefundResponse.builder()
                            .success(false)
                            .errorCode(null)
                            .errorDescription("Gateway declined refund")
                            .build();
                }
                return ProviderRefundResponse.builder()
                        .success(true)
                        .providerRefundId("rfnd_retry_ok")
                        .build();
            }

            @Override
            public boolean isHealthy() {
                return true;
            }

            @Override
            public String getProviderName() {
                return "CUSTOM_REFUND_PSP";
            }
        };

        RefundService isolatedService = new RefundService(paymentRepository, refundRepository, customProvider, stateMachine);
        org.springframework.test.util.ReflectionTestUtils.setField(isolatedService, "ledgerService", ledgerService);
        org.springframework.test.util.ReflectionTestUtils.setField(isolatedService, "transactionTemplate", transactionTemplate);

        Order order = orderRepository.save(Order.builder()
                .merchantId(merchantId)
                .amount(30000L)
                .currency("INR")
                .status(OrderStatus.PAID)
                .receipt("rcpt_ref_fail_" + UUID.randomUUID())
                .build());

        Payment payment = paymentRepository.save(Payment.builder()
                .orderId(order.getId())
                .merchantId(merchantId)
                .amount(30000L)
                .currency("INR")
                .status(PaymentStatus.SUCCESS)
                .method("CARD")
                .provider("CUSTOM_REFUND_PSP")
                .providerPaymentId("pay_ref_fail_1")
                .build());

        // 1. Failure with null errorCode MUST mark REFUND_FAILED (not falsely REFUND_PENDING)
        RefundResponse failed = isolatedService.createRefund(merchantId, payment.getId(), "ref-fail-1",
                CreateRefundRequest.builder().amount(30000L).reason("Customer cancel").build());
        assertFalse(txActiveDuringPspRefund.get(), "Provider refund HTTP call must run outside DB transaction");
        assertEquals(PaymentStatus.REFUND_FAILED, failed.getStatus());
        assertEquals(PaymentStatus.REFUND_FAILED, paymentRepository.findById(payment.getId()).orElseThrow().getStatus());

        // 2. Subsequent retry on REFUND_FAILED succeeds cleanly
        shouldFail.set(false);
        RefundResponse retried = isolatedService.createRefund(merchantId, payment.getId(), "ref-retry-2",
                CreateRefundRequest.builder().amount(30000L).reason("Customer cancel retry").build());
        assertEquals(PaymentStatus.SUCCESS, retried.getStatus());
        assertEquals(PaymentStatus.REFUNDED, paymentRepository.findById(payment.getId()).orElseThrow().getStatus());
    }

    @Test
    void testPendingRefundAsyncWebhookSettlementUpdatesPaymentAndLedger() {
        Order order = orderRepository.save(Order.builder()
                .merchantId(merchantId)
                .amount(25000L)
                .currency("INR")
                .status(OrderStatus.PAID)
                .receipt("rcpt_ref_async_" + UUID.randomUUID())
                .build());

        Payment payment = paymentRepository.save(Payment.builder()
                .orderId(order.getId())
                .merchantId(merchantId)
                .amount(25000L)
                .currency("INR")
                .status(PaymentStatus.REFUND_PENDING)
                .method("CARD")
                .provider("RAZORPAY")
                .providerPaymentId("pay_async_ref_1")
                .build());

        Refund pendingRefund = refundRepository.save(Refund.builder()
                .paymentId(payment.getId())
                .merchantId(merchantId)
                .amount(25000L)
                .status(PaymentStatus.REFUND_PENDING)
                .providerRefundId("rfnd_rzp_async_1")
                .idempotencyKey("idem_async_ref_1")
                .build());

        RefundResponse settled = refundService.processRefundStatusUpdate(
                "rfnd_rzp_async_1", PaymentStatus.SUCCESS, null, null).orElseThrow();
        assertEquals(PaymentStatus.SUCCESS, settled.getStatus());
        assertEquals(PaymentStatus.REFUNDED, paymentRepository.findById(payment.getId()).orElseThrow().getStatus());
        assertTrue(ledgerService.getMerchantBalance(merchantId) < 0, "Refund debit entry must be posted on async confirmation");
    }
}
