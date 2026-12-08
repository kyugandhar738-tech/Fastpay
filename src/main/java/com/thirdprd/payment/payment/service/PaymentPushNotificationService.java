package com.thirdprd.payment.payment.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.event.PaymentCreatedEvent;
import com.thirdprd.payment.payment.event.PaymentFailedEvent;
import com.thirdprd.payment.payment.event.PaymentSucceededEvent;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

@Service
public class PaymentPushNotificationService {

    private static final Logger log = LoggerFactory.getLogger(PaymentPushNotificationService.class);
    public static final String SSE_PUBSUB_CHANNEL = "fastpay:sse:payment-status";
    private static final int MAX_ACTIVE_EMITTERS = 500;

    private final String instanceNodeId = UUID.randomUUID().toString();
    private final Map<UUID, Set<SseEmitter>> activeEmitters = new ConcurrentHashMap<>();

    @Value("${payment.sse.timeout-ms:300000}")
    private long sseTimeoutMs = 300_000L; // Aligned with 300s frontend checkout timeout

    @Autowired(required = false)
    private PaymentRepository paymentRepository;

    @Autowired(required = false)
    private StringRedisTemplate redisTemplate;

    @Autowired(required = false)
    private Environment environment;

    private ObjectMapper objectMapper = new ObjectMapper();

    @Autowired(required = false)
    public void setObjectMapper(ObjectMapper objectMapper) {
        if (objectMapper != null) {
            this.objectMapper = objectMapper;
        }
    }

    public long getSseTimeoutMs() {
        return sseTimeoutMs;
    }

    public String getInstanceNodeId() {
        return instanceNodeId;
    }

    public SseEmitter subscribe(UUID paymentId) {
        int currentTotal = activeEmitters.values().stream().mapToInt(Set::size).sum();
        if (currentTotal >= MAX_ACTIVE_EMITTERS) {
            throw new com.thirdprd.payment.common.exception.ServiceUnavailableException("SSE connection limit reached. Please retry shortly.");
        }

        SseEmitter emitter = new SseEmitter(sseTimeoutMs);

        activeEmitters.computeIfAbsent(paymentId, k -> new CopyOnWriteArraySet<>()).add(emitter);

        emitter.onCompletion(() -> removeEmitter(paymentId, emitter));
        emitter.onTimeout(() -> removeEmitter(paymentId, emitter));
        emitter.onError((ex) -> removeEmitter(paymentId, emitter));

        // Initial State Sync on Connect: Push current payment status if initialized
        if (paymentRepository != null && paymentId != null) {
            try {
                Optional<Payment> paymentOpt = paymentRepository.findById(paymentId);
                if (paymentOpt.isPresent()) {
                    Payment payment = paymentOpt.get();
                    Map<String, Object> initialSync = Map.of(
                            "event", "INITIAL_SYNC",
                            "paymentId", payment.getId().toString(),
                            "status", payment.getStatus().name(),
                            "providerPaymentId", payment.getProviderPaymentId() != null ? payment.getProviderPaymentId() : ""
                    );
                    emitter.send(SseEmitter.event().name("payment-status").data(initialSync));
                }
            } catch (Exception e) {
                log.warn("Failed to send initial state sync for paymentId {}: {}", paymentId, e.getMessage());
            }
        }

        log.info("Client subscribed to SSE stream for paymentId: {}. Active subscribers: {}", paymentId, getSubscriberCount(paymentId));
        return emitter;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handlePaymentCreated(PaymentCreatedEvent event) {
        pushStatusEvent(event.getPaymentId(), "CREATED", PaymentStatus.CREATED.name(), Map.of(
                "orderId", event.getOrderId().toString(),
                "amount", event.getAmount(),
                "currency", event.getCurrency()
        ));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handlePaymentSucceeded(PaymentSucceededEvent event) {
        pushStatusEvent(event.getPaymentId(), "SUCCEEDED", PaymentStatus.SUCCESS.name(), Map.of(
                "orderId", event.getOrderId().toString(),
                "providerPaymentId", event.getProviderPaymentId() != null ? event.getProviderPaymentId() : ""
        ));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handlePaymentFailed(PaymentFailedEvent event) {
        pushStatusEvent(event.getPaymentId(), "FAILED", PaymentStatus.FAILED.name(), Map.of(
                "orderId", event.getOrderId().toString(),
                "errorCode", event.getErrorCode() != null ? event.getErrorCode() : "PAYMENT_FAILED",
                "errorDescription", event.getErrorDescription() != null ? event.getErrorDescription() : ""
        ));
    }

    private void pushStatusEvent(UUID paymentId, String eventType, String status, Map<String, Object> details) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("event", eventType);
        payload.put("paymentId", paymentId.toString());
        payload.put("status", status);
        payload.put("timestamp", System.currentTimeMillis());
        if (details != null) {
            payload.putAll(details);
        }

        deliverToLocalEmitters(paymentId, payload);
        broadcastToCluster(payload);
    }

    /**
     * Receives cross-instance SSE broadcasts from Redis Pub/Sub and delivers to local subscribers.
     */
    public void onRedisSseMessage(String messageJson) {
        if (messageJson == null || messageJson.isBlank()) {
            return;
        }
        try {
            Map<String, Object> msg = objectMapper.readValue(messageJson, new TypeReference<Map<String, Object>>() {});
            String origin = msg.get("originNodeId") != null ? String.valueOf(msg.get("originNodeId")) : null;
            if (instanceNodeId.equals(origin)) {
                return; // Already delivered locally on origin node
            }
            Object pidObj = msg.get("paymentId");
            if (pidObj == null) {
                return;
            }
            UUID paymentId = UUID.fromString(String.valueOf(pidObj));
            msg.remove("originNodeId");
            deliverToLocalEmitters(paymentId, msg);
        } catch (Exception e) {
            log.warn("Failed to process Redis Pub/Sub SSE broadcast: {}", e.getMessage());
        }
    }

    private void broadcastToCluster(Map<String, Object> payload) {
        if (redisTemplate == null) {
            return;
        }
        boolean isTestProfile = environment != null && environment.acceptsProfiles(Profiles.of("test"));
        if (isTestProfile) {
            return;
        }
        try {
            Map<String, Object> clusterPayload = new HashMap<>(payload);
            clusterPayload.put("originNodeId", instanceNodeId);
            redisTemplate.convertAndSend(SSE_PUBSUB_CHANNEL, objectMapper.writeValueAsString(clusterPayload));
        } catch (Exception e) {
            log.debug("Redis SSE Pub/Sub broadcast skipped ({}): {}", SSE_PUBSUB_CHANNEL, e.getMessage());
        }
    }

    private void deliverToLocalEmitters(UUID paymentId, Map<String, Object> payload) {
        long startMs = System.currentTimeMillis();
        Set<SseEmitter> emitters = activeEmitters.get(paymentId);
        if (emitters == null || emitters.isEmpty()) {
            log.debug("No active SSE subscribers for paymentId: {}", paymentId);
            return;
        }

        String status = payload.get("status") != null ? String.valueOf(payload.get("status")) : "";
        boolean isTerminal = PaymentStatus.SUCCESS.name().equals(status) || PaymentStatus.FAILED.name().equals(status);

        List<SseEmitter> deadEmitters = new ArrayList<>();
        for (SseEmitter emitter : emitters) {
            try {
                emitter.send(SseEmitter.event().name("payment-status").data(payload));
                if (isTerminal) {
                    emitter.complete();
                    deadEmitters.add(emitter);
                }
            } catch (IOException | IllegalStateException e) {
                deadEmitters.add(emitter);
            }
        }

        for (SseEmitter dead : deadEmitters) {
            removeEmitter(paymentId, dead);
        }

        long pushLatencyMs = System.currentTimeMillis() - startMs;
        log.info("[PERF_TIMING] paymentId={} | hop=T5->T6_push | status={} | latencyMs={}", paymentId, status, pushLatencyMs);
    }

    @Scheduled(fixedDelayString = "${payment.sse.heartbeat-ms:25000}")
    public void sendHeartbeats() {
        for (Map.Entry<UUID, Set<SseEmitter>> entry : activeEmitters.entrySet()) {
            UUID paymentId = entry.getKey();
            for (SseEmitter emitter : entry.getValue()) {
                try {
                    emitter.send(SseEmitter.event().name("heartbeat").data("ping"));
                } catch (IOException | IllegalStateException e) {
                    removeEmitter(paymentId, emitter);
                }
            }
        }
    }

    private void removeEmitter(UUID paymentId, SseEmitter emitter) {
        Set<SseEmitter> emitters = activeEmitters.get(paymentId);
        if (emitters != null) {
            emitters.remove(emitter);
            if (emitters.isEmpty()) {
                activeEmitters.remove(paymentId);
            }
        }
    }

    public int getSubscriberCount(UUID paymentId) {
        Set<SseEmitter> emitters = activeEmitters.get(paymentId);
        return emitters != null ? emitters.size() : 0;
    }
}
