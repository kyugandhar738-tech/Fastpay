package com.thirdprd.payment.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.config.RabbitMQConfig;
import com.thirdprd.payment.outbox.entity.OutboxEvent;
import com.thirdprd.payment.outbox.repository.OutboxEventRepository;
import com.thirdprd.payment.outbox.service.OutboxRelayScheduler;
import com.thirdprd.payment.payment.event.PaymentCreatedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

@SpringBootTest
@ActiveProfiles("test")
class OutboxRelayComprehensiveIntegrationTest {

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @BeforeEach
    void setUp() {
        outboxEventRepository.deleteAll();
    }

    @Test
    void testRelayPublishesOutsideActiveDbTransactionAndReclaimsStaleDispatching() throws Exception {
        AtomicBoolean txActiveDuringAmqpPublish = new AtomicBoolean(true);
        AtomicBoolean txActiveDuringAppEvent = new AtomicBoolean(true);

        RabbitTemplate probeRabbit = Mockito.mock(RabbitTemplate.class);
        doAnswer(inv -> {
            txActiveDuringAmqpPublish.set(TransactionSynchronizationManager.isActualTransactionActive());
            return null;
        }).when(probeRabbit).convertAndSend(eq(RabbitMQConfig.EXCHANGE_NAME), eq(RabbitMQConfig.ROUTING_KEY_PAYMENT_CREATED), any(Object.class));

        ApplicationEventPublisher probeAppPublisher = evt ->
                txActiveDuringAppEvent.set(TransactionSynchronizationManager.isActualTransactionActive());

        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        OutboxRelayScheduler scheduler = new OutboxRelayScheduler(
                outboxEventRepository, probeRabbit, probeAppPublisher, objectMapper, prodEnv
        );
        scheduler.setTransactionTemplate(transactionTemplate);

        PaymentCreatedEvent payload = new PaymentCreatedEvent(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 50000L, "INR");
        String json = objectMapper.writeValueAsString(payload);

        // Stale DISPATCHING row whose lease expired in the past should also be reclaimed cleanly
        OutboxEvent staleDispatching = new OutboxEvent(
                PaymentCreatedEvent.class.getName(), RabbitMQConfig.ROUTING_KEY_PAYMENT_CREATED, json);
        staleDispatching.setStatus("DISPATCHING");
        staleDispatching.setNextRetryAt(Instant.now().minusSeconds(120));
        staleDispatching = outboxEventRepository.save(staleDispatching);

        scheduler.relayPendingEvents();

        assertFalse(txActiveDuringAmqpPublish.get(), "AMQP publish must run strictly outside active DB transaction");
        assertFalse(txActiveDuringAppEvent.get(), "ApplicationEventPublisher dispatch must run outside active DB transaction");

        OutboxEvent updated = outboxEventRepository.findById(staleDispatching.getId()).orElseThrow();
        assertEquals("PUBLISHED", updated.getStatus());
        assertNotNull(updated.getPublishedAt());
        assertNull(updated.getNextRetryAt());
    }

    @Test
    void testBrokerFailureReschedulesWithBackoffAndEventuallyMarksFailed() throws Exception {
        RabbitTemplate failingRabbit = Mockito.mock(RabbitTemplate.class);
        doThrow(new RuntimeException("RabbitMQ broker unreachable"))
                .when(failingRabbit).convertAndSend(any(String.class), any(String.class), any(Object.class));

        MockEnvironment prodEnv = new MockEnvironment();
        prodEnv.setActiveProfiles("prod");

        OutboxRelayScheduler scheduler = new OutboxRelayScheduler(
                outboxEventRepository, failingRabbit, evt -> {}, objectMapper, prodEnv
        );
        scheduler.setTransactionTemplate(transactionTemplate);

        PaymentCreatedEvent payload = new PaymentCreatedEvent(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 25000L, "INR");
        OutboxEvent evt = outboxEventRepository.save(new OutboxEvent(
                PaymentCreatedEvent.class.getName(),
                RabbitMQConfig.ROUTING_KEY_PAYMENT_CREATED,
                objectMapper.writeValueAsString(payload)
        ));

        // Attempt 1 fails -> PENDING with backoff nextRetryAt in the future
        scheduler.dispatchById(evt.getId());
        OutboxEvent afterAttempt1 = outboxEventRepository.findById(evt.getId()).orElseThrow();
        assertEquals("PENDING", afterAttempt1.getStatus());
        assertEquals(1, afterAttempt1.getRetryCount());
        assertNotNull(afterAttempt1.getNextRetryAt());
        assertTrue(afterAttempt1.getNextRetryAt().isAfter(Instant.now()));

        // Simulate retryCount already at MAX_RETRIES - 1 -> next failure transitions to FAILED
        afterAttempt1.setRetryCount(OutboxRelayScheduler.MAX_RETRIES - 1);
        afterAttempt1.setNextRetryAt(Instant.now().minusSeconds(5));
        outboxEventRepository.save(afterAttempt1);

        scheduler.relayPendingEvents();
        OutboxEvent exhausted = outboxEventRepository.findById(evt.getId()).orElseThrow();
        assertEquals("FAILED", exhausted.getStatus());
        assertEquals(OutboxRelayScheduler.MAX_RETRIES, exhausted.getRetryCount());
        assertNull(exhausted.getNextRetryAt());
    }
}
