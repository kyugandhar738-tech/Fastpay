package com.thirdprd.payment.reconciliation;

import com.thirdprd.payment.common.enums.OrderStatus;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.order.entity.Order;
import com.thirdprd.payment.order.repository.OrderRepository;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentEventRepository;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.provider.PaymentProvider;
import com.thirdprd.payment.provider.dto.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class PaymentReconciliationSchedulerIntegrationTest {

    @Autowired
    private PaymentReconciliationScheduler reconciliationScheduler;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private PaymentEventRepository paymentEventRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private com.thirdprd.payment.payment.service.PaymentService paymentService;

    private UUID merchantId;

    @BeforeEach
    void setUp() {
        paymentEventRepository.deleteAll();
        paymentRepository.deleteAll();
        orderRepository.deleteAll();

        Merchant merchant = merchantRepository.findByEmail("recon_phase5@fastpay.io")
                .orElseGet(() -> merchantRepository.save(Merchant.builder()
                        .name("Recon Phase5 Store")
                        .email("recon_phase5@fastpay.io")
                        .status("ACTIVE")
                        .build()));
        merchantId = merchant.getId();
    }

    @Test
    void testNoActiveDbTransactionDuringProviderInquiry() {
        AtomicBoolean txActiveDuringInquiry = new AtomicBoolean(true);
        PaymentProvider probeProvider = new PaymentProvider() {
            @Override
            public ProviderResponse createPayment(PaymentRequest request) {
                return null;
            }

            @Override
            public ProviderStatusResponse getStatus(String providerPaymentId) {
                txActiveDuringInquiry.set(TransactionSynchronizationManager.isActualTransactionActive());
                return ProviderStatusResponse.builder()
                        .providerPaymentId(providerPaymentId)
                        .status(PaymentStatus.SUCCESS)
                        .build();
            }

            @Override
            public ProviderRefundResponse refund(RefundRequest request) {
                return null;
            }

            @Override
            public boolean isHealthy() {
                return true;
            }

            @Override
            public String getProviderName() {
                return "TX_PROBE_PSP";
            }
        };

        PaymentReconciliationScheduler isolatedScheduler = new PaymentReconciliationScheduler(
                paymentService, probeProvider, List.of(probeProvider), 2L
        );
        org.springframework.test.util.ReflectionTestUtils.setField(isolatedScheduler, "paymentRepository", paymentRepository);

        Order order = orderRepository.save(Order.builder()
                .merchantId(merchantId)
                .amount(25000L)
                .currency("INR")
                .status(OrderStatus.ATTEMPTED)
                .receipt("rcpt_probe_" + UUID.randomUUID())
                .build());

        Payment payment = paymentRepository.save(Payment.builder()
                .orderId(order.getId())
                .merchantId(merchantId)
                .amount(25000L)
                .currency("INR")
                .status(PaymentStatus.PROCESSING)
                .method("CARD")
                .provider("TX_PROBE_PSP")
                .providerPaymentId("pay_probe_1")
                .updatedAt(Instant.now().minus(5, ChronoUnit.MINUTES))
                .build());

        boolean updated = isolatedScheduler.reconcileSinglePayment(payment.getId());
        assertTrue(updated);
        assertFalse(txActiveDuringInquiry.get(), "PSP HTTP inquiry must NOT execute inside an active DB transaction");

        Payment saved = paymentRepository.findById(payment.getId()).orElseThrow();
        assertEquals(PaymentStatus.SUCCESS, saved.getStatus());
    }

    @Test
    void testReconcileViaRazorpayOrderIdAndStaleMissingRefAndBoundedRetries() {
        // 1. Stuck payment with razorpayOrderId fallback (providerPaymentId == null)
        Order rzpOrder = orderRepository.save(Order.builder()
                .merchantId(merchantId)
                .amount(30000L)
                .currency("INR")
                .status(OrderStatus.ATTEMPTED)
                .receipt("rcpt_rzp_fallback_" + UUID.randomUUID())
                .build());

        String rzpOrderRef = "order_rzp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        Payment rzpPayment = Payment.builder()
                .orderId(rzpOrder.getId())
                .merchantId(merchantId)
                .amount(30000L)
                .currency("INR")
                .status(PaymentStatus.PENDING)
                .method("CARD")
                .provider("MOCK_PROVIDER")
                .providerPaymentId(null)
                .updatedAt(Instant.now().minus(5, ChronoUnit.MINUTES))
                .build();
        rzpPayment.setRazorpayOrderId(rzpOrderRef);
        rzpPayment = paymentRepository.save(rzpPayment);

        // 2. Stale PROCESSING payment with NO providerPaymentId AND NO razorpayOrderId older than 20 minutes
        Order staleOrder = orderRepository.save(Order.builder()
                .merchantId(merchantId)
                .amount(40000L)
                .currency("INR")
                .status(OrderStatus.ATTEMPTED)
                .receipt("rcpt_stale_" + UUID.randomUUID())
                .build());

        Payment stalePayment = Payment.builder()
                .orderId(staleOrder.getId())
                .merchantId(merchantId)
                .amount(40000L)
                .currency("INR")
                .status(PaymentStatus.PROCESSING)
                .method("CARD")
                .provider("MOCK_PROVIDER")
                .providerPaymentId(null)
                .updatedAt(Instant.now().minus(25, ChronoUnit.MINUTES))
                .build();
        stalePayment.setRazorpayOrderId(null);
        stalePayment = paymentRepository.save(stalePayment);

        // 3. Payment already at max reconciliation attempts must not be picked up
        Order exhaustedOrder = orderRepository.save(Order.builder()
                .merchantId(merchantId)
                .amount(50000L)
                .currency("INR")
                .status(OrderStatus.ATTEMPTED)
                .receipt("rcpt_exhausted_" + UUID.randomUUID())
                .build());

        Payment exhaustedPayment = Payment.builder()
                .orderId(exhaustedOrder.getId())
                .merchantId(merchantId)
                .amount(50000L)
                .currency("INR")
                .status(PaymentStatus.UNKNOWN)
                .method("CARD")
                .provider("MOCK_PROVIDER")
                .providerPaymentId("pay_exhausted_1")
                .updatedAt(Instant.now().minus(10, ChronoUnit.MINUTES))
                .build();
        exhaustedPayment.setReconciliationAttempts(5);
        exhaustedPayment = paymentRepository.save(exhaustedPayment);

        Map<String, Object> summary = reconciliationScheduler.reconcileNow();
        assertEquals(2, summary.get("checked"), "Exhausted payment must be excluded from eligible batch");
        assertEquals(2, summary.get("updated"));

        Payment updatedRzp = paymentRepository.findById(rzpPayment.getId()).orElseThrow();
        assertEquals(PaymentStatus.SUCCESS, updatedRzp.getStatus());

        Payment updatedStale = paymentRepository.findById(stalePayment.getId()).orElseThrow();
        assertEquals(PaymentStatus.FAILED, updatedStale.getStatus());
        assertEquals("RECONCILIATION_STALE_NO_PROVIDER_REF", updatedStale.getErrorCode());

        Payment untouchedExhausted = paymentRepository.findById(exhaustedPayment.getId()).orElseThrow();
        assertEquals(PaymentStatus.UNKNOWN, untouchedExhausted.getStatus());
    }
}
