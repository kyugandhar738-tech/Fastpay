package com.thirdprd.payment.provider.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

import java.util.Set;

/**
 * Configuration properties and startup fail-safe validation for Cashfree PG v2023-08-01.
 */
@Configuration
public class CashfreeConfig {

    private static final Logger log = LoggerFactory.getLogger(CashfreeConfig.class);

    private static final Set<String> PLACEHOLDER_VALUES = Set.of(
            "cf_test_mockappid", "cf_mock_secret", "placeholder", "xxxxxxxxxxxxxxxx", "default_webhook_secret_key"
    );

    @Value("${payment.provider:mock}")
    private String paymentProvider = "mock";

    @Value("${cashfree.app_id:}")
    private String appId = "";

    @Value("${cashfree.secret_key:}")
    private String secretKey = "";

    @Value("${cashfree.webhook_secret:}")
    private String webhookSecret = "";

    @Value("${cashfree.api_version:2023-08-01}")
    private String apiVersion = "2023-08-01";

    @Value("${cashfree.base_url:https://sandbox.cashfree.com/pg}")
    private String baseUrl = "https://sandbox.cashfree.com/pg";

    @PostConstruct
    public void validateConfiguration() {
        String mode = paymentProvider != null ? paymentProvider.trim().toLowerCase() : "mock";
        if ("cashfree-sandbox".equals(mode) || "cashfree-live".equals(mode)) {
            if (!isConfigured()) {
                String msg = String.format(
                        "FAIL-SAFE STARTUP BLOCKER: Payment provider is set to '%s', but valid Cashfree credentials are missing.",
                        paymentProvider
                );
                log.error(msg);
                throw new IllegalStateException(msg);
            }
            log.info("Cashfree provider configuration validated for mode '{}' (baseUrl={})", paymentProvider, resolveBaseUrl());
        }
    }

    public boolean isConfigured() {
        return !isBlankOrPlaceholder(appId) && !isBlankOrPlaceholder(secretKey);
    }

    public String resolveBaseUrl() {
        if ("cashfree-live".equalsIgnoreCase(paymentProvider)
                && (baseUrl == null || baseUrl.contains("sandbox.cashfree.com"))) {
            return "https://api.cashfree.com/pg";
        }
        return (baseUrl != null && !baseUrl.isBlank()) ? baseUrl.trim() : "https://sandbox.cashfree.com/pg";
    }

    private boolean isBlankOrPlaceholder(String value) {
        return value == null || value.isBlank() || PLACEHOLDER_VALUES.contains(value.trim().toLowerCase());
    }

    public String getPaymentProvider() {
        return paymentProvider;
    }

    public void setPaymentProvider(String paymentProvider) {
        this.paymentProvider = paymentProvider;
    }

    public String getAppId() {
        return appId;
    }

    public void setAppId(String appId) {
        this.appId = appId;
    }

    public String getSecretKey() {
        return secretKey;
    }

    public void setSecretKey(String secretKey) {
        this.secretKey = secretKey;
    }

    public String getWebhookSecret() {
        return webhookSecret;
    }

    public void setWebhookSecret(String webhookSecret) {
        this.webhookSecret = webhookSecret;
    }

    public String getApiVersion() {
        return apiVersion;
    }

    public void setApiVersion(String apiVersion) {
        this.apiVersion = apiVersion;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }
}
