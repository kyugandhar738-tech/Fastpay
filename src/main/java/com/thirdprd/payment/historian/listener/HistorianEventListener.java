package com.thirdprd.payment.historian.listener;

import com.thirdprd.payment.config.RabbitMQConfig;
import com.thirdprd.payment.historian.entity.HistorianPaymentEvent;
import com.thirdprd.payment.historian.entity.HistorianWebhookEvent;
import com.thirdprd.payment.historian.repository.HistorianPaymentEventRepository;
import com.thirdprd.payment.historian.repository.HistorianWebhookEventRepository;
import com.thirdprd.payment.payment.event.PaymentCreatedEvent;
import com.thirdprd.payment.payment.event.PaymentFailedEvent;
import com.thirdprd.payment.payment.event.PaymentSucceededEvent;
import com.thirdprd.payment.webhook.event.WebhookReceivedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

@Component
public class HistorianEventListener {

    private static final Logger log = LoggerFactory.getLogger(HistorianEventListener.class);

    private final HistorianWebhookEventRepository webhookEventRepository;
    private final HistorianPaymentEventRepository paymentEventRepository;

    @Autowired(required = false)
    private Environment environment;

    public HistorianEventListener(HistorianWebhookEventRepository webhookEventRepository,
                                  HistorianPaymentEventRepository paymentEventRepository) {
        this.webhookEventRepository = webhookEventRepository;
        this.paymentEventRepository = paymentEventRepository;
    }

    private boolean isLocalSpringFallbackActive() {
        if (environment == null) {
            return true;
        }
        boolean autoStartup = Boolean.parseBoolean(
                environment.getProperty("spring.rabbitmq.listener.simple.auto-startup", "true"));
        return !autoStartup || environment.acceptsProfiles(Profiles.of("test"));
    }

    @RabbitListener(queues = RabbitMQConfig.WEBHOOK_HISTORIAN_QUEUE, autoStartup = "${spring.rabbitmq.listener.simple.auto-startup:true}")
    @Transactional(transactionManager = "mysqlTransactionManager")
    public void handleWebhookEventFromRabbit(WebhookReceivedEvent event) {
        log.info("Historian: Consuming WebhookReceivedEvent from RabbitMQ for event ID: {}", event.getWebhookEventId());
        saveWebhookEventToMysql(event);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(transactionManager = "mysqlTransactionManager", propagation = Propagation.REQUIRES_NEW)
    public void handleWebhookEventFromSpring(WebhookReceivedEvent event) {
        if (!isLocalSpringFallbackActive()) {
            return;
        }
        log.info("Historian: Processing WebhookReceivedEvent from local event bus for event ID: {}", event.getWebhookEventId());
        saveWebhookEventToMysql(event);
    }

    @RabbitListener(queues = RabbitMQConfig.PAYMENT_HISTORIAN_QUEUE, autoStartup = "${spring.rabbitmq.listener.simple.auto-startup:true}")
    @Transactional(transactionManager = "mysqlTransactionManager")
    public void handlePaymentEventFromRabbit(Object event) {
        if (event instanceof PaymentSucceededEvent succeeded) {
            savePaymentEventToMysql(succeeded.getPaymentId().toString(), "PROCESSING", "SUCCEEDED", "Payment captured successfully");
        } else if (event instanceof PaymentFailedEvent failed) {
            savePaymentEventToMysql(failed.getPaymentId().toString(), "PROCESSING", "FAILED", failed.getReason());
        } else if (event instanceof PaymentCreatedEvent created) {
            savePaymentEventToMysql(created.getPaymentId().toString(), null, "CREATED", "Payment created");
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(transactionManager = "mysqlTransactionManager", propagation = Propagation.REQUIRES_NEW)
    public void handlePaymentSucceededFromSpring(PaymentSucceededEvent event) {
        if (!isLocalSpringFallbackActive()) {
            return;
        }
        savePaymentEventToMysql(event.getPaymentId().toString(), "PROCESSING", "SUCCEEDED", "Payment captured successfully");
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(transactionManager = "mysqlTransactionManager", propagation = Propagation.REQUIRES_NEW)
    public void handlePaymentFailedFromSpring(PaymentFailedEvent event) {
        if (!isLocalSpringFallbackActive()) {
            return;
        }
        savePaymentEventToMysql(event.getPaymentId().toString(), "PROCESSING", "FAILED", event.getReason());
    }

    private void saveWebhookEventToMysql(WebhookReceivedEvent event) {
        if (event == null || event.getWebhookEventId() == null) return;

        String idStr = event.getWebhookEventId().toString();
        String provider = event.getProvider() != null ? event.getProvider() : "UNKNOWN";
        String providerEventId = event.getProviderEventId() != null ? event.getProviderEventId() : "evt_" + idStr.substring(0, 8);

        if (webhookEventRepository.findByProviderAndProviderEventId(provider, providerEventId).isPresent()
                || webhookEventRepository.findById(idStr).isPresent()) {
            log.info("Historian: Webhook event {}/{} already recorded in MySQL. Skipping duplicate.", provider, providerEventId);
            return;
        }

        HistorianWebhookEvent entity = HistorianWebhookEvent.builder()
                .id(idStr)
                .provider(provider)
                .providerEventId(providerEventId)
                .payload(event.getRawPayload() != null ? event.getRawPayload() : "{}")
                .signatureValid(event.getSignatureValid() != null ? event.getSignatureValid() : false)
                .processed(true)
                .receivedAt(Instant.now())
                .processedAt(Instant.now())
                .build();

        try {
            webhookEventRepository.save(entity);
            log.info("Historian: Successfully persisted WebhookEvent {} to MySQL Historian datastore", idStr);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            log.info("Historian: Duplicate webhook event {}/{} detected and deduplicated safely: {}",
                    provider, providerEventId, e.getMessage());
        }
    }

    private void savePaymentEventToMysql(String paymentId, String fromStatus, String toStatus, String reason) {
        String deterministicId = UUID.nameUUIDFromBytes(
                (paymentId + ":" + toStatus).getBytes(StandardCharsets.UTF_8)).toString();
        if (paymentEventRepository.findById(deterministicId).isPresent()) {
            return;
        }
        HistorianPaymentEvent entity = HistorianPaymentEvent.builder()
                .id(deterministicId)
                .paymentId(paymentId)
                .fromStatus(fromStatus)
                .toStatus(toStatus)
                .reason(reason)
                .createdAt(Instant.now())
                .build();

        paymentEventRepository.save(entity);
        log.info("Historian: Successfully persisted PaymentEvent for paymentId {} to MySQL Historian datastore", paymentId);
    }
}
