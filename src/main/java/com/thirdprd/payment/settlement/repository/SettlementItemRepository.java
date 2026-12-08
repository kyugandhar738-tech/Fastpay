package com.thirdprd.payment.settlement.repository;

import com.thirdprd.payment.settlement.entity.SettlementItem;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface SettlementItemRepository extends JpaRepository<SettlementItem, UUID> {
    List<SettlementItem> findBySettlementId(UUID settlementId);
}
