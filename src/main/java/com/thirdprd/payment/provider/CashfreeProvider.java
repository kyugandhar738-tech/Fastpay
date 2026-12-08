package com.thirdprd.payment.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.provider.config.CashfreeConfig;
import com.thirdprd.payment.provider.dto.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Cashfree PG (v2023-08-01) PaymentProvider adapter.
 * Converts FastPay minor-unit paise accurately with BigDecimal and normalizes Cashfree errors.
 * Note: Live Cashfree Sandbox API calls require real client credentials in CashfreeConfig.
 */
@Component
public class CashfreeProvider implements PaymentProvider {

    public static final String CASHFREE_PROVIDER_NAME = "CASHFREE";
    private static final Logger log = LoggerFactory.getLogger(CashfreeProvider.class);

    private final CashfreeConfig config;
    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    @Autowired
    public CashfreeProvider(CashfreeConfig config, ObjectMapper objectMapper) {
        this.config = config;
        this.objectMapper = objectMapper != null ? objectMapper : defaultObjectMapper();
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(5000);
        requestFactory.setReadTimeout(10000);
        this.restClient = RestClient.builder()
                .baseUrl(config.resolveBaseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    public CashfreeProvider(CashfreeConfig config, RestClient.Builder restClientBuilder, ObjectMapper objectMapper) {
        this.config = config;
        this.objectMapper = objectMapper != null ? objectMapper : defaultObjectMapper();
        this.restClient = restClientBuilder.baseUrl(config.resolveBaseUrl()).build();
    }

    private static ObjectMapper defaultObjectMapper() {
        return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Override
    public ProviderResponse createPayment(PaymentRequest request) {
        if (!config.isConfigured()) {
            return ProviderResponse.builder()
                    .success(false)
                    .providerName(CASHFREE_PROVIDER_NAME)
                    .status(PaymentStatus.FAILED)
                    .errorCode("CASHFREE_NOT_CONFIGURED")
                    .errorDescription("Cashfree credentials are not configured")
                    .errorCategory(ProviderErrorCategory.CONFIGURATION_ERROR)
                    .build();
        }
        if (request == null || request.getAmount() == null || request.getAmount() <= 0) {
            return ProviderResponse.builder()
                    .success(false)
                    .providerName(CASHFREE_PROVIDER_NAME)
                    .status(PaymentStatus.FAILED)
                    .errorCode("INVALID_PAYMENT_REQUEST")
                    .errorDescription("Valid payment amount is required")
                    .errorCategory(ProviderErrorCategory.INVALID_REQUEST)
                    .build();
        }

        String cfOrderRef = request.getOrderId() != null
                ? "fp_ord_" + request.getOrderId().toString().replace("-", "").substring(0, 16)
                : "fp_ord_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);

        Map<String, Object> customerDetails = new LinkedHashMap<>();
        customerDetails.put("customer_id", request.getMerchantId() != null ? request.getMerchantId().toString() : "cust_fastpay");
        customerDetails.put("customer_phone", "9999999999");

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("order_id", cfOrderRef);
        body.put("order_amount", paiseToRupees(request.getAmount()));
        body.put("order_currency", request.getCurrency() != null ? request.getCurrency().toUpperCase() : "INR");
        body.put("customer_details", customerDetails);

        try {
            String rawJson = restClient.post()
                    .uri("/orders")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("x-client-id", config.getAppId())
                    .header("x-client-secret", config.getSecretKey())
                    .header("x-api-version", config.getApiVersion())
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode json = objectMapper.readTree(rawJson);
            String orderId = textOrNull(json, "order_id");
            String cfOrderId = textOrNull(json, "cf_order_id");
            String orderStatus = textOrNull(json, "order_status");
            String providerRef = orderId != null ? orderId : cfOrderId;

            PaymentStatus mappedStatus = mapCashfreeOrderStatus(orderStatus);
            boolean accepted = mappedStatus == PaymentStatus.SUCCESS || mappedStatus == PaymentStatus.PENDING;

            return ProviderResponse.builder()
                    .success(accepted)
                    .providerPaymentId(providerRef)
                    .providerName(CASHFREE_PROVIDER_NAME)
                    .status(mappedStatus)
                    .errorCategory(accepted ? ProviderErrorCategory.NONE : ProviderErrorCategory.UNKNOWN)
                    .rawProviderPayload(rawJson)
                    .build();
        } catch (RestClientResponseException ex) {
            int code = ex.getStatusCode().value();
            ProviderErrorCategory category = ProviderErrorNormalizer.normalize(false, null, ex.getResponseBodyAsString(), code);
            PaymentStatus status = ProviderErrorNormalizer.isRetryable(category) ? PaymentStatus.UNKNOWN : PaymentStatus.FAILED;
            return ProviderResponse.builder()
                    .success(false)
                    .providerPaymentId(cfOrderRef)
                    .providerName(CASHFREE_PROVIDER_NAME)
                    .status(status)
                    .errorCode("CASHFREE_HTTP_" + code)
                    .errorDescription(extractCashfreeErrorMessage(ex))
                    .errorCategory(category)
                    .rawProviderPayload(ex.getResponseBodyAsString())
                    .build();
        } catch (RestClientException ex) {
            ProviderErrorCategory category = ProviderErrorNormalizer.normalizeException(ex);
            log.warn("Cashfree createPayment communication failure: {}", ex.getMessage());
            return ProviderResponse.builder()
                    .success(false)
                    .providerPaymentId(cfOrderRef)
                    .providerName(CASHFREE_PROVIDER_NAME)
                    .status(PaymentStatus.UNKNOWN)
                    .errorCode("CASHFREE_NETWORK_ERROR")
                    .errorDescription(ex.getMessage())
                    .errorCategory(category)
                    .build();
        } catch (Exception ex) {
            return ProviderResponse.builder()
                    .success(false)
                    .providerName(CASHFREE_PROVIDER_NAME)
                    .status(PaymentStatus.FAILED)
                    .errorCode("CASHFREE_PARSE_ERROR")
                    .errorDescription(ex.getMessage())
                    .errorCategory(ProviderErrorCategory.UNKNOWN)
                    .build();
        }
    }

    @Override
    public ProviderStatusResponse getStatus(String providerPaymentId) {
        if (!config.isConfigured()) {
            return ProviderStatusResponse.builder()
                    .providerPaymentId(providerPaymentId)
                    .status(PaymentStatus.UNKNOWN)
                    .errorCode("CASHFREE_NOT_CONFIGURED")
                    .errorDescription("Cashfree credentials are not configured")
                    .errorCategory(ProviderErrorCategory.CONFIGURATION_ERROR)
                    .build();
        }
        if (providerPaymentId == null || providerPaymentId.isBlank()) {
            return ProviderStatusResponse.builder()
                    .status(PaymentStatus.UNKNOWN)
                    .errorCode("MISSING_ORDER_ID")
                    .errorDescription("Cashfree order_id is required for status inquiry")
                    .errorCategory(ProviderErrorCategory.INVALID_REQUEST)
                    .build();
        }

        try {
            String rawJson = restClient.get()
                    .uri("/orders/{orderId}", providerPaymentId)
                    .header("x-client-id", config.getAppId())
                    .header("x-client-secret", config.getSecretKey())
                    .header("x-api-version", config.getApiVersion())
                    .retrieve()
                    .body(String.class);

            JsonNode json = objectMapper.readTree(rawJson);
            String orderStatus = textOrNull(json, "order_status");
            PaymentStatus mapped = mapCashfreeOrderStatus(orderStatus);

            return ProviderStatusResponse.builder()
                    .providerPaymentId(providerPaymentId)
                    .status(mapped)
                    .errorDescription(orderStatus)
                    .errorCategory(mapped == PaymentStatus.FAILED ? ProviderErrorCategory.CARD_DECLINED : ProviderErrorCategory.NONE)
                    .build();
        } catch (RestClientResponseException ex) {
            int code = ex.getStatusCode().value();
            ProviderErrorCategory category = ProviderErrorNormalizer.normalize(false, null, ex.getResponseBodyAsString(), code);
            return ProviderStatusResponse.builder()
                    .providerPaymentId(providerPaymentId)
                    .status(PaymentStatus.UNKNOWN)
                    .errorCode("CASHFREE_HTTP_" + code)
                    .errorDescription(extractCashfreeErrorMessage(ex))
                    .errorCategory(category)
                    .build();
        } catch (Exception ex) {
            return ProviderStatusResponse.builder()
                    .providerPaymentId(providerPaymentId)
                    .status(PaymentStatus.UNKNOWN)
                    .errorCode("CASHFREE_INQUIRY_ERROR")
                    .errorDescription(ex.getMessage())
                    .errorCategory(ProviderErrorNormalizer.normalizeException(ex))
                    .build();
        }
    }

    @Override
    public ProviderRefundResponse refund(RefundRequest request) {
        if (!config.isConfigured()) {
            return ProviderRefundResponse.builder()
                    .success(false)
                    .errorCode("CASHFREE_NOT_CONFIGURED")
                    .errorDescription("Cashfree credentials are not configured")
                    .errorCategory(ProviderErrorCategory.CONFIGURATION_ERROR)
                    .build();
        }
        if (request == null || request.getProviderPaymentId() == null || request.getAmount() == null || request.getAmount() <= 0) {
            return ProviderRefundResponse.builder()
                    .success(false)
                    .errorCode("INVALID_REFUND_REQUEST")
                    .errorDescription("Valid Cashfree order_id and positive refund amount are required")
                    .errorCategory(ProviderErrorCategory.INVALID_REQUEST)
                    .build();
        }

        String refundId = request.getRefundId() != null
                ? "cf_rfnd_" + request.getRefundId().toString().replace("-", "").substring(0, 16)
                : "cf_rfnd_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("refund_amount", paiseToRupees(request.getAmount()));
        body.put("refund_id", refundId);
        if (request.getReason() != null && !request.getReason().isBlank()) {
            body.put("refund_note", request.getReason());
        }

        try {
            String rawJson = restClient.post()
                    .uri("/orders/{orderId}/refunds", request.getProviderPaymentId())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("x-client-id", config.getAppId())
                    .header("x-client-secret", config.getSecretKey())
                    .header("x-api-version", config.getApiVersion())
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode json = objectMapper.readTree(rawJson);
            String cfRefundId = textOrNull(json, "cf_refund_id");
            String refundStatus = textOrNull(json, "refund_status");
            boolean ok = "SUCCESS".equalsIgnoreCase(refundStatus) || "PENDING".equalsIgnoreCase(refundStatus);

            return ProviderRefundResponse.builder()
                    .success(ok)
                    .providerRefundId(cfRefundId != null ? cfRefundId : refundId)
                    .errorCode(ok ? null : "CASHFREE_REFUND_" + (refundStatus != null ? refundStatus : "FAILED"))
                    .errorDescription(ok ? null : textOrNull(json, "status_description"))
                    .errorCategory(ok ? ProviderErrorCategory.NONE : ProviderErrorCategory.UNKNOWN)
                    .build();
        } catch (RestClientResponseException ex) {
            int code = ex.getStatusCode().value();
            return ProviderRefundResponse.builder()
                    .success(false)
                    .errorCode("CASHFREE_HTTP_" + code)
                    .errorDescription(extractCashfreeErrorMessage(ex))
                    .errorCategory(ProviderErrorNormalizer.normalize(false, null, ex.getResponseBodyAsString(), code))
                    .build();
        } catch (Exception ex) {
            return ProviderRefundResponse.builder()
                    .success(false)
                    .errorCode("CASHFREE_REFUND_ERROR")
                    .errorDescription(ex.getMessage())
                    .errorCategory(ProviderErrorNormalizer.normalizeException(ex))
                    .build();
        }
    }

    @Override
    public boolean isHealthy() {
        return config.isConfigured();
    }

    @Override
    public String getProviderName() {
        return CASHFREE_PROVIDER_NAME;
    }

    public static BigDecimal paiseToRupees(long paise) {
        return BigDecimal.valueOf(paise, 2).setScale(2, RoundingMode.UNNECESSARY);
    }

    private static PaymentStatus mapCashfreeOrderStatus(String status) {
        if (status == null) {
            return PaymentStatus.UNKNOWN;
        }
        return switch (status.trim().toUpperCase()) {
            case "PAID", "SUCCESS" -> PaymentStatus.SUCCESS;
            case "ACTIVE", "PENDING", "FLAGGED" -> PaymentStatus.PENDING;
            case "EXPIRED", "TERMINATED", "CANCELLED", "FAILED" -> PaymentStatus.FAILED;
            default -> PaymentStatus.UNKNOWN;
        };
    }

    private String extractCashfreeErrorMessage(RestClientResponseException ex) {
        try {
            JsonNode err = objectMapper.readTree(ex.getResponseBodyAsString());
            if (err.has("message") && !err.get("message").asText().isBlank()) {
                return err.get("message").asText();
            }
        } catch (Exception ignored) {
        }
        return ex.getMessage();
    }

    private static String textOrNull(JsonNode node, String field) {
        return node != null && node.hasNonNull(field) ? node.get(field).asText() : null;
    }
}
