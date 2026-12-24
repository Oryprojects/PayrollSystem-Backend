package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceDay;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.AttendanceAuditLogRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceDayRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** NOV 2026 pay, cycle 21 Oct - 20 Nov: someone joining on 2 November has 4 week offs and 15 working days, not 8 and 23. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AttendanceEmploymentFitTest {

    private static final LocalDate FROM = LocalDate.of(2026, 10, 21), TO = LocalDate.of(2026, 11, 20);
    private static final UUID RUN = UUID.randomUUID();

    @Mock PayrollRunRepository runRepository;
    @Mock PayrollAttendanceRecordRepository recordRepository;
    @Mock PayrollAttendanceDayRepository dayRepository;
    @Mock EmployeeRepository employeeRepository;
    @Mock AttendanceAuditLogRepository auditLogRepository;
    @Spy PayPeriodCalculator payPeriodCalculator = new PayPeriodCalculator();
    @InjectMocks AttendanceEmploymentFit fit;

    private PayrollRun run;

    @BeforeEach
    void setUp() {
        run = new PayrollRun();
        run.setStatus(PayrollRunStatus.ATTENDANCE_REVIEW);
        run.setCycleStart(FROM);
        run.setCycleEnd(TO);
        when(runRepository.findById(RUN)).thenReturn(Optional.of(run));
    }

    private Employee employee(LocalDate joined) {
        Employee e = new Employee();
        e.setEmployeeId("EMP2");
        e.setJoinDate(joined);
        when(employeeRepository.findByEmployeeId("EMP2")).thenReturn(Optional.of(e));
        return e;
    }

    private PayrollAttendanceRecord row(int working, int weekOffs, double present) {
        PayrollAttendanceRecord r = new PayrollAttendanceRecord();
        r.setId(1L);
        r.setRunId(RUN);
        r.setEmployeeId("EMP2");
        r.setTotalMonthDays(31);
        r.setTotalWorkingDays(working);
        r.setWeekOffDays(weekOffs);
        r.setPublicHolidayDays(0);
        r.setPresentDays(present);
        r.setAbsentDays(0d);
        r.setLopDays(0d);
        when(recordRepository.findByRunId(RUN)).thenReturn(List.of(r));
        return r;
    }

    private static boolean weekend(LocalDate d) {
        return d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY;
    }

    @Test
    @DisplayName("a row counted before the joining date was set is counted again from that date: 15 working, 4 week offs, 19 paid")
    void aStaleJoinerRow() {
        employee(LocalDate.of(2026, 11, 2));
        PayrollAttendanceRecord r = row(23, 8, 15);

        fit.fit(RUN);

        assertThat(r.getTotalWorkingDays()).isEqualTo(15);
        assertThat(r.getWeekOffDays()).isEqualTo(4);
        assertThat(r.getPublicHolidayDays()).isZero();
        assertThat(r.getPresentDays() + r.getWeekOffDays()).isEqualTo(19);
        assertThat(r.isAnomaly()).isFalse();
        verify(recordRepository).save(r);
    }

    @Test
    @DisplayName("with day rows, days typed before joining drop out of present and LOP too")
    void daysBeforeJoiningDropOut() {
        employee(LocalDate.of(2026, 11, 2));
        PayrollAttendanceRecord r = row(23, 8, 22);
        r.setLopDays(1d);
        List<PayrollAttendanceDay> days = new ArrayList<>();
        for (LocalDate d = FROM; !d.isAfter(TO); d = d.plusDays(1)) {
            String code = weekend(d) ? "WO" : d.equals(LocalDate.of(2026, 10, 22)) ? "LOP" : "P";
            days.add(new PayrollAttendanceDay(RUN, "EMP2", d, code));
        }
        when(dayRepository.findByRunIdAndEmployeeIdOrderByDayAsc(RUN, "EMP2")).thenReturn(days);

        fit.fit(RUN);

        assertThat(r.getTotalWorkingDays()).isEqualTo(15);
        assertThat(r.getWeekOffDays()).isEqualTo(4);
        assertThat(r.getPresentDays()).isEqualTo(15);
        assertThat(r.getLopDays()).isZero();
    }

    @Test
    @DisplayName("a leaver is counted up to the last working day")
    void aLeaver() {
        employee(LocalDate.of(2024, 1, 1)).setLastWorkingDay(LocalDate.of(2026, 10, 30));
        PayrollAttendanceRecord r = row(23, 8, 8);

        fit.fit(RUN);

        assertThat(r.getTotalWorkingDays()).isEqualTo(8);
        assertThat(r.getWeekOffDays()).isEqualTo(2);
    }

    @Test
    @DisplayName("present days that no longer fit are flagged for HR, not dropped")
    void presentThatNoLongerFits() {
        employee(LocalDate.of(2026, 11, 2));
        PayrollAttendanceRecord r = row(23, 8, 23);

        fit.fit(RUN);

        assertThat(r.getPresentDays()).isEqualTo(23);
        assertThat(r.isAnomaly()).isTrue();
        assertThat(r.getAnomalyReason()).contains("exceeds workingDaysInCycle(15)");
    }

    @Test
    @DisplayName("a row that already fits, a whole-cycle employee and a locked run are left as they are")
    void leftAlone() {
        employee(LocalDate.of(2026, 11, 2));
        row(15, 4, 15);
        fit.fit(RUN);

        employee(LocalDate.of(2024, 1, 1));
        row(23, 8, 23);
        fit.fit(RUN);

        employee(LocalDate.of(2026, 11, 2));
        row(23, 8, 15);
        run.setStatus(PayrollRunStatus.ATTENDANCE_LOCKED);
        fit.fit(RUN);

        verify(recordRepository, never()).save(any());
    }
}
