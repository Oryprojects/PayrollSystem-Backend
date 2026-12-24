package com.ofps.integration;

import java.util.List;

/**
 * Result of an {@link AttendanceProvider#fetchAttendance} call.
 *
 * @param success  overall success — false means the provider could not deliver
 *                 (HRMS down/unconfigured); the caller must surface the Excel fallback
 * @param provider provider name ("STUB" | "HRMS_API")
 * @param records  fetched employee-day records (possibly partial when errors occurred)
 * @param errors   per-day / per-record error messages
 * @param message  human-readable summary
 */
public record AttendanceFetchResult(
        boolean success,
        String provider,
        List<AttendanceDayRecord> records,
        List<String> errors,
        String message) {

    public static AttendanceFetchResult ok(String provider, List<AttendanceDayRecord> records,
                                           List<String> errors, String message) {
        return new AttendanceFetchResult(true, provider, records, errors, message);
    }

    public static AttendanceFetchResult failure(String provider, String message) {
        return new AttendanceFetchResult(false, provider, List.of(), List.of(message), message);
    }
}
