package com.ofps.service;

import java.time.LocalDate;

/**
 * Published by {@link SalaryIncrementService#apply} once an approved increment has changed an employee's CTC. Payroll listens
 * ({@link CompensationPayrollSync}) so that a pay run still open for a cycle the increment covers is worked out on the new figure.
 *
 * @param effectiveFrom the first pay cycle (its start date) the new CTC applies to
 */
public record CompensationChangedEvent(String employeeId, Long requestId, LocalDate effectiveFrom, String actor) {
}
