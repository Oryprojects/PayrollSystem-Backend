package com.ofps.integration;

import java.time.LocalDate;

/**
 * One employee-day attendance entry returned by an {@link AttendanceProvider}.
 *
 * @param employeeId   employee code (e.g. "EMP001")
 * @param employeeName display name when the provider knows it (nullable)
 * @param date         attendance date
 * @param status       HRMS status code: P | A | HD | WO | H | LWP
 * @param checkIn      check-in time string when available (nullable)
 * @param checkOut     check-out time string when available (nullable)
 * @param hoursWorked  hours-worked string when available (nullable)
 * @param department   department reported by HRMS, for employee-master reconciliation (nullable)
 */
public record AttendanceDayRecord(
        String employeeId,
        String employeeName,
        LocalDate date,
        String status,
        String checkIn,
        String checkOut,
        String hoursWorked,
        String department) {
}
