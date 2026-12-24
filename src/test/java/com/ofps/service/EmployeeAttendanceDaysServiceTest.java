package com.ofps.service;

import com.ofps.dto.EmployeeAttendanceDaysDTO;
import com.ofps.model.CompanyHoliday;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayrollAttendanceDay;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.CompanyHolidayRepository;
import com.ofps.repository.PayrollAttendanceDayRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * BUG-008 (EMP-HOL-003): the employee can see which days were LOP - and that weekends and holidays were not.
 *
 * <p>June 2026 pay month = 21 May - 20 Jun (31 days; 21 May is a Thursday; 27 May is the company holiday "Bakrid").
 */
class EmployeeAttendanceDaysServiceTest {

    private static final LocalDate START = LocalDate.of(2026, 5, 21);
    private static final LocalDate END = LocalDate.of(2026, 6, 20);
    private static final LocalDate HOLIDAY = LocalDate.of(2026, 5, 27);   // Wednesday

    private EmployeeAttendanceDaysService svc;
    private PayrollAttendanceRecordRepository parRepo;
    private PayrollRunRepository runRepo;
    private PayrollAttendanceDayRepository dayRepo;
    private com.ofps.repository.PayslipRepository payslipRepo;
    private com.ofps.repository.PayrollRecordRepository payrollRecordRepo;
    private Employee emp;

    @BeforeEach
    void setUp() {
        parRepo = mock(PayrollAttendanceRecordRepository.class);
        runRepo = mock(PayrollRunRepository.class);
        dayRepo = mock(PayrollAttendanceDayRepository.class);
        payslipRepo = mock(com.ofps.repository.PayslipRepository.class);
        payrollRecordRepo = mock(com.ofps.repository.PayrollRecordRepository.class);
        when(payslipRepo.findByEmployeeIdAndStatusIn(anyString(), any())).thenReturn(List.of());
        when(payrollRecordRepo.findByEmployeeId(anyString())).thenReturn(List.of());

        CompanyHolidayRepository holidays = mock(CompanyHolidayRepository.class);
        CompanyHoliday bakrid = new CompanyHoliday();
        bakrid.setDate(HOLIDAY);
        bakrid.setName("Bakrid");
        bakrid.setYear(2026);
        when(holidays.findByYearAndDeletedAtIsNullOrderByDateAsc(2026)).thenReturn(List.of(bakrid));
        PayPeriodCalculator calendar = new PayPeriodCalculator();
        ReflectionTestUtils.setField(calendar, "holidayRepo", holidays);

        svc = new EmployeeAttendanceDaysService();
        ReflectionTestUtils.setField(svc, "attendanceRepo", parRepo);
        ReflectionTestUtils.setField(svc, "runRepo", runRepo);
        ReflectionTestUtils.setField(svc, "dayRepo", dayRepo);
        ReflectionTestUtils.setField(svc, "payPeriodCalculator", calendar);
        ReflectionTestUtils.setField(svc, "payslipRepository", payslipRepo);
        ReflectionTestUtils.setField(svc, "payrollRecordRepository", payrollRecordRepo);

        emp = new Employee();
        emp.setEmployeeId("EMP-1");
        emp.setName("Asha");
    }

    // ── builders ─────────────────────────────────────────────────────────────────────────────────────────────

    private PayrollRun run(UUID id, String month, int year, PayrollRunStatus status) {
        PayrollRun r = new PayrollRun();
        r.setId(id);
        r.setMonth(month);
        r.setYear(year);
        r.setStatus(status);
        r.setCycleStart(START);
        r.setCycleEnd(END);
        return r;
    }

    private PayrollAttendanceRecord par(UUID runId, double present, double paidLeave, double lop) {
        PayrollAttendanceRecord p = new PayrollAttendanceRecord();
        p.setRunId(runId);
        p.setEmployeeId("EMP-1");
        p.setPresentDays(present);
        p.setAbsentDays(paidLeave);
        p.setLopDays(lop);
        p.setSyncSource("EXCEL_UPLOAD");
        return p;
    }

    /** A full cycle: weekdays P, weekends WO, the holiday PH - with the given dates swapped to another code. */
    private List<PayrollAttendanceDay> cycle(UUID runId, java.util.Map<LocalDate, String> overrides) {
        List<PayrollAttendanceDay> out = new ArrayList<>();
        for (LocalDate d = START; !d.isAfter(END); d = d.plusDays(1)) {
            String code = d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY ? "WO"
                    : d.equals(HOLIDAY) ? "PH" : "P";
            if (overrides.containsKey(d)) code = overrides.get(d);
            out.add(new PayrollAttendanceDay(runId, "EMP-1", d, code));
        }
        return out;
    }

    private EmployeeAttendanceDaysDTO.Day day(EmployeeAttendanceDaysDTO dto, LocalDate date) {
        return dto.getDays().stream().filter(d -> d.getDate().equals(date)).findFirst().orElseThrow();
    }

    private UUID lockedMonth(java.util.Map<LocalDate, String> overrides, double present, double paidLeave, double lop) {
        UUID id = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, present, paidLeave, lop)));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, PayrollRunStatus.ATTENDANCE_LOCKED)));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1")).thenReturn(cycle(id, overrides));
        return id;
    }

    // ── the day view ─────────────────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("a locked month lists every day of the 21st-20th cycle with its code, weekday, and why it was not a working day")
    void lockedMonth_listsEveryDay() {
        // 22 weekdays - 1 holiday = 21 working days: 1 LOP, 1 half day (other half LOP), 19 P  -> present 19.5, LOP 1.5
        lockedMonth(java.util.Map.of(LocalDate.of(2026, 5, 26), "LOP", LocalDate.of(2026, 5, 28), "HL"), 19.5, 0, 1.5);

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(dto.isAvailable()).isTrue();
        assertThat(dto.getMonth()).isEqualTo("June");
        assertThat(dto.getYear()).isEqualTo(2026);
        assertThat(dto.getCycleStart()).isEqualTo(START);
        assertThat(dto.getCycleEnd()).isEqualTo(END);
        assertThat(dto.getSource()).isEqualTo("EXCEL_UPLOAD");
        assertThat(dto.getDays()).hasSize(31);
        assertThat(dto.getDays().get(0).getDate()).isEqualTo(START);
        assertThat(dto.getDays().get(30).getDate()).isEqualTo(END);

        EmployeeAttendanceDaysDTO.Day thursday = day(dto, START);
        assertThat(thursday.getDayOfWeek()).isEqualTo(4);
        assertThat(thursday.getCode()).isEqualTo("P");
        assertThat(thursday.isWorking()).isTrue();
        assertThat(thursday.isWeekend()).isFalse();
        assertThat(thursday.getHoliday()).isNull();
        assertThat(thursday.getLop()).isZero();

        EmployeeAttendanceDaysDTO.Day saturday = day(dto, LocalDate.of(2026, 5, 23));
        assertThat(saturday.isWeekend()).isTrue();
        assertThat(saturday.isWorking()).isFalse();
        assertThat(saturday.getCode()).isEqualTo("WO");

        EmployeeAttendanceDaysDTO.Day holiday = day(dto, HOLIDAY);
        assertThat(holiday.getHoliday()).isEqualTo("Bakrid");
        assertThat(holiday.isWorking()).isFalse();
        assertThat(holiday.getCode()).isEqualTo("PH");

        EmployeeAttendanceDaysDTO.Day lop = day(dto, LocalDate.of(2026, 5, 26));
        assertThat(lop.getCode()).isEqualTo("LOP");
        assertThat(lop.getLabel()).isEqualTo("Loss of pay");
        assertThat(lop.getLop()).isEqualTo(1.0);
        assertThat(lop.isWorking()).isTrue();

        assertThat(day(dto, LocalDate.of(2026, 5, 28)).getLop()).isEqualTo(0.5);   // half day: half a day of LOP

        assertThat(dto.getFromDays().getPresent()).isEqualTo(19.5);
        assertThat(dto.getFromDays().getLop()).isEqualTo(1.5);
        assertThat(dto.getRecorded().getLop()).isEqualTo(1.5);
        assertThat(dto.isMatchesTotals()).isTrue();
        assertThat(dto.isAdjustedByHr()).isFalse();
        assertThat(dto.isLopOnNonWorkingDay()).isFalse();           // LOP only on working days
    }

    @Test
    @DisplayName("LOP on a Saturday is flagged: the employee can see a weekend was marked as loss of pay")
    void lopOnASaturday_isFlagged() {
        lockedMonth(java.util.Map.of(LocalDate.of(2026, 5, 23), "LOP"), 21.0, 0, 1.0);

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(dto.isLopOnNonWorkingDay()).isTrue();
        EmployeeAttendanceDaysDTO.Day saturday = day(dto, LocalDate.of(2026, 5, 23));
        assertThat(saturday.getLop()).isEqualTo(1.0);
        assertThat(saturday.isWeekend()).isTrue();
        assertThat(saturday.isWorking()).isFalse();
    }

    @Test
    @DisplayName("LOP on a company holiday is flagged too, and the holiday keeps its name")
    void lopOnAHoliday_isFlagged() {
        lockedMonth(java.util.Map.of(HOLIDAY, "LOP"), 21.0, 0, 1.0);

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(dto.isLopOnNonWorkingDay()).isTrue();
        assertThat(day(dto, HOLIDAY).getHoliday()).isEqualTo("Bakrid");
    }

    @Test
    @DisplayName("a half-day LOP on a weekend is flagged as well (half a day of LOP is still LOP)")
    void halfDayLopOnAWeekend_isFlagged() {
        lockedMonth(java.util.Map.of(LocalDate.of(2026, 5, 24), "HL"), 21.5, 0, 0.5);

        assertThat(svc.view(emp, 6, 2026).isLopOnNonWorkingDay()).isTrue();
    }

    @Test
    @DisplayName("paid leave and a paid half day on a weekend are not LOP, so nothing is flagged")
    void paidLeaveOnAWeekend_isNotFlagged() {
        lockedMonth(java.util.Map.of(LocalDate.of(2026, 5, 24), "A", LocalDate.of(2026, 5, 30), "HP"), 21.5, 1.5, 0);

        assertThat(svc.view(emp, 6, 2026).isLopOnNonWorkingDay()).isFalse();
    }

    @Test
    @DisplayName("when HR changed the monthly totals after loading, the view says so and does not claim the days add up")
    void totalsChangedByHr_areFlagged() {
        UUID id = UUID.randomUUID();
        PayrollAttendanceRecord edited = par(id, 20.0, 0, 1.0);      // days say LOP 1.5 / present 19.5
        edited.setEdited(true);
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(edited));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, PayrollRunStatus.APPROVED)));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1")).thenReturn(
                cycle(id, java.util.Map.of(LocalDate.of(2026, 5, 26), "LOP", LocalDate.of(2026, 5, 28), "HL")));

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(dto.isAvailable()).isTrue();
        assertThat(dto.isAdjustedByHr()).isTrue();
        assertThat(dto.isMatchesTotals()).isFalse();
        assertThat(dto.getFromDays().getLop()).isEqualTo(1.5);
        assertThat(dto.getRecorded().getLop()).isEqualTo(1.0);       // the recorded totals are what pay is based on
    }

    // ── visibility ───────────────────────────────────────────────────────────────────────────────────────────

    @ParameterizedTest
    @EnumSource(PayrollRunStatus.class)
    @DisplayName("only a month HR has locked is shown; before that it is 'under review' and no day is exposed")
    void visibilityFollowsTheLock(PayrollRunStatus status) {
        UUID id = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, 21, 0, 0)));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, status)));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1")).thenReturn(cycle(id, java.util.Map.of()));

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        if (status.ordinal() < PayrollRunStatus.ATTENDANCE_LOCKED.ordinal()) {
            assertThat(dto.isAvailable()).isFalse();
            assertThat(dto.getReason()).isEqualTo(EmployeeAttendanceDaysDTO.UNDER_REVIEW);
            assertThat(dto.getDays()).isNull();
            verifyNoInteractions(dayRepo);
        } else {
            assertThat(dto.isAvailable()).isTrue();
        }
    }

    @Test
    @DisplayName("no attendance record for the month: not recorded")
    void noRecordForTheMonth_isNotRecorded() {
        UUID id = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, 21, 0, 0)));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "May", 2026, PayrollRunStatus.PAID)));

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(dto.isAvailable()).isFalse();
        assertThat(dto.getReason()).isEqualTo(EmployeeAttendanceDaysDTO.NOT_RECORDED);
        assertThat(dto.getMonth()).isEqualTo("June");
    }

    @Test
    @DisplayName("a month recorded as totals only with leave/LOP shows the calendar's known days only: working days blank, nothing invented")
    void recordWithoutDays_isPartialCalendar() {
        UUID id = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, 20, 0, 2)));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, PayrollRunStatus.PAID)));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1")).thenReturn(List.of());

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertPartial(dto);
        assertThat(dto.getRecorded().getLop()).isEqualTo(2.0);
    }

    @Test
    @DisplayName("a totals-only month stored as calendar days paid shows the same present days as the cards: working days less LOP and paid leave")
    void partialMonth_takesLopOffThePresentDaysToo() {
        UUID id = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, 31, 1, 2)));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, PayrollRunStatus.PAID)));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1")).thenReturn(List.of());

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(dto.getRecorded().getPresent()).isEqualTo(workingDaysOfCycle() - 3);
    }

    @Test
    @DisplayName("the same for a month known only from its payslip: LOP comes off the capped present days")
    void partialPayslipMonth_takesLopOffThePresentDays() {
        when(payslipRepo.findByEmployeeIdAndStatusIn(eq("EMP-1"), any())).thenReturn(List.of(payslip("June", 2026, 31, 1)));

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(dto.getRecorded().getPresent()).isEqualTo(workingDaysOfCycle() - 1);
    }

    /** Totals shown, weekends/holidays coded, every working day left without a code (never guessed), flagged partial. */
    private static void assertPartial(EmployeeAttendanceDaysDTO dto) {
        assertThat(dto.isAvailable()).isTrue();
        assertThat(dto.isPartial()).isTrue();
        assertThat(dto.isDerived()).isFalse();
        assertThat(dto.getNote()).isNotBlank();
        assertThat(dto.getDays()).isNotEmpty();
        assertThat(dto.getDays()).filteredOn(d -> d.isEmployed() && d.isWorking()).extracting(EmployeeAttendanceDaysDTO.Day::getCode).containsOnlyNulls();
        assertThat(dto.getDays()).filteredOn(d -> d.isEmployed() && d.isWeekend()).extracting(EmployeeAttendanceDaysDTO.Day::getCode).containsOnly("WO");
    }

    @Test
    @DisplayName("a newer DRAFT run for the same month does not hide the locked run's days")
    void furthestRunWins_overANewerDraft() {
        UUID locked = UUID.randomUUID();
        UUID draft = UUID.randomUUID();
        PayrollAttendanceRecord lockedPar = par(locked, 19.5, 0, 1.5);
        lockedPar.setSyncedAt(LocalDateTime.of(2026, 6, 21, 9, 0));
        PayrollAttendanceRecord draftPar = par(draft, 21, 0, 0);
        draftPar.setSyncedAt(LocalDateTime.of(2026, 6, 25, 9, 0));        // synced later, but only a draft
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(draftPar, lockedPar));
        when(runRepo.findAllById(any())).thenReturn(List.of(
                run(draft, "June", 2026, PayrollRunStatus.DRAFT), run(locked, "June", 2026, PayrollRunStatus.PAID)));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(locked, "EMP-1")).thenReturn(
                cycle(locked, java.util.Map.of(LocalDate.of(2026, 5, 26), "LOP", LocalDate.of(2026, 5, 28), "HL")));

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(dto.isAvailable()).isTrue();
        assertThat(dto.getRecorded().getLop()).isEqualTo(1.5);
        verify(dayRepo).findByRunIdAndEmployeeIdOrderByDayAsc(locked, "EMP-1");
    }

    @Test
    @DisplayName("of two locked runs for a month, the later sync is shown")
    void sameStatus_laterSyncWins() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        PayrollAttendanceRecord a = par(first, 21, 0, 0);
        a.setSyncedAt(LocalDateTime.of(2026, 6, 21, 9, 0));
        PayrollAttendanceRecord b = par(second, 20, 0, 1);
        b.setSyncedAt(LocalDateTime.of(2026, 6, 22, 9, 0));
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(a, b));
        when(runRepo.findAllById(any())).thenReturn(List.of(
                run(first, "June", 2026, PayrollRunStatus.PAID), run(second, "June", 2026, PayrollRunStatus.PAID)));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(second, "EMP-1")).thenReturn(
                cycle(second, java.util.Map.of(LocalDate.of(2026, 5, 26), "LOP")));

        assertThat(svc.view(emp, 6, 2026).getRecorded().getLop()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("the month may be stored as 'Jun', 'JUNE' or '6': the run is still found")
    void monthSpelling_isTolerated() {
        for (String spelling : new String[]{"Jun", "JUNE", "6", "june"}) {
            UUID id = UUID.randomUUID();
            when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, 21, 0, 0)));
            when(runRepo.findAllById(any())).thenReturn(List.of(run(id, spelling, 2026, PayrollRunStatus.PAID)));
            when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1")).thenReturn(cycle(id, java.util.Map.of()));

            assertThat(svc.view(emp, 6, 2026).isAvailable()).as(spelling).isTrue();
        }
    }

    @Test
    @DisplayName("a record filed under the numeric employee id (old imports) is found through the fallback")
    void legacyNumericEmployeeId_isFound() {
        emp.setId(77L);
        UUID id = UUID.randomUUID();
        PayrollAttendanceRecord legacy = par(id, 21, 0, 0);
        legacy.setEmployeeId("77");
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
        when(parRepo.findByEmployeeIdAndDeletedFalse("77")).thenReturn(List.of(legacy));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, PayrollRunStatus.PAID)));
        List<PayrollAttendanceDay> rows = new ArrayList<>();
        for (PayrollAttendanceDay d : cycle(id, java.util.Map.of())) rows.add(new PayrollAttendanceDay(id, "77", d.getDay(), d.getCode()));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "77")).thenReturn(rows);

        assertThat(svc.view(emp, 6, 2026).isAvailable()).isTrue();
    }

    // ── edge cases ───────────────────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("a blank day stays blank (no code, no label) and an unrecognised stored code is treated as not recorded")
    void blankAndUnknownCodes_showNothing() {
        UUID id = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, 20, 0, 0)));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, PayrollRunStatus.PAID)));
        List<PayrollAttendanceDay> rows = cycle(id, java.util.Map.of(LocalDate.of(2026, 5, 26), "ZZ"));
        rows.removeIf(d -> d.getDay().equals(LocalDate.of(2026, 5, 25)));        // never recorded
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1")).thenReturn(rows);

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(dto.getDays()).hasSize(31);
        EmployeeAttendanceDaysDTO.Day blank = day(dto, LocalDate.of(2026, 5, 25));
        assertThat(blank.getCode()).isNull();
        assertThat(blank.getLabel()).isNull();
        assertThat(day(dto, LocalDate.of(2026, 5, 26)).getCode()).isNull();
    }

    @Test
    @DisplayName("day rows that fall outside the cycle are ignored")
    void rowsOutsideTheCycle_areIgnored() {
        UUID id = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, 21, 0, 0)));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, PayrollRunStatus.PAID)));
        List<PayrollAttendanceDay> rows = cycle(id, java.util.Map.of());
        rows.add(new PayrollAttendanceDay(id, "EMP-1", LocalDate.of(2026, 5, 20), "LOP"));
        rows.add(new PayrollAttendanceDay(id, "EMP-1", LocalDate.of(2026, 6, 21), "LOP"));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1")).thenReturn(rows);

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(dto.getDays()).hasSize(31);
        assertThat(dto.getFromDays().getLop()).isZero();
        assertThat(dto.isMatchesTotals()).isTrue();
    }

    @Test
    @DisplayName("days before the join date are marked 'not employed', and a stray LOP there is not flagged as a weekend LOP")
    void daysBeforeJoining_areNotEmployed() {
        emp.setJoinDate(LocalDate.of(2026, 6, 1));
        UUID id = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, 14, 0, 0)));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, PayrollRunStatus.PAID)));
        List<PayrollAttendanceDay> rows = new ArrayList<>();
        for (PayrollAttendanceDay d : cycle(id, java.util.Map.of(LocalDate.of(2026, 5, 23), "LOP"))) {
            rows.add(d);
        }
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1")).thenReturn(rows);

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(day(dto, LocalDate.of(2026, 5, 29)).isEmployed()).isFalse();
        assertThat(day(dto, LocalDate.of(2026, 6, 1)).isEmployed()).isTrue();
        assertThat(dto.isLopOnNonWorkingDay()).isFalse();
    }

    @Test
    @DisplayName("a month outside 1-12 is simply not recorded")
    void invalidMonth_isNotRecorded() {
        assertThat(svc.view(emp, 0, 2026).isAvailable()).isFalse();
        assertThat(svc.view(emp, 13, 2026).getReason()).isEqualTo(EmployeeAttendanceDaysDTO.NOT_RECORDED);
        verifyNoInteractions(parRepo);
    }

    @Test
    @DisplayName("a cycle that crosses the year (January = 21 Dec - 20 Jan) lists both years' days and holiday names")
    void yearBoundaryCycle() {
        LocalDate s = LocalDate.of(2025, 12, 21);
        LocalDate e = LocalDate.of(2026, 1, 20);
        UUID id = UUID.randomUUID();
        PayrollRun jan = run(id, "January", 2026, PayrollRunStatus.PAID);
        jan.setCycleStart(s);
        jan.setCycleEnd(e);
        CompanyHolidayRepository holidays = mock(CompanyHolidayRepository.class);
        CompanyHoliday christmas = new CompanyHoliday();
        christmas.setDate(LocalDate.of(2025, 12, 25));
        christmas.setName("Christmas");
        CompanyHoliday republic = new CompanyHoliday();
        republic.setDate(LocalDate.of(2026, 1, 26));        // outside the cycle: must not appear
        republic.setName("Republic Day");
        CompanyHoliday pongal = new CompanyHoliday();
        pongal.setDate(LocalDate.of(2026, 1, 15));
        pongal.setName("Pongal");
        when(holidays.findByYearAndDeletedAtIsNullOrderByDateAsc(2025)).thenReturn(List.of(christmas));
        when(holidays.findByYearAndDeletedAtIsNullOrderByDateAsc(2026)).thenReturn(List.of(pongal, republic));
        PayPeriodCalculator calendar = new PayPeriodCalculator();
        ReflectionTestUtils.setField(calendar, "holidayRepo", holidays);
        ReflectionTestUtils.setField(svc, "payPeriodCalculator", calendar);

        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, 20, 0, 0)));
        when(runRepo.findAllById(any())).thenReturn(List.of(jan));
        List<PayrollAttendanceDay> rows = new ArrayList<>();
        for (LocalDate d = s; !d.isAfter(e); d = d.plusDays(1)) rows.add(new PayrollAttendanceDay(id, "EMP-1", d, "P"));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1")).thenReturn(rows);

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 1, 2026);

        assertThat(dto.getDays()).hasSize(31);
        assertThat(day(dto, LocalDate.of(2025, 12, 25)).getHoliday()).isEqualTo("Christmas");
        assertThat(day(dto, LocalDate.of(2026, 1, 15)).getHoliday()).isEqualTo("Pongal");
        assertThat(dto.getDays().stream().filter(d -> d.getHoliday() != null)).hasSize(2);
    }

    // ── months recorded as totals only: the calendar is worked out ONLY where the totals leave no choice ──────────

    /** Working days of the test cycle (21 May - 20 Jun 2026): Mon-Fri minus the Bakrid holiday. */
    private static int workingDaysOfCycle() {
        int n = 0;
        for (LocalDate d = START; !d.isAfter(END); d = d.plusDays(1)) {
            boolean weekend = d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY;
            if (!weekend && !d.equals(HOLIDAY)) n++;
        }
        return n;
    }

    private Payslip payslip(String month, int year, int workingDays, double lop) {
        Payslip p = new Payslip();
        p.setEmployeeId("EMP-1");
        p.setMonth(month);
        p.setYear(year);
        p.setWorkingDays(workingDays);
        p.setLopDays(lop);
        p.setStatus("PAID");
        return p;
    }

    @Test
    @DisplayName("a seeded month (payslip only, 'days paid' = 31 calendar days, no LOP) gets its calendar: working days Present, weekends WO, holiday PH")
    void payslipOnlyMonthWithoutLop_isDerived() {
        when(payslipRepo.findByEmployeeIdAndStatusIn(eq("EMP-1"), any())).thenReturn(List.of(payslip("June", 2026, 31, 0)));

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(dto.isAvailable()).isTrue();
        assertThat(dto.isDerived()).isTrue();
        assertThat(dto.getNote()).contains("monthly totals only");
        assertThat(dto.getDays()).hasSize(31);
        assertThat(dto.getFromDays().getPresent()).isEqualTo(workingDaysOfCycle());
        assertThat(dto.getFromDays().getLop()).isZero();
        assertThat(day(dto, HOLIDAY).getCode()).isEqualTo("PH");
        assertThat(day(dto, LocalDate.of(2026, 5, 23)).getCode()).isEqualTo("WO");       // a Saturday
        assertThat(day(dto, LocalDate.of(2026, 5, 22)).getCode()).isEqualTo("P");        // a Friday
        assertThat(dto.isMatchesTotals()).isTrue();
    }

    @Test
    @DisplayName("a month with loss of pay is NOT reconstructed - the totals do not say which dates; only the known days are shown")
    void monthWithLop_isNotDerived() {
        when(payslipRepo.findByEmployeeIdAndStatusIn(eq("EMP-1"), any())).thenReturn(List.of(payslip("June", 2026, 31, 2)));

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertPartial(dto);
    }

    @Test
    @DisplayName("an attendance record without day rows: derived when there is no leave and no LOP, not when there is paid leave")
    void recordWithoutDays_derivedOnlyWithoutLeaveOrLop() {
        UUID id = UUID.randomUUID();
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, PayrollRunStatus.PAID)));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1")).thenReturn(List.of());

        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, workingDaysOfCycle(), 0, 0)));
        assertThat(svc.view(emp, 6, 2026).isDerived()).isTrue();

        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, workingDaysOfCycle() - 2, 2, 0)));
        assertPartial(svc.view(emp, 6, 2026));                                  // 2 paid-leave days: which ones? not guessed

        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, workingDaysOfCycle() - 1, 0, 0)));
        assertPartial(svc.view(emp, 6, 2026));                                  // one day short, unexplained: not guessed
    }

    @Test
    @DisplayName("a part month (joined mid-cycle) is only derived when the totals match the days actually employed")
    void partMonth_isDerivedOnlyWhenTotalsMatch() {
        emp.setJoinDate(LocalDate.of(2026, 6, 1));
        when(payslipRepo.findByEmployeeIdAndStatusIn(eq("EMP-1"), any())).thenReturn(List.of(payslip("June", 2026, 31, 0)));
        // 'days paid' 31 is capped to the working days employed (14 here), which is exactly what the calendar gives
        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);
        assertThat(dto.isDerived()).isTrue();
        assertThat(day(dto, LocalDate.of(2026, 5, 29)).isEmployed()).isFalse();
        assertThat(day(dto, LocalDate.of(2026, 5, 29)).getCode()).isNull();         // before joining: nothing shown
        assertThat(dto.getFromDays().getPresent()).isLessThan(workingDaysOfCycle());
    }

    @Test
    @DisplayName("a month that is not locked/paid yet is never reconstructed")
    void unlockedMonth_isNotDerived() {
        UUID id = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, workingDaysOfCycle(), 0, 0)));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, PayrollRunStatus.ATTENDANCE_REVIEW)));

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026);

        assertThat(dto.isAvailable()).isFalse();
        assertThat(dto.getReason()).isEqualTo(EmployeeAttendanceDaysDTO.UNDER_REVIEW);
    }

    // ── HR / Manager view of one employee's month ──────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("staff see the loaded day rows of a month still under review; the employee does not")
    void staffSeeAnUnlockedMonthsLoadedDays() {
        UUID id = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, 20, 0, 1)));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, PayrollRunStatus.ATTENDANCE_REVIEW)));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1"))
                .thenReturn(cycle(id, java.util.Map.of(LocalDate.of(2026, 6, 5), "LOP")));

        assertThat(svc.view(emp, 6, 2026).getReason()).isEqualTo(EmployeeAttendanceDaysDTO.UNDER_REVIEW);

        EmployeeAttendanceDaysDTO staff = svc.view(emp, 6, 2026, true);
        assertThat(staff.isAvailable()).isTrue();
        assertThat(staff.isDerived()).isFalse();
        assertThat(day(staff, LocalDate.of(2026, 6, 5)).getCode()).isEqualTo("LOP");
    }

    @Test
    @DisplayName("an unlocked month recorded as totals only is NOT reconstructed for staff either (the totals can still change): only known days shown")
    void staffDoNotGetACalendarWorkedOutFromUnlockedTotals() {
        UUID id = UUID.randomUUID();
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par(id, workingDaysOfCycle(), 0, 0)));
        when(runRepo.findAllById(any())).thenReturn(List.of(run(id, "June", 2026, PayrollRunStatus.ATTENDANCE_REVIEW)));
        when(dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(id, "EMP-1")).thenReturn(List.of());

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026, true);

        assertPartial(dto);
    }

    @Test
    @DisplayName("staff get the reconstructed calendar for a locked month with no leave or LOP, like the employee does")
    void staffGetTheSameReconstructionForALockedMonth() {
        when(payslipRepo.findByEmployeeIdAndStatusIn(eq("EMP-1"), any())).thenReturn(List.of(payslip("June", 2026, 31, 0)));

        EmployeeAttendanceDaysDTO dto = svc.view(emp, 6, 2026, true);

        assertThat(dto.isDerived()).isTrue();
        assertThat(dto.getFromDays().getPresent()).isEqualTo(workingDaysOfCycle());
    }
}
