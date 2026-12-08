package com.thirdprd.payment.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.entity.MerchantApiKey;
import com.thirdprd.payment.merchant.repository.MerchantApiKeyRepository;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class Phase2InputValidationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private MerchantApiKeyRepository apiKeyRepository;

    private String apiKey;

    @BeforeEach
    void setUp() {
        Merchant merchant = merchantRepository.save(Merchant.builder()
                .name("Phase2 Validation Store")
                .email("phase2_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());
        apiKey = "rzp_test_p2_" + UUID.randomUUID().toString().replace("-", "");
        apiKeyRepository.save(MerchantApiKey.builder()
                .merchantId(merchant.getId())
                .keyId(apiKey)
                .keySecretHash("hash")
                .isTestMode(true)
                .build());
    }

    @Test
    void oversizedReceiptIsRejectedWith400BeforePersistence() throws Exception {
        String oversizedReceipt = "r".repeat(150);
        mockMvc.perform(post("/api/v1/orders")
                        .header("Authorization", "Bearer " + apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "amount", 50000L,
                                "currency", "INR",
                                "receipt", oversizedReceipt
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));

        String maxValidReceipt = "r".repeat(100);
        mockMvc.perform(post("/api/v1/orders")
                        .header("Authorization", "Bearer " + apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "amount", 50000L,
                                "currency", "INR",
                                "receipt", maxValidReceipt
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.receipt").value(maxValidReceipt));
    }

    @Test
    void unknownPaymentPropertyRejectedAndOrderAmountCannotBeOverridden() throws Exception {
        MvcResult orderRes = mockMvc.perform(post("/api/v1/orders")
                        .header("Authorization", "Bearer " + apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "amount", 100000L,
                                "currency", "INR",
                                "receipt", "rcpt_p2_strict"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode orderData = objectMapper.readTree(orderRes.getResponse().getContentAsString()).path("data");
        String orderId = orderData.path("id").asText();
        String checkoutToken = orderData.path("checkoutToken").asText();

        // Unknown JSON field must be rejected with 400 BAD_REQUEST
        mockMvc.perform(post("/api/v1/payments")
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Idempotency-Key", "idem-unk-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "orderId", orderId,
                                "method", "CARD",
                                "unexpectedHackField", "override"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));

        // Attempting to override order amount (99900 vs 100000) with a new key must return 400 BAD_REQUEST
        mockMvc.perform(post("/api/v1/payments")
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Idempotency-Key", "idem-amt-override-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "orderId", orderId,
                                "method", "CARD",
                                "amount", 99900L
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));

        // Valid frontend-compatible checkout request (including matching amount, bank, confirm) succeeds
        String idemKey = "idem-valid-" + UUID.randomUUID();
        MvcResult payRes = mockMvc.perform(post("/api/v1/checkout-session/payments")
                        .header("X-Checkout-Token", checkoutToken)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "orderId", orderId,
                                "method", "NETBANKING",
                                "bank", "HDFC",
                                "amount", 100000L,
                                "confirm", true
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.amount").value(100000))
                .andReturn();
        assertNotNull(payRes);

        // Reusing an Idempotency-Key on /api/v1/payments with mismatched amount yields 409 IDEMPOTENCY_CONFLICT
        String repeatKey = "idem-repeat-" + UUID.randomUUID();
        MvcResult order2Res = mockMvc.perform(post("/api/v1/orders")
                        .header("Authorization", "Bearer " + apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "amount", 100000L,
                                "currency", "INR",
                                "receipt", "rcpt_p2_idem"
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        String order2Id = objectMapper.readTree(order2Res.getResponse().getContentAsString()).path("data").path("id").asText();

        mockMvc.perform(post("/api/v1/payments")
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Idempotency-Key", repeatKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "orderId", order2Id,
                                "method", "CARD"
                        ))))
                .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/payments")
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Idempotency-Key", repeatKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "orderId", order2Id,
                                "method", "CARD",
                                "amount", 99900L
                        ))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_CONFLICT"));
    }
}
