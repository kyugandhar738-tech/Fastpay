package com.thirdprd.payment.config.metrics;

import com.thirdprd.payment.config.security.JwtService;
import com.thirdprd.payment.config.tracing.LogMaskingUtil;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ObservabilityMetricsIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PaymentMetrics paymentMetrics;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private JwtService jwtService;

    @Test
    void outboxHealthAndCustomMetricsAreExposedViaActuator() throws Exception {
        paymentMetrics.recordPayment("SUCCESS", "UPI", "mock");
        paymentMetrics.recordProviderFailover("razorpay", "mock");
        paymentMetrics.recordOutboxEvent("PUBLISHED");
        paymentMetrics.recordOutboundWebhook("payment.succeeded", true, 42L);
        paymentMetrics.recordSettlement("PROCESSED", 97876L);
        paymentMetrics.recordDispute("OPENED");

        assertNotNull(meterRegistry.find("fastpay.payments.total").counter());
        assertNotNull(meterRegistry.find("fastpay.provider.failovers.total").counter());
        assertNotNull(meterRegistry.find("fastpay.outbox.events.total").counter());
        assertNotNull(meterRegistry.find("fastpay.outbound.webhooks.total").counter());
        assertNotNull(meterRegistry.find("fastpay.settlements.total").counter());
        assertNotNull(meterRegistry.find("fastpay.disputes.total").counter());

        mockMvc.perform(get("/actuator/health"))
                .andExpect(jsonPath("$.components.outbox.status").value("UP"))
                .andExpect(jsonPath("$.components.outbox.details.pendingCount").exists())
                .andExpect(jsonPath("$.components.outbox.details.failedCount").exists());

        String adminJwt = jwtService.generateToken(UUID.randomUUID(), "admin@fastpay.io", "ADMIN");
        mockMvc.perform(get("/actuator/metrics/fastpay.outbox.events.total"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/actuator/metrics/fastpay.outbox.events.total")
                        .header("Authorization", "Bearer " + adminJwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("fastpay.outbox.events.total"));
    }

    @Test
    void logMaskingUtilSanitizesSecretsCardsAndAuthHeaders() {
        assertEquals("rzp_****_key", LogMaskingUtil.maskSecret("rzp_live_secret_key"));
        assertEquals("****", LogMaskingUtil.maskSecret("short"));
        assertEquals("411111******1111", LogMaskingUtil.maskCardNumber("4111 1111 1111 1111"));
        assertEquals("Bearer eyJh****sig9", LogMaskingUtil.redactAuthorizationHeader("Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.payload.sig9"));
        assertEquals("<none>", LogMaskingUtil.redactAuthorizationHeader(null));
    }
}
