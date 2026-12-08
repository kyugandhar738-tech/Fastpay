package com.thirdprd.payment.config.metrics;

import com.thirdprd.payment.outbox.repository.OutboxEventRepository;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Exposes transactional outbox backlog & dead-letter queue status to /actuator/health.
 */
@Component("outbox")
public class OutboxHealthIndicator implements HealthIndicator {

    private final OutboxEventRepository outboxEventRepository;

    public OutboxHealthIndicator(OutboxEventRepository outboxEventRepository) {
        this.outboxEventRepository = outboxEventRepository;
    }

    @Override
    public Health health() {
        try {
            long pending = outboxEventRepository.countByStatus("PENDING");
            long dispatching = outboxEventRepository.countByStatus("DISPATCHING");
            long failed = outboxEventRepository.countByStatus("FAILED");

            Health.Builder builder = pending > 5000 ? Health.down() : Health.up();
            return builder
                    .withDetail("pendingCount", pending)
                    .withDetail("dispatchingCount", dispatching)
                    .withDetail("failedCount", failed)
                    .build();
        } catch (Exception ex) {
            return Health.down(ex).build();
        }
    }
}
