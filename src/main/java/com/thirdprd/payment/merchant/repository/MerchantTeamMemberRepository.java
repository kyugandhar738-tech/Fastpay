package com.thirdprd.payment.merchant.repository;

import com.thirdprd.payment.merchant.entity.MerchantTeamMember;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface MerchantTeamMemberRepository extends JpaRepository<MerchantTeamMember, UUID> {
    List<MerchantTeamMember> findByMerchantIdOrderByCreatedAtAsc(UUID merchantId);
    Optional<MerchantTeamMember> findByMerchantIdAndEmail(UUID merchantId, String email);
}
