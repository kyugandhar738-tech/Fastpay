package com.thirdprd.payment.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.provider.config.CashfreeConfig;
import com.thirdprd.payment.provider.dto.*;
import com.thirdprd.payment.webhook.service.WebhookSignatureVerifier;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class CashfreeProviderTest {

    private CashfreeConfig configuredCashfree() {
        CashfreeConfig cfg = new CashfreeConfig();
        cfg.setPaymentProvider("cashfree-sandbox");
        cfg.setAppId("cf_app_test_123");
        cfg.setSecretKey("cf_secret_test_456");
        cfg.setWebhookSecret("cf_webhook_secret_789");
        cfg.setApiVersion("2023-08-01");
        cfg.setBaseUrl("https://sandbox.cashfree.com/pg");
        return cfg;
    }

    @Test
    void testCreateOrderGetStatusAndRefundWithMockedHttpContract() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        CashfreeProvider provider = new CashfreeProvider(configuredCashfree(), builder, new ObjectMapper());

        server.expect(requestTo("https://sandbox.cashfree.com/pg/orders"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("x-client-id", "cf_app_test_123"))
                .andExpect(header("x-client-secret", "cf_secret_test_456"))
                .andExpect(header("x-api-version", "2023-08-01"))
                .andRespond(withSuccess(
                        "{\"cf_order_id\":\"cf_9988\",\"order_id\":\"fp_ord_123\",\"order_status\":\"ACTIVE\",\"payment_session_id\":\"session_abc\"}",
                        MediaType.APPLICATION_JSON));

        server.expect(requestTo("https://sandbox.cashfree.com/pg/orders/fp_ord_123"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        "{\"cf_order_id\":\"cf_9988\",\"order_id\":\"fp_ord_123\",\"order_status\":\"PAID\"}",
                        MediaType.APPLICATION_JSON));

        server.expect(requestTo("https://sandbox.cashfree.com/pg/orders/fp_ord_123/refunds"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(
                        "{\"cf_refund_id\":\"cf_rfnd_777\",\"refund_status\":\"SUCCESS\"}",
                        MediaType.APPLICATION_JSON));

        ProviderResponse createResp = provider.createPayment(PaymentRequest.builder()
                .paymentId(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .merchantId(UUID.randomUUID())
                .amount(50000L)
                .currency("INR")
                .method("UPI")
                .build());

        assertTrue(createResp.isSuccess());
        assertEquals(PaymentStatus.PENDING, createResp.getStatus());
        assertEquals("CASHFREE", createResp.getProviderName());
        assertEquals("fp_ord_123", createResp.getProviderPaymentId());

        ProviderStatusResponse statusResp = provider.getStatus("fp_ord_123");
        assertEquals(PaymentStatus.SUCCESS, statusResp.getStatus());
        assertEquals(ProviderErrorCategory.NONE, statusResp.getErrorCategory());

        ProviderRefundResponse refundResp = provider.refund(RefundRequest.builder()
                .refundId(UUID.randomUUID())
                .providerPaymentId("fp_ord_123")
                .amount(25000L)
                .reason("Customer requested")
                .build());
        assertTrue(refundResp.isSuccess());
        assertEquals("cf_rfnd_777", refundResp.getProviderRefundId());

        server.verify();
    }

    @Test
    void testCashfreeHttp429And401ErrorNormalization() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        CashfreeProvider provider = new CashfreeProvider(configuredCashfree(), builder, new ObjectMapper());

        server.expect(requestTo("https://sandbox.cashfree.com/pg/orders"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS)
                        .body("{\"message\":\"Rate limit exceeded\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        server.expect(requestTo("https://sandbox.cashfree.com/pg/orders/fp_ord_err"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED)
                        .body("{\"message\":\"Invalid client secret\"}")
                        .contentType(MediaType.APPLICATION_JSON));

        ProviderResponse rateLimited = provider.createPayment(PaymentRequest.builder()
                .amount(10000L)
                .currency("INR")
                .build());
        assertFalse(rateLimited.isSuccess());
        assertEquals(PaymentStatus.UNKNOWN, rateLimited.getStatus());
        assertEquals(ProviderErrorCategory.RETRYABLE_RATE_LIMIT, rateLimited.getErrorCategory());

        ProviderStatusResponse authFailed = provider.getStatus("fp_ord_err");
        assertEquals(PaymentStatus.UNKNOWN, authFailed.getStatus());
        assertEquals(ProviderErrorCategory.AUTHENTICATION_FAILED, authFailed.getErrorCategory());

        server.verify();
    }

    @Test
    void testCashfreeWebhookBase64HmacVerification() {
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier("fallback_secret");
        String timestamp = "1733600000000";
        String payload = "{\"type\":\"PAYMENT_SUCCESS_WEBHOOK\",\"data\":{\"order\":{\"order_id\":\"fp_ord_123\"},\"payment\":{\"cf_payment_id\":\"112233\",\"payment_amount\":500.00,\"payment_currency\":\"INR\",\"payment_status\":\"SUCCESS\"}}}";
        String validSig = verifier.calculateCashfreeSignature(timestamp, payload, "cf_webhook_secret_789");

        assertTrue(verifier.verifyCashfreeSignature(timestamp, payload, validSig, "cf_webhook_secret_789"));
        assertFalse(verifier.verifyCashfreeSignature("1733600000999", payload, validSig, "cf_webhook_secret_789"));
        assertFalse(verifier.verifyCashfreeSignature(timestamp, payload, "tampered", "cf_webhook_secret_789"));
    }

    @Test
    void testMockProvidersDisabledWhenNonMockProviderConfiguredOutsideTestProfile() {
        MockEnvironment prodEnv = new MockEnvironment().withProperty("payment.provider", "razorpay-live");
        prodEnv.setActiveProfiles("prod");
        assertFalse(prodEnv.acceptsProfiles(Profiles.of("test")));

        MockPaymentProvider mockA = new MockPaymentProvider();
        ReflectionTestUtils.setField(mockA, "environment", (Environment) prodEnv);
        ReflectionTestUtils.setField(mockA, "configuredProviderMode", "razorpay-live");
        assertFalse(mockA.isHealthy());
        assertThrows(BusinessException.class, () -> mockA.createPayment(PaymentRequest.builder().amount(10000L).build()));

        MockPaymentProviderB mockB = new MockPaymentProviderB();
        ReflectionTestUtils.setField(mockB, "environment", (Environment) prodEnv);
        ReflectionTestUtils.setField(mockB, "configuredProviderMode", "cashfree-live");
        assertFalse(mockB.isHealthy());
        assertThrows(BusinessException.class, () -> mockB.createPayment(PaymentRequest.builder().amount(10000L).build()));
    }
}
