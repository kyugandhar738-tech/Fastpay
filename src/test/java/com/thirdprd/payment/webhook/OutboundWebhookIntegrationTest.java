package com.thirdprd.payment.webhook;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.config.security.JwtService;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.webhook.entity.MerchantWebhook;
import com.thirdprd.payment.webhook.entity.WebhookDelivery;
import com.thirdprd.payment.webhook.repository.MerchantWebhookRepository;
import com.thirdprd.payment.webhook.repository.WebhookDeliveryRepository;
import com.thirdprd.payment.webhook.service.OutboundWebhookService;
import com.thirdprd.payment.webhook.service.WebhookSignatureVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OutboundWebhookIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OutboundWebhookService outboundWebhookService;

    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private MerchantWebhookRepository merchantWebhookRepository;

    @Autowired
    private WebhookDeliveryRepository deliveryRepository;

    @Autowired
    private WebhookSignatureVerifier signatureVerifier;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private ObjectMapper objectMapper;

    private UUID merchantId;
    private String jwtToken;

    @BeforeEach
    void setUp() {
        deliveryRepository.deleteAll();
        merchantWebhookRepository.deleteAll();

        Merchant merchant = merchantRepository.save(Merchant.builder()
                .name("Outbound Webhook Store")
                .email("outbound_wh_" + UUID.randomUUID() + "@fastpay.io")
                .status("ACTIVE")
                .build());
        merchantId = merchant.getId();
        jwtToken = jwtService.generateToken(merchantId, merchant.getEmail(), "OWNER");
    }

    @Test
    void testSsrfUrlsRejectedOnWebhookRegistration() throws Exception {
        for (String ssrfUrl : List.of(
                "http://127.0.0.1:8080/internal",
                "http://localhost:3000/hook",
                "http://169.254.169.254/latest/meta-data",
                "http://10.0.0.1/admin",
                "ftp://example.com/hook")) {
            mockMvc.perform(post("/api/v1/merchant/webhooks")
                            .header("Authorization", "Bearer " + jwtToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("url", ssrfUrl))))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void testSignedOutboundWebhookDeliveryRetryAndHistory() throws Exception {
        String safeUrl = "https://hooks.merchant-test.example/fastpay";
        mockMvc.perform(post("/api/v1/merchant/webhooks")
                        .header("Authorization", "Bearer " + jwtToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("url", safeUrl))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.url", is(safeUrl)));

        MerchantWebhook savedHook = merchantWebhookRepository.findByMerchantId(merchantId).get(0);

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        outboundWebhookService.setRestClientBuilderForTest(builder);

        // First delivery returns HTTP 500 -> RETRYING with backoff
        server.expect(requestTo(safeUrl))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-FastPay-Event-Type", "payment.captured"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).body("downstream error"));

        // Second delivery returns HTTP 200 -> DELIVERED with valid HMAC signature
        server.expect(requestTo(safeUrl))
                .andExpect(method(HttpMethod.POST))
                .andExpect(req -> {
                    String sigHeader = req.getHeaders().getFirst("X-FastPay-Signature");
                    assertNotNull(sigHeader);
                    assertTrue(sigHeader.contains("t=") && sigHeader.contains(",v1="));
                    String[] parts = sigHeader.split(",v1=");
                    String ts = parts[0].substring(2);
                    String sig = parts[1];
                    String body = req.getBody().toString();
                    assertTrue(signatureVerifier.verifySignature(ts + "." + body, sig, savedHook.getSecretEncrypted()));
                })
                .andRespond(withSuccess("{\"received\":true}", MediaType.APPLICATION_JSON));

        List<WebhookDelivery> queued = outboundWebhookService.enqueueEvent(
                merchantId, "payment.captured", "evt_out_1", Map.of("paymentId", UUID.randomUUID().toString()));
        assertEquals(1, queued.size());
        UUID deliveryId = queued.get(0).getId();

        // Dispatch 1: fails 500 -> RETRYING
        outboundWebhookService.dispatchPendingDeliveries();
        WebhookDelivery afterFail = deliveryRepository.findById(deliveryId).orElseThrow();
        assertEquals("RETRYING", afterFail.getStatus());
        assertEquals(500, afterFail.getHttpStatus());
        assertEquals(1, afterFail.getAttemptCount());

        // Reset nextRetryAt to now so scheduler picks up retry immediately
        afterFail.setNextRetryAt(java.time.Instant.now().minusSeconds(1));
        deliveryRepository.save(afterFail);

        // Dispatch 2: succeeds 200 -> DELIVERED
        outboundWebhookService.dispatchPendingDeliveries();
        WebhookDelivery afterSuccess = deliveryRepository.findById(deliveryId).orElseThrow();
        assertEquals("DELIVERED", afterSuccess.getStatus());
        assertEquals(200, afterSuccess.getHttpStatus());
        assertEquals(2, afterSuccess.getAttemptCount());
        assertNotNull(afterSuccess.getDeliveredAt());

        server.verify();

        // Verify Merchant deliveries endpoint returns history and webhook stats are non-mocked
        mockMvc.perform(get("/api/v1/merchant/webhooks/deliveries")
                        .header("Authorization", "Bearer " + jwtToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].status", is("DELIVERED")))
                .andExpect(jsonPath("$.data[0].httpStatus", is(200)));

        try {
            mockMvc.perform(get("/api/v1/merchant/webhooks")
                            .header("Authorization", "Bearer " + jwtToken))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data[0].successRate", is("100%")))
                    .andExpect(jsonPath("$.data[0].totalDeliveries", is(1)))
                    .andExpect(jsonPath("$.data[0].secret", containsString("****")));
        } finally {
            outboundWebhookService.setRestClientBuilderForTest(RestClient.builder());
        }
    }
}
