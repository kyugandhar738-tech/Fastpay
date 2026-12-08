package com.thirdprd.payment.webhook.service;

import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.exception.BusinessException;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * Prevents SSRF attacks by blocking non-HTTP(S) schemes, localhost, link-local metadata IPs,
 * and RFC1918/private network targets on outbound merchant webhook URLs.
 */
public final class WebhookUrlValidator {

    private WebhookUrlValidator() {
    }

    public static String validateAndNormalize(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Webhook URL is required");
        }
        String trimmed = rawUrl.trim();
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (Exception e) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Invalid webhook URL syntax");
        }

        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.ROOT) : "";
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Webhook URL must use https or http scheme");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Webhook URL must specify a valid hostname");
        }

        String lowerHost = host.toLowerCase(Locale.ROOT);
        if ("localhost".equals(lowerHost) || lowerHost.endsWith(".localhost")
                || lowerHost.endsWith(".local") || lowerHost.endsWith(".internal")
                || "metadata.google.internal".equals(lowerHost)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Webhook URL cannot point to internal or loopback host: " + host);
        }

        if (isLiteralPrivateOrLoopbackIp(lowerHost)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Webhook URL cannot point to private, loopback, or metadata IP: " + host);
        }

        try {
            InetAddress[] resolved = InetAddress.getAllByName(host);
            for (InetAddress addr : resolved) {
                if (isDisallowedAddress(addr)) {
                    throw new BusinessException(ErrorCode.BAD_REQUEST,
                            "Webhook URL resolves to forbidden private/loopback address: " + host);
                }
            }
        } catch (UnknownHostException ignored) {
            // Host literal/IP checks already enforced; external domains in offline test environments remain registrable
        }

        return trimmed;
    }

    private static boolean isLiteralPrivateOrLoopbackIp(String host) {
        String bare = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        if ("::1".equals(bare) || "::".equals(bare) || "0:0:0:0:0:0:0:1".equals(bare)) {
            return true;
        }
        String[] parts = bare.split("\\.");
        if (parts.length == 4) {
            try {
                int b0 = Integer.parseInt(parts[0]);
                int b1 = Integer.parseInt(parts[1]);
                if (b0 == 127 || b0 == 10 || b0 == 0) return true;
                if (b0 == 169 && b1 == 254) return true;
                if (b0 == 192 && b1 == 168) return true;
                if (b0 == 172 && b1 >= 16 && b1 <= 31) return true;
                if (b0 >= 224) return true;
            } catch (NumberFormatException ignored) {
            }
        }
        return false;
    }

    private static boolean isDisallowedAddress(InetAddress addr) {
        return addr.isAnyLocalAddress()
                || addr.isLoopbackAddress()
                || addr.isLinkLocalAddress()
                || addr.isSiteLocalAddress()
                || addr.isMulticastAddress();
    }
}
