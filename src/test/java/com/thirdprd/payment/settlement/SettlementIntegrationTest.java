package com.thirdprd.payment.settlement;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.config.security.JwtService;
import com.thirdprd.payment.ledger.service.LedgerService;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.refund.entity.Refund;
import com.thirdprd.payment.settlement.repository.SettlementRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SettlementIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private SettlementRepository settlementRepository;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private JwtService jwtService;

    private Merchant merchantA;
    private Merchant merchantB;
    private String jwtA;
    private String jwtB;
    private String jwtAdmin;

    @BeforeEach
    void setUp() {
        merchantA = merchantRepository.save(Merchant.builder()
                .name("Settlement Merchant A")
                .email("settle_a_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());
        merchantB = merchantRepository.save(Merchant.builder()
                .name("Settlement Merchant B")
                .email("settle_b_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());

        jwtA = jwtService.generateToken(merchantA.getId(), merchantA.getEmail(), "OWNER");
        jwtB = jwtService.generateToken(merchantB.getId(), merchantB.getEmail(), "OWNER");
        jwtAdmin = jwtService.generateToken(merchantA.getId(), "admin@fastpay.io", "ADMIN");
    }

    @Test
    void settlementAggregatesLedgerSubtractsRefundsAndPreventsDoubleSettlement() throws Exception {
        // 1. Fresh merchant must return empty array (no fake ₹5,000 stub)
        mockMvc.perform(get("/api/v1/merchant/settlements")
                        .header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        // 2. Record 2 successful payments + 1 partial refund in ledger
        Payment p1 = Payment.builder()
                .id(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .merchantId(merchantA.getId())
                .amount(100_000L) // ₹1,000.00 (fee=1800, gst=324, net=97876)
                .currency("INR")
                .status(PaymentStatus.SUCCESS)
                .build();
        Payment p2 = Payment.builder()
                .id(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .merchantId(merchantA.getId())
                .amount(50_000L) // ₹500.00 (fee=900, gst=162, net=48938)
                .currency("INR")
                .status(PaymentStatus.SUCCESS)
                .build();
        Refund r1 = Refund.builder()
                .id(UUID.randomUUID())
                .paymentId(p1.getId())
                .merchantId(merchantA.getId())
                .amount(20_000L) // ₹200.00 refund
                .currency("INR")
                .reason("Partial return")
                .build();

        ledgerService.recordPaymentSuccess(p1, null);
        ledgerService.recordPaymentSuccess(p2, null);
        ledgerService.recordRefund(r1);

        assertEquals(126_814L, ledgerService.getMerchantBalance(merchantA.getId()));

        // 3. Check pending summary
        mockMvc.perform(get("/api/v1/merchant/settlements/summary")
                        .header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.unsettledBalancePaise").value(126_814L));

        // 4. Process settlement payout
        MvcResult payoutResult = mockMvc.perform(post("/api/v1/merchant/settlements")
                        .header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.grossAmount").value(150_000L))
                .andExpect(jsonPath("$.data.fees").value(2_700L))
                .andExpect(jsonPath("$.data.gst").value(486L))
                .andExpect(jsonPath("$.data.refunds").value(20_000L))
                .andExpect(jsonPath("$.data.netAmount").value(126_814L))
                .andExpect(jsonPath("$.data.status").value("PROCESSED"))
                .andReturn();

        JsonNode payoutData = objectMapper.readTree(payoutResult.getResponse().getContentAsString()).path("data");
        String utr = payoutData.path("utr").asText();
        assertFalse(utr.isBlank());

        // Ledger balance is zeroed out by the settlement payout DEBIT
        assertEquals(0L, ledgerService.getMerchantBalance(merchantA.getId()));

        // Repeated GET returns the exact same persisted UTR
        mockMvc.perform(get("/api/v1/merchant/settlements")
                        .header("Authorization", "Bearer " + jwtA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].utr").value(utr));

        // 5. Re-triggering payout immediately must fail (no double settlement)
        mockMvc.perform(post("/api/v1/merchant/settlements")
                        .header("Authorization", "Bearer " + jwtA))
                .andExpect(status().is4xxClientError());

        // 6. Merchant B isolation
        mockMvc.perform(get("/api/v1/merchant/settlements")
                        .header("Authorization", "Bearer " + jwtB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));

        // 7. Subsequent payment settles independently via admin batch endpoint
        Payment p3 = Payment.builder()
                .id(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .merchantId(merchantA.getId())
                .amount(10_000L) // ₹100.00 (fee=180, gst=32, net=9788)
                .currency("INR")
                .status(PaymentStatus.SUCCESS)
                .build();
        ledgerService.recordPaymentSuccess(p3, null);

        mockMvc.perform(post("/api/v1/reconciliation/settlements/run")
                        .header("Authorization", "Bearer " + jwtAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processedCount", org.hamcrest.Matchers.greaterThanOrEqualTo(1)));

        // Re-running batch immediately settles zero remaining entries
        mockMvc.perform(post("/api/v1/reconciliation/settlements/run")
                        .header("Authorization", "Bearer " + jwtAdmin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.processedCount").value(0));

        assertEquals(0L, ledgerService.getMerchantBalance(merchantA.getId()));
        assertEquals(2, settlementRepository.findByMerchantIdOrderBySettlementDateDescCreatedAtDesc(merchantA.getId()).size());
    }
}
