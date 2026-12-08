package com.thirdprd.payment.dispute.service;

import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.common.exception.ResourceNotFoundException;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import com.thirdprd.payment.config.metrics.PaymentMetrics;
import com.thirdprd.payment.dispute.entity.Dispute;
import com.thirdprd.payment.dispute.repository.DisputeRepository;
import com.thirdprd.payment.ledger.service.LedgerService;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.statemachine.PaymentStateMachine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class DisputeService {

    private static final Logger log = LoggerFactory.getLogger(DisputeService.class);

    private final DisputeRepository disputeRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentStateMachine paymentStateMachine;
    private final LedgerService ledgerService;

    @Autowired(required = false)
    private PaymentMetrics paymentMetrics;

    public DisputeService(
            DisputeRepository disputeRepository,
            PaymentRepository paymentRepository,
            PaymentStateMachine paymentStateMachine,
            LedgerService ledgerService) {
        this.disputeRepository = disputeRepository;
        this.paymentRepository = paymentRepository;
        this.paymentStateMachine = paymentStateMachine;
        this.ledgerService = ledgerService;
    }

    @Transactional(readOnly = true)
    public List<Dispute> getDisputes(UUID merchantId) {
        return disputeRepository.findByMerchantIdOrderByCreatedAtDesc(merchantId);
    }

    @Transactional
    public Dispute openDispute(UUID merchantId, UUID paymentId, Long amountPaise, String reason) {
        if (paymentId == null) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "paymentId is required");
        }
        Payment payment = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Payment", paymentId.toString()));

        if (!merchantId.equals(payment.getMerchantId())) {
            throw new UnauthorizedException("Access denied to dispute another merchant's payment");
        }

        paymentStateMachine.validateTransition(payment.getStatus(), PaymentStatus.DISPUTED);

        long disputeAmount = amountPaise != null ? amountPaise : payment.getAmount();
        if (disputeAmount <= 0 || disputeAmount > payment.getAmount()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Dispute amount must be > 0 and <= payment amount");
        }

        String normalizedReason = (reason == null || reason.isBlank()) ? "CUSTOMER_DISPUTE" : reason.trim();
        String disputeId = "dsp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        Dispute dispute = Dispute.builder()
                .disputeId(disputeId)
                .merchantId(merchantId)
                .paymentId(payment.getId())
                .amount(disputeAmount)
                .reason(normalizedReason)
                .status("NEEDS_RESPONSE")
                .responseDeadline(Instant.now().plusSeconds(7 * 24 * 3600L))
                .build();
        dispute = disputeRepository.save(dispute);

        payment.setStatus(PaymentStatus.DISPUTED);
        paymentRepository.save(payment);

        // Place ledger hold debit for the disputed amount
        ledgerService.recordMerchantAdjustment(
                merchantId,
                payment.getId(),
                "DEBIT",
                disputeAmount,
                payment.getCurrency() != null ? payment.getCurrency() : "INR",
                "Dispute hold " + disputeId + " (" + normalizedReason + ")"
        );

        log.info("[DISPUTE] Opened {} for payment {} (merchant={}, amount={})",
                disputeId, paymentId, merchantId, disputeAmount);
        if (paymentMetrics != null) {
            paymentMetrics.recordDispute("OPENED");
        }
        return dispute;
    }

    @Transactional
    public Dispute submitEvidence(UUID merchantId, String disputeId, String evidenceText) {
        if (evidenceText == null || evidenceText.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "evidenceText is required");
        }
        Dispute dispute = disputeRepository.findByMerchantIdAndDisputeId(merchantId, disputeId)
                .orElseThrow(() -> new ResourceNotFoundException("Dispute", disputeId));

        if ("WON".equals(dispute.getStatus()) || "LOST".equals(dispute.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_STATE_TRANSITION,
                    "Cannot submit evidence for resolved dispute in status " + dispute.getStatus());
        }

        Instant now = Instant.now();
        dispute.setStatus("UNDER_REVIEW");
        dispute.setEvidenceText(evidenceText.trim());
        dispute.setEvidenceSubmittedAt(now);
        dispute.setUpdatedAt(now);
        return disputeRepository.save(dispute);
    }

    @Transactional
    public Dispute resolveDispute(UUID merchantId, String disputeId, String outcome, String resolutionNotes) {
        String normalizedOutcome = outcome != null ? outcome.trim().toUpperCase() : "";
        if (!"WON".equals(normalizedOutcome) && !"LOST".equals(normalizedOutcome)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "outcome must be WON or LOST");
        }

        Dispute dispute = disputeRepository.findByMerchantIdAndDisputeId(merchantId, disputeId)
                .orElseThrow(() -> new ResourceNotFoundException("Dispute", disputeId));

        if ("WON".equals(dispute.getStatus()) || "LOST".equals(dispute.getStatus())) {
            throw new BusinessException(ErrorCode.INVALID_STATE_TRANSITION,
                    "Dispute is already resolved with status " + dispute.getStatus());
        }

        Instant now = Instant.now();
        dispute.setStatus(normalizedOutcome);
        dispute.setResolvedAt(now);
        dispute.setResolutionNotes(resolutionNotes != null ? resolutionNotes.trim() : null);
        dispute.setUpdatedAt(now);
        dispute = disputeRepository.save(dispute);

        if ("WON".equals(normalizedOutcome)) {
            Payment payment = paymentRepository.findByIdForUpdate(dispute.getPaymentId()).orElse(null);
            if (payment != null && payment.getStatus() == PaymentStatus.DISPUTED) {
                paymentStateMachine.validateTransition(payment.getStatus(), PaymentStatus.SUCCESS);
                payment.setStatus(PaymentStatus.SUCCESS);
                paymentRepository.save(payment);
            }
            ledgerService.recordMerchantAdjustment(
                    merchantId,
                    dispute.getPaymentId(),
                    "CREDIT",
                    dispute.getAmount(),
                    "INR",
                    "Dispute WON hold release for " + dispute.getDisputeId()
            );
        }

        log.info("[DISPUTE] Resolved {} as {} for merchant {}", disputeId, normalizedOutcome, merchantId);
        if (paymentMetrics != null) {
            paymentMetrics.recordDispute("RESOLVED_" + normalizedOutcome);
        }
        return dispute;
    }
}
