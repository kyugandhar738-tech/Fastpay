package com.thirdprd.payment.merchant.repository;

import com.thirdprd.payment.merchant.entity.MerchantSession;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface MerchantSessionRepository extends JpaRepository<MerchantSession, UUID> {
    List<MerchantSession> findByMerchantIdAndRevokedAtIsNullOrderByLastActiveAtDesc(UUID merchantId);

    Optional<MerchantSession> findFirstByMerchantIdAndTokenFingerprintAndRevokedAtIsNull(UUID merchantId, String tokenFingerprint);

    boolean existsByTokenFingerprintAndRevokedAtIsNotNull(String tokenFingerprint);
}
