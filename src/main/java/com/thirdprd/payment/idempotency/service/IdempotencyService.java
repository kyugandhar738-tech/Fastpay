package com.thirdprd.payment.idempotency.service;

import com.thirdprd.payment.common.exception.IdempotencyConflictException;
import com.thirdprd.payment.idempotency.entity.IdempotencyKey;
import com.thirdprd.payment.idempotency.repository.IdempotencyKeyRepository;
import com.thirdprd.payment.payment.entity.Payment;
import com.thirdprd.payment.payment.repository.PaymentRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

@Service
public class IdempotencyService {

    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final IdempotencyLockService lockService;

    @Autowired(required = false)
    private PaymentRepository paymentRepository;

    public IdempotencyService(IdempotencyKeyRepository idempotencyKeyRepository, IdempotencyLockService lockService) {
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.lockService = lockService;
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

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void clearUnfinishedProcessingRecord(UUID merchantId, String keyHeader) {
        if (keyHeader == null || keyHeader.isBlank()) {
            return;
        }
        if (paymentRepository != null && paymentRepository.findByMerchantIdAndIdempotencyKey(merchantId, keyHeader).isPresent()) {
            return; // Payment already persisted; never release key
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
