package com.thirdprd.payment.merchant.auth;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.thirdprd.payment.common.exception.ServiceUnavailableException;
import com.thirdprd.payment.common.exception.UnauthorizedException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SpringGoogleTokenVerifierTest {

    private static final String TEST_CLIENT_ID = "1234567890-test.apps.googleusercontent.com";

    private static RSAPublicKey publicKey;
    private static RSAPrivateKey privateKey;
    private static RSAPrivateKey wrongPrivateKey;

    @BeforeAll
    static void initKeys() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair kp = gen.generateKeyPair();
        publicKey = (RSAPublicKey) kp.getPublic();
        privateKey = (RSAPrivateKey) kp.getPrivate();

        KeyPair wrongKp = gen.generateKeyPair();
        wrongPrivateKey = (RSAPrivateKey) wrongKp.getPrivate();
    }

    private SpringGoogleTokenVerifier createVerifier(GoogleNonceService nonceService) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(publicKey).build();
        return new SpringGoogleTokenVerifier(TEST_CLIENT_ID, decoder, nonceService);
    }

    private String signToken(JWTClaimsSet claims, RSAPrivateKey signingKey) throws JOSEException {
        SignedJWT signedJwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        signedJwt.sign(new RSASSASigner(signingKey));
        return signedJwt.serialize();
    }

    private JWTClaimsSet.Builder validClaims() {
        Instant now = Instant.now();
        return new JWTClaimsSet.Builder()
                .issuer("https://accounts.google.com")
                .audience(List.of(TEST_CLIENT_ID))
                .subject("google-sub-1001")
                .claim("email", "Merchant.Owner@Example.COM ")
                .claim("email_verified", true)
                .claim("name", "Ananya Sharma")
                .claim("picture", "https://lh3.googleusercontent.com/a/photo")
                .issueTime(Date.from(now.minusSeconds(10)))
                .expirationTime(Date.from(now.plusSeconds(300)));
    }

    @Test
    void validTokenAndServerIssuedNoncePass() throws Exception {
        GoogleNonceService nonceService = new GoogleNonceService();
        String nonce = nonceService.issueNonce();
        SpringGoogleTokenVerifier verifier = createVerifier(nonceService);

        String idToken = signToken(validClaims().claim("nonce", nonce).build(), privateKey);
        GoogleUserInfo info = verifier.verify(idToken, nonce);

        assertEquals("google-sub-1001", info.sub());
        assertEquals("merchant.owner@example.com", info.email());
        assertTrue(info.emailVerified());
        assertEquals("Ananya Sharma", info.name());
        assertEquals("https://lh3.googleusercontent.com/a/photo", info.pictureUrl());

        // Single-use nonce replay must fail on second verification attempt
        assertThrows(UnauthorizedException.class, () -> verifier.verify(idToken, nonce));
    }

    @Test
    void invalidSignatureIsRejected() throws Exception {
        SpringGoogleTokenVerifier verifier = createVerifier(null);
        String idToken = signToken(validClaims().build(), wrongPrivateKey);
        assertThrows(UnauthorizedException.class, () -> verifier.verify(idToken, null));
    }

    @Test
    void expiredTokenIsRejected() throws Exception {
        SpringGoogleTokenVerifier verifier = createVerifier(null);
        Instant past = Instant.now().minusSeconds(600);
        String idToken = signToken(validClaims()
                .issueTime(Date.from(past.minusSeconds(60)))
                .expirationTime(Date.from(past))
                .build(), privateKey);
        assertThrows(UnauthorizedException.class, () -> verifier.verify(idToken, null));
    }

    @Test
    void wrongAudienceIsRejected() throws Exception {
        SpringGoogleTokenVerifier verifier = createVerifier(null);
        String idToken = signToken(validClaims()
                .audience(List.of("999999-wrong.apps.googleusercontent.com"))
                .build(), privateKey);
        assertThrows(UnauthorizedException.class, () -> verifier.verify(idToken, null));
    }

    @Test
    void wrongIssuerIsRejected() throws Exception {
        SpringGoogleTokenVerifier verifier = createVerifier(null);
        String idToken = signToken(validClaims()
                .issuer("https://evil-idp.example.com")
                .build(), privateKey);
        assertThrows(UnauthorizedException.class, () -> verifier.verify(idToken, null));
    }

    @Test
    void unverifiedEmailIsRejected() throws Exception {
        SpringGoogleTokenVerifier verifier = createVerifier(null);
        String idToken = signToken(validClaims()
                .claim("email_verified", false)
                .build(), privateKey);
        assertThrows(UnauthorizedException.class, () -> verifier.verify(idToken, null));
    }

    @Test
    void nonceMismatchIsRejected() throws Exception {
        GoogleNonceService nonceService = new GoogleNonceService();
        String expected = nonceService.issueNonce();
        SpringGoogleTokenVerifier verifier = createVerifier(nonceService);
        String idToken = signToken(validClaims().claim("nonce", "fpn_different").build(), privateKey);
        assertThrows(UnauthorizedException.class, () -> verifier.verify(idToken, expected));
    }

    @Test
    void unissuedServerNonceIsRejected() throws Exception {
        GoogleNonceService nonceService = new GoogleNonceService();
        SpringGoogleTokenVerifier verifier = createVerifier(nonceService);
        String idToken = signToken(validClaims().claim("nonce", "fpn_forgednonce123").build(), privateKey);
        assertThrows(UnauthorizedException.class, () -> verifier.verify(idToken, "fpn_forgednonce123"));
    }

    @Test
    void missingOrPlaceholderClientIdThrowsServiceUnavailable() {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(publicKey).build();
        SpringGoogleTokenVerifier blank = new SpringGoogleTokenVerifier("", decoder);
        assertThrows(ServiceUnavailableException.class, () -> blank.verify("token", null));

        SpringGoogleTokenVerifier placeholder = new SpringGoogleTokenVerifier("your-client-id.apps.googleusercontent.com", decoder);
        assertThrows(ServiceUnavailableException.class, () -> placeholder.verify("token", null));
    }
}
