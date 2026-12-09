package com.thirdprd.payment.customer.auth;

/**
 * Verified identity claims extracted strictly from a validated Google OIDC ID token.
 */
public record GoogleUserInfo(
        String sub,
        String email,
        boolean emailVerified,
        String name,
        String pictureUrl
) {
}
