package com.thirdprd.payment.settlement.service;

import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.config.metrics.PaymentMetrics;
import com.thirdprd.payment.ledger.entity.LedgerEntry;
import com.thirdprd.payment.ledger.repository.LedgerRepository;
import com.thirdprd.payment.ledger.service.LedgerService;
import com.thirdprd.payment.merchant.entity.Merchant;
import com.thirdprd.payment.merchant.repository.MerchantRepository;
import com.thirdprd.payment.settlement.entity.Settlement;
import com.thirdprd.payment.settlement.entity.SettlementItem;
import com.thirdprd.payment.settlement.repository.SettlementItemRepository;
import com.thirdprd.payment.settlement.repository.SettlementRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

@Service
public class SettlementService {

    private static final Logger log = LoggerFactory.getLogger(SettlementService.class);

    private final SettlementRepository settlementRepository;
    private final SettlementItemRepository settlementItemRepository;
    private final LedgerRepository ledgerRepository;
    private final LedgerService ledgerService;
    private final MerchantRepository merchantRepository;

    @Autowired(required = false)
    private PaymentMetrics paymentMetrics;

    @Autowired
    public SettlementService(
            SettlementRepository settlementRepository,
            SettlementItemRepository settlementItemRepository,
            LedgerRepository ledgerRepository,
            LedgerService ledgerService,
            MerchantRepository merchantRepository) {
        this.settlementRepository = settlementRepository;
        this.settlementItemRepository = settlementItemRepository;
        this.ledgerRepository = ledgerRepository;
        this.ledgerService = ledgerService;
        this.merchantRepository = merchantRepository;
    }

    @Transactional
    public Settlement settleMerchantNow(UUID merchantId) {
        return processMerchantSettlement(merchantId)
                .orElseThrow(() -> new BusinessException(
                        ErrorCode.BAD_REQUEST,
                        "No positive unsettled ledger balance available for settlement"
                ));
    }

    @Transactional
    public Optional<Settlement> processMerchantSettlement(UUID merchantId) {
        if (merchantId == null) {
            return Optional.empty();
        }

        // Serialize per merchant so concurrent settlement runs never double-settle the same ledger rows
        merchantRepository.findByIdForUpdate(merchantId);

        List<LedgerEntry> unsettled = ledgerRepository.findUnsettledEntriesByMerchantId(merchantId);
        if (unsettled.isEmpty()) {
            return Optional.empty();
        }

        long gross = 0L;
        long fees = 0L;
        long gst = 0L;
        long refundDebits = 0L;
        long refundCredits = 0L;
        long adjustments = 0L;
        long netFromEntries = 0L;

        for (LedgerEntry entry : unsettled) {
            long amt = entry.getAmount() != null ? entry.getAmount() : 0L;
            long signedNet = entry.getNetAmount() != null ? entry.getNetAmount() : 0L;
            netFromEntries += signedNet;

            switch (entry.getType()) {
                case "CREDIT" -> gross += amt;
                case "FEE" -> fees += amt;
                case "TAX" -> gst += amt;
                case "REFUND_DEBIT" -> refundDebits += amt;
                case "REFUND_CREDIT" -> refundCredits += amt;
                default -> adjustments += signedNet;
            }
        }

        long netRefunds = refundDebits - refundCredits;
        if (netFromEntries <= 0L) {
            log.info("[SETTLEMENT] Skipping merchant {} because net unsettled balance is {} paise",
                    merchantId, netFromEntries);
            return Optional.empty();
        }

        String settlementId = "setl_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String utr = "UTR" + System.currentTimeMillis()
                + UUID.randomUUID().toString().replace("-", "").substring(0, 4).toUpperCase();

        Settlement settlement = Settlement.builder()
                .settlementId(settlementId)
                .merchantId(merchantId)
                .grossAmount(gross)
                .fees(fees)
                .gst(gst)
                .refunds(netRefunds)
                .adjustments(adjustments)
                .netAmount(netFromEntries)
                .status("PROCESSED")
                .utr(utr)
                .build();
        settlement = settlementRepository.save(settlement);

        List<SettlementItem> items = new ArrayList<>(unsettled.size() + 1);
        for (LedgerEntry entry : unsettled) {
            items.add(new SettlementItem(settlement.getId(), entry.getId()));
        }

        LedgerEntry payoutDebit = ledgerService.recordMerchantAdjustment(
                merchantId,
                null,
                "DEBIT",
                netFromEntries,
                "INR",
                "Settlement payout " + settlementId + " (UTR: " + utr + ")"
        );
        if (payoutDebit != null && payoutDebit.getId() != null) {
            items.add(new SettlementItem(settlement.getId(), payoutDebit.getId()));
        }
        settlementItemRepository.saveAll(items);

        log.info("[SETTLEMENT] Processed {} for merchant {}: gross={}, fees={}, gst={}, refunds={}, adj={}, net={}, utr={}",
                settlementId, merchantId, gross, fees, gst, netRefunds, adjustments, netFromEntries, utr);
        if (paymentMetrics != null) {
            paymentMetrics.recordSettlement("PROCESSED", netFromEntries);
        }

        return Optional.of(settlement);
    }

    @Transactional
    public List<Settlement> runBatchSettlementForAllMerchants() {
        List<Settlement> processed = new ArrayList<>();
        for (Merchant merchant : merchantRepository.findAll()) {
            processMerchantSettlement(merchant.getId()).ifPresent(processed::add);
        }
        return processed;
    }

    @Transactional(readOnly = true)
    public List<Settlement> getMerchantSettlements(UUID merchantId) {
        return settlementRepository.findByMerchantIdOrderBySettlementDateDescCreatedAtDesc(merchantId);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getSettlementSummary(UUID merchantId) {
        List<LedgerEntry> unsettled = ledgerRepository.findUnsettledEntriesByMerchantId(merchantId);
        long pendingBalancePaise = unsettled.stream()
                .mapToLong(e -> e.getNetAmount() != null ? e.getNetAmount() : 0L)
                .sum();
        List<Settlement> history = settlementRepository.findByMerchantIdOrderBySettlementDateDescCreatedAtDesc(merchantId);
        long settledTotalPaise = history.stream()
                .mapToLong(s -> s.getNetAmount() != null ? s.getNetAmount() : 0L)
                .sum();

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("merchantId", merchantId.toString());
        summary.put("unsettledBalancePaise", pendingBalancePaise);
        summary.put("unsettledEntriesCount", unsettled.size());
        summary.put("settledTotalPaise", settledTotalPaise);
        summary.put("settlementCount", history.size());
        summary.put("asOf", Instant.now().toString());
        return summary;
    }
}
