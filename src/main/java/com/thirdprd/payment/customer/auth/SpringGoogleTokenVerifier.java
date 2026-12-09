package com.thirdprd.payment.customer.auth;

import com.thirdprd.payment.common.exception.ServiceUnavailableException;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Set;

/**
 * Cryptographically verifies Google OpenID Connect ID tokens against Google's JWK Set using Spring Security JOSE.
 */
@Service
public class SpringGoogleTokenVerifier implements GoogleTokenVerifier {

    private static final Logger log = LoggerFactory.getLogger(SpringGoogleTokenVerifier.class);

    private static final Set<String> VALID_GOOGLE_ISSUERS = Set.of(
            "https://accounts.google.com",
            "accounts.google.com"
    );
    static final String SERVER_NONCE_PREFIX = "fpn_";

    private final String clientId;
    private final String jwkSetUri;
    private volatile JwtDecoder jwtDecoder;

    @Autowired(required = false)
    private GoogleNonceService nonceService;

    @Autowired
    public SpringGoogleTokenVerifier(
            @Value("${google.auth.client-id:}") String clientId,
            @Value("${google.auth.jwk-set-uri:https://www.googleapis.com/oauth2/v3/certs}") String jwkSetUri) {
        this.clientId = clientId != null ? clientId.trim() : "";
        this.jwkSetUri = (jwkSetUri != null && !jwkSetUri.isBlank())
                ? jwkSetUri.trim()
                : "https://www.googleapis.com/oauth2/v3/certs";
    }

    /**
     * Package-private constructor for unit/integration tests injecting a NimbusJwtDecoder backed by a test RSA key.
     */
    SpringGoogleTokenVerifier(String clientId, JwtDecoder customDecoder) {
        this(clientId, customDecoder, null);
    }

    SpringGoogleTokenVerifier(String clientId, JwtDecoder customDecoder, GoogleNonceService nonceService) {
        this.clientId = clientId != null ? clientId.trim() : "";
        this.jwkSetUri = "https://www.googleapis.com/oauth2/v3/certs";
        this.jwtDecoder = customDecoder;
        this.nonceService = nonceService;
        if (customDecoder instanceof NimbusJwtDecoder nimbus && !this.clientId.isBlank()) {
            nimbus.setJwtValidator(buildTokenValidator(this.clientId));
        }
    }

    @Override
    public GoogleUserInfo verify(String idToken) {
        return verify(idToken, null);
    }

    @Override
    public GoogleUserInfo verify(String idToken, String expectedNonce) {
        String lowerId = clientId.toLowerCase();
        if (clientId.isBlank() || lowerId.contains("sampleplaceholder") || lowerId.startsWith("your-")) {
            throw new ServiceUnavailableException(
                    "Google Sign-In is not configured on this server (replace placeholder GOOGLE_CLIENT_ID in .env)."
            );
        }
        if (idToken == null || idToken.isBlank()) {
            throw new UnauthorizedException("Google ID token is required.");
        }

        Jwt jwt;
        try {
            jwt = getOrCreateDecoder().decode(idToken.trim());
        } catch (JwtException ex) {
            log.warn("Rejected invalid Google ID token: {}", ex.getMessage());
            throw new UnauthorizedException("Invalid or expired Google authentication token.");
        }

        validateNonce(jwt.getClaimAsString("nonce"), expectedNonce);

        String sub = jwt.getSubject();
        if (sub == null || sub.isBlank()) {
            throw new UnauthorizedException("Google token missing required subject claim.");
        }

        String email = jwt.getClaimAsString("email");
        if (email == null || email.isBlank()) {
            throw new UnauthorizedException("Google token missing verified email address.");
        }

        Boolean emailVerified = jwt.getClaimAsBoolean("email_verified");
        if (!Boolean.TRUE.equals(emailVerified)) {
            throw new UnauthorizedException("Google account email address is not verified.");
        }

        String name = jwt.getClaimAsString("name");
        String picture = jwt.getClaimAsString("picture");

        return new GoogleUserInfo(
                sub.trim(),
                email.trim().toLowerCase(),
                true,
                name != null && !name.isBlank() ? name.trim() : email.trim().toLowerCase(),
                picture != null && !picture.isBlank() ? picture.trim() : null
        );
    }

    private void validateNonce(String tokenNonceRaw, String expectedNonceRaw) {
        String tokenNonce = tokenNonceRaw != null ? tokenNonceRaw.trim() : null;
        String expectedNonce = expectedNonceRaw != null ? expectedNonceRaw.trim() : null;

        if (expectedNonce != null && !expectedNonce.isBlank()) {
            if (tokenNonce == null || !MessageDigest.isEqual(
                    expectedNonce.getBytes(StandardCharsets.UTF_8),
                    tokenNonce.getBytes(StandardCharsets.UTF_8))) {
                throw new UnauthorizedException("Google token nonce mismatch.");
            }
            if (expectedNonce.startsWith(SERVER_NONCE_PREFIX) && nonceService != null
                    && !nonceService.consumeIfIssued(expectedNonce)) {
                throw new UnauthorizedException("Google authentication session expired or already used. Please retry.");
            }
        } else if (tokenNonce != null && tokenNonce.startsWith(SERVER_NONCE_PREFIX) && nonceService != null) {
            if (!nonceService.consumeIfIssued(tokenNonce)) {
                throw new UnauthorizedException("Google authentication session expired or already used. Please retry.");
            }
        }
    }

    private JwtDecoder getOrCreateDecoder() {
        JwtDecoder current = this.jwtDecoder;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (this.jwtDecoder == null) {
                NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri).build();
                decoder.setJwtValidator(buildTokenValidator(clientId));
                this.jwtDecoder = decoder;
            }
            return this.jwtDecoder;
        }
    }

    static OAuth2TokenValidator<Jwt> buildTokenValidator(String expectedClientId) {
        OAuth2TokenValidator<Jwt> timestampValidator = new JwtTimestampValidator(Duration.ofSeconds(60));
        OAuth2TokenValidator<Jwt> issuerValidator = jwt -> {
            Object issObj = jwt.getClaims().get("iss");
            String iss = issObj != null ? issObj.toString() : null;
            if (iss != null && VALID_GOOGLE_ISSUERS.contains(iss)) {
                return OAuth2TokenValidatorResult.success();
            }
            return OAuth2TokenValidatorResult.failure(
                    new OAuth2Error("invalid_token", "Invalid Google token issuer", null));
        };
        OAuth2TokenValidator<Jwt> audienceValidator = jwt -> {
            List<String> audiences = jwt.getAudience();
            if (audiences != null && audiences.contains(expectedClientId)) {
                return OAuth2TokenValidatorResult.success();
            }
            return OAuth2TokenValidatorResult.failure(
                    new OAuth2Error("invalid_token", "Google token audience mismatch", null));
        };
        return new DelegatingOAuth2TokenValidator<>(timestampValidator, issuerValidator, audienceValidator);
    }
}
