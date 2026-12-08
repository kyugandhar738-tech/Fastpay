package com.thirdprd.payment.refund.controller;

import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.idempotency.service.IdempotencyService;
import com.thirdprd.payment.refund.dto.CreateRefundRequest;
import com.thirdprd.payment.refund.dto.RefundResponse;
import com.thirdprd.payment.refund.service.RefundService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
public class RefundController {

    private final RefundService refundService;
    private final IdempotencyService idempotencyService;

    public RefundController(RefundService refundService, IdempotencyService idempotencyService) {
        this.refundService = refundService;
        this.idempotencyService = idempotencyService;
    }

    @PostMapping("/{paymentId}/refunds")
    public ResponseEntity<Object> createRefund(
            Authentication authentication,
            @PathVariable("paymentId") UUID paymentId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateRefundRequest request) throws Exception {

        UUID merchantId = (UUID) authentication.getPrincipal();

        Map<String, Object> hashEnvelope = new java.util.LinkedHashMap<>();
        hashEnvelope.put("paymentId", paymentId);
        hashEnvelope.put("request", request);

        return idempotencyService.executeIdempotent(
                merchantId,
                idempotencyKey,
                hashEnvelope,
                HttpStatus.CREATED,
                () -> refundService.findByIdempotencyKey(merchantId, idempotencyKey)
                        .filter(r -> r.getStatus() != com.thirdprd.payment.common.enums.PaymentStatus.PROCESSING),
                () -> refundService.createRefund(merchantId, paymentId, idempotencyKey, request)
        );
    }

    @GetMapping("/{paymentId}/refunds")
    public ResponseEntity<ApiResponse<List<RefundResponse>>> getRefunds(
            Authentication authentication,
            @PathVariable("paymentId") UUID paymentId) {

        UUID merchantId = (UUID) authentication.getPrincipal();
        List<RefundResponse> responses = refundService.getRefundsForPayment(merchantId, paymentId);
        return ResponseEntity.ok(ApiResponse.success(responses));
    }
}
