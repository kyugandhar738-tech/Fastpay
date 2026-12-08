package com.thirdprd.payment.payment.repository;

import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.payment.entity.Payment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, UUID> {
    Optional<Payment> findByIdAndMerchantId(UUID id, UUID merchantId);

    @Query(value = "SELECT * FROM payments WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<Payment> findByIdForUpdate(@Param("id") UUID id);

    @Query(value = "SELECT * FROM payments WHERE id = :id AND merchant_id = :merchantId FOR UPDATE", nativeQuery = true)
    Optional<Payment> findByIdAndMerchantIdForUpdate(@Param("id") UUID id, @Param("merchantId") UUID merchantId);

    boolean existsByOrderIdAndStatusIn(UUID orderId, List<PaymentStatus> statuses);
    Optional<Payment> findByMerchantIdAndIdempotencyKey(UUID merchantId, String idempotencyKey);
    Optional<Payment> findByProviderPaymentId(String providerPaymentId);
    Optional<Payment> findByUpiReferenceId(String upiReferenceId);
    Optional<Payment> findByRazorpayOrderId(String razorpayOrderId);
    List<Payment> findByStatusIn(List<PaymentStatus> statuses);
    List<Payment> findByMerchantId(UUID merchantId);
    List<Payment> findByMerchantIdOrderByCreatedAtDesc(UUID merchantId);

    @Query(value = "SELECT * FROM payments WHERE status IN (:statusStrings) AND updated_at < :cutoffTime FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<Payment> findStuckPaymentsForUpdate(@Param("statusStrings") List<String> statusStrings, @Param("cutoffTime") Instant cutoffTime);

    @Query(value = "SELECT * FROM payments WHERE status IN (:statusStrings) " +
            "AND updated_at < :cutoffTime " +
            "AND reconciliation_attempts < :maxAttempts " +
            "AND (next_retry_at IS NULL OR next_retry_at <= :now) " +
            "ORDER BY updated_at ASC LIMIT 50 FOR UPDATE SKIP LOCKED", nativeQuery = true)
    List<Payment> findEligibleStuckPaymentsForUpdate(
            @Param("statusStrings") List<String> statusStrings,
            @Param("cutoffTime") Instant cutoffTime,
            @Param("maxAttempts") int maxAttempts,
            @Param("now") Instant now);
}
