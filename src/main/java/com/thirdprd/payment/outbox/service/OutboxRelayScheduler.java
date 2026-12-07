package com.thirdprd.payment.outbox.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.config.RabbitMQConfig;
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
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

@Service
public class OutboxRelayScheduler {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayScheduler.class);
    private static final int MAX_RETRIES = 10;

    private final OutboxEventRepository outboxEventRepository;
    private final RabbitTemplate rabbitTemplate;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final ObjectMapper objectMapper;
    private final Environment environment;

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

    @Scheduled(fixedDelayString = "${payment.outbox.relay-interval-ms:5000}")
    @Transactional
    public void relayPendingEvents() {
        List<OutboxEvent> pending = outboxEventRepository.findTop50ByStatusOrderByCreatedAtAsc("PENDING");
        for (OutboxEvent event : pending) {
            dispatchSingle(event);
        }
    }

    @Transactional
    public void dispatchById(java.util.UUID outboxId) {
        outboxEventRepository.findById(outboxId)
                .filter(e -> "PENDING".equals(e.getStatus()))
                .ifPresent(this::dispatchSingle);
    }

    private void dispatchSingle(OutboxEvent event) {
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
            event.setStatus("PUBLISHED");
            event.setPublishedAt(Instant.now());
            event.setLastError(null);
            outboxEventRepository.save(event);
        } catch (Exception ex) {
            int retries = event.getRetryCount() + 1;
            event.setRetryCount(retries);
            String msg = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            event.setLastError(msg.length() > 500 ? msg.substring(0, 500) : msg);
            if (retries >= MAX_RETRIES) {
                event.setStatus("FAILED");
                log.error("[OUTBOX] Outbox event {} exceeded max retries ({}): {}", event.getId(), MAX_RETRIES, msg);
            } else {
                log.warn("[OUTBOX] Failed to dispatch outbox event {} (attempt {}): {}", event.getId(), retries, msg);
            }
            outboxEventRepository.save(event);
        }
    }
}

