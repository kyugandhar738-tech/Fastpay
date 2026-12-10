package com.thirdprd.payment.merchant.auth;

public interface GoogleTokenVerifier {
    GoogleUserInfo verify(String idToken);

    default GoogleUserInfo verify(String idToken, String expectedNonce) {
        return verify(idToken);
    }
}
