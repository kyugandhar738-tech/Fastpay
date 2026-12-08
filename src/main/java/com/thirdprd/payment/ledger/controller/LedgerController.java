package com.thirdprd.payment.ledger.controller;

import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.ledger.dto.LedgerResponse;
import com.thirdprd.payment.ledger.entity.LedgerEntry;
import com.thirdprd.payment.ledger.service.LedgerService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping({"/api/v1/ledger", "/api/ledger"})
public class LedgerController {

    private final LedgerService ledgerService;

    public LedgerController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    @GetMapping
    public ResponseEntity<ApiResponse<?>> getLedger(
            Authentication authentication,
            @RequestParam(required = false) UUID merchantId) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UUID authenticatedMerchantId)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResponse.error("UNAUTHORIZED", "Authentication required"));
        }

        if (merchantId != null && !merchantId.equals(authenticatedMerchantId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error("FORBIDDEN", "Cannot access another merchant's ledger"));
        }

        List<LedgerEntry> entries = ledgerService.getLedgerEntries(authenticatedMerchantId);
        Long balance = ledgerService.getMerchantBalance(authenticatedMerchantId);

        return ResponseEntity.ok(new LedgerResponse(authenticatedMerchantId, balance, entries));
    }
}
