package com.thirdprd.payment.refund.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.idempotency.entity.IdempotencyKey;
import com.thirdprd.payment.idempotency.service.IdempotencyService;
import com.thirdprd.payment.refund.dto.CreateRefundRequest;
import com.thirdprd.payment.refund.dto.RefundResponse;
import com.thirdprd.payment.refund.service.RefundService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
public class RefundController {

    private final RefundService refundService;
    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;

    public RefundController(RefundService refundService, IdempotencyService idempotencyService, ObjectMapper objectMapper) {
        this.refundService = refundService;
        this.idempotencyService = idempotencyService;
        this.objectMapper = objectMapper;
    }

    @PostMapping("/{paymentId}/refunds")
    public ResponseEntity<Object> createRefund(
            Authentication authentication,
            @PathVariable("paymentId") UUID paymentId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateRefundRequest request) throws Exception {

        UUID merchantId = (UUID) authentication.getPrincipal();

        String requestJsonPayload = objectMapper.writeValueAsString(request);
        String requestHash = idempotencyService.computeHash("refund_" + paymentId + "_" + requestJsonPayload);

        String lockToken = null;
        boolean reservedProcessingRecord = false;
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Optional<IdempotencyKey> existing = idempotencyService.checkIdempotency(merchantId, idempotencyKey, requestHash);
            if (existing.isPresent() && existing.get().getResponseBody() != null && existing.get().getStatusCode() != null) {
                Object cachedObj = objectMapper.readValue(existing.get().getResponseBody(), Object.class);
                return ResponseEntity.status(existing.get().getStatusCode())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(cachedObj);
            }

            lockToken = idempotencyService.acquireIdempotencyLockWithToken(merchantId, idempotencyKey, 30);
            if (lockToken == null) {
                Optional<IdempotencyKey> completedRecord = idempotencyService.waitForCompletedRecord(merchantId, idempotencyKey, requestHash, 5000);
                if (completedRecord.isPresent() && completedRecord.get().getResponseBody() != null && completedRecord.get().getStatusCode() != null) {
                    Object cachedObj = objectMapper.readValue(completedRecord.get().getResponseBody(), Object.class);
                    return ResponseEntity.status(completedRecord.get().getStatusCode())
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(cachedObj);
                }
                lockToken = idempotencyService.acquireIdempotencyLockWithToken(merchantId, idempotencyKey, 30);
            }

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
                Optional<RefundResponse> committedRefund = refundService.findByIdempotencyKey(merchantId, idempotencyKey);
                if (committedRefund.isPresent() && lockToken != null) {
                    ApiResponse<RefundResponse> recoveredApiResponse = ApiResponse.success(committedRefund.get());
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
                        .body(ApiResponse.error("IDEMPOTENCY_IN_PROGRESS", "A refund request with this Idempotency-Key is currently processing"));
            }
        }

        try {
            RefundResponse response = refundService.createRefund(merchantId, paymentId, idempotencyKey, request);
            ApiResponse<RefundResponse> apiResponse = ApiResponse.success(response);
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

    @GetMapping("/{paymentId}/refunds")
    public ResponseEntity<ApiResponse<List<RefundResponse>>> getRefunds(
            Authentication authentication,
            @PathVariable("paymentId") UUID paymentId) {

        UUID merchantId = (UUID) authentication.getPrincipal();
        List<RefundResponse> responses = refundService.getRefundsForPayment(merchantId, paymentId);
        return ResponseEntity.ok(ApiResponse.success(responses));
    }
}
