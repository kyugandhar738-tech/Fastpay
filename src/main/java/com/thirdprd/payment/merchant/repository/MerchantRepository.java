package com.thirdprd.payment.merchant.repository;

import com.thirdprd.payment.merchant.entity.Merchant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface MerchantRepository extends JpaRepository<Merchant, UUID> {
    Optional<Merchant> findByEmail(String email);

    @Query(value = "SELECT * FROM merchants WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<Merchant> findByIdForUpdate(@Param("id") UUID id);
}
