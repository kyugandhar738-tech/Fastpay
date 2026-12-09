package com.thirdprd.payment.customer.auth;

public interface GoogleTokenVerifier {
    GoogleUserInfo verify(String idToken);

    default GoogleUserInfo verify(String idToken, String expectedNonce) {
        return verify(idToken);
    }
}
