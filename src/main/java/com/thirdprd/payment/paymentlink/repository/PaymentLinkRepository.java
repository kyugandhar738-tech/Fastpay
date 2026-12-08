package com.thirdprd.payment.paymentlink.repository;

import com.thirdprd.payment.paymentlink.entity.PaymentLink;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentLinkRepository extends JpaRepository<PaymentLink, UUID> {
    List<PaymentLink> findByMerchantId(UUID merchantId);
    Optional<PaymentLink> findByShortCode(String shortCode);

    @Query(value = "SELECT * FROM payment_links WHERE short_code = :shortCode FOR UPDATE", nativeQuery = true)
    Optional<PaymentLink> findByShortCodeForUpdate(@Param("shortCode") String shortCode);
}
