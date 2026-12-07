package com.thirdprd.payment.order.repository;

import com.thirdprd.payment.order.entity.Order;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface OrderRepository extends JpaRepository<Order, UUID> {
    Optional<Order> findByIdAndMerchantId(UUID id, UUID merchantId);

    @Query(value = "SELECT * FROM orders WHERE id = :id AND merchant_id = :merchantId FOR UPDATE", nativeQuery = true)
    Optional<Order> findByIdAndMerchantIdForUpdate(@Param("id") UUID id, @Param("merchantId") UUID merchantId);

    Optional<Order> findByReceipt(String receipt);
    java.util.List<Order> findByMerchantIdOrderByCreatedAtDesc(UUID merchantId);
}
