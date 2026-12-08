package com.thirdprd.payment.dispute;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.config.security.JwtService;
import com.thirdprd.payment.ledger.service.LedgerService;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DisputeIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private JwtService jwtService;

    private Merchant merchantA;
    private Merchant merchantB;
    private String jwtA;
    private String jwtB;

    @BeforeEach
    void setUp() {
        merchantA = merchantRepository.save(Merchant.builder()
                .name("Dispute Merchant A")
                .email("dispute_a_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());
        merchantB = merchantRepository.save(Merchant.builder()
                .name("Dispute Merchant B")
                .email("dispute_b_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());

        jwtA = jwtService.generateToken(merchantA.getId(), merchantA.getEmail(), "OWNER");
        jwtB = jwtService.generateToken(merchantB.getId(), merchantB.getEmail(), "OWNER");
    }

    @Test
    void fullDisputeLifecycleWonAndLostUpdatesPaymentStateAndLedgerHoldsSafely() throws Exception {
        // Payment 1: ₹1,000.00 -> net 97,876 paise
        Payment p1 = paymentRepository.save(Payment.builder()
                .orderId(UUID.randomUUID())
                .merchantId(merchantA.getId())
                .amount(100_000L)
                .currency("INR")
                .status(PaymentStatus.SUCCESS)
                .method("CARD")
                .provider("razorpay")
                .build());
        ledgerService.recordPaymentSuccess(p1, null);
        assertEquals(97_876L, ledgerService.getMerchantBalance(merchantA.getId()));

        // Cross-merchant open attempt blocked
        mockMvc.perform(post("/api/v1/merchant/disputes")
                        .header("Authorization", "Bearer " + jwtB)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "paymentId", p1.getId().toString(),
                                "amount", 100_000L,
                                "reason", "UNAUTHORIZED_TEST"
                        ))))
                .andExpect(status().isUnauthorized());

        // Open dispute for p1 -> places 100,000 hold debit & sets PaymentStatus.DISPUTED
        MvcResult openRes = mockMvc.perform(post("/api/v1/merchant/disputes")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "paymentId", p1.getId().toString(),
                                "amount", 100_000L,
                                "reason", "PRODUCT_NOT_RECEIVED"
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("NEEDS_RESPONSE"))
                .andReturn();

        JsonNode d1Data = objectMapper.readTree(openRes.getResponse().getContentAsString()).path("data");
        String d1Id = d1Data.path("disputeId").asText();

        assertEquals(PaymentStatus.DISPUTED, paymentRepository.findById(p1.getId()).orElseThrow().getStatus());
        assertEquals(-2_124L, ledgerService.getMerchantBalance(merchantA.getId()));

        // Submit evidence
        mockMvc.perform(post("/api/v1/merchant/disputes/" + d1Id + "/respond")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "evidenceText", "Signed courier POD #AWB99887766"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("UNDER_REVIEW"))
                .andExpect(jsonPath("$.data.evidenceSubmitted").value("Signed courier POD #AWB99887766"));

        // Resolve WON -> credits back 100,000 hold and restores PaymentStatus.SUCCESS
        mockMvc.perform(post("/api/v1/merchant/disputes/" + d1Id + "/resolve")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "outcome", "WON",
                                "resolutionNotes", "Customer confirmed delivery"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("WON"))
                .andExpect(jsonPath("$.data.resolutionNotes").value("Customer confirmed delivery"));

        assertEquals(PaymentStatus.SUCCESS, paymentRepository.findById(p1.getId()).orElseThrow().getStatus());
        assertEquals(97_876L, ledgerService.getMerchantBalance(merchantA.getId()));

        // Re-resolving or submitting evidence after WON rejected
        mockMvc.perform(post("/api/v1/merchant/disputes/" + d1Id + "/resolve")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"WON\"}"))
                .andExpect(status().is4xxClientError());

        mockMvc.perform(post("/api/v1/merchant/disputes/" + d1Id + "/respond")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"evidenceText\":\"late evidence\"}"))
                .andExpect(status().is4xxClientError());

        // Payment 2: ₹500.00 -> net 48,938 paise, disputed & LOST
        Payment p2 = paymentRepository.save(Payment.builder()
                .orderId(UUID.randomUUID())
                .merchantId(merchantA.getId())
                .amount(50_000L)
                .currency("INR")
                .status(PaymentStatus.SUCCESS)
                .method("UPI")
                .provider("mock")
                .build());
        ledgerService.recordPaymentSuccess(p2, null);

        MvcResult openP2 = mockMvc.perform(post("/api/v1/merchant/disputes")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "paymentId", p2.getId().toString(),
                                "amount", 50_000L,
                                "reason", "FRAUDULENT"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String d2Id = objectMapper.readTree(openP2.getResponse().getContentAsString()).path("data").path("disputeId").asText();

        mockMvc.perform(post("/api/v1/merchant/disputes/" + d2Id + "/resolve")
                        .header("Authorization", "Bearer " + jwtA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"outcome\":\"LOST\",\"resolutionNotes\":\"Insufficient 3DS proof\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("LOST"));

        assertEquals(PaymentStatus.DISPUTED, paymentRepository.findById(p2.getId()).orElseThrow().getStatus());
        // Balance = 97876 + 48938 - 50000 = 96814
        assertEquals(96_814L, ledgerService.getMerchantBalance(merchantA.getId()));
    }
}
