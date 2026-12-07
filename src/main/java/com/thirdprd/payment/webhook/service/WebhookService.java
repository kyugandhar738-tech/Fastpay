package com.thirdprd.payment.webhook.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.payment.event.PaymentEventPublisher;
import com.thirdprd.payment.payment.service.PaymentService;
import com.thirdprd.payment.webhook.event.WebhookReceivedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;

@Service
public class WebhookService {

    private static final Logger log = LoggerFactory.getLogger(WebhookService.class);
    private static final Set<String> PLACEHOLDER_WEBHOOK_SECRETS = Set.of(
            "default_webhook_secret_key", "xxxxxxxxxxxxxxxx", "placeholder"
    );

    private final WebhookSignatureVerifier signatureVerifier;
    private final PaymentService paymentService;
    private final ObjectMapper objectMapper;
    private final PaymentEventPublisher eventPublisher;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thirdprd.payment.webhook.repository.WebhookInboundEventRepository inboundEventRepository;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thirdprd.payment.provider.config.RazorpayConfig razorpayConfig;

    public WebhookService(WebhookSignatureVerifier signatureVerifier,
                          PaymentService paymentService,
                          ObjectMapper objectMapper,
                          PaymentEventPublisher eventPublisher) {
        this.signatureVerifier = signatureVerifier;
        this.paymentService = paymentService;
        this.objectMapper = objectMapper;
        this.eventPublisher = eventPublisher;
    }

    public enum WebhookIngestionResult {
        SUCCESS,
        INVALID_SIGNATURE,
        DUPLICATE_ALREADY_PROCESSED
    }

    public WebhookIngestionResult ingestWebhook(String provider, String signature, String rawPayload) {
        return ingestWebhook(provider, signature, null, rawPayload);
    }

    public WebhookIngestionResult ingestWebhook(String provider, String signature, String eventIdHeader, String rawPayload) {
        String providerSecret = resolveProviderSecret(provider);

        // Step 1: Verify HMAC signature directly on raw bytes string
        boolean isSignatureValid = signatureVerifier.verifySignature(rawPayload, signature, providerSecret);
        String providerEventId = extractProviderEventId(provider, rawPayload, eventIdHeader);
        UUID webhookEventId = UUID.randomUUID();

        WebhookReceivedEvent event = new WebhookReceivedEvent(
                webhookEventId,
                provider,
                providerEventId,
                rawPayload,
                isSignatureValid
        );

        // Step 2: Explicit early-return if signature is invalid (publish audit event only, NEVER touch PaymentStateMachine)
        if (!isSignatureValid) {
            eventPublisher.publishWebhookReceived(event);
            log.warn("Invalid signature for webhook event {} from {}. Published audit event but aborting state transition.", providerEventId, provider);
            return WebhookIngestionResult.INVALID_SIGNATURE;
        }

        // Step 3: Deduplicate BEFORE publishing valid WebhookReceivedEvent to RabbitMQ/async consumers
        if (inboundEventRepository != null) {
            if (inboundEventRepository.existsByProviderAndProviderEventId(provider, providerEventId)) {
                log.info("Duplicate webhook event {} from {} already processed. Skipping duplicate dispatch.", providerEventId, provider);
                return WebhookIngestionResult.DUPLICATE_ALREADY_PROCESSED;
            }
            try {
                String payloadHash = sha256Hex(rawPayload != null ? rawPayload : "");
                com.thirdprd.payment.webhook.entity.WebhookInboundEvent inboundEvent =
                        com.thirdprd.payment.webhook.entity.WebhookInboundEvent.builder()
                                .provider(provider)
                                .providerEventId(providerEventId)
                                .payloadHash(payloadHash)
                                .status("PROCESSED")
                                .build();
                inboundEventRepository.save(inboundEvent);
            } catch (org.springframework.dao.DataIntegrityViolationException e) {
                log.info("Duplicate concurrent webhook event {} from {} captured via DB unique constraint. Skipping duplicate dispatch.", providerEventId, provider);
                return WebhookIngestionResult.DUPLICATE_ALREADY_PROCESSED;
            }
        }

        // Step 4: Publish verified, non-duplicate WebhookReceivedEvent
        eventPublisher.publishWebhookReceived(event);

        return WebhookIngestionResult.SUCCESS;
    }

    private String resolveProviderSecret(String provider) {
        if ("RAZORPAY".equalsIgnoreCase(provider) && razorpayConfig != null) {
            String rzpSecret = razorpayConfig.getWebhookSecret();
            if (rzpSecret != null && !rzpSecret.isBlank()
                    && !PLACEHOLDER_WEBHOOK_SECRETS.contains(rzpSecret.trim().toLowerCase())) {
                return rzpSecret;
            }
        }
        return null;
    }

    @Async("webhookTaskExecutor")
    public void processWebhookAsync(WebhookReceivedEvent event) {
        try {
            processWebhookEvent(event);
        } catch (Exception e) {
            log.error("Failed to process webhook event ID: {}",
                    event != null ? event.getProviderEventId() : "null", e);
        }
    }

    /**
     * Synchronous webhook state transition handler used by RabbitMQ listeners so transient DB/service
     * failures propagate back to the broker for retry and DLQ routing.
     */
    public void processWebhookEvent(WebhookReceivedEvent event) {
        if (event == null || Boolean.FALSE.equals(event.getSignatureValid())) {
            log.warn("Skipping state processing for webhook event: missing event or invalid signature");
            return;
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(event.getRawPayload());
            if (root.isTextual()) {
                root = objectMapper.readTree(root.asText());
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("Malformed webhook payload for event ID: " + event.getProviderEventId(), e);
        }
            String providerPaymentId = null;
            PaymentStatus targetStatus = null;
            String errorCode = null;
            String errorDescription = null;
            Long payloadAmount = null;
            String payloadCurrency = null;

            // Check if payload matches Razorpay webhook event schema
            if (root.has("event") && root.has("payload")) {
                String eventName = root.get("event").asText();
                JsonNode payloadNode = root.get("payload");

                if (payloadNode.has("payment") && payloadNode.get("payment").has("entity")) {
                    JsonNode paymentEntity = payloadNode.get("payment").get("entity");
                    providerPaymentId = paymentEntity.has("id") ? paymentEntity.get("id").asText() : null;
                    if (providerPaymentId == null && paymentEntity.has("order_id")) {
                        providerPaymentId = paymentEntity.get("order_id").asText();
                    }
                    if (paymentEntity.has("amount")) {
                        payloadAmount = paymentEntity.get("amount").asLong();
                    }
                    if (paymentEntity.has("currency")) {
                        payloadCurrency = paymentEntity.get("currency").asText();
                    }

                    if ("payment.captured".equalsIgnoreCase(eventName) || "order.paid".equalsIgnoreCase(eventName)) {
                        targetStatus = PaymentStatus.SUCCESS;
                    } else if ("payment.failed".equalsIgnoreCase(eventName)) {
                        targetStatus = PaymentStatus.FAILED;
                        errorCode = paymentEntity.has("error_code") ? paymentEntity.get("error_code").asText() : "PAYMENT_FAILED";
                        errorDescription = paymentEntity.has("error_description") ? paymentEntity.get("error_description").asText() : "Razorpay payment failed";
                    }
                } else if (payloadNode.has("order") && payloadNode.get("order").has("entity")) {
                    JsonNode orderEntity = payloadNode.get("order").get("entity");
                    providerPaymentId = orderEntity.has("id") ? orderEntity.get("id").asText() : null;
                    if (orderEntity.has("amount")) {
                        payloadAmount = orderEntity.get("amount").asLong();
                    }
                    if (orderEntity.has("currency")) {
                        payloadCurrency = orderEntity.get("currency").asText();
                    }
                    if ("order.paid".equalsIgnoreCase(eventName)) {
                        targetStatus = PaymentStatus.SUCCESS;
                    }
                }
            } else {
                // Mock / default / UPI payload format
                providerPaymentId = root.has("provider_payment_id") ? root.get("provider_payment_id").asText() : null;
                if (providerPaymentId == null && root.has("paymentId")) {
                    providerPaymentId = root.get("paymentId").asText();
                }
                if (providerPaymentId == null && root.has("payment_id")) {
                    providerPaymentId = root.get("payment_id").asText();
                }
                if (providerPaymentId == null && root.has("upi_reference_id")) {
                    providerPaymentId = root.get("upi_reference_id").asText();
                }
                if (root.has("amount")) {
                    payloadAmount = root.get("amount").asLong();
                }
                if (root.has("currency")) {
                    payloadCurrency = root.get("currency").asText();
                }
                if (root.has("event")) {
                    String evt = root.get("event").asText();
                    if ("PAYMENT_SUCCESS".equalsIgnoreCase(evt)) {
                        targetStatus = PaymentStatus.SUCCESS;
                    } else if ("PAYMENT_FAILED".equalsIgnoreCase(evt)) {
                        targetStatus = PaymentStatus.FAILED;
                    }
                }
                String statusStr = root.has("status") ? root.get("status").asText() : null;
                if (statusStr != null) {
                    try {
                        targetStatus = PaymentStatus.valueOf(statusStr.toUpperCase());
                    } catch (IllegalArgumentException ignored) {}
                }
                errorCode = root.has("error_code") ? root.get("error_code").asText() : null;
                errorDescription = root.has("error_description") ? root.get("error_description").asText() : null;
            }

            if (providerPaymentId != null && targetStatus != null) {
                try {
                    long t3Start = System.currentTimeMillis();
                    paymentService.processProviderStatusUpdate(
                            providerPaymentId,
                            targetStatus,
                            errorCode,
                            errorDescription,
                            "Updated via inbound webhook event: " + event.getProviderEventId(),
                            payloadAmount,
                            payloadCurrency
                    );
                    long t3toT4Ms = System.currentTimeMillis() - t3Start;
                    log.info("[PERF_TIMING] webhookEventId={} | hop=T3->T4_state_transition | latencyMs={}", event.getWebhookEventId(), t3toT4Ms);
                } catch (com.thirdprd.payment.common.exception.InvalidStateTransitionException iste) {
                    log.warn("[OUT_OF_ORDER_WEBHOOK] Ignoring invalid state transition for payment with ref {}: {}. Payment state will not regress.",
                            providerPaymentId, iste.getMessage());
                }
            }

            log.info("Successfully processed webhook event ID: {}", event.getProviderEventId());
    }

    public void processWebhookAsync(UUID webhookEventId) {
        log.warn("Legacy processWebhookAsync called with UUID {}; state processing delegated to WebhookReceivedEvent consumer", webhookEventId);
    }

    private String extractProviderEventId(String provider, String rawPayload, String eventIdHeader) {
        if (eventIdHeader != null && !eventIdHeader.isBlank()) {
            return eventIdHeader.trim();
        }
        try {
            JsonNode node = objectMapper.readTree(rawPayload);
            if (node.has("eventId") && !node.get("eventId").asText().isBlank()) {
                return node.get("eventId").asText();
            }
            if (node.has("event_id") && !node.get("event_id").asText().isBlank()) {
                return node.get("event_id").asText();
            }
            if (node.has("id") && !node.get("id").asText().isBlank()) {
                return node.get("id").asText();
            }
        } catch (Exception ignored) {
        }
        String deterministicInput = (provider != null ? provider.toUpperCase() : "UNKNOWN") + ":" + (rawPayload != null ? rawPayload : "");
        return "evt_hash_" + sha256Hex(deterministicInput).substring(0, 24);
    }

    private String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
