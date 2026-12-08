package com.thirdprd.payment.provider.dto;

/**
 * Normalized PSP error classifications across Razorpay, Cashfree, UPI, and simulated adapters.
 */
public enum ProviderErrorCategory {
    NONE,
    RETRYABLE_TIMEOUT,
    RETRYABLE_NETWORK,
    RETRYABLE_RATE_LIMIT,
    PROVIDER_DOWN,
    CARD_DECLINED,
    AUTHENTICATION_FAILED,
    INVALID_REQUEST,
    CONFIGURATION_ERROR,
    UNKNOWN
}
