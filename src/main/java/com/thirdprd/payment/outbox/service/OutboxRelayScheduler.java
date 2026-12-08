package com.thirdprd.payment.outbox.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.config.RabbitMQConfig;
import com.thirdprd.payment.config.metrics.PaymentMetrics;
import com.thirdprd.payment.outbox.entity.OutboxEvent;
import com.thirdprd.payment.outbox.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class OutboxRelayScheduler {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayScheduler.class);
    public static final int MAX_RETRIES = 10;

    private final OutboxEventRepository outboxEventRepository;
    private final RabbitTemplate rabbitTemplate;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final ObjectMapper objectMapper;
    private final Environment environment;

    @Autowired(required = false)
    private TransactionTemplate transactionTemplate;
    @Autowired(required = false)
    private PaymentMetrics paymentMetrics;

    public OutboxRelayScheduler(
            OutboxEventRepository outboxEventRepository,
            @Autowired(required = false) RabbitTemplate rabbitTemplate,
            ApplicationEventPublisher applicationEventPublisher,
            ObjectMapper objectMapper,
            Environment environment) {
        this.outboxEventRepository = outboxEventRepository;
        this.rabbitTemplate = rabbitTemplate;
        this.applicationEventPublisher = applicationEventPublisher;
        this.objectMapper = objectMapper;
        this.environment = environment;
    }

    @Autowired(required = false)
    public void setTransactionTemplate(TransactionTemplate transactionTemplate) {
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Claim-Publish-Ack outbox relay:
     * Step 1 (short TX): Claim eligible rows by marking DISPATCHING with a 60s lease and release DB locks.
     * Step 2 (no TX): Publish to RabbitMQ / local bus without holding HikariCP connections or row locks.
     * Step 3 (short TX): Mark PUBLISHED on success or reschedule/FAILED on failure.
     */
    @Scheduled(fixedDelayString = "${payment.outbox.relay-interval-ms:5000}")
    public void relayPendingEvents() {
        List<OutboxEvent> claimed = claimEligibleBatch();
        for (OutboxEvent event : claimed) {
            publishAndAck(event);
        }
    }

    public void dispatchById(UUID outboxId) {
        if (outboxId == null) {
            return;
        }
        claimSingleEvent(outboxId).ifPresent(this::publishAndAck);
    }

    private List<OutboxEvent> claimEligibleBatch() {
        Instant now = Instant.now();
        if (transactionTemplate != null) {
            List<OutboxEvent> claimed = transactionTemplate.execute(status -> markClaimed(
                    outboxEventRepository.lockEligiblePendingEventsForUpdate(now), now));
            return claimed != null ? claimed : List.of();
        }
        return markClaimed(outboxEventRepository.lockEligiblePendingEventsForUpdate(now), now);
    }

    private java.util.Optional<OutboxEvent> claimSingleEvent(UUID outboxId) {
        Instant now = Instant.now();
        if (transactionTemplate != null) {
            return transactionTemplate.execute(status -> outboxEventRepository.lockPendingEventByIdForUpdate(outboxId)
                    .map(evt -> markSingleClaimed(evt, now)));
        }
        return outboxEventRepository.lockPendingEventByIdForUpdate(outboxId)
                .map(evt -> markSingleClaimed(evt, now));
    }

    private List<OutboxEvent> markClaimed(List<OutboxEvent> pending, Instant now) {
        if (pending == null || pending.isEmpty()) {
            return List.of();
        }
        List<OutboxEvent> snapshots = new ArrayList<>(pending.size());
        for (OutboxEvent event : pending) {
            snapshots.add(markSingleClaimed(event, now));
        }
        return snapshots;
    }

    private OutboxEvent markSingleClaimed(OutboxEvent event, Instant now) {
        event.setStatus("DISPATCHING");
        event.setNextRetryAt(now.plusSeconds(60));
        return outboxEventRepository.save(event);
    }

    private void publishAndAck(OutboxEvent event) {
        try {
            Class<?> eventClass = Class.forName(event.getEventType());
            Object payload = objectMapper.readValue(event.getPayloadJson(), eventClass);
            boolean isTestProfile = environment.acceptsProfiles(Profiles.of("test"));

            if (rabbitTemplate != null) {
                try {
                    rabbitTemplate.convertAndSend(RabbitMQConfig.EXCHANGE_NAME, event.getRoutingKey(), payload);
                } catch (Exception amqpEx) {
                    if (!isTestProfile) {
                        throw amqpEx;
                    }
                    log.debug("[OUTBOX] RabbitMQ unavailable in test profile for outbox {}: {}", event.getId(), amqpEx.getMessage());
                }
            } else if (!isTestProfile) {
                throw new IllegalStateException("RabbitTemplate unavailable in production profile");
            }

            applicationEventPublisher.publishEvent(payload);
            markPublishedInTx(event.getId());
            if (paymentMetrics != null) {
                paymentMetrics.recordOutboxEvent("PUBLISHED");
            }
        } catch (Exception ex) {
            markRetryOrFailedInTx(event.getId(), ex);
            if (paymentMetrics != null) {
                paymentMetrics.recordOutboxEvent("RETRY_OR_FAILED");
            }
        }
    }

    private void markPublishedInTx(UUID eventId) {
        Runnable updater = () -> outboxEventRepository.findById(eventId).ifPresent(evt -> {
            evt.setStatus("PUBLISHED");
            evt.setPublishedAt(Instant.now());
            evt.setNextRetryAt(null);
            evt.setLastError(null);
            outboxEventRepository.save(evt);
        });
        executeUpdaterInTx(updater);
    }

    private void markRetryOrFailedInTx(UUID eventId, Exception ex) {
        Runnable updater = () -> outboxEventRepository.findById(eventId).ifPresent(evt -> {
            int retries = evt.getRetryCount() + 1;
            evt.setRetryCount(retries);
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            evt.setLastError(msg.length() > 500 ? msg.substring(0, 500) : msg);
            if (retries >= MAX_RETRIES) {
                evt.setStatus("FAILED");
                evt.setNextRetryAt(null);
                log.error("[OUTBOX] Outbox event {} exceeded max retries ({}): {}", evt.getId(), MAX_RETRIES, msg);
            } else {
                long backoffSeconds = Math.min(300L, 10L * (1L << Math.min(retries - 1, 5)));
                evt.setStatus("PENDING");
                evt.setNextRetryAt(Instant.now().plusSeconds(backoffSeconds));
                log.warn("[OUTBOX] Failed to dispatch outbox event {} (attempt {}, nextRetry={}s): {}",
                        evt.getId(), retries, backoffSeconds, msg);
            }
            outboxEventRepository.save(evt);
        });
        executeUpdaterInTx(updater);
    }

    private void executeUpdaterInTx(Runnable updater) {
        if (transactionTemplate != null) {
            transactionTemplate.executeWithoutResult(status -> updater.run());
        } else {
            updater.run();
        }
    }
}

