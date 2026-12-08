package com.thirdprd.payment.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.order.repository.OrderRepository;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.paymentlink.entity.PaymentLink;
import com.thirdprd.payment.paymentlink.repository.PaymentLinkRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.UUID;

import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CheckoutSecurityAndPaymentLinkIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private PaymentLinkRepository paymentLinkRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private ObjectMapper objectMapper;

    private UUID merchantId;

    @BeforeEach
    void setUp() {
        paymentRepository.deleteAll();
        orderRepository.deleteAll();
        paymentLinkRepository.deleteAll();

        Merchant merchant = merchantRepository.findByEmail("checkout_sec@fastpay.io")
                .orElseGet(() -> merchantRepository.save(Merchant.builder()
                        .name("Checkout Security Merchant")
                        .email("checkout_sec@fastpay.io")
                        .status("ACTIVE")
                        .build()));
        merchantId = merchant.getId();
    }

    @Test
    void testScopedCheckoutTokenEnforcedAcrossOrdersPaymentsAndSseStream() throws Exception {
        MvcResult demoOrderRes = mockMvc.perform(post("/api/v1/checkout-session/demo-order?amount=35000"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.checkoutToken", notNullValue()))
                .andReturn();

        JsonNode orderData = objectMapper.readTree(demoOrderRes.getResponse().getContentAsString()).path("data");
        String orderId = orderData.path("id").asText();
        String orderToken = orderData.path("checkoutToken").asText();

        // Missing or wrong-order token must fail with 401
        mockMvc.perform(get("/api/v1/checkout-session/orders/" + orderId))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/v1/checkout-session/payments")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"" + orderId + "\",\"method\":\"CARD\"}"))
                .andExpect(status().isUnauthorized());

        // Valid scoped order token allows order read and payment initiation
        mockMvc.perform(get("/api/v1/checkout-session/orders/" + orderId)
                        .header("X-Checkout-Token", orderToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.amount", is(35000)));

        MvcResult payRes = mockMvc.perform(post("/api/v1/checkout-session/payments")
                        .header("X-Checkout-Token", orderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"" + orderId + "\",\"method\":\"CARD\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status", is("SUCCESS")))
                .andExpect(jsonPath("$.data.checkoutToken", notNullValue()))
                .andReturn();

        JsonNode payData = objectMapper.readTree(payRes.getResponse().getContentAsString()).path("data");
        String paymentId = payData.path("id").asText();
        String paymentToken = payData.path("checkoutToken").asText();

        // Unauthorized SSE stream blocked; scoped payment token allowed
        mockMvc.perform(get("/api/v1/payments/" + paymentId + "/stream"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/v1/payments/" + paymentId + "/stream")
                        .queryParam("checkoutToken", paymentToken))
                .andExpect(status().isOk());
    }

    @Test
    void testSingleUsePaymentLinkAtomicRedemptionRejectsSecondCheckout() throws Exception {
        String shortCode = "single_" + UUID.randomUUID().toString().substring(0, 8);
        paymentLinkRepository.save(PaymentLink.builder()
                .paymentLinkId("plink_" + shortCode)
                .merchantId(merchantId)
                .amount(45000L)
                .currency("INR")
                .description("Single-use invoice link")
                .shortCode(shortCode)
                .status("ACTIVE")
                .maxUses(1)
                .expiresAt(Instant.now().plusSeconds(3600))
                .build());

        // First redemption succeeds and marks link USED
        mockMvc.perform(post("/api/v1/checkout-session/links/" + shortCode + "/order"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.checkoutToken", notNullValue()));

        PaymentLink consumed = paymentLinkRepository.findByShortCode(shortCode).orElseThrow();
        assertEquals("USED", consumed.getStatus());
        assertEquals(1, consumed.getUsedCount());

        // Second redemption rejected
        mockMvc.perform(post("/api/v1/checkout-session/links/" + shortCode + "/order"))
                .andExpect(status().isBadRequest());
    }
}
