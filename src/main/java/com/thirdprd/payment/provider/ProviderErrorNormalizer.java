package com.thirdprd.payment.provider;

import com.thirdprd.payment.provider.dto.ProviderErrorCategory;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.Locale;

/**
 * Normalizes heterogeneous PSP HTTP status codes, SDK exceptions, and gateway error codes
 * into deterministic FastPay {@link ProviderErrorCategory} values.
 */
public final class ProviderErrorNormalizer {

    private ProviderErrorNormalizer() {
    }

    public static ProviderErrorCategory normalize(boolean success, String errorCode, String errorDescription, Integer httpStatus) {
        if (success && (errorCode == null || errorCode.isBlank())) {
            return ProviderErrorCategory.NONE;
        }
        if (httpStatus != null) {
            if (httpStatus == 401 || httpStatus == 403) {
                return ProviderErrorCategory.AUTHENTICATION_FAILED;
            }
            if (httpStatus == 429) {
                return ProviderErrorCategory.RETRYABLE_RATE_LIMIT;
            }
            if (httpStatus == 408 || httpStatus == 504) {
                return ProviderErrorCategory.RETRYABLE_TIMEOUT;
            }
            if (httpStatus >= 500) {
                return ProviderErrorCategory.PROVIDER_DOWN;
            }
            if (httpStatus == 400 || httpStatus == 404 || httpStatus == 422) {
                return ProviderErrorCategory.INVALID_REQUEST;
            }
        }

        String combined = ((errorCode != null ? errorCode : "") + " " + (errorDescription != null ? errorDescription : ""))
                .toLowerCase(Locale.ROOT);

        if (combined.contains("uninitialized") || combined.contains("not_configured") || combined.contains("disabled")) {
            return ProviderErrorCategory.CONFIGURATION_ERROR;
        }
        if (combined.contains("timeout") || combined.contains("timed out")) {
            return ProviderErrorCategory.RETRYABLE_TIMEOUT;
        }
        if (combined.contains("rate_limit") || combined.contains("too many requests") || combined.contains("429")) {
            return ProviderErrorCategory.RETRYABLE_RATE_LIMIT;
        }
        if (combined.contains("connect") || combined.contains("network") || combined.contains("unreachable")) {
            return ProviderErrorCategory.RETRYABLE_NETWORK;
        }
        if (combined.contains("decline") || combined.contains("insufficient") || combined.contains("bad_card") || combined.contains("expired_card")) {
            return ProviderErrorCategory.CARD_DECLINED;
        }
        if (combined.contains("auth") || combined.contains("unauthorized") || combined.contains("invalid_api_key")) {
            return ProviderErrorCategory.AUTHENTICATION_FAILED;
        }
        if (combined.contains("invalid") || combined.contains("bad_request") || combined.contains("missing")) {
            return ProviderErrorCategory.INVALID_REQUEST;
        }
        if (combined.contains("down") || combined.contains("5xx") || combined.contains("unavailable")) {
            return ProviderErrorCategory.PROVIDER_DOWN;
        }
        return ProviderErrorCategory.UNKNOWN;
    }

    public static ProviderErrorCategory normalizeException(Throwable throwable) {
        Throwable cursor = throwable;
        while (cursor != null) {
            if (cursor instanceof SocketTimeoutException) {
                return ProviderErrorCategory.RETRYABLE_TIMEOUT;
            }
            if (cursor instanceof ConnectException) {
                return ProviderErrorCategory.RETRYABLE_NETWORK;
            }
            cursor = cursor.getCause();
        }
        return normalize(false, null, throwable != null ? throwable.getMessage() : null, null);
    }

    public static boolean isRetryable(ProviderErrorCategory category) {
        return category == ProviderErrorCategory.RETRYABLE_TIMEOUT
                || category == ProviderErrorCategory.RETRYABLE_NETWORK
                || category == ProviderErrorCategory.RETRYABLE_RATE_LIMIT;
    }
}
