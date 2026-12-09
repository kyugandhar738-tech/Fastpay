package com.thirdprd.payment.config.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

@Service
public class JwtService {

    private static final String DEFAULT_DEV_SECRET = "FastPayDevOnlySecretKey2026_MustBeAtLeast256BitsLongForHmacSha256!";

    private final String secret;
    private static final long EXPIRATION_MS = 24 * 60 * 60 * 1000L; // 24 hours
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired(required = false)
    private Environment environment;

    public JwtService(@Value("${jwt.secret:" + DEFAULT_DEV_SECRET + "}") String secret) {
        this.secret = secret;
    }

    @PostConstruct
    public void validateSecret() {
        boolean isTestProfile = environment != null && environment.acceptsProfiles(Profiles.of("test"));
        if (isTestProfile || environment == null) {
            return;
        }
        if (secret == null || secret.isBlank() || secret.length() < 32 || DEFAULT_DEV_SECRET.equals(secret.trim())) {
            throw new IllegalStateException(
                    "SECURITY BLOCKER: jwt.secret must be set to a strong >= 32-character secret in non-test environments.");
        }
    }

    public String generateToken(UUID merchantId, String email, String role) {
        long now = System.currentTimeMillis();
        long exp = now + EXPIRATION_MS;

        Map<String, Object> header = Map.of("alg", "HS256", "typ", "JWT");
        Map<String, Object> payload = Map.of(
                "merchantId", merchantId.toString(),
                "email", email,
                "role", role != null ? role : "MERCHANT",
                "iat", now / 1000,
                "exp", exp / 1000
        );

        try {
            String headerB64 = encodeBase64(objectMapper.writeValueAsString(header));
            String payloadB64 = encodeBase64(objectMapper.writeValueAsString(payload));
            String content = headerB64 + "." + payloadB64;
            String signature = hmacSha256(content, secret);

            return content + "." + signature;
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate JWT token", e);
        }
    }

    public String generateCustomerToken(UUID customerId, String email, String name, String authProvider) {
        long now = System.currentTimeMillis();
        long exp = now + EXPIRATION_MS;

        Map<String, Object> header = Map.of("alg", "HS256", "typ", "JWT");
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("tokenType", "CUSTOMER");
        payload.put("customerId", customerId.toString());
        payload.put("email", email != null ? email : "");
        payload.put("name", name != null ? name : "FastPay Customer");
        payload.put("authProvider", authProvider != null ? authProvider : "LOCAL");
        payload.put("role", "CUSTOMER");
        payload.put("iat", now / 1000);
        payload.put("exp", exp / 1000);

        try {
            String headerB64 = encodeBase64(objectMapper.writeValueAsString(header));
            String payloadB64 = encodeBase64(objectMapper.writeValueAsString(payload));
            String content = headerB64 + "." + payloadB64;
            String signature = hmacSha256(content, secret);

            return content + "." + signature;
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate customer JWT token", e);
        }
    }

    public boolean validateToken(String token) {
        if (token == null || token.isBlank()) return false;
        String[] parts = token.split("\\.");
        if (parts.length != 3) return false;

        try {
            String content = parts[0] + "." + parts[1];
            String expectedSignature = hmacSha256(content, secret);
            if (!MessageDigest.isEqual(
                    expectedSignature.getBytes(StandardCharsets.UTF_8),
                    parts[2].getBytes(StandardCharsets.UTF_8))) {
                return false;
            }

            String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            Map<?, ?> payload = objectMapper.readValue(payloadJson, Map.class);
            Number exp = (Number) payload.get("exp");
            if (exp != null && (exp.longValue() * 1000) < System.currentTimeMillis()) {
                return false; // Token expired
            }

            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public String getEmailFromToken(String token) {
        try {
            String[] parts = token.split("\\.");
            String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            Map<?, ?> payload = objectMapper.readValue(payloadJson, Map.class);
            return (String) payload.get("email");
        } catch (Exception e) {
            return null;
        }
    }

    public String getMerchantIdFromToken(String token) {
        try {
            String[] parts = token.split("\\.");
            String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            Map<?, ?> payload = objectMapper.readValue(payloadJson, Map.class);
            return (String) payload.get("merchantId");
        } catch (Exception e) {
            return null;
        }
    }

    public String getRoleFromToken(String token) {
        try {
            String[] parts = token.split("\\.");
            String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            Map<?, ?> payload = objectMapper.readValue(payloadJson, Map.class);
            Object role = payload.get("role");
            return role != null ? role.toString() : "MERCHANT";
        } catch (Exception e) {
            return "MERCHANT";
        }
    }

    public boolean isCustomerToken(String token) {
        try {
            String[] parts = token.split("\\.");
            if (parts.length < 2) return false;
            String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            Map<?, ?> payload = objectMapper.readValue(payloadJson, Map.class);
            Object tokenType = payload.get("tokenType");
            Object role = payload.get("role");
            Object customerId = payload.get("customerId");
            return customerId != null
                    && ("CUSTOMER".equalsIgnoreCase(String.valueOf(tokenType))
                    || "CUSTOMER".equalsIgnoreCase(String.valueOf(role)));
        } catch (Exception e) {
            return false;
        }
    }

    public String getCustomerIdFromToken(String token) {
        try {
            String[] parts = token.split("\\.");
            String payloadJson = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            Map<?, ?> payload = objectMapper.readValue(payloadJson, Map.class);
            return payload.get("customerId") != null ? String.valueOf(payload.get("customerId")) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String encodeBase64(String input) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(input.getBytes(StandardCharsets.UTF_8));
    }

    private String hmacSha256(String data, String key) throws NoSuchAlgorithmException, InvalidKeyException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] rawHmac = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(rawHmac);
    }
}
