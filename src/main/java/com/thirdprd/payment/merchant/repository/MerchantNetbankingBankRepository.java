package com.thirdprd.payment.merchant.repository;

import com.thirdprd.payment.merchant.entity.MerchantNetbankingBank;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface MerchantNetbankingBankRepository extends JpaRepository<MerchantNetbankingBank, UUID> {
    List<MerchantNetbankingBank> findByMerchantIdOrderByBankCodeAsc(UUID merchantId);
    Optional<MerchantNetbankingBank> findByMerchantIdAndBankCode(UUID merchantId, String bankCode);
}
