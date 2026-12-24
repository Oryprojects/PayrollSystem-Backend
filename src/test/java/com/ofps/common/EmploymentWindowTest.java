package com.ofps.common;

import com.ofps.model.Employee;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Which days of a pay cycle an employee is on the payroll. The August 2026 cycle is 21-Jul to 20-Aug, 31 days:
 * Manisha Bathala joined on 01-Aug, so she is employed for 20 of them.
 */
class EmploymentWindowTest {

    private static final LocalDate START = LocalDate.of(2026, 7, 21);
    private static final LocalDate END = LocalDate.of(2026, 8, 20);

    private static Employee emp(LocalDate join, LocalDate lastWorkingDay) {
        Employee e = new Employee();
        e.setEmployeeId("EMP-T");
        e.setJoinDate(join);
        e.setLastWorkingDay(lastWorkingDay);
        return e;
    }

    @Test
    @DisplayName("the cycle is 31 days, both ends included")
    void cycleLength() {
        assertThat(EmploymentWindow.cycleDays(START, END)).isEqualTo(31);
    }

    @Test
    @DisplayName("joined before the cycle, or no dates at all: employed for the whole cycle, nothing to pro-rate")
    void wholeCycle() {
        assertThat(EmploymentWindow.employedDays(emp(LocalDate.of(2024, 3, 4), null), START, END)).isEqualTo(31);
        assertThat(EmploymentWindow.employedDays(emp(null, null), START, END)).isEqualTo(31);
        assertThat(EmploymentWindow.partialDays(emp(LocalDate.of(2024, 3, 4), null), START, END)).isNull();
        assertThat(EmploymentWindow.partialDays(emp(null, null), START, END)).isNull();
    }

    @Test
    @DisplayName("joined mid-cycle: employed from the join date to the cycle end, join date included (1 Aug -> 20 days)")
    void joinerIsEmployedFromTheJoinDate() {
        Employee manisha = emp(LocalDate.of(2026, 8, 1), null);
        assertThat(EmploymentWindow.firstDay(manisha, START)).isEqualTo(LocalDate.of(2026, 8, 1));
        assertThat(EmploymentWindow.lastDay(manisha, END)).isEqualTo(END);
        assertThat(EmploymentWindow.employedDays(manisha, START, END)).isEqualTo(20);
        assertThat(EmploymentWindow.partialDays(manisha, START, END)).isEqualTo(20);
    }

    @Test
    @DisplayName("joining on the first day is the whole cycle; joining on the last day is one day")
    void joinEdges() {
        assertThat(EmploymentWindow.partialDays(emp(START, null), START, END)).isNull();
        assertThat(EmploymentWindow.partialDays(emp(END, null), START, END)).isEqualTo(1);
    }

    @Test
    @DisplayName("joining after the cycle ended: not employed in it at all (0 days)")
    void joinedAfterTheCycle() {
        assertThat(EmploymentWindow.employedDays(emp(END.plusDays(1), null), START, END)).isZero();
        assertThat(EmploymentWindow.partialDays(emp(END.plusDays(1), null), START, END)).isZero();
    }

    @Test
    @DisplayName("left mid-cycle: paid through the last working day, which is included (10 Aug -> 21 days)")
    void leaverIsEmployedThroughTheLastWorkingDay() {
        Employee leaver = emp(LocalDate.of(2024, 1, 1), LocalDate.of(2026, 8, 10));
        assertThat(EmploymentWindow.lastDay(leaver, END)).isEqualTo(LocalDate.of(2026, 8, 10));
        assertThat(EmploymentWindow.employedDays(leaver, START, END)).isEqualTo(21);
        assertThat(EmploymentWindow.partialDays(leaver, START, END)).isEqualTo(21);
    }

    @Test
    @DisplayName("last working day on the cycle's last day is the whole cycle; before the cycle began is 0 days")
    void leaverEdges() {
        assertThat(EmploymentWindow.partialDays(emp(null, END), START, END)).isNull();
        assertThat(EmploymentWindow.partialDays(emp(null, END.plusDays(30)), START, END)).isNull();
        assertThat(EmploymentWindow.partialDays(emp(null, START.minusDays(1)), START, END)).isZero();
        assertThat(EmploymentWindow.partialDays(emp(null, START), START, END)).isEqualTo(1);
    }

    @Test
    @DisplayName("joined and left inside the same cycle: only the days between")
    void joinedAndLeftInTheSameCycle() {
        assertThat(EmploymentWindow.employedDays(
                emp(LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 10)), START, END)).isEqualTo(10);
    }

    @Test
    @DisplayName("an employee soft-deleted without a recorded last working day left on the day they were deleted")
    void softDeleteDateIsTheExitDateWhenNoLastWorkingDay() {
        Employee e = emp(LocalDate.of(2024, 1, 1), null);
        e.setIsDeleted(true);
        e.setDeletedAt(LocalDateTime.of(2026, 8, 5, 14, 30));
        assertThat(ActiveRoster.exitDate(e)).isEqualTo(LocalDate.of(2026, 8, 5));
        assertThat(EmploymentWindow.employedDays(e, START, END)).isEqualTo(16); // 21 Jul .. 5 Aug

        e.setLastWorkingDay(LocalDate.of(2026, 8, 12));   // an explicit last working day wins
        assertThat(ActiveRoster.exitDate(e)).isEqualTo(LocalDate.of(2026, 8, 12));
    }

    @Test
    @DisplayName("no cycle dates known: nothing to pro-rate")
    void noCycleDates() {
        assertThat(EmploymentWindow.partialDays(emp(LocalDate.of(2026, 8, 1), null), null, END)).isNull();
        assertThat(EmploymentWindow.partialDays(emp(LocalDate.of(2026, 8, 1), null), START, null)).isNull();
    }

    @Test
    @DisplayName("employedOn is inclusive at both ends and true when a date is missing")
    void employedOnIsInclusive() {
        Employee e = emp(LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 18));
        assertThat(EmploymentWindow.employedOn(e, LocalDate.of(2026, 7, 31))).isFalse();
        assertThat(EmploymentWindow.employedOn(e, LocalDate.of(2026, 8, 1))).isTrue();
        assertThat(EmploymentWindow.employedOn(e, LocalDate.of(2026, 8, 18))).isTrue();
        assertThat(EmploymentWindow.employedOn(e, LocalDate.of(2026, 8, 19))).isFalse();
        assertThat(EmploymentWindow.employedOn(e, null)).isTrue();
        assertThat(EmploymentWindow.employedOn(emp(null, null), LocalDate.of(1999, 1, 1))).isTrue();
    }
}
