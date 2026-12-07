package com.thirdprd.payment.analytics.controller;

import com.thirdprd.payment.analytics.document.PaymentAnalyticsDocument;
import com.thirdprd.payment.analytics.repository.PaymentAnalyticsRepository;
import com.thirdprd.payment.common.dto.ApiResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/analytics/payments")
public class AnalyticsController {

    private final PaymentAnalyticsRepository analyticsRepository;

    public AnalyticsController(@Autowired(required = false) PaymentAnalyticsRepository analyticsRepository) {
        this.analyticsRepository = analyticsRepository;
    }

    @GetMapping("/search")
    public ResponseEntity<ApiResponse<List<PaymentAnalyticsDocument>>> searchPayments(
            Authentication authentication,
            @RequestParam(required = false) String query,
            @RequestParam(required = false) String merchantId,
            @RequestParam(required = false) String status) {

        if (authentication == null || !(authentication.getPrincipal() instanceof UUID authMerchantId)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(ApiResponse.error("UNAUTHORIZED", "Authentication required"));
        }

        String scopedMerchantId = authMerchantId.toString();
        if (merchantId != null && !merchantId.isBlank() && !merchantId.equals(scopedMerchantId)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(ApiResponse.error("FORBIDDEN", "Cannot search analytics for another merchant"));
        }

        List<PaymentAnalyticsDocument> results = new ArrayList<>();

        if (analyticsRepository != null) {
            try {
                if (status != null && !status.isBlank()) {
                    results = analyticsRepository.findByMerchantIdAndStatus(scopedMerchantId, status);
                } else if (query != null && !query.isBlank()) {
                    results = analyticsRepository.findByMerchantIdAndReceiptContaining(scopedMerchantId, query);
                } else {
                    results = analyticsRepository.findByMerchantId(scopedMerchantId);
                }
            } catch (Exception e) {
                // If Elasticsearch cluster is offline/unreachable, return clean empty list
            }
        }

        return ResponseEntity.ok(ApiResponse.success(results));
    }
}
