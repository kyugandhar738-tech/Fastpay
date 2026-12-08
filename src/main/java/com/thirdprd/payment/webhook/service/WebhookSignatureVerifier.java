package com.thirdprd.payment.webhook.service;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;

@Component
public class WebhookSignatureVerifier {

    private static final Set<String> INSECURE_DEFAULT_SECRETS = Set.of(
            "default_webhook_secret_key",
            "test_shared_webhook_secret_key_123"
    );

    private final String defaultSecret;

    @Autowired(required = false)
    private Environment environment;

    public WebhookSignatureVerifier(@Value("${webhook.secret:default_webhook_secret_key}") String defaultSecret) {
        this.defaultSecret = defaultSecret;
    }

    @PostConstruct
    public void validateWebhookSecret() {
        boolean isTestProfile = environment != null && environment.acceptsProfiles(Profiles.of("test"));
        if (isTestProfile || environment == null) {
            return;
        }
        if (defaultSecret == null || defaultSecret.isBlank() || INSECURE_DEFAULT_SECRETS.contains(defaultSecret.trim())) {
            throw new IllegalStateException(
                    "SECURITY BLOCKER: webhook.secret must be set to a non-default secret in non-test environments.");
        }
    }

    public boolean verifySignature(String payload, String signature, String secret) {
        if (signature == null || signature.isBlank()) {
            return false;
        }

        String signingSecret = (secret != null && !secret.isBlank()) ? secret : defaultSecret;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec secretKeySpec = new SecretKeySpec(signingSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
            mac.init(secretKeySpec);
            byte[] hmacBytes = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            String expectedSignature = HexFormat.of().formatHex(hmacBytes);
            return java.security.MessageDigest.isEqual(
                    expectedSignature.getBytes(StandardCharsets.UTF_8),
                    signature.trim().getBytes(StandardCharsets.UTF_8)
            );
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            return false;
        }
    }

    public String calculateSignature(String payload, String secret) {
        String signingSecret = (secret != null && !secret.isBlank()) ? secret : defaultSecret;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec secretKeySpec = new SecretKeySpec(signingSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
            mac.init(secretKeySpec);
            byte[] hmacBytes = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hmacBytes);
        } catch (Exception e) {
            throw new RuntimeException("HMAC SHA256 computation failed", e);
        }
    }

    /**
     * Cashfree webhook verification uses HMAC-SHA256 Base64 over (timestamp + rawPayload).
     */
    public boolean verifyCashfreeSignature(String timestamp, String rawPayload, String signature, String secret) {
        if (signature == null || signature.isBlank() || rawPayload == null) {
            return false;
        }
        String expected = calculateCashfreeSignature(timestamp, rawPayload, secret);
        return java.security.MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().getBytes(StandardCharsets.UTF_8)
        );
    }

    public String calculateCashfreeSignature(String timestamp, String rawPayload, String secret) {
        String signingSecret = (secret != null && !secret.isBlank()) ? secret : defaultSecret;
        String signedPayload = (timestamp != null ? timestamp : "") + (rawPayload != null ? rawPayload : "");
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec secretKeySpec = new SecretKeySpec(signingSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
            mac.init(secretKeySpec);
            byte[] hmacBytes = mac.doFinal(signedPayload.getBytes(StandardCharsets.UTF_8));
            return java.util.Base64.getEncoder().encodeToString(hmacBytes);
        } catch (Exception e) {
            throw new RuntimeException("Cashfree HMAC SHA256 computation failed", e);
        }
    }
}
