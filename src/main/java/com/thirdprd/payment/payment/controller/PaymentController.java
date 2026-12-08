package com.thirdprd.payment.payment.controller;

import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.common.enums.PaymentStatus;
import com.thirdprd.payment.idempotency.service.IdempotencyService;
import com.thirdprd.payment.payment.dto.CreatePaymentRequest;
import com.thirdprd.payment.payment.dto.PaymentResponse;
import com.thirdprd.payment.payment.service.PaymentService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private final PaymentService paymentService;
    private final IdempotencyService idempotencyService;

    public PaymentController(PaymentService paymentService, IdempotencyService idempotencyService) {
        this.paymentService = paymentService;
        this.idempotencyService = idempotencyService;
    }

    @PostMapping
    public ResponseEntity<Object> createPayment(
            Authentication authentication,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request) throws Exception {

        UUID merchantId = (UUID) authentication.getPrincipal();

        return idempotencyService.executeIdempotent(
                merchantId,
                idempotencyKey,
                request,
                HttpStatus.CREATED,
                () -> paymentService.findByIdempotencyKey(merchantId, idempotencyKey)
                        .filter(p -> p.getStatus() != PaymentStatus.PROCESSING),
                () -> paymentService.createPayment(merchantId, idempotencyKey, request)
        );
    }

    @GetMapping
    public ResponseEntity<ApiResponse<java.util.List<PaymentResponse>>> listPayments(Authentication authentication) {
        UUID merchantId = (UUID) authentication.getPrincipal();
        return ResponseEntity.ok(ApiResponse.success(paymentService.getPaymentsForMerchant(merchantId)));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<PaymentResponse>> getPayment(
            Authentication authentication,
            @PathVariable("id") UUID paymentId) {

        UUID merchantId = (UUID) authentication.getPrincipal();

        PaymentResponse response = paymentService.getPayment(merchantId, paymentId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }
}
