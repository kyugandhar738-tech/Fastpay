package com.thirdprd.payment.idempotency.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.common.exception.IdempotencyConflictException;
import com.thirdprd.payment.idempotency.entity.IdempotencyKey;
import com.thirdprd.payment.idempotency.repository.IdempotencyKeyRepository;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import com.thirdprd.payment.refund.repository.RefundRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@Service
public class IdempotencyService {

    @FunctionalInterface
    public interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final IdempotencyLockService lockService;
    private ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Autowired(required = false)
    private PaymentRepository paymentRepository;

    @Autowired(required = false)
    private RefundRepository refundRepository;

    public IdempotencyService(IdempotencyKeyRepository idempotencyKeyRepository, IdempotencyLockService lockService) {
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.lockService = lockService;
    }

    @Autowired(required = false)
    public void setObjectMapper(ObjectMapper objectMapper) {
        if (objectMapper != null) {
            this.objectMapper = objectMapper;
        }
    }

    public String computeHash(String requestPayload) {
        if (requestPayload == null) {
            requestPayload = "";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(requestPayload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new RuntimeException("SHA-256 algorithm unavailable", e);
        }
    }

    @Transactional(readOnly = true)
    public Optional<IdempotencyKey> checkIdempotency(UUID merchantId, String keyHeader, String requestHash) {
        if (keyHeader == null || keyHeader.isBlank()) {
            return Optional.empty();
        }

        Optional<IdempotencyKey> existingKey = idempotencyKeyRepository
                .findByMerchantIdAndIdempotencyKey(merchantId, keyHeader);

        if (existingKey.isPresent()) {
            IdempotencyKey record = existingKey.get();
            if (!record.getRequestHash().equals(requestHash)) {
                throw new IdempotencyConflictException(keyHeader);
            }
        }

        return existingKey;
    }

    public boolean acquireIdempotencyLock(UUID merchantId, String keyHeader, long timeoutSeconds) {
        if (keyHeader == null || keyHeader.isBlank()) {
            return true;
        }
        String lockKey = "lock:idempotency:" + merchantId + ":" + keyHeader;
        return lockService.acquireLock(lockKey, timeoutSeconds);
    }

    public String acquireIdempotencyLockWithToken(UUID merchantId, String keyHeader, long timeoutSeconds) {
        if (keyHeader == null || keyHeader.isBlank()) {
            return "EMPTY_KEY";
        }
        String lockKey = "lock:idempotency:" + merchantId + ":" + keyHeader;
        return lockService.acquireLockWithToken(lockKey, timeoutSeconds);
    }

    public void releaseIdempotencyLock(UUID merchantId, String keyHeader) {
        if (keyHeader == null || keyHeader.isBlank()) {
            return;
        }
        String lockKey = "lock:idempotency:" + merchantId + ":" + keyHeader;
        lockService.releaseLock(lockKey);
    }

    public void releaseIdempotencyLockWithToken(UUID merchantId, String keyHeader, String lockToken) {
        if (keyHeader == null || keyHeader.isBlank() || lockToken == null) {
            return;
        }
        String lockKey = "lock:idempotency:" + merchantId + ":" + keyHeader;
        lockService.releaseLockWithToken(lockKey, lockToken);
    }

    public Optional<IdempotencyKey> waitForCompletedRecord(UUID merchantId, String keyHeader, String requestHash, long maxWaitMs) {
        long startTime = System.currentTimeMillis();
        long pollIntervalMs = 50;

        while (System.currentTimeMillis() - startTime < maxWaitMs) {
            Optional<IdempotencyKey> record = checkIdempotency(merchantId, keyHeader, requestHash);
            if (record.isPresent() && record.get().getResponseBody() != null && record.get().getStatusCode() != null) {
                return record;
            }
            if (paymentRepository != null) {
                Optional<Payment> payment = paymentRepository.findByMerchantIdAndIdempotencyKey(merchantId, keyHeader);
                if (payment.isPresent()) {
                    try {
                        Thread.sleep(pollIntervalMs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    record = checkIdempotency(merchantId, keyHeader, requestHash);
                    if (record.isPresent() && record.get().getResponseBody() != null && record.get().getStatusCode() != null) {
                        return record;
                    }
                }
            }
            try {
                Thread.sleep(pollIntervalMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        Optional<IdempotencyKey> finalCheck = checkIdempotency(merchantId, keyHeader, requestHash);
        if (finalCheck.isPresent() && finalCheck.get().getResponseBody() != null && finalCheck.get().getStatusCode() != null) {
            return finalCheck;
        }
        return Optional.empty();
    }

    /**
     * Atomically reserves the (merchant_id, idempotency_key) slot in PostgreSQL before executing
     * an external charge so that Redis outages or lock expirations cannot cause duplicate charges.
     *
     * @return true if this caller inserted the PROCESSING record and owns execution; false if a record already exists.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean tryAcquireProcessingRecord(UUID merchantId, String keyHeader, String requestHash) {
        if (keyHeader == null || keyHeader.isBlank()) {
            return true;
        }
        Optional<IdempotencyKey> existing = checkIdempotency(merchantId, keyHeader, requestHash);
        if (existing.isPresent()) {
            return false;
        }
        IdempotencyKey placeholder = IdempotencyKey.builder()
                .merchantId(merchantId)
                .idempotencyKey(keyHeader)
                .requestHash(requestHash)
                .responseBody(null)
                .statusCode(null)
                .build();
        try {
            idempotencyKeyRepository.saveAndFlush(placeholder);
            return true;
        } catch (DataIntegrityViolationException e) {
            checkIdempotency(merchantId, keyHeader, requestHash);
            return false;
        }
    }

    /**
     * Executes an idempotent POST operation guarded by distributed locking, DB placeholder reservation,
     * in-flight polling, and lock-independent crash recovery against already committed domain records.
     */
    public <T> ResponseEntity<Object> executeIdempotent(
            UUID merchantId,
            String idempotencyKey,
            Object requestPayload,
            HttpStatus successStatus,
            Supplier<Optional<T>> committedRecoverySupplier,
            ThrowingSupplier<T> action) throws Exception {

        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            T result = action.get();
            return ResponseEntity.status(successStatus).body(ApiResponse.success(result));
        }

        String requestJson = objectMapper.writeValueAsString(requestPayload);
        String requestHash = computeHash(requestJson);

        Optional<IdempotencyKey> existing = checkIdempotency(merchantId, idempotencyKey, requestHash);
        if (existing.isPresent() && existing.get().getResponseBody() != null && existing.get().getStatusCode() != null) {
            return buildCachedResponse(existing.get());
        }

        boolean waitedForCompletion = false;
        String lockToken = acquireIdempotencyLockWithToken(merchantId, idempotencyKey, 30);
        if (lockToken == null) {
            Optional<IdempotencyKey> completed = waitForCompletedRecord(merchantId, idempotencyKey, requestHash, 5000);
            waitedForCompletion = true;
            if (completed.isPresent() && completed.get().getResponseBody() != null && completed.get().getStatusCode() != null) {
                return buildCachedResponse(completed.get());
            }
            lockToken = acquireIdempotencyLockWithToken(merchantId, idempotencyKey, 30);
        }

        boolean reservedProcessingRecord = tryAcquireProcessingRecord(merchantId, idempotencyKey, requestHash);
        if (!reservedProcessingRecord) {
            Optional<IdempotencyKey> completed = waitedForCompletion
                    ? checkIdempotency(merchantId, idempotencyKey, requestHash)
                        .filter(r -> r.getResponseBody() != null && r.getStatusCode() != null)
                    : waitForCompletedRecord(merchantId, idempotencyKey, requestHash, 5000);
            if (completed.isPresent() && completed.get().getResponseBody() != null && completed.get().getStatusCode() != null) {
                releaseIdempotencyLockWithToken(merchantId, idempotencyKey, lockToken);
                return buildCachedResponse(completed.get());
            }

            if (committedRecoverySupplier != null) {
                Optional<T> committed = committedRecoverySupplier.get();
                if (committed.isPresent()) {
                    ApiResponse<T> recoveredApiResponse = ApiResponse.success(committed.get());
                    String recoveredJson = objectMapper.writeValueAsString(recoveredApiResponse);
                    saveIdempotencyRecord(merchantId, idempotencyKey, requestHash, recoveredJson, successStatus.value());
                    releaseIdempotencyLockWithToken(merchantId, idempotencyKey, lockToken);
                    return ResponseEntity.status(successStatus).body(recoveredApiResponse);
                }
            }

            releaseIdempotencyLockWithToken(merchantId, idempotencyKey, lockToken);
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.error("IDEMPOTENCY_IN_PROGRESS", "A request with this Idempotency-Key is currently processing"));
        }

        try {
            T result = action.get();
            ApiResponse<T> apiResponse = ApiResponse.success(result);
            String responseJson = objectMapper.writeValueAsString(apiResponse);
            saveIdempotencyRecord(merchantId, idempotencyKey, requestHash, responseJson, successStatus.value());
            return ResponseEntity.status(successStatus).body(apiResponse);
        } catch (Exception ex) {
            clearUnfinishedProcessingRecord(merchantId, idempotencyKey);
            throw ex;
        } finally {
            releaseIdempotencyLockWithToken(merchantId, idempotencyKey, lockToken);
        }
    }

    private ResponseEntity<Object> buildCachedResponse(IdempotencyKey record) throws Exception {
        String rawBody = record.getResponseBody();
        JsonNode jsonNode = objectMapper.readTree(rawBody);
        Object bodyToReturn = jsonNode.isTextual()
                ? objectMapper.readValue(jsonNode.asText(), Object.class)
                : objectMapper.treeToValue(jsonNode, Object.class);
        return ResponseEntity.status(record.getStatusCode())
                .contentType(MediaType.APPLICATION_JSON)
                .body(bodyToReturn);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void clearUnfinishedProcessingRecord(UUID merchantId, String keyHeader) {
        if (keyHeader == null || keyHeader.isBlank()) {
            return;
        }
        if (paymentRepository != null && paymentRepository.findByMerchantIdAndIdempotencyKey(merchantId, keyHeader).isPresent()) {
            return; // Payment already persisted; never release key
        }
        if (refundRepository != null && refundRepository.findByMerchantIdAndIdempotencyKey(merchantId, keyHeader).isPresent()) {
            return; // Refund already persisted; never release key
        }
        idempotencyKeyRepository.findByMerchantIdAndIdempotencyKey(merchantId, keyHeader)
                .filter(k -> k.getStatusCode() == null && k.getResponseBody() == null)
                .ifPresent(idempotencyKeyRepository::delete);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public IdempotencyKey saveIdempotencyRecord(UUID merchantId, String keyHeader, String requestHash, String responseBody, int statusCode) {
        if (keyHeader == null || keyHeader.isBlank() || requestHash == null || requestHash.isBlank()) {
            return null;
        }

        Optional<IdempotencyKey> existingOpt = idempotencyKeyRepository.findByMerchantIdAndIdempotencyKey(merchantId, keyHeader);
        if (existingOpt.isPresent()) {
            IdempotencyKey existing = existingOpt.get();
            if (!existing.getRequestHash().equals(requestHash)) {
                throw new IdempotencyConflictException(keyHeader);
            }
            existing.setResponseBody(responseBody);
            existing.setStatusCode(statusCode);
            return idempotencyKeyRepository.save(existing);
        }

        IdempotencyKey record = IdempotencyKey.builder()
                .merchantId(merchantId)
                .idempotencyKey(keyHeader)
                .requestHash(requestHash)
                .responseBody(responseBody)
                .statusCode(statusCode)
                .build();

        try {
            return idempotencyKeyRepository.save(record);
        } catch (DataIntegrityViolationException e) {
            Optional<IdempotencyKey> existing = checkIdempotency(merchantId, keyHeader, requestHash);
            return existing.orElse(record);
        }
    }
}
