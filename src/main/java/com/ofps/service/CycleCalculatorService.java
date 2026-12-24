package com.ofps.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
public class CycleCalculatorService {

    // Single source of the cycle window (fixed 21→20) and the working-day /
    // holiday rules. Delegating here keeps cycle-day counts consistent with the
    // attendance window used everywhere else.
    @Autowired
    private PayPeriodCalculator payPeriodCalculator;

    /**
     * Total calendar days in the attendance cycle
     * (21st of M-1 → 20th of M, inclusive — fixed business rule).
     */
    public int calculateCycleDays(int payrollMonth, int payrollYear) {
        LocalDate start = payPeriodCalculator.getPayPeriodStart(payrollMonth, payrollYear);
        LocalDate end   = payPeriodCalculator.getPayPeriodEnd(payrollMonth, payrollYear);
        return (int) ChronoUnit.DAYS.between(start, end) + 1;
    }

    /**
     * Working days in the attendance cycle: Mon–Fri excluding company holidays.
     * Holidays now come from PayPeriodCalculator (DB-backed); the {@code publicHolidays}
     * argument is retained for API compatibility but is no longer required.
     */
    public int calculateWorkingDays(int payrollMonth, int payrollYear, List<LocalDate> publicHolidays) {
        LocalDate start = payPeriodCalculator.getPayPeriodStart(payrollMonth, payrollYear);
        LocalDate end   = payPeriodCalculator.getPayPeriodEnd(payrollMonth, payrollYear);
        int count = 0;
        LocalDate d = start;
        while (!d.isAfter(end)) {
            if (payPeriodCalculator.isWorkingDay(d)) count++;
            d = d.plusDays(1);
        }
        return count;
    }
}
