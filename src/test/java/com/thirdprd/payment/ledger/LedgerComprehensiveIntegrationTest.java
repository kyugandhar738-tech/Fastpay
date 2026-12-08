package com.thirdprd.payment.ledger;

import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.ledger.entity.LedgerEntry;
import com.thirdprd.payment.ledger.repository.LedgerRepository;
import com.thirdprd.payment.ledger.service.FeePolicy;
import com.thirdprd.payment.ledger.service.LedgerService;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.refund.entity.Refund;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
class LedgerComprehensiveIntegrationTest {

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private FeePolicy feePolicy;

    @Autowired
    private LedgerRepository ledgerRepository;

    @Autowired
    private MerchantRepository merchantRepository;

    private UUID merchantId;

    @BeforeEach
    void setUp() {
        Merchant merchant = merchantRepository.save(Merchant.builder()
                .name("Ledger Phase7 Store")
                .email("ledger_p7_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());
        merchantId = merchant.getId();
    }

    @Test
    void testFeePolicyExactMinorUnitRounding() {
        FeePolicy.FeeBreakdown standard = feePolicy.calculate(100000L);
        assertEquals(1800L, standard.feePaise());
        assertEquals(324L, standard.gstPaise());
        assertEquals(97876L, standard.netPaise());

        // Odd amount 101 paise -> 101 * 0.018 = 1.818 -> HALF_UP = 2 paise; GST 2 * 0.18 = 0.36 -> 0 paise
        FeePolicy.FeeBreakdown odd = feePolicy.calculate(101L);
        assertEquals(2L, odd.feePaise());
        assertEquals(0L, odd.gstPaise());
        assertEquals(99L, odd.netPaise());

        assertThrows(IllegalArgumentException.class, () -> feePolicy.calculate(0L));
        assertThrows(IllegalStateException.class, () -> feePolicy.calculate(1000L, new BigDecimal("0.95")));
    }

    @Test
    void testConcurrentLedgerMutationsMaintainExactNetBalanceAndBalancedEntries() throws Exception {
        int paymentCount = 10;
        int refundCount = 4;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(paymentCount + refundCount);

        long eachPaymentGross = 50000L; // fee=900, gst=162, net=48938
        long eachRefund = 10000L;

        for (int i = 0; i < paymentCount; i++) {
            pool.submit(() -> {
                try {
                    ready.await();
                    Payment p = Payment.builder()
                            .id(UUID.randomUUID())
                            .orderId(UUID.randomUUID())
                            .merchantId(merchantId)
                            .amount(eachPaymentGross)
                            .currency("INR")
                            .status(PaymentStatus.SUCCESS)
                            .method("CARD")
                            .build();
                    ledgerService.recordPaymentSuccess(p, null);
                } catch (Exception ignored) {
                } finally {
                    done.countDown();
                }
            });
        }

        for (int i = 0; i < refundCount; i++) {
            pool.submit(() -> {
                try {
                    ready.await();
                    Refund r = Refund.builder()
                            .id(UUID.randomUUID())
                            .paymentId(UUID.randomUUID())
                            .merchantId(merchantId)
                            .amount(eachRefund)
                            .currency("INR")
                            .status(PaymentStatus.SUCCESS)
                            .reason("Partial concurrent refund")
                            .build();
                    ledgerService.recordRefund(r);
                } catch (Exception ignored) {
                } finally {
                    done.countDown();
                }
            });
        }

        ready.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS));
        pool.shutdown();

        long expectedNetPerPayment = 50000L - 900L - 162L;
        long expectedBalance = (paymentCount * expectedNetPerPayment) - (refundCount * eachRefund);

        Long actualBalance = ledgerService.getMerchantBalance(merchantId);
        assertEquals(expectedBalance, actualBalance, "Concurrent ledger writes must produce exact balance without drift");

        List<LedgerEntry> entries = ledgerService.getLedgerEntries(merchantId);
        assertEquals(paymentCount * 4 + refundCount, entries.size());
        LedgerEntry lastEntry = entries.get(entries.size() - 1);
        assertEquals(expectedBalance, lastEntry.getBalanceAfter(), "Final entry balanceAfter must equal aggregate merchant balance");
    }
}
