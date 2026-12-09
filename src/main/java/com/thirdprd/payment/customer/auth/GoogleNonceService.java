package com.thirdprd.payment.customer.auth;

import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Generates and consumes short-lived single-use OIDC nonces to prevent Google ID token replay attacks.
 */
@Service
public class GoogleNonceService {

    private static final Duration NONCE_TTL = Duration.ofMinutes(5);
    private static final int MAX_TRACKED_NONCES = 10_000;

    private final SecureRandom secureRandom = new SecureRandom();
    private final Map<String, Instant> issuedNonces = new ConcurrentHashMap<>();

    public String issueNonce() {
        pruneExpired();
        byte[] bytes = new byte[16];
        secureRandom.nextBytes(bytes);
        String nonce = SpringGoogleTokenVerifier.SERVER_NONCE_PREFIX + HexFormat.of().formatHex(bytes);
        issuedNonces.put(nonce, Instant.now().plus(NONCE_TTL));
        return nonce;
    }

    /**
     * Checks if a nonce was issued by this server and has not been consumed or expired yet.
     */
    public boolean consumeIfIssued(String nonce) {
        if (nonce == null || nonce.isBlank()) {
            return false;
        }
        Instant expiresAt = issuedNonces.remove(nonce.trim());
        return expiresAt != null && expiresAt.isAfter(Instant.now());
    }

    private void pruneExpired() {
        Instant now = Instant.now();
        issuedNonces.entrySet().removeIf(entry -> entry.getValue().isBefore(now));
        if (issuedNonces.size() > MAX_TRACKED_NONCES) {
            issuedNonces.clear();
        }
    }
}
