package com.thirdprd.payment.api;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Issues and verifies short-lived HMAC-SHA256 tokens scoped strictly to a checkout Order/Payment session.
 */
@Service
public class CheckoutTokenService {

    private static final long DEFAULT_TTL_SECONDS = 1800L;

    private final byte[] hmacKeyBytes;
    private final ObjectMapper objectMapper;

    @Autowired
    public CheckoutTokenService(
            @Value("${jwt.secret:FastPayDevOnlySecretKey2026_MustBeAtLeast256BitsLongForHmacSha256!}") String jwtSecret,
            ObjectMapper objectMapper) {
        String material = "checkout_scope:" + (jwtSecret != null ? jwtSecret : "fastpay_checkout_fallback");
        this.hmacKeyBytes = deriveKey(material);
        this.objectMapper = objectMapper;
    }

    private static byte[] deriveKey(String material) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return material.getBytes(StandardCharsets.UTF_8);
        }
    }

    public String issueToken(UUID orderId, UUID paymentId) {
        if (orderId == null && paymentId == null) {
            throw new IllegalArgumentException("At least one of orderId or paymentId is required");
        }
        try {
            Map<String, Object> claims = new LinkedHashMap<>();
            claims.put("scope", "checkout");
            if (orderId != null) claims.put("oid", orderId.toString());
            if (paymentId != null) claims.put("pid", paymentId.toString());
            claims.put("exp", Instant.now().plusSeconds(DEFAULT_TTL_SECONDS).getEpochSecond());

            String payloadB64 = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(objectMapper.writeValueAsString(claims).getBytes(StandardCharsets.UTF_8));
            String sigB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(sign(payloadB64));
            return payloadB64 + "." + sigB64;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to sign checkout token", e);
        }
    }

    public void verifyOrderAccess(String token, UUID expectedOrderId) {
        Map<String, Object> claims = parseAndVerify(token);
        String oid = claims.get("oid") != null ? String.valueOf(claims.get("oid")) : null;
        if (expectedOrderId == null || !expectedOrderId.toString().equals(oid)) {
            throw new UnauthorizedException("Checkout token is not scoped for order " + expectedOrderId);
        }
    }

    public void verifyPaymentAccess(String token, UUID expectedPaymentId, UUID expectedOrderId) {
        Map<String, Object> claims = parseAndVerify(token);
        String pid = claims.get("pid") != null ? String.valueOf(claims.get("pid")) : null;
        String oid = claims.get("oid") != null ? String.valueOf(claims.get("oid")) : null;

        boolean matchesPayment = expectedPaymentId != null && expectedPaymentId.toString().equals(pid);
        boolean matchesOrder = expectedOrderId != null && expectedOrderId.toString().equals(oid);
        if (!matchesPayment && !matchesOrder) {
            throw new UnauthorizedException("Checkout token is not scoped for payment " + expectedPaymentId);
        }
    }

    private Map<String, Object> parseAndVerify(String token) {
        if (token == null || token.isBlank()) {
            throw new UnauthorizedException("Scoped X-Checkout-Token is required");
        }
        String[] parts = token.trim().split("\\.");
        if (parts.length != 2) {
            throw new UnauthorizedException("Invalid checkout token format");
        }
        byte[] expectedSig = sign(parts[0]);
        byte[] actualSig;
        try {
            actualSig = Base64.getUrlDecoder().decode(parts[1]);
        } catch (IllegalArgumentException e) {
            throw new UnauthorizedException("Malformed checkout token signature");
        }
        if (!MessageDigest.isEqual(expectedSig, actualSig)) {
            throw new UnauthorizedException("Checkout token signature mismatch");
        }
        try {
            String json = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
            Map<String, Object> claims = objectMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
            if (!"checkout".equals(claims.get("scope"))) {
                throw new UnauthorizedException("Invalid token scope for checkout");
            }
            long exp = ((Number) claims.get("exp")).longValue();
            if (Instant.now().getEpochSecond() > exp) {
                throw new UnauthorizedException("Checkout session token has expired");
            }
            return claims;
        } catch (UnauthorizedException ue) {
            throw ue;
        } catch (Exception e) {
            throw new UnauthorizedException("Invalid checkout token payload");
        }
    }

    private byte[] sign(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacKeyBytes, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC computation failed", e);
        }
    }
}
