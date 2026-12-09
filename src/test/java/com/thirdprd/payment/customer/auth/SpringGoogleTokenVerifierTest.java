package com.thirdprd.payment.customer.auth;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.thirdprd.payment.common.exception.ServiceUnavailableException;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SpringGoogleTokenVerifierTest {

    private static final String TEST_CLIENT_ID = "1234567890-test.apps.googleusercontent.com";
    private static RSAKey validKey;
    private static RSAKey wrongKey;
    private static SpringGoogleTokenVerifier verifier;

    @BeforeAll
    static void initKeys() throws Exception {
        validKey = new RSAKeyGenerator(2048).keyID("google-key-1").generate();
        wrongKey = new RSAKeyGenerator(2048).keyID("google-key-other").generate();

        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(validKey.toRSAPublicKey()).build();
        verifier = new SpringGoogleTokenVerifier(TEST_CLIENT_ID, decoder);
    }

    @Test
    void verifiesValidGoogleIdTokenWithHttpsIssuer() throws Exception {
        String token = signToken(validKey, "https://accounts.google.com", List.of(TEST_CLIENT_ID),
                "google-sub-123", "Alice@Example.com", true, Instant.now().plusSeconds(300));

        GoogleUserInfo user = verifier.verify(token);
        assertEquals("google-sub-123", user.sub());
        assertEquals("alice@example.com", user.email());
        assertTrue(user.emailVerified());
        assertEquals("Alice Sharma", user.name());
        assertEquals("https://lh3.googleusercontent.com/a/photo", user.pictureUrl());
    }

    @Test
    void verifiesValidGoogleIdTokenWithBareAccountsIssuer() throws Exception {
        String token = signToken(validKey, "accounts.google.com", List.of(TEST_CLIENT_ID),
                "google-sub-456", "bob@example.com", true, Instant.now().plusSeconds(300));

        GoogleUserInfo user = verifier.verify(token);
        assertEquals("google-sub-456", user.sub());
        assertEquals("bob@example.com", user.email());
    }

    @Test
    void rejectsTokenWithInvalidSignature() throws Exception {
        String token = signToken(wrongKey, "https://accounts.google.com", List.of(TEST_CLIENT_ID),
                "google-sub-123", "alice@example.com", true, Instant.now().plusSeconds(300));

        assertThrows(UnauthorizedException.class, () -> verifier.verify(token));
    }

    @Test
    void rejectsExpiredToken() throws Exception {
        String token = signToken(validKey, "https://accounts.google.com", List.of(TEST_CLIENT_ID),
                "google-sub-123", "alice@example.com", true, Instant.now().minusSeconds(600));

        assertThrows(UnauthorizedException.class, () -> verifier.verify(token));
    }

    @Test
    void rejectsIncorrectAudience() throws Exception {
        String token = signToken(validKey, "https://accounts.google.com", List.of("other-client.apps.googleusercontent.com"),
                "google-sub-123", "alice@example.com", true, Instant.now().plusSeconds(300));

        assertThrows(UnauthorizedException.class, () -> verifier.verify(token));
    }

    @Test
    void rejectsIncorrectIssuer() throws Exception {
        String token = signToken(validKey, "https://attacker.example.com", List.of(TEST_CLIENT_ID),
                "google-sub-123", "alice@example.com", true, Instant.now().plusSeconds(300));

        assertThrows(UnauthorizedException.class, () -> verifier.verify(token));
    }

    @Test
    void rejectsUnverifiedEmail() throws Exception {
        String token = signToken(validKey, "https://accounts.google.com", List.of(TEST_CLIENT_ID),
                "google-sub-123", "alice@example.com", false, Instant.now().plusSeconds(300));

        UnauthorizedException ex = assertThrows(UnauthorizedException.class, () -> verifier.verify(token));
        assertTrue(ex.getMessage().toLowerCase().contains("not verified"));
    }

    @Test
    void throwsServiceUnavailableWhenClientIdMissing() throws Exception {
        SpringGoogleTokenVerifier unconfigured = new SpringGoogleTokenVerifier("", NimbusJwtDecoder.withPublicKey(validKey.toRSAPublicKey()).build());
        assertThrows(ServiceUnavailableException.class, () -> unconfigured.verify("any-token"));
    }

    @Test
    void enforcesSingleUseServerNonceAndRejectsMismatchOrReplay() throws Exception {
        GoogleNonceService nonceService = new GoogleNonceService();
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(validKey.toRSAPublicKey()).build();
        SpringGoogleTokenVerifier nonceVerifier = new SpringGoogleTokenVerifier(TEST_CLIENT_ID, decoder, nonceService);

        String serverNonce = nonceService.issueNonce();
        assertTrue(serverNonce.startsWith("fpn_"));

        String token = signTokenWithNonce(validKey, "https://accounts.google.com", List.of(TEST_CLIENT_ID),
                "google-sub-nonce", "nonceuser@example.com", true, Instant.now().plusSeconds(300), serverNonce);

        // Wrong expected nonce is rejected without consuming valid nonce? Check mismatch rejection
        assertThrows(UnauthorizedException.class, () -> nonceVerifier.verify(token, "fpn_wrong_nonce"));

        // Matching nonce succeeds once
        GoogleUserInfo verified = nonceVerifier.verify(token, serverNonce);
        assertEquals("google-sub-nonce", verified.sub());

        // Replaying same token/nonce a second time is rejected
        assertThrows(UnauthorizedException.class, () -> nonceVerifier.verify(token, serverNonce));
        assertThrows(UnauthorizedException.class, () -> nonceVerifier.verify(token));
    }

    private static String signToken(
            RSAKey signingKey,
            String issuer,
            List<String> audience,
            String subject,
            String email,
            boolean emailVerified,
            Instant expiresAt) throws Exception {
        return signTokenWithNonce(signingKey, issuer, audience, subject, email, emailVerified, expiresAt, null);
    }

    private static String signTokenWithNonce(
            RSAKey signingKey,
            String issuer,
            List<String> audience,
            String subject,
            String email,
            boolean emailVerified,
            Instant expiresAt,
            String nonce) throws Exception {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .audience(audience)
                .subject(subject)
                .claim("email", email)
                .claim("email_verified", emailVerified)
                .claim("name", "Alice Sharma")
                .claim("picture", "https://lh3.googleusercontent.com/a/photo")
                .issueTime(Date.from(Instant.now().minusSeconds(10)))
                .expirationTime(Date.from(expiresAt));
        if (nonce != null) {
            builder.claim("nonce", nonce);
        }
        JWTClaimsSet claims = builder.build();

        SignedJWT jwt = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).build(),
                claims
        );
        jwt.sign(new RSASSASigner(signingKey));
        return jwt.serialize();
    }
}
