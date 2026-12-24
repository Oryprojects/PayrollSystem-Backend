package com.ofps.integration;

import java.time.LocalDate;
import java.util.List;

/**
 * HRMS attendance source abstraction (REDESIGN.md §4).
 *
 * <p>Implementations:
 * <ul>
 *   <li>{@link HrmsApiAttendanceProvider} — real HRMS REST API
 *       (WebClient + X-API-Key, config from the {@code hrms_config} table)</li>
 *   <li>{@link StubAttendanceProvider} — deterministic mock used while the
 *       real HRMS API is in development</li>
 * </ul>
 *
 * <p>Selection is config-only via the {@code hrms.provider} property
 * ({@code stub} | {@code api}, default {@code stub}) — swapping to the real
 * API requires zero structural change. Excel upload remains the manual
 * fallback, orchestrated by {@code AttendanceSyncService}.
 *
 * <p>Day status contract (CLAUDE.md §8): {@code P, A, HD, WO, H, LWP}.
 */
public interface AttendanceProvider {

    /**
     * Fetch attendance for the given period.
     *
     * @param from        inclusive start date
     * @param to          inclusive end date
     * @param employeeIds employee ids to fetch; null/empty = all employees
     */
    AttendanceFetchResult fetchAttendance(LocalDate from, LocalDate to, List<String> employeeIds);

    /** Lightweight health probe for the provider. */
    ProviderHealth testConnection();
}
