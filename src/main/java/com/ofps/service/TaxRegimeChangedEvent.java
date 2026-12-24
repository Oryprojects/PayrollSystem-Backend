package com.ofps.service;

import java.time.LocalDateTime;

/**
 * Published by {@link TaxRegimeService#switchRegime} once an employee's regime has changed. Payroll listens
 * ({@link TaxRegimePayrollSync}) so that a pay run still open for that employee is worked out on the regime in effect.
 */
public record TaxRegimeChangedEvent(String employeeId, String fromRegime, String toRegime,
                                    LocalDateTime changedAt, String actor) {
}
