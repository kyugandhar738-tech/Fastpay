package com.thirdprd.payment.webhook.listener;

import com.thirdprd.payment.config.RabbitMQConfig;
import com.thirdprd.payment.webhook.event.WebhookReceivedEvent;
import com.thirdprd.payment.webhook.service.WebhookService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Arrays;

@Component
public class WebhookEventListener {

    private static final Logger log = LoggerFactory.getLogger(WebhookEventListener.class);

    private final WebhookService webhookService;
    private Environment environment;

    public WebhookEventListener(WebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @Autowired(required = false)
    public void setEnvironment(Environment environment) {
        this.environment = environment;
    }

    private boolean isLocalSpringFallbackActive() {
        if (environment == null) {
            return false;
        }
        boolean autoStartup = environment.getProperty("spring.rabbitmq.listener.simple.auto-startup", Boolean.class, true);
        boolean isTestProfile = Arrays.asList(environment.getActiveProfiles()).contains("test");
        return !autoStartup || isTestProfile;
    }

    @RabbitListener(queues = RabbitMQConfig.WEBHOOK_EVENTS_QUEUE, autoStartup = "${spring.rabbitmq.listener.simple.auto-startup:true}")
    public void handleWebhookReceivedFromRabbit(WebhookReceivedEvent event) {
        log.info("Consuming WebhookReceivedEvent from RabbitMQ queue for event ID: {}", event.getWebhookEventId());
        webhookService.processWebhookEvent(event);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handleWebhookReceivedFromSpringEvent(WebhookReceivedEvent event) {
        if (!isLocalSpringFallbackActive()) {
            return;
        }
        log.info("Processing WebhookReceivedEvent from local event bus for event ID: {}", event.getWebhookEventId());
        webhookService.processWebhookAsync(event);
    }
}
