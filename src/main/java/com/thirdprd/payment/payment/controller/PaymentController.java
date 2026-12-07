package com.thirdprd.payment.payment.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.idempotency.entity.IdempotencyKey;
import com.thirdprd.payment.idempotency.service.IdempotencyService;
import com.thirdprd.payment.payment.dto.CreatePaymentRequest;
import com.thirdprd.payment.payment.dto.PaymentResponse;
import com.thirdprd.payment.payment.service.PaymentService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
public class PaymentController {

    private final PaymentService paymentService;
    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;

    public PaymentController(PaymentService paymentService, IdempotencyService idempotencyService, ObjectMapper objectMapper) {
        this.paymentService = paymentService;
        this.idempotencyService = idempotencyService;
        this.objectMapper = objectMapper;
    }

    @PostMapping
    public ResponseEntity<Object> createPayment(
            Authentication authentication,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request) throws Exception {

        UUID merchantId = (UUID) authentication.getPrincipal();

        String requestJsonPayload = objectMapper.writeValueAsString(request);
        String requestHash = idempotencyService.computeHash(requestJsonPayload);

        String lockToken = null;
        boolean reservedProcessingRecord = false;
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            // 1. Check if completed idempotency record already exists before acquiring lock
            Optional<IdempotencyKey> existing = idempotencyService.checkIdempotency(merchantId, idempotencyKey, requestHash);
            if (existing.isPresent() && existing.get().getResponseBody() != null && existing.get().getStatusCode() != null) {
                Object cachedObj = objectMapper.readValue(existing.get().getResponseBody(), Object.class);
                return ResponseEntity.status(existing.get().getStatusCode())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(cachedObj);
            }

            // 2. Try to acquire tokenized Redis / local idempotency lock (30s TTL to cover provider latency)
            lockToken = idempotencyService.acquireIdempotencyLockWithToken(merchantId, idempotencyKey, 30);
            if (lockToken == null) {
                // In-flight request in progress: wait for it to complete and read its result
                Optional<IdempotencyKey> completedRecord = idempotencyService.waitForCompletedRecord(merchantId, idempotencyKey, requestHash, 5000);
                if (completedRecord.isPresent() && completedRecord.get().getResponseBody() != null && completedRecord.get().getStatusCode() != null) {
                    Object cachedObj = objectMapper.readValue(completedRecord.get().getResponseBody(), Object.class);
                    return ResponseEntity.status(completedRecord.get().getStatusCode())
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(cachedObj);
                }
                lockToken = idempotencyService.acquireIdempotencyLockWithToken(merchantId, idempotencyKey, 30);
            }

            // 3. Reserve persistent PostgreSQL PROCESSING record before executing external charge
            reservedProcessingRecord = idempotencyService.tryAcquireProcessingRecord(merchantId, idempotencyKey, requestHash);
            if (!reservedProcessingRecord) {
                Optional<IdempotencyKey> completedRecord = idempotencyService.waitForCompletedRecord(merchantId, idempotencyKey, requestHash, 5000);
                if (completedRecord.isPresent() && completedRecord.get().getResponseBody() != null && completedRecord.get().getStatusCode() != null) {
                    if (lockToken != null) {
                        idempotencyService.releaseIdempotencyLockWithToken(merchantId, idempotencyKey, lockToken);
                        lockToken = null;
                    }
                    Object cachedObj = objectMapper.readValue(completedRecord.get().getResponseBody(), Object.class);
                    return ResponseEntity.status(completedRecord.get().getStatusCode())
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(cachedObj);
                }
                // Crash-recovery: if Payment already committed in Postgres while IdempotencyKey stayed incomplete, backfill and return it
                Optional<PaymentResponse> committedPayment = paymentService.findByIdempotencyKey(merchantId, idempotencyKey);
                if (committedPayment.isPresent() && lockToken != null) {
                    ApiResponse<PaymentResponse> recoveredApiResponse = ApiResponse.success(committedPayment.get());
                    String recoveredJson = objectMapper.writeValueAsString(recoveredApiResponse);
                    idempotencyService.saveIdempotencyRecord(merchantId, idempotencyKey, requestHash, recoveredJson, HttpStatus.CREATED.value());
                    idempotencyService.releaseIdempotencyLockWithToken(merchantId, idempotencyKey, lockToken);
                    lockToken = null;
                    return ResponseEntity.status(HttpStatus.CREATED).body(recoveredApiResponse);
                }
                if (lockToken != null) {
                    idempotencyService.releaseIdempotencyLockWithToken(merchantId, idempotencyKey, lockToken);
                    lockToken = null;
                }
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiResponse.error("IDEMPOTENCY_IN_PROGRESS", "A request with this Idempotency-Key is currently processing"));
            }
        }

        try {
            PaymentResponse response = paymentService.createPayment(merchantId, idempotencyKey, request);
            ApiResponse<PaymentResponse> apiResponse = ApiResponse.success(response);
            String responseJson = objectMapper.writeValueAsString(apiResponse);
            idempotencyService.saveIdempotencyRecord(merchantId, idempotencyKey, requestHash, responseJson, HttpStatus.CREATED.value());
            return ResponseEntity.status(HttpStatus.CREATED).body(apiResponse);
        } catch (Exception ex) {
            if (reservedProcessingRecord) {
                idempotencyService.clearUnfinishedProcessingRecord(merchantId, idempotencyKey);
            }
            throw ex;
        } finally {
            if (lockToken != null && idempotencyKey != null && !idempotencyKey.isBlank()) {
                idempotencyService.releaseIdempotencyLockWithToken(merchantId, idempotencyKey, lockToken);
            }
        }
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
