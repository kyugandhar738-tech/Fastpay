package com.thirdprd.payment.config.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Service;

import java.util.concurrent.TimeUnit;

@Service
public class PaymentMetrics {

    private final MeterRegistry meterRegistry;

    public PaymentMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public void recordPayment(String status, String method, String provider) {
        Counter.builder("fastpay.payments.total")
                .description("Total number of processed payment attempts")
                .tag("status", status != null ? status : "UNKNOWN")
                .tag("method", method != null ? method : "UNKNOWN")
                .tag("provider", provider != null ? provider : "UNKNOWN")
                .register(meterRegistry)
                .increment();
    }

    public void recordWebhookLatency(long durationMs) {
        Timer.builder("fastpay.webhook.latency")
                .description("Webhook processing latency in seconds")
                .register(meterRegistry)
                .record(durationMs, TimeUnit.MILLISECONDS);
    }

    public void recordLoginAttempt(boolean success) {
        Counter.builder("fastpay.login.attempts")
                .description("Total number of merchant authentication attempts")
                .tag("status", success ? "SUCCESS" : "FAILED")
                .register(meterRegistry)
                .increment();
    }

    public void recordRefund(String status) {
        Counter.builder("fastpay.refunds.total")
                .description("Total number of refund requests processed")
                .tag("status", status != null ? status : "UNKNOWN")
                .register(meterRegistry)
                .increment();
    }

    public void recordProviderFailover(String fromProvider, String toProvider) {
        Counter.builder("fastpay.provider.failovers.total")
                .description("Total number of PSP routing failovers executed")
                .tag("from", fromProvider != null ? fromProvider : "UNKNOWN")
                .tag("to", toProvider != null ? toProvider : "UNKNOWN")
                .register(meterRegistry)
                .increment();
    }

    public void recordOutboxEvent(String outcome) {
        Counter.builder("fastpay.outbox.events.total")
                .description("Total transactional outbox relay outcomes")
                .tag("outcome", outcome != null ? outcome : "UNKNOWN")
                .register(meterRegistry)
                .increment();
    }

    public void recordOutboundWebhook(String eventType, boolean success, long durationMs) {
        Counter.builder("fastpay.outbound.webhooks.total")
                .description("Total outbound merchant webhook delivery attempts")
                .tag("event", eventType != null ? eventType : "UNKNOWN")
                .tag("status", success ? "DELIVERED" : "RETRY_OR_FAILED")
                .register(meterRegistry)
                .increment();

        Timer.builder("fastpay.outbound.webhooks.latency")
                .description("Outbound merchant webhook delivery latency")
                .tag("event", eventType != null ? eventType : "UNKNOWN")
                .register(meterRegistry)
                .record(Math.max(0L, durationMs), TimeUnit.MILLISECONDS);
    }

    public void recordSettlement(String status, long netAmountPaise) {
        Counter.builder("fastpay.settlements.total")
                .description("Total settlement batches processed")
                .tag("status", status != null ? status : "UNKNOWN")
                .register(meterRegistry)
                .increment();

        if (netAmountPaise > 0) {
            Counter.builder("fastpay.settlements.amount.paise")
                    .description("Cumulative settled net amount in paise")
                    .register(meterRegistry)
                    .increment(netAmountPaise);
        }
    }

    public void recordDispute(String action) {
        Counter.builder("fastpay.disputes.total")
                .description("Total dispute lifecycle actions")
                .tag("action", action != null ? action : "UNKNOWN")
                .register(meterRegistry)
                .increment();
    }
}
