package com.ofps.integration;

/**
 * Health probe result for an {@link AttendanceProvider}.
 *
 * @param healthy  the provider can serve attendance right now
 * @param status   short status code: ACTIVE | UNCONFIGURED | UNAUTHORIZED | UNREACHABLE | ERROR | STUB
 * @param message  human-readable detail (e.g. "HRMS unreachable — use Excel fallback")
 */
public record ProviderHealth(boolean healthy, String status, String message) {

    public static ProviderHealth up(String status, String message) {
        return new ProviderHealth(true, status, message);
    }

    public static ProviderHealth down(String status, String message) {
        return new ProviderHealth(false, status, message);
    }
}
