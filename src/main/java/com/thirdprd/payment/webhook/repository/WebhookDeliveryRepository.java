package com.thirdprd.payment.webhook.repository;

import com.thirdprd.payment.webhook.entity.WebhookDelivery;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Repository
public interface WebhookDeliveryRepository extends JpaRepository<WebhookDelivery, UUID> {

    List<WebhookDelivery> findByMerchantIdOrderByCreatedAtDesc(UUID merchantId);

    List<WebhookDelivery> findByWebhookIdOrderByCreatedAtDesc(String webhookId);

    @Query(value = "SELECT * FROM webhook_deliveries " +
            "WHERE (status IN ('PENDING', 'RETRYING') AND (next_retry_at IS NULL OR next_retry_at <= :now)) " +
            "OR (status = 'DISPATCHING' AND next_retry_at IS NOT NULL AND next_retry_at < :now) " +
            "ORDER BY created_at ASC LIMIT 50 FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<WebhookDelivery> lockEligibleDeliveriesForUpdate(@Param("now") Instant now);
}
