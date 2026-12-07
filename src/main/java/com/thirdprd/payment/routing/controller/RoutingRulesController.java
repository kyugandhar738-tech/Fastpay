package com.thirdprd.payment.routing.controller;

import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.provider.health.ProviderHealthEngine;
import com.thirdprd.payment.routing.entity.RoutingDecision;
import com.thirdprd.payment.routing.entity.RoutingRule;
import com.thirdprd.payment.routing.repository.RoutingDecisionRepository;
import com.thirdprd.payment.routing.repository.RoutingRuleRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/routing")
public class RoutingRulesController {

    private final RoutingRuleRepository ruleRepository;
    private final RoutingDecisionRepository decisionRepository;
    private final ProviderHealthEngine healthEngine;

    @Autowired(required = false)
    private PaymentRepository paymentRepository;

    public RoutingRulesController(RoutingRuleRepository ruleRepository,
                                  RoutingDecisionRepository decisionRepository,
                                  ProviderHealthEngine healthEngine) {
        this.ruleRepository = ruleRepository;
        this.decisionRepository = decisionRepository;
        this.healthEngine = healthEngine;
    }

    @GetMapping("/rules")
    public ResponseEntity<?> getRoutingRules(
            Authentication authentication,
            @RequestParam(required = false) UUID merchantId) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UUID authMerchantId)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("success", false, "error", "UNAUTHORIZED"));
        }
        if (merchantId != null && !merchantId.equals(authMerchantId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("success", false, "error", "FORBIDDEN"));
        }
        List<RoutingRule> rules = ruleRepository.findActiveRulesForMerchant(authMerchantId);
        return ResponseEntity.ok(Map.of("success", true, "data", rules));
    }

    @PostMapping("/rules")
    public ResponseEntity<?> createRoutingRule(
            Authentication authentication,
            @RequestBody RoutingRule rule) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UUID authMerchantId)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("success", false, "error", "UNAUTHORIZED"));
        }
        rule.setMerchantId(authMerchantId);
        if (rule.getCreatedAt() == null) rule.setCreatedAt(Instant.now());
        rule.setUpdatedAt(Instant.now());
        RoutingRule saved = ruleRepository.save(rule);
        return ResponseEntity.ok(Map.of("success", true, "data", saved));
    }

    @DeleteMapping("/rules/{id}")
    public ResponseEntity<?> deleteRoutingRule(
            Authentication authentication,
            @PathVariable UUID id) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UUID authMerchantId)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("success", false, "error", "UNAUTHORIZED"));
        }
        RoutingRule rule = ruleRepository.findById(id).orElse(null);
        if (rule == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("success", false, "error", "NOT_FOUND"));
        }
        if (rule.getMerchantId() == null || !rule.getMerchantId().equals(authMerchantId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("success", false, "error", "FORBIDDEN"));
        }
        ruleRepository.deleteById(id);
        return ResponseEntity.ok(Map.of("success", true, "message", "Routing rule removed"));
    }

    @GetMapping("/providers/health")
    public ResponseEntity<?> getProviderHealthTelemetry() {
        return ResponseEntity.ok(Map.of("success", true, "data", healthEngine.getAllTelemetry()));
    }

    @GetMapping("/decisions/{paymentId}")
    public ResponseEntity<?> getDecisionForPayment(
            Authentication authentication,
            @PathVariable UUID paymentId) {
        if (authentication == null || !(authentication.getPrincipal() instanceof UUID authMerchantId)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("success", false, "error", "UNAUTHORIZED"));
        }
        if (paymentRepository != null) {
            Payment payment = paymentRepository.findById(paymentId).orElse(null);
            if (payment != null && !authMerchantId.equals(payment.getMerchantId())) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("success", false, "error", "FORBIDDEN"));
            }
        }
        RoutingDecision decision = decisionRepository.findByPaymentId(paymentId).orElse(null);
        return ResponseEntity.ok(Map.of("success", true, "data", decision != null ? decision : Map.of()));
    }
}
