package com.thirdprd.payment.config.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.thirdprd.payment.common.dto.ApiResponse;
import com.thirdprd.payment.merchant.entity.MerchantApiKey;
import com.thirdprd.payment.merchant.repository.MerchantApiKeyRepository;
import com.thirdprd.payment.merchant.repository.MerchantSessionRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

@Component
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    private static final BCryptPasswordEncoder BCRYPT = new BCryptPasswordEncoder();
    private static final ObjectMapper ERROR_MAPPER = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    private final MerchantApiKeyRepository apiKeyRepository;
    private final JwtService jwtService;

    @Value("${security.api-key.require-secret:true}")
    private boolean requireApiKeySecret = true;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MerchantSessionRepository merchantSessionRepository;

    public ApiKeyAuthenticationFilter(MerchantApiKeyRepository apiKeyRepository, JwtService jwtService) {
        this.apiKeyRepository = apiKeyRepository;
        this.jwtService = jwtService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        String authHeader = request.getHeader("Authorization");

        if (authHeader != null && authHeader.startsWith("Basic ")) {
            authenticateBasicApiKey(authHeader.substring(6).trim());
        } else if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7).trim();

            if (token.isEmpty()) {
                response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
                response.setContentType("application/json");
                response.getWriter().write(ERROR_MAPPER.writeValueAsString(
                        ApiResponse.error("UNAUTHORIZED", "Empty Authorization bearer key. Please log in.")));
                return;
            }

            if (jwtService != null && jwtService.validateToken(token)) {
                if (jwtService.isCustomerToken(token)) {
                    String customerIdStr = jwtService.getCustomerIdFromToken(token);
                    if (customerIdStr != null && !customerIdStr.isBlank()) {
                        try {
                            java.util.UUID customerId = java.util.UUID.fromString(customerIdStr);
                            String email = jwtService.getEmailFromToken(token);
                            CustomerPrincipal principal = new CustomerPrincipal(customerId, email, "CUSTOMER");
                            CustomerAuthenticationToken customerAuth = new CustomerAuthenticationToken(
                                    principal,
                                    token,
                                    List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"))
                            );
                            SecurityContextHolder.getContext().setAuthentication(customerAuth);
                        } catch (IllegalArgumentException ignored) {
                            // Invalid customer UUID in token -> leave unauthenticated
                        }
                    }
                } else {
                    boolean sessionRevoked = merchantSessionRepository != null
                            && merchantSessionRepository.existsByTokenFingerprintAndRevokedAtIsNotNull(sha256Hex(token));
                    if (!sessionRevoked) {
                        String merchantIdStr = jwtService.getMerchantIdFromToken(token);
                        if (merchantIdStr != null && !merchantIdStr.isBlank()) {
                            try {
                                java.util.UUID merchantId = java.util.UUID.fromString(merchantIdStr);
                                String role = jwtService.getRoleFromToken(token);
                                String authority = "ROLE_" + (role != null && !role.isBlank() ? role.trim().toUpperCase() : "MERCHANT");
                                MerchantAuthenticationToken authToken = new MerchantAuthenticationToken(
                                        merchantId,
                                        token,
                                        List.of(new SimpleGrantedAuthority(authority))
                                );
                                SecurityContextHolder.getContext().setAuthentication(authToken);
                            } catch (IllegalArgumentException ignored) {
                                // Invalid merchant UUID in token -> leave unauthenticated
                            }
                        }
                    }
                }
            } else {
                String keyId = token;
                String providedSecret = request.getHeader("X-Api-Secret");
                int colonIdx = token.indexOf(':');
                if (colonIdx > 0) {
                    keyId = token.substring(0, colonIdx);
                    providedSecret = token.substring(colonIdx + 1);
                }
                authenticateApiKey(keyId, providedSecret);
            }
        }

        filterChain.doFilter(request, response);
    }

    private void authenticateBasicApiKey(String encodedCredentials) {
        try {
            String decoded = new String(Base64.getDecoder().decode(encodedCredentials), StandardCharsets.UTF_8);
            int colonIdx = decoded.indexOf(':');
            if (colonIdx <= 0) {
                return;
            }
            String keyId = decoded.substring(0, colonIdx);
            String keySecret = decoded.substring(colonIdx + 1);
            authenticateApiKey(keyId, keySecret);
        } catch (IllegalArgumentException ignored) {
            // Invalid base64 -> leave unauthenticated
        }
    }

    private void authenticateApiKey(String keyId, String providedSecret) {
        if (keyId == null || keyId.isBlank()) {
            return;
        }
        Optional<MerchantApiKey> keyOptional = apiKeyRepository.findByKeyIdAndRevokedAtIsNull(keyId);
        if (keyOptional.isEmpty()) {
            return;
        }
        MerchantApiKey merchantApiKey = keyOptional.get();
        if (requireApiKeySecret) {
            if (providedSecret == null || providedSecret.isBlank() || !verifyKeySecret(providedSecret, merchantApiKey.getKeySecretHash())) {
                return;
            }
        } else if (providedSecret != null && !providedSecret.isBlank()) {
            if (!verifyKeySecret(providedSecret, merchantApiKey.getKeySecretHash())) {
                return;
            }
        }
        MerchantAuthenticationToken authToken = new MerchantAuthenticationToken(
                merchantApiKey.getMerchantId(),
                merchantApiKey.getKeyId(),
                List.of(new SimpleGrantedAuthority("ROLE_MERCHANT"))
        );
        SecurityContextHolder.getContext().setAuthentication(authToken);
    }

    private boolean verifyKeySecret(String rawSecret, String storedHash) {
        if (rawSecret == null || storedHash == null || storedHash.isBlank()) {
            return false;
        }
        if (storedHash.startsWith("$2a$") || storedHash.startsWith("$2b$") || storedHash.startsWith("$2y$")) {
            return BCRYPT.matches(rawSecret, storedHash);
        }
        String sha256Hex = sha256Hex(rawSecret);
        return MessageDigest.isEqual(
                sha256Hex.getBytes(StandardCharsets.UTF_8),
                storedHash.trim().toLowerCase().getBytes(StandardCharsets.UTF_8)
        );
    }

    private String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
