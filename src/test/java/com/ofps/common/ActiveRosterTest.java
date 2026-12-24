package com.ofps.common;

import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * ActiveRoster is the single definition of "who this payroll cycle must account for" —
 * shared by the template generator, both Excel upload parsers, the HRMS sync, and the
 * wizard's headcount display. These tests pin the behaviours that used to differ
 * between those call sites (soft-deleted employees excluded even when their status
 * string still says "Active"; sorted by employee code) plus the 2026-09-04 fix: every
 * method is now cycle-scoped, requiring a real day of employment inside
 * [cycleStart, cycleEnd] rather than answering "who's active today" for every cycle.
 */
class ActiveRosterTest {

    private static final LocalDate CYCLE_START = LocalDate.of(2026, 7, 21);
    private static final LocalDate CYCLE_END   = LocalDate.of(2026, 8, 20);

    private Employee emp(String id, String status, Boolean deleted) {
        return emp(id, status, deleted, null, null);
    }

    private Employee emp(String id, String status, Boolean deleted, LocalDate joinDate, LocalDateTime deletedAt) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setStatus(status);
        e.setIsDeleted(deleted);
        e.setJoinDate(joinDate);
        e.setDeletedAt(deletedAt);
        return e;
    }

    @Test
    void excludesSoftDeletedEmployeeWithNoRecordedDeletionDate() {
        // isDeleted=true with deletedAt=null carries no date to reason about -- excluded
        // from every cycle, matching the previous (date-blind) behaviour.
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                emp("EMP-1", "Active", false),
                emp("EMP-2", "Active", true)   // soft-deleted, no deletedAt -> excluded
        ));

        List<Employee> actives = ActiveRoster.list(repo, CYCLE_START, CYCLE_END);

        assertThat(actives).extracting(Employee::getEmployeeId).containsExactly("EMP-1");
        assertThat(ActiveRoster.count(repo, CYCLE_START, CYCLE_END)).isEqualTo(1);
    }

    @Test
    void draftBoxEmployeeIsNeverOnTheRoster() {
        // BUG-005: removing an employee stamps lastWorkingDay with the day of the click, which used to read as
        // "left that day" and admit them to every cycle from their join date up to it -- so the Draft Box was
        // downloaded in the attendance template.
        Employee removed = emp("EMP-2", "Active", true, LocalDate.of(2022, 1, 1),
                LocalDateTime.of(2026, 8, 5, 10, 0));
        removed.setLastWorkingDay(LocalDate.of(2026, 8, 5));   // inside CYCLE_START..CYCLE_END
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(emp("EMP-1", "Active", false), removed));

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END))
                .extracting(Employee::getEmployeeId).containsExactly("EMP-1");
        // an older cycle they worked in, and a caller with no window at all
        assertThat(ActiveRoster.list(repo, LocalDate.of(2026, 6, 21), LocalDate.of(2026, 7, 20)))
                .extracting(Employee::getEmployeeId).containsExactly("EMP-1");
        assertThat(ActiveRoster.list(repo, null, null))
                .extracting(Employee::getEmployeeId).containsExactly("EMP-1");
        assertThat(ActiveRoster.byCode(repo, CYCLE_START, CYCLE_END)).containsOnlyKeys("EMP-1");
        assertThat(ActiveRoster.count(repo, CYCLE_START, CYCLE_END)).isEqualTo(1);
        assertThat(ActiveRoster.employedDuringCycle(removed, CYCLE_START, CYCLE_END)).isFalse();
    }

    @Test
    void restoringAnEmployeeBringsThemBackOntoTheRoster() {
        // restoreEmployee clears isDeleted, deletedAt and lastWorkingDay.
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                emp("EMP-2", "Active", false, LocalDate.of(2022, 1, 1), null)));

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END))
                .extracting(Employee::getEmployeeId).containsExactly("EMP-2");
    }

    @Test
    void isInDraftBoxReadsOnlyTheIsDeletedFlag() {
        assertThat(ActiveRoster.isInDraftBox(emp("E", "Active", true))).isTrue();
        assertThat(ActiveRoster.isInDraftBox(emp("E", "Active", false))).isFalse();
        assertThat(ActiveRoster.isInDraftBox(emp("E", "Active", null))).isFalse();
    }

    @Test
    void excludesEmployeeWhoJoinsAfterTheCycleEnds() {
        // EMP-2026-002-style case: exists in the DB, status is fine, but their join
        // date is after this cycle's last day -- they were never employed during it.
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                emp("EMP-1", "Active", false, LocalDate.of(2022, 1, 1), null),
                emp("EMP-2", "Probation", false, LocalDate.of(2026, 9, 2), null)
        ));

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END))
                .extracting(Employee::getEmployeeId).containsExactly("EMP-1");
    }

    @Test
    void includesEmployeeWhoJoinsMidCycle() {
        // EMP-2026-001-style case: joins partway through this cycle -- still counts,
        // the day-level split is handled by the sync/import layer, not here.
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                emp("EMP-1", "Active", false, LocalDate.of(2026, 8, 1), null)
        ));

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END))
                .extracting(Employee::getEmployeeId).containsExactly("EMP-1");
    }

    @Test
    void excludesEmployeeTerminatedBeforeTheCycleStarts() {
        // EMP-2024-005-style case: deletedAt is well before this cycle opens -- fully
        // excluded, not just "still counted because status never changed".
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                emp("EMP-1", "Active", false, LocalDate.of(2022, 1, 1),
                        LocalDateTime.of(2026, 7, 14, 3, 58))
        ));

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END)).isEmpty();
    }

    @Test
    void includesEmployeeTerminatedPartwayThroughTheCycle() {
        // Same employee, but checked against the PRIOR cycle their termination date
        // actually falls inside -- they worked part of it, so they must still appear.
        LocalDate priorCycleStart = LocalDate.of(2026, 6, 21);
        LocalDate priorCycleEnd   = LocalDate.of(2026, 7, 20);
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                emp("EMP-1", "Active", false, LocalDate.of(2022, 1, 1),
                        LocalDateTime.of(2026, 7, 14, 3, 58))
        ));

        assertThat(ActiveRoster.list(repo, priorCycleStart, priorCycleEnd))
                .extracting(Employee::getEmployeeId).containsExactly("EMP-1");
    }

    // ── someone marked Terminated is still owed the days they worked (2026-12-15) ───────────────────────────

    private Employee leaver(String id, String status, LocalDate lastWorkingDay) {
        Employee e = emp(id, status, false, LocalDate.of(2022, 1, 1), null);
        e.setLastWorkingDay(lastWorkingDay);
        return e;
    }

    @Test
    void aTerminatedPersonIsOnTheRosterForTheCycleHoldingTheirLastWorkingDay() {
        // Terminated mid-cycle on the edit screen: status Terminated + a last working day, nothing soft-deleted. The
        // status gate used to drop them here, so the attendance template, the upload and the run never had a row for
        // the days they worked and no payslip was ever made.
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                emp("EMP-1", "Active", false),
                leaver("EMP-2", "Terminated", LocalDate.of(2026, 8, 5))));

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END))
                .extracting(Employee::getEmployeeId).containsExactly("EMP-1", "EMP-2");
        assertThat(ActiveRoster.count(repo, CYCLE_START, CYCLE_END)).isEqualTo(2);
        assertThat(ActiveRoster.byCode(repo, CYCLE_START, CYCLE_END)).containsOnlyKeys("EMP-1", "EMP-2");
    }

    @Test
    void aLeaverIsOnTheRosterOnTheirLastDayAndNotInTheNextCycle() {
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(leaver("EMP-2", "Terminated", CYCLE_START)));

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END)).hasSize(1);   // left on the first day of the cycle: that day is paid
        assertThat(ActiveRoster.list(repo, CYCLE_END.plusDays(1), CYCLE_END.plusMonths(1))).isEmpty();
    }

    @Test
    void absconderAndDeceasedWithALastWorkingDayAreOwedTheirDaysToo() {
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                leaver("EMP-2", "Absconded", LocalDate.of(2026, 8, 5)),
                leaver("EMP-3", "Deceased", LocalDate.of(2026, 8, 6)),
                leaver("EMP-4", "terminated ", LocalDate.of(2026, 8, 7))));   // case and spaces as isExited reads them

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END))
                .extracting(Employee::getEmployeeId).containsExactly("EMP-2", "EMP-3", "EMP-4");
    }

    @Test
    void aLeaverWithNoLastWorkingDayIsOnNoCycle() {
        // An old row marked Terminated before a last working day was required: nothing says which cycles they worked,
        // and "no date" must never read as "employed for ever".
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(leaver("EMP-2", "Terminated", null)));

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END)).isEmpty();
    }

    @Test
    void aLeaverWhoLeftBeforeTheCycleStartedIsNotOnIt() {
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(leaver("EMP-2", "Terminated", CYCLE_START.minusDays(1))));

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END)).isEmpty();
    }

    @Test
    void aLeaverInTheDraftBoxIsStillNeverOnTheRoster() {
        Employee removed = leaver("EMP-2", "Terminated", LocalDate.of(2026, 8, 5));
        removed.setIsDeleted(true);
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(removed));

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END)).isEmpty();
    }

    @Test
    void aMonthScreenListsALeaverForTheMonthTheyLeftIn() {
        Employee gone = leaver("EMP-2", "Terminated", LocalDate.of(2026, 8, 5));
        List<Employee> everyone = List.of(emp("EMP-1", "Active", false), gone);

        assertThat(ActiveRoster.forMonth(everyone, java.util.Set.of(), false, CYCLE_START, CYCLE_END))
                .extracting(Employee::getEmployeeId).containsExactly("EMP-1", "EMP-2");
    }

    @Test
    void trustsDeletedAtEvenWhenIsDeletedFlagIsStale() {
        // The exact inconsistency this fix was written for: isDeleted still false, but
        // deletedAt is populated. The date must still exclude them from a later cycle.
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                emp("EMP-1", "Active", false, LocalDate.of(2022, 1, 1),
                        LocalDateTime.of(2026, 7, 14, 3, 58))
        ));

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END)).isEmpty();
    }

    @Test
    void sortsByEmployeeCode() {
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                emp("EMP-3", "Probation", null),
                emp("EMP-1", "Active", null),
                emp("EMP-2", "On Leave", false)
        ));

        assertThat(ActiveRoster.list(repo, CYCLE_START, CYCLE_END)).extracting(Employee::getEmployeeId)
                .containsExactly("EMP-1", "EMP-2", "EMP-3");
    }

    @Test
    void byCodeKeysOnEmployeeId() {
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(emp("EMP-1", "Active", null)));

        assertThat(ActiveRoster.byCode(repo, CYCLE_START, CYCLE_END)).containsOnlyKeys("EMP-1");
    }

    @Test
    void nullCycleBoundsAdmitEveryone() {
        // Defensive fallback for a caller that genuinely has no cycle to check against
        // -- behaves like the old status-only filter rather than excluding everyone.
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findAll()).thenReturn(List.of(
                emp("EMP-1", "Active", false, LocalDate.of(2099, 1, 1), null)
        ));

        assertThat(ActiveRoster.list(repo, null, null))
                .extracting(Employee::getEmployeeId).containsExactly("EMP-1");
    }
}
