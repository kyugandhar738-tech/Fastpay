package com.thirdprd.payment.provider;

import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.provider.dto.*;
import com.thirdprd.payment.webhook.service.WebhookSignatureVerifier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class MockPaymentProvider implements PaymentProvider {

    public static final String MOCK_PROVIDER_NAME = "MOCK_PROVIDER";

    private final Map<String, PaymentStatus> simulatedStatusStore = new ConcurrentHashMap<>();

    @Autowired(required = false)
    private WebhookSignatureVerifier signatureVerifier;

    @Autowired(required = false)
    private Environment environment;

    @Value("${payment.provider:mock}")
    private String configuredProviderMode = "mock";

    private void ensureMockEnabled() {
        if (!MockProviderGuard.isMockEnabled(environment, configuredProviderMode)) {
            throw new BusinessException(ErrorCode.PAYMENT_FAILED,
                    "MockPaymentProvider is disabled when payment.provider=" + configuredProviderMode);
        }
    }

    @Override
    public ProviderResponse createPayment(PaymentRequest request) {
        ensureMockEnabled();
        String providerPaymentId = "pay_mock_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);

        String simulate = null;
        if (request != null && request.getNotes() != null && request.getNotes().containsKey("simulate")) {
            simulate = String.valueOf(request.getNotes().get("simulate"));
        }

        if ("fail".equalsIgnoreCase(simulate) || "decline".equalsIgnoreCase(simulate)) {
            simulatedStatusStore.put(providerPaymentId, PaymentStatus.FAILED);
            return ProviderResponse.builder()
                    .success(false)
                    .providerPaymentId(providerPaymentId)
                    .providerName(getProviderName())
                    .status(PaymentStatus.FAILED)
                    .errorCode("BAD_CARD_OR_DECLINED")
                    .errorDescription("Simulated payment decline by bank")
                    .rawProviderPayload("{\"mock\": true, \"result\": \"DECLINED\"}")
                    .build();
        }

        if ("timeout".equalsIgnoreCase(simulate) || "pending".equalsIgnoreCase(simulate)) {
            simulatedStatusStore.put(providerPaymentId, PaymentStatus.PENDING);
            return ProviderResponse.builder()
                    .success(true)
                    .providerPaymentId(providerPaymentId)
                    .providerName(getProviderName())
                    .status(PaymentStatus.PENDING)
                    .errorCode("GATEWAY_TIMEOUT")
                    .errorDescription("Simulated upstream provider timeout")
                    .rawProviderPayload("{\"mock\": true, \"result\": \"TIMEOUT\"}")
                    .build();
        }

        simulatedStatusStore.put(providerPaymentId, PaymentStatus.SUCCESS);
        return ProviderResponse.builder()
                .success(true)
                .providerPaymentId(providerPaymentId)
                .providerName(getProviderName())
                .status(PaymentStatus.SUCCESS)
                .rawProviderPayload("{\"mock\": true, \"result\": \"SUCCESS\"}")
                .build();
    }

    @Override
    public ProviderStatusResponse getStatus(String providerPaymentId) {
        ensureMockEnabled();
        PaymentStatus status = simulatedStatusStore.getOrDefault(providerPaymentId, PaymentStatus.SUCCESS);
        return ProviderStatusResponse.builder()
                .providerPaymentId(providerPaymentId)
                .status(status)
                .build();
    }

    public void updateSimulatedStatus(String providerPaymentId, PaymentStatus status) {
        simulatedStatusStore.put(providerPaymentId, status);
    }

    @Override
    public ProviderRefundResponse refund(RefundRequest request) {
        ensureMockEnabled();
        String refundId = "rfnd_mock_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        return ProviderRefundResponse.builder()
                .success(true)
                .providerRefundId(refundId)
                .build();
    }

    private volatile boolean healthy = true;

    public void setHealthy(boolean healthy) {
        this.healthy = healthy;
    }

    @Override
    public boolean isHealthy() {
        return healthy && MockProviderGuard.isMockEnabled(environment, configuredProviderMode);
    }

    @Override
    public String getProviderName() {
        return MOCK_PROVIDER_NAME;
    }

    public String generateMockWebhookPayload(String eventId, String providerPaymentId, PaymentStatus status) {
        return String.format("{\"event_id\":\"%s\",\"provider_payment_id\":\"%s\",\"status\":\"%s\"}",
                eventId, providerPaymentId, status.name());
    }

    public String calculateMockSignature(String payload) {
        if (signatureVerifier != null) {
            return signatureVerifier.calculateSignature(payload, null);
        }
        return "mock_sig";
    }
}
