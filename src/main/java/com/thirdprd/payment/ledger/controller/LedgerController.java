package com.thirdprd.payment.ledger.controller;

import com.thirdprd.payment.ledger.entity.LedgerEntry;
import com.thirdprd.payment.ledger.service.LedgerService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping({"/api/v1/ledger", "/api/ledger"})
public class LedgerController {

    private final LedgerService ledgerService;

    public LedgerController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    @GetMapping
    public ResponseEntity<?> getLedger(
            Authentication authentication,
            @RequestParam(required = false) UUID merchantId) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UUID authenticatedMerchantId)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(Map.of("success", false, "error", "UNAUTHORIZED"));
        }

        if (merchantId != null && !merchantId.equals(authenticatedMerchantId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(Map.of("success", false, "error", "FORBIDDEN", "message", "Cannot access another merchant's ledger"));
        }

        List<LedgerEntry> entries = ledgerService.getLedgerEntries(authenticatedMerchantId);
        Long balance = ledgerService.getMerchantBalance(authenticatedMerchantId);

        return ResponseEntity.ok(Map.of(
                "success", true,
                "merchantId", authenticatedMerchantId,
                "netBalance", balance,
                "count", entries.size(),
                "entries", entries
        ));
    }
}
