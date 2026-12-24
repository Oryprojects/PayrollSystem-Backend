package com.ofps.dto;

import com.ofps.model.SalaryRevision;
import com.ofps.service.PayPeriodCalculator;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * What an employee sees of one entry in their own salary history. Deliberately not the {@link SalaryRevision} row: that carries
 * the reason a manager gave HR for a raise ("matching a competing offer", "keeps threatening to leave"), who proposed it and which
 * request it came from, none of which is the employee's to read. An increment is headed with what it is; a profile edit keeps the
 * reason HR typed when making it, as it always did.
 *
 * @param kind           {@code INCREMENT} (an approved raise) or {@code REVISION} (any other change HR/Admin made to the profile).
 *                       A row left from when HR could take a raise back is a revision too, and does not carry the reason HR gave
 *                       (it is not the employee's to read)
 * @param effectiveFrom  the first pay cycle (its start date) the new figure applies to; null for a profile edit
 * @param effectiveMonth that pay month as a label such as {@code NOV 2026}; null for a profile edit
 */
public record EmployeeSalaryRevisionView(
        Long id, String kind, String title,
        BigDecimal oldSalary, BigDecimal newSalary, BigDecimal oldAnnualCtc, BigDecimal newAnnualCtc,
        LocalDate effectiveFrom, String effectiveMonth, String changedBy, LocalDateTime changedAt) {

    public static final String KIND_INCREMENT = "INCREMENT";
    public static final String KIND_REVISION = "REVISION";

    public static EmployeeSalaryRevisionView of(SalaryRevision r) {
        boolean increment = SalaryRevision.SOURCE_INCREMENT.equals(r.getSource());
        boolean oldReversal = SalaryRevision.SOURCE_INCREMENT_REVERSAL.equals(r.getSource());
        String title = increment ? "Salary increment"
                : oldReversal || r.getReason() == null || r.getReason().isBlank() ? "Salary Revision" : r.getReason();
        return new EmployeeSalaryRevisionView(
                r.getId(), increment ? KIND_INCREMENT : KIND_REVISION, title,
                r.getOldSalary(), r.getNewSalary(), r.getOldAnnualCtc(), r.getNewAnnualCtc(),
                r.getEffectiveFrom(),
                r.getEffectiveFrom() == null ? null : PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom()),
                r.getChangedBy(), r.getChangedAt());
    }
}
