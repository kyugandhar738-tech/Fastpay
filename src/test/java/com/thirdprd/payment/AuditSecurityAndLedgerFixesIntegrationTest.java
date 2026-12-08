package com.thirdprd.payment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.config.security.JwtService;
import com.thirdprd.payment.ledger.entity.LedgerEntry;
import com.thirdprd.payment.ledger.repository.LedgerRepository;
import com.thirdprd.payment.ledger.service.LedgerService;
import com.thirdprd.payment.outbox.entity.OutboxEvent;
import com.thirdprd.payment.outbox.repository.OutboxEventRepository;
import com.thirdprd.payment.payment.event.PaymentCreatedEvent;
import com.thirdprd.payment.payment.event.PaymentEventPublisher;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.entity.MerchantApiKey;
import com.thirdprd.payment.merchant.repository.MerchantApiKeyRepository;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.order.dto.CreateOrderRequest;
import com.thirdprd.payment.payment.dto.CreatePaymentRequest;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.provider.PaymentProvider;
import com.thirdprd.payment.provider.dto.ProviderRefundResponse;
import com.thirdprd.payment.refund.dto.CreateRefundRequest;
import com.thirdprd.payment.refund.service.RefundService;
import com.thirdprd.payment.user.entity.User;
import com.thirdprd.payment.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuditSecurityAndLedgerFixesIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private MerchantApiKeyRepository apiKeyRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private LedgerRepository ledgerRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private PaymentEventPublisher paymentEventPublisher;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private ObjectMapper objectMapper;

    private Merchant merchantA;
    private Merchant merchantB;
    private String apiKeyA;
    private String jwtMerchantA;
    private String jwtAdmin;

    @BeforeEach
    void setUp() {
        apiKeyRepository.deleteAll();
        userRepository.deleteAll();

        merchantA = merchantRepository.save(Merchant.builder()
                .name("Audit Merchant A")
                .email("audit_a_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());

        merchantB = merchantRepository.save(Merchant.builder()
                .name("Audit Merchant B")
                .email("audit_b_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());

        apiKeyA = "rzp_test_audit_" + UUID.randomUUID().toString().replace("-", "");
        apiKeyRepository.save(MerchantApiKey.builder()
                .merchantId(merchantA.getId())
                .keyId(apiKeyA)
                .keySecretHash("secret")
                .isTestMode(true)
                .build());

        jwtMerchantA = jwtService.generateToken(merchantA.getId(), merchantA.getEmail(), "MERCHANT");
        jwtAdmin = jwtService.generateToken(merchantA.getId(), "admin@fastpay.io", "ADMIN");
    }

    @Test
    void testLedgerDoesNotDoubleCountMerchantBalance() {
        Payment payment = Payment.builder()
                .id(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .merchantId(merchantA.getId())
                .amount(100000L) // ₹1,000.00
                .currency("INR")
                .status(PaymentStatus.SUCCESS)
                .method("CARD")
                .build();

        ledgerService.recordPaymentSuccess(payment, null);

        // 100000 - 1800 (1.8% fee) - 324 (18% GST on 1800) = 97876 paise
        Long balance = ledgerService.getMerchantBalance(merchantA.getId());
        assertEquals(97876L, balance, "Net merchant balance must equal gross - fee - gst without double-counting NET_SETTLEMENT");
    }

    @Test
    void testLedgerCrossMerchantAccessRejected() throws Exception {
        mockMvc.perform(get("/api/v1/ledger"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.error.message").exists())
                .andExpect(jsonPath("$.error.description").exists())
                .andExpect(jsonPath("$.timestamp").exists());

        mockMvc.perform(get("/api/v1/ledger")
                        .param("merchantId", merchantB.getId().toString())
                        .header("Authorization", "Bearer " + jwtMerchantA))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.error.message").value("Cannot access another merchant's ledger"))
                .andExpect(jsonPath("$.error.description").value("Cannot access another merchant's ledger"))
                .andExpect(jsonPath("$.timestamp").exists());

        mockMvc.perform(get("/api/v1/ledger")
                        .header("Authorization", "Bearer " + jwtMerchantA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.merchantId").value(merchantA.getId().toString()))
                .andExpect(jsonPath("$.merchantId").value(merchantA.getId().toString()))
                .andExpect(jsonPath("$.netBalance").exists())
                .andExpect(jsonPath("$.data.netBalance").exists())
                .andExpect(jsonPath("$.timestamp").exists());
    }

    @Test
    void testAdminAndExternalPaymentEndpointsEnforceAuthAndRoles() throws Exception {
        mockMvc.perform(get("/api/payments"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/admin/simulations/reset")
                        .header("Authorization", "Bearer " + jwtMerchantA))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.error.message").exists())
                .andExpect(jsonPath("$.error.description").exists())
                .andExpect(jsonPath("$.timestamp").exists());

        mockMvc.perform(post("/api/v1/reconciliation/run")
                        .header("Authorization", "Bearer " + jwtMerchantA))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/admin/simulations/reset")
                        .header("Authorization", "Bearer " + jwtAdmin))
                .andExpect(status().isOk());
    }

    @Test
    void testLoginReturnsStableMerchantIdAndWebhooksMaskSecret() throws Exception {
        String email = "stable_" + UUID.randomUUID() + "@fastpay.io";
        userRepository.save(User.builder()
                .email(email)
                .passwordHash(new BCryptPasswordEncoder().encode("StrongPass2026!"))
                .name("Stable Store")
                .role("OWNER")
                .build());

        String loginBody = objectMapper.writeValueAsString(java.util.Map.of(
                "email", email,
                "password", "StrongPass2026!"
        ));

        MvcResult login1 = mockMvc.perform(post("/api/v1/merchant/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody))
                .andExpect(status().isOk())
                .andReturn();

        MvcResult login2 = mockMvc.perform(post("/api/v1/merchant/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody))
                .andExpect(status().isOk())
                .andReturn();

        String mid1 = objectMapper.readTree(login1.getResponse().getContentAsString()).path("data").path("merchantId").asText();
        String mid2 = objectMapper.readTree(login2.getResponse().getContentAsString()).path("data").path("merchantId").asText();
        assertEquals(mid1, mid2, "Repeated logins must resolve to the same persistent Merchant UUID");

        String token = objectMapper.readTree(login1.getResponse().getContentAsString()).path("data").path("token").asText();
        mockMvc.perform(post("/api/v1/merchant/webhooks")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"https://example.com/hook\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.secret").exists());

        mockMvc.perform(get("/api/v1/merchant/webhooks")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].secret", containsString("****")));
    }

    @Test
    void testOutboxPersistsAndPublishesEventAndLedgerEntriesAreImmutable() {
        long beforeCount = outboxEventRepository.count();
        PaymentCreatedEvent evt = new PaymentCreatedEvent(
                UUID.randomUUID(), UUID.randomUUID(), merchantA.getId(), 50000L, "INR");
        paymentEventPublisher.publishPaymentCreated(evt);

        assertTrue(outboxEventRepository.count() > beforeCount, "Outbox event must be persisted in PostgreSQL");
        OutboxEvent latest = outboxEventRepository.findAll().stream()
                .reduce((first, second) -> second)
                .orElseThrow();
        assertEquals("PUBLISHED", latest.getStatus(), "Outbox event must be marked PUBLISHED after dispatch");

        Payment payment = Payment.builder()
                .id(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .merchantId(merchantA.getId())
                .amount(25000L)
                .currency("INR")
                .status(PaymentStatus.SUCCESS)
                .method("UPI")
                .build();
        java.util.List<LedgerEntry> entries = ledgerService.recordPaymentSuccess(payment, null);
        assertFalse(entries.isEmpty());
        LedgerEntry entry = entries.get(0);
        entry.setAmount(999999L);
        assertThrows(Exception.class, () -> ledgerRepository.saveAndFlush(entry),
                "Posted ledger entries must be immutable and reject updates");
    }
}

