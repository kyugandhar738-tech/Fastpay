package com.thirdprd.payment.webhook.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.config.metrics.PaymentMetrics;
import com.thirdprd.payment.payment.event.PaymentFailedEvent;
import com.thirdprd.payment.payment.event.PaymentSucceededEvent;
import com.thirdprd.payment.webhook.entity.MerchantWebhook;
import com.thirdprd.payment.webhook.entity.WebhookDelivery;
import com.thirdprd.payment.webhook.repository.MerchantWebhookRepository;
import com.thirdprd.payment.webhook.repository.WebhookDeliveryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.time.Instant;
import java.util.*;

/**
 * Reliable outbound merchant webhook delivery engine with HMAC SHA256 signing,
 * SSRF validation (with HTTP redirect disabled), bounded exponential backoff retries,
 * and persistent delivery attempt history.
 */
@Service
public class OutboundWebhookService {

    private static final Logger log = LoggerFactory.getLogger(OutboundWebhookService.class);
    public static final int MAX_ATTEMPTS = 5;

    private final MerchantWebhookRepository webhookRepository;
    private final WebhookDeliveryRepository deliveryRepository;
    private final WebhookSignatureVerifier signatureVerifier;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private volatile RestClient restClient;
    @Autowired(required = false)
    private PaymentMetrics paymentMetrics;

    @Autowired
    public OutboundWebhookService(
            MerchantWebhookRepository webhookRepository,
            WebhookDeliveryRepository deliveryRepository,
            WebhookSignatureVerifier signatureVerifier,
            ObjectMapper objectMapper,
            @Autowired(required = false) TransactionTemplate transactionTemplate) {
        this.webhookRepository = webhookRepository;
        this.deliveryRepository = deliveryRepository;
        this.signatureVerifier = signatureVerifier;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
        this.restClient = RestClient.builder()
                .requestFactory(nonRedirectingRequestFactory())
                .build();
    }

    public void setRestClientBuilderForTest(RestClient.Builder builder) {
        if (builder != null) {
            this.restClient = builder.build();
        }
    }

    private static SimpleClientHttpRequestFactory nonRedirectingRequestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod) throws IOException {
                super.prepareConnection(connection, httpMethod);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(4000);
        factory.setReadTimeout(5000);
        return factory;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPaymentSucceeded(PaymentSucceededEvent event) {
        if (event == null || event.getMerchantId() == null) return;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("paymentId", event.getPaymentId());
        data.put("orderId", event.getOrderId());
        data.put("providerPaymentId", event.getProviderPaymentId());
        data.put("status", "SUCCESS");
        enqueueEvent(event.getMerchantId(), "payment.captured", "evt_pay_" + event.getPaymentId(), data);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onPaymentFailed(PaymentFailedEvent event) {
        if (event == null || event.getMerchantId() == null) return;
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("paymentId", event.getPaymentId());
        data.put("orderId", event.getOrderId());
        data.put("errorCode", event.getErrorCode());
        data.put("errorDescription", event.getErrorDescription());
        data.put("status", "FAILED");
        enqueueEvent(event.getMerchantId(), "payment.failed", "evt_fail_" + event.getPaymentId(), data);
    }

    public List<WebhookDelivery> enqueueEvent(UUID merchantId, String eventType, String eventId, Map<String, Object> data) {
        List<MerchantWebhook> hooks = webhookRepository.findByMerchantId(merchantId).stream()
                .filter(w -> "ACTIVE".equalsIgnoreCase(w.getStatus()))
                .toList();
        if (hooks.isEmpty()) {
            return List.of();
        }

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId);
        envelope.put("event", eventType);
        envelope.put("merchantId", merchantId);
        envelope.put("createdAt", Instant.now().toString());
        envelope.put("data", data);

        String payloadJson;
        try {
            payloadJson = objectMapper.writeValueAsString(envelope);
        } catch (Exception e) {
            log.warn("Failed to serialize outbound merchant webhook payload for {}: {}", eventId, e.getMessage());
            return List.of();
        }

        List<WebhookDelivery> created = new ArrayList<>();
        for (MerchantWebhook hook : hooks) {
            WebhookDelivery delivery = new WebhookDelivery();
            delivery.setWebhookId(hook.getWebhookId());
            delivery.setMerchantId(merchantId);
            delivery.setEventType(eventType);
            delivery.setEventId(eventId);
            delivery.setTargetUrl(hook.getUrl());
            delivery.setPayloadJson(payloadJson);
            delivery.setStatus("PENDING");
            delivery.setAttemptCount(0);
            created.add(deliveryRepository.save(delivery));
        }
        return created;
    }

    @Scheduled(fixedDelayString = "${payment.webhooks.outbound-relay-ms:5000}")
    public void dispatchPendingDeliveries() {
        List<WebhookDelivery> claimed = claimEligibleDeliveries();
        for (WebhookDelivery delivery : claimed) {
            deliverSingleOutsideTx(delivery);
        }
    }

    public void deliverNow(UUID deliveryId) {
        deliveryRepository.findById(deliveryId).ifPresent(this::deliverSingleOutsideTx);
    }

    private List<WebhookDelivery> claimEligibleDeliveries() {
        Instant now = Instant.now();
        if (transactionTemplate != null) {
            List<WebhookDelivery> res = transactionTemplate.execute(status -> markClaimed(
                    deliveryRepository.lockEligibleDeliveriesForUpdate(now), now));
            return res != null ? res : List.of();
        }
        return markClaimed(deliveryRepository.lockEligibleDeliveriesForUpdate(now), now);
    }

    private List<WebhookDelivery> markClaimed(List<WebhookDelivery> eligible, Instant now) {
        if (eligible == null || eligible.isEmpty()) {
            return List.of();
        }
        List<WebhookDelivery> claimed = new ArrayList<>(eligible.size());
        for (WebhookDelivery d : eligible) {
            d.setStatus("DISPATCHING");
            d.setNextRetryAt(now.plusSeconds(60));
            d.setUpdatedAt(now);
            claimed.add(deliveryRepository.save(d));
        }
        return claimed;
    }

    private void deliverSingleOutsideTx(WebhookDelivery delivery) {
        String secret = webhookRepository.findByMerchantId(delivery.getMerchantId()).stream()
                .filter(w -> w.getWebhookId().equals(delivery.getWebhookId()))
                .map(MerchantWebhook::getSecretEncrypted)
                .findFirst()
                .orElse(null);

        long startNs = System.nanoTime();
        try {
            String safeUrl = WebhookUrlValidator.validateAndNormalize(delivery.getTargetUrl());
            String timestamp = String.valueOf(Instant.now().getEpochSecond());
            String signatureHex = signatureVerifier.calculateSignature(timestamp + "." + delivery.getPayloadJson(), secret);
            String signatureHeader = "t=" + timestamp + ",v1=" + signatureHex;

            ResponseEntity<String> resp = restClient.post()
                    .uri(safeUrl)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-FastPay-Signature", signatureHeader)
                    .header("X-FastPay-Event-Id", delivery.getEventId())
                    .header("X-FastPay-Event-Type", delivery.getEventType())
                    .body(delivery.getPayloadJson())
                    .retrieve()
                    .toEntity(String.class);

            int statusCode = resp.getStatusCode().value();
            long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
            if (statusCode >= 200 && statusCode < 300) {
                markDeliveredInTx(delivery.getId(), statusCode);
                if (paymentMetrics != null) {
                    paymentMetrics.recordOutboundWebhook(delivery.getEventType(), true, durationMs);
                }
            } else {
                markRetryOrFailedInTx(delivery.getId(), statusCode, "Unexpected HTTP status " + statusCode);
                if (paymentMetrics != null) {
                    paymentMetrics.recordOutboundWebhook(delivery.getEventType(), false, durationMs);
                }
            }
        } catch (RestClientResponseException ex) {
            markRetryOrFailedInTx(delivery.getId(), ex.getStatusCode().value(),
                    "HTTP " + ex.getStatusCode().value() + ": " + ex.getMessage());
            if (paymentMetrics != null) {
                paymentMetrics.recordOutboundWebhook(delivery.getEventType(), false, (System.nanoTime() - startNs) / 1_000_000L);
            }
        } catch (Exception ex) {
            markRetryOrFailedInTx(delivery.getId(), null,
                    ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
            if (paymentMetrics != null) {
                paymentMetrics.recordOutboundWebhook(delivery.getEventType(), false, (System.nanoTime() - startNs) / 1_000_000L);
            }
        }
    }

    private void markDeliveredInTx(UUID deliveryId, int statusCode) {
        executeInTx(() -> deliveryRepository.findById(deliveryId).ifPresent(d -> {
            d.setStatus("DELIVERED");
            d.setHttpStatus(statusCode);
            d.setAttemptCount(d.getAttemptCount() + 1);
            d.setDeliveredAt(Instant.now());
            d.setNextRetryAt(null);
            d.setLastError(null);
            d.setUpdatedAt(Instant.now());
            deliveryRepository.save(d);
        }));
    }

    private void markRetryOrFailedInTx(UUID deliveryId, Integer statusCode, String errorMessage) {
        executeInTx(() -> deliveryRepository.findById(deliveryId).ifPresent(d -> {
            int nextAttempt = d.getAttemptCount() + 1;
            d.setAttemptCount(nextAttempt);
            d.setHttpStatus(statusCode);
            d.setLastError(errorMessage != null && errorMessage.length() > 500
                    ? errorMessage.substring(0, 500) : errorMessage);
            d.setUpdatedAt(Instant.now());

            if (nextAttempt >= MAX_ATTEMPTS) {
                d.setStatus("FAILED");
                d.setNextRetryAt(null);
                log.error("[OUTBOUND_WEBHOOK] Delivery {} to {} permanently FAILED after {} attempts: {}",
                        deliveryId, d.getTargetUrl(), nextAttempt, d.getLastError());
            } else {
                long backoffSeconds = Math.min(900L, 30L * (1L << Math.min(nextAttempt - 1, 5)));
                d.setStatus("RETRYING");
                d.setNextRetryAt(Instant.now().plusSeconds(backoffSeconds));
                log.warn("[OUTBOUND_WEBHOOK] Delivery {} attempt {} failed (retry in {}s): {}",
                        deliveryId, nextAttempt, backoffSeconds, d.getLastError());
            }
            deliveryRepository.save(d);
        }));
    }

    private void executeInTx(Runnable action) {
        if (transactionTemplate != null) {
            transactionTemplate.executeWithoutResult(status -> action.run());
        } else {
            action.run();
        }
    }
}
