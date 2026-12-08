package com.thirdprd.payment.provider;

import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

/**
 * Prevents mock PSP adapters from simulating payments when a real provider mode is configured outside tests.
 */
public final class MockProviderGuard {

    private MockProviderGuard() {
    }

    public static boolean isMockEnabled(Environment environment, String paymentProvider) {
        if (environment != null && environment.acceptsProfiles(Profiles.of("test"))) {
            return true;
        }
        if (paymentProvider == null || paymentProvider.isBlank()) {
            return true;
        }
        String normalized = paymentProvider.trim().toLowerCase();
        return "mock".equals(normalized) || "simulated".equals(normalized);
    }
}
