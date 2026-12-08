package com.thirdprd.payment.config.tracing;

/**
 * Utility to sanitize secrets, credentials, and card PANs before emitting structured application logs.
 */
public final class LogMaskingUtil {

    private LogMaskingUtil() {
    }

    public static String maskSecret(String secret) {
        if (secret == null || secret.isBlank()) {
            return "****";
        }
        String trimmed = secret.trim();
        if (trimmed.length() <= 8) {
            return "****";
        }
        return trimmed.substring(0, 4) + "****" + trimmed.substring(trimmed.length() - 4);
    }

    public static String maskCardNumber(String pan) {
        if (pan == null) {
            return "****";
        }
        String digits = pan.replaceAll("\\D", "");
        if (digits.length() < 8) {
            return "****";
        }
        String prefix = digits.substring(0, 6);
        String suffix = digits.substring(digits.length() - 4);
        return prefix + "*".repeat(Math.max(0, digits.length() - 10)) + suffix;
    }

    public static String redactAuthorizationHeader(String authHeader) {
        if (authHeader == null || authHeader.isBlank()) {
            return "<none>";
        }
        int space = authHeader.indexOf(' ');
        if (space <= 0) {
            return maskSecret(authHeader);
        }
        String scheme = authHeader.substring(0, space);
        String token = authHeader.substring(space + 1).trim();
        return scheme + " " + maskSecret(token);
    }
}
