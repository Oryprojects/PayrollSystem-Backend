package com.ofps.service;

import com.ofps.model.CompanyHoliday;
import com.ofps.repository.CompanyHolidayRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collections;
import java.util.List;

/**
 * Pay date = LAST WORKING DAY (Mon–Fri) of the pay month, stepping backwards
 * over weekends AND over company_holidays entries (REDESIGN.md §3.4).
 */
@Service
public class SalaryDayCalculator {

    @Autowired(required = false)
    private CompanyHolidayRepository holidayRepository;

    /**
     * Pay date for the given pay month, using company_holidays from the DB.
     */
    public LocalDate calculateSalaryDay(int payrollMonth, int payrollYear) {
        return calculateSalaryDay(payrollMonth, payrollYear, loadHolidays(payrollYear));
    }

    /**
     * Pay date with an explicit holiday list (pure; used by unit tests).
     * Steps back from the calendar end of the month over Sat/Sun and holidays.
     */
    public LocalDate calculateSalaryDay(int payrollMonth, int payrollYear, List<LocalDate> publicHolidays) {
        YearMonth yearMonth = YearMonth.of(payrollYear, payrollMonth);
        LocalDate d = yearMonth.atEndOfMonth();
        while (true) {
            DayOfWeek dow = d.getDayOfWeek();
            if (dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY
                    && (publicHolidays == null || !publicHolidays.contains(d))) {
                return d;
            }
            d = d.minusDays(1);
        }
    }

    private List<LocalDate> loadHolidays(int year) {
        if (holidayRepository == null) return Collections.emptyList();
        try {
            return holidayRepository.findByYearAndDeletedAtIsNullOrderByDateAsc(year).stream()
                    .map(CompanyHoliday::getDate)
                    .toList();
        } catch (Exception e) {
            return Collections.emptyList();
        }
    }
}
