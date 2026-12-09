package com.thirdprd.payment.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.config.security.JwtService;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.entity.MerchantApiKey;
import com.thirdprd.payment.merchant.entity.MerchantPaymentMethod;
import com.thirdprd.payment.merchant.repository.MerchantApiKeyRepository;
import com.thirdprd.payment.merchant.repository.MerchantPaymentMethodRepository;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class FinalAuditFixesIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private MerchantApiKeyRepository apiKeyRepository;

    @Autowired
    private MerchantPaymentMethodRepository paymentMethodRepository;

    @Autowired
    private JwtService jwtService;

    private UUID merchantId;
    private String apiKey;
    private String adminJwt;

    @BeforeEach
    void setUp() {
        Merchant merchant = merchantRepository.save(Merchant.builder()
                .name("Final Audit Fixes Store")
                .email("final_audit_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());
        merchantId = merchant.getId();
        apiKey = "rzp_test_fa_" + UUID.randomUUID().toString().replace("-", "");
        apiKeyRepository.save(MerchantApiKey.builder()
                .merchantId(merchantId)
                .keyId(apiKey)
                .keySecretHash("hash")
                .isTestMode(true)
                .build());
        adminJwt = jwtService.generateToken(merchantId, "admin@fastpay.io", "ADMIN");
    }

    @Test
    void checkoutSessionPaymentsEnforcesFullPayloadIdempotencyConflict() throws Exception {
        MvcResult orderRes = mockMvc.perform(post("/api/v1/checkout-session/demo-order?amount=35000"))
                .andExpect(status().isCreated())
                .andReturn();

        JsonNode orderData = objectMapper.readTree(orderRes.getResponse().getContentAsString()).path("data");
        String orderId = orderData.path("id").asText();
        String checkoutToken = orderData.path("checkoutToken").asText();

        String idemKey = "chk-full-idem-" + UUID.randomUUID();
        String cardPayload = objectMapper.writeValueAsString(Map.of(
                "orderId", orderId,
                "method", "CARD",
                "amount", 35000L,
                "confirm", true
        ));

        MvcResult first = mockMvc.perform(post("/api/v1/checkout-session/payments")
                        .header("X-Checkout-Token", checkoutToken)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(cardPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.method").value("CARD"))
                .andReturn();
        String firstPaymentId = objectMapper.readTree(first.getResponse().getContentAsString())
                .path("data").path("id").asText();

        // Identical replay returns exact same payment ID
        MvcResult replay = mockMvc.perform(post("/api/v1/checkout-session/payments")
                        .header("X-Checkout-Token", checkoutToken)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(cardPayload))
                .andExpect(status().isCreated())
                .andReturn();
        assertEquals(firstPaymentId, objectMapper.readTree(replay.getResponse().getContentAsString())
                .path("data").path("id").asText());

        // Different method with same Idempotency-Key must be rejected with 409 IDEMPOTENCY_CONFLICT
        String upiPayload = objectMapper.writeValueAsString(Map.of(
                "orderId", orderId,
                "method", "UPI",
                "vpa", "user@okaxis",
                "amount", 35000L,
                "confirm", true
        ));

        mockMvc.perform(post("/api/v1/checkout-session/payments")
                        .header("X-Checkout-Token", checkoutToken)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(upiPayload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_CONFLICT"));
    }

    @Test
    void rawMapMerchantAndSimulationEndpointsReturn400InsteadOf500OnInvalidValues() throws Exception {
        mockMvc.perform(post("/api/v1/merchant/disputes")
                        .header("Authorization", "Bearer " + apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentId\":\"not-a-uuid\",\"amount\":1000}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));

        mockMvc.perform(post("/api/v1/merchant/disputes")
                        .header("Authorization", "Bearer " + apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"paymentId\":\"" + UUID.randomUUID() + "\",\"amount\":\"bad-num\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));

        mockMvc.perform(post("/api/v1/merchant/links")
                        .header("Authorization", "Bearer " + apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":\"abc\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));

        mockMvc.perform(post("/api/v1/merchant/invoices")
                        .header("Authorization", "Bearer " + apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"total\":\"abc\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));

        mockMvc.perform(post("/api/v1/admin/simulations/PSP_A")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"simulationMode\":\"BOGUS_MODE\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));

        mockMvc.perform(post("/api/v1/admin/simulations/PSP_A")
                        .header("Authorization", "Bearer " + adminJwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"injectedLatencyMs\":\"nan\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("BAD_REQUEST"));
    }

    @Test
    void standardizedApiErrorAndSuccessEnvelopesAcrossFiltersAndControllers() throws Exception {
        // Empty bearer space after "Bearer " hits ApiKeyAuthenticationFilter directly
        mockMvc.perform(get("/api/v1/orders")
                        .header("Authorization", "Bearer   "))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.error.message").exists())
                .andExpect(jsonPath("$.error.description").exists())
                .andExpect(jsonPath("$.timestamp").exists());

        mockMvc.perform(get("/api/v1/payment-methods/netbanking"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.SBIN").value("State Bank of India"))
                .andExpect(jsonPath("$.timestamp").exists());

        mockMvc.perform(get("/api/payments/" + UUID.randomUUID())
                        .header("Authorization", "Bearer " + apiKey))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.error.message").exists())
                .andExpect(jsonPath("$.error.description").exists())
                .andExpect(jsonPath("$.timestamp").exists());

        mockMvc.perform(get("/api/v1/reconciliation")
                        .header("Authorization", "Bearer " + adminJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.timestamp").exists());

        // Verify MerchantPaymentMethod JSON configuration persistence (unwrapping H2 JSONB string quoting if present)
        MerchantPaymentMethod saved = paymentMethodRepository.save(MerchantPaymentMethod.builder()
                .merchantId(merchantId)
                .method("UPI")
                .status("ENABLED")
                .configuration("{\"collectTimeoutSec\":120}")
                .build());
        MerchantPaymentMethod reloaded = paymentMethodRepository.findById(saved.getId()).orElseThrow();
        JsonNode cfgNode = objectMapper.readTree(reloaded.getConfiguration());
        if (cfgNode.isTextual()) {
            cfgNode = objectMapper.readTree(cfgNode.asText());
        }
        assertEquals(120, cfgNode.path("collectTimeoutSec").asInt());
    }
}
