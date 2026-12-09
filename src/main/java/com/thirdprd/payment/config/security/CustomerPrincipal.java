package com.thirdprd.payment.config.security;

import java.util.UUID;

/**
 * Authenticated customer identity principal, kept strictly separate from merchant UUID principals.
 */
public record CustomerPrincipal(UUID customerId, String email, String role) {
}
