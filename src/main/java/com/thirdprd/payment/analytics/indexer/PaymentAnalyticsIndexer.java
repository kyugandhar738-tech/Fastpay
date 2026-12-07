package com.thirdprd.payment.analytics.indexer;

import com.thirdprd.payment.analytics.document.PaymentAnalyticsDocument;
import com.thirdprd.payment.analytics.repository.PaymentAnalyticsRepository;
import com.thirdprd.payment.config.RabbitMQConfig;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.event.PaymentCreatedEvent;
import com.thirdprd.payment.payment.event.PaymentFailedEvent;
import com.thirdprd.payment.payment.event.PaymentSucceededEvent;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

@Component
public class PaymentAnalyticsIndexer {

    private static final Logger log = LoggerFactory.getLogger(PaymentAnalyticsIndexer.class);

    private final PaymentAnalyticsRepository analyticsRepository;
    private final PaymentRepository paymentRepository;
    private Environment environment;

    public PaymentAnalyticsIndexer(@Autowired(required = false) PaymentAnalyticsRepository analyticsRepository,
                                  PaymentRepository paymentRepository) {
        this.analyticsRepository = analyticsRepository;
        this.paymentRepository = paymentRepository;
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

    @RabbitListener(queues = RabbitMQConfig.PAYMENT_EVENTS_QUEUE, autoStartup = "${spring.rabbitmq.listener.simple.auto-startup:true}")
    public void indexPaymentEventFromRabbit(Object event) {
        if (event instanceof PaymentSucceededEvent succeeded) {
            indexPaymentInternal(succeeded.getPaymentId(), "SUCCEEDED", null, true);
        } else if (event instanceof PaymentFailedEvent failed) {
            indexPaymentInternal(failed.getPaymentId(), "FAILED", failed.getReason(), true);
        } else if (event instanceof PaymentCreatedEvent created) {
            indexPaymentInternal(created.getPaymentId(), "CREATED", null, true);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void indexPaymentSucceededFromSpring(PaymentSucceededEvent event) {
        if (!isLocalSpringFallbackActive()) {
            return;
        }
        indexPayment(event.getPaymentId(), "SUCCEEDED", null);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void indexPaymentFailedFromSpring(PaymentFailedEvent event) {
        if (!isLocalSpringFallbackActive()) {
            return;
        }
        indexPayment(event.getPaymentId(), "FAILED", event.getReason());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void indexPaymentCreatedFromSpring(PaymentCreatedEvent event) {
        if (!isLocalSpringFallbackActive()) {
            return;
        }
        indexPayment(event.getPaymentId(), "CREATED", null);
    }

    public void indexPayment(UUID paymentId, String status, String reason) {
        indexPaymentInternal(paymentId, status, reason, false);
    }

    private void indexPaymentInternal(UUID paymentId, String status, String reason, boolean propagateFailure) {
        if (analyticsRepository == null) {
            log.debug("PaymentAnalyticsRepository uninitialized (Elasticsearch disabled/mocked). Skipping indexing.");
            return;
        }

        try {
            Payment payment = paymentRepository.findById(paymentId).orElse(null);
            if (payment == null) return;

            PaymentAnalyticsDocument doc = PaymentAnalyticsDocument.builder()
                    .id(payment.getId().toString())
                    .paymentId(payment.getId().toString())
                    .merchantId(payment.getMerchantId() != null ? payment.getMerchantId().toString() : null)
                    .amount(payment.getAmount())
                    .currency(payment.getCurrency())
                    .status(status != null ? status : payment.getStatus().name())
                    .provider(payment.getProvider())
                    .method(payment.getMethod())
                    .receipt("rcpt_" + payment.getId().toString().substring(0, 8))
                    .createdAt(payment.getCreatedAt() != null ? payment.getCreatedAt() : Instant.now())
                    .build();

            analyticsRepository.save(doc);
            log.info("Analytics: Successfully projected paymentId {} into Elasticsearch analytics index", paymentId);
        } catch (Exception e) {
            log.warn("Analytics: Elasticsearch indexing skipped/failed for paymentId {}: {}", paymentId, e.getMessage());
            if (propagateFailure) {
                throw (e instanceof RuntimeException re) ? re : new IllegalStateException("Analytics indexing failed for paymentId " + paymentId, e);
            }
        }
    }
}
