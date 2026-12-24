package com.ofps.service;

import com.ofps.dto.AttendanceRegisterDTO;
import com.ofps.dto.EmployeeAttendanceDaysDTO;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AttendanceRegisterServiceTest {

    private static final LocalDate START = LocalDate.of(2026, 5, 21);
    private static final LocalDate END = LocalDate.of(2026, 5, 24);   // a short cycle keeps the fixtures readable

    private AttendanceRegisterService svc;
    private EmployeeRepository employees;
    private EmployeeAttendanceDaysService days;

    @BeforeEach
    void setUp() {
        employees = mock(EmployeeRepository.class);
        days = mock(EmployeeAttendanceDaysService.class);
        PayPeriodCalculator calc = mock(PayPeriodCalculator.class);
        when(calc.getPayPeriodStart(anyInt(), anyInt())).thenReturn(START);
        when(calc.getPayPeriodEnd(anyInt(), anyInt())).thenReturn(END);
        when(calc.holidayNamesBetween(any(), any())).thenReturn(Map.of());
        svc = new AttendanceRegisterService();
        ReflectionTestUtils.setField(svc, "employeeRepository", employees);
        ReflectionTestUtils.setField(svc, "daysService", days);
        ReflectionTestUtils.setField(svc, "payPeriodCalculator", calc);
    }

    private Employee emp(String id, String name) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(name);
        e.setStatus("Active");
        return e;
    }

    private EmployeeAttendanceDaysDTO.Day day(LocalDate d, String code, String label, double lop) {
        EmployeeAttendanceDaysDTO.Day x = new EmployeeAttendanceDaysDTO.Day();
        x.setDate(d);
        x.setDayOfWeek(d.getDayOfWeek().getValue());
        x.setCode(code);
        x.setLabel(label);
        x.setLop(lop);
        x.setEmployed(true);
        x.setWorking(true);
        return x;
    }

    private EmployeeAttendanceDaysDTO view(String... codes) {
        EmployeeAttendanceDaysDTO v = new EmployeeAttendanceDaysDTO();
        v.setAvailable(true);
        List<EmployeeAttendanceDaysDTO.Day> list = new ArrayList<>();
        for (int i = 0; i < codes.length; i++) {
            String c = codes[i];
            double lop = "LOP".equals(c) ? 1 : "HL".equals(c) ? 0.5 : 0;
            list.add(day(START.plusDays(i), c, c, lop));
        }
        v.setDays(list);
        v.setFromDays(new EmployeeAttendanceDaysDTO.Totals(2, 0, 1));
        v.setRecorded(new EmployeeAttendanceDaysDTO.Totals(2, 0, 1));
        v.setMatchesTotals(true);
        return v;
    }

    @Test
    void laysEachEmployeesCalendarAcrossTheCycleAndListsTheirExceptions() {
        Employee a = emp("EMP-1", "Asha");
        when(employees.findAll()).thenReturn(List.of(a));
        when(days.view(eq(a), eq(5), eq(2026), eq(true))).thenReturn(view("P", "LOP", "HL", "A"));

        AttendanceRegisterDTO out = svc.build(5, 2026);

        assertThat(out.getColumns()).hasSize(4);
        assertThat(out.getRows()).hasSize(1);
        assertThat(out.getRows().get(0).getCodes()).containsExactly("P", "LOP", "HL", "A");
        assertThat(out.getRows().get(0).getBasis()).isEqualTo(AttendanceRegisterDTO.DAYS);
        assertThat(out.getExceptions()).extracting(AttendanceRegisterDTO.Exception::getType)
                .containsExactly(AttendanceRegisterDTO.LOP, AttendanceRegisterDTO.HALF_DAY_LOP, AttendanceRegisterDTO.PAID_LEAVE);
        assertThat(out.getExceptions().get(0).getDate()).isEqualTo(START.plusDays(1));
        assertThat(out.getWarnings()).isEmpty();
    }

    @Test
    void aMonthWithNoDatesIsAnEmptyRowAndAWarning_neverGuessedDays() {
        Employee a = emp("EMP-1", "Asha");
        when(employees.findAll()).thenReturn(List.of(a));
        when(days.view(eq(a), eq(5), eq(2026), eq(true)))
                .thenReturn(EmployeeAttendanceDaysDTO.unavailable(EmployeeAttendanceDaysDTO.NOT_RECORDED, "May", 2026));

        AttendanceRegisterDTO out = svc.build(5, 2026);

        assertThat(out.getRows().get(0).getBasis()).isEqualTo(AttendanceRegisterDTO.NOT_RECORDED);
        assertThat(out.getRows().get(0).getCodes()).containsOnlyNulls().hasSize(4);
        assertThat(out.getExceptions()).isEmpty();
        assertThat(out.getWarnings()).extracting(AttendanceRegisterDTO.Warning::getType)
                .containsExactly(AttendanceRegisterDTO.DATES_NOT_RECORDED);
    }

    @Test
    void flagsTotalsThatDisagreeWithTheDaysAndLopOnAWeekend() {
        Employee a = emp("EMP-1", "Asha");
        when(employees.findAll()).thenReturn(List.of(a));
        EmployeeAttendanceDaysDTO v = view("P", "P", "P", "P");
        v.setMatchesTotals(false);
        v.setFromDays(new EmployeeAttendanceDaysDTO.Totals(4, 0, 0));
        v.setRecorded(new EmployeeAttendanceDaysDTO.Totals(3, 0, 1));
        v.setLopOnNonWorkingDay(true);
        when(days.view(eq(a), eq(5), eq(2026), eq(true))).thenReturn(v);

        AttendanceRegisterDTO out = svc.build(5, 2026);

        assertThat(out.getWarnings()).extracting(AttendanceRegisterDTO.Warning::getType)
                .containsExactly(AttendanceRegisterDTO.TOTALS_MISMATCH, AttendanceRegisterDTO.LOP_ON_NON_WORKING_DAY);
        assertThat(out.getWarnings().get(0).getDetail()).contains("4 present").contains("3 / 0 / 1");
    }

    @Test
    void derivedCalendarsAreMarkedAndAddNoExceptions() {
        Employee a = emp("EMP-1", "Asha");
        when(employees.findAll()).thenReturn(List.of(a));
        EmployeeAttendanceDaysDTO v = view("P", "P", "WO", "WO");
        v.setDerived(true);
        when(days.view(eq(a), eq(5), eq(2026), eq(true))).thenReturn(v);

        AttendanceRegisterDTO out = svc.build(5, 2026);

        assertThat(out.getRows().get(0).getBasis()).isEqualTo(AttendanceRegisterDTO.DERIVED);
        assertThat(out.getExceptions()).isEmpty();
    }

    @Test
    void daysBeforeJoiningAreLeftBlank() {
        Employee a = emp("EMP-1", "Asha");
        when(employees.findAll()).thenReturn(List.of(a));
        EmployeeAttendanceDaysDTO v = view("P", "P", "P", "P");
        v.getDays().get(0).setEmployed(false);
        when(days.view(eq(a), eq(5), eq(2026), eq(true))).thenReturn(v);

        assertThat(svc.build(5, 2026).getRows().get(0).getCodes().get(0)).isNull();
    }

    @Test
    void totalsOnlyMonthIsMarkedAndWarned_noExceptionsInvented() {
        Employee a = emp("EMP-1", "Asha");
        when(employees.findAll()).thenReturn(List.of(a));
        EmployeeAttendanceDaysDTO v = view("WO", null, null, "WO");
        v.setPartial(true);
        v.setRecorded(new EmployeeAttendanceDaysDTO.Totals(18, 1, 2));
        v.setFromDays(v.getRecorded());
        when(days.view(eq(a), eq(5), eq(2026), eq(true))).thenReturn(v);

        AttendanceRegisterDTO out = svc.build(5, 2026);

        assertThat(out.getRows().get(0).getBasis()).isEqualTo(AttendanceRegisterDTO.TOTALS_ONLY);
        assertThat(out.getRows().get(0).getLop()).isEqualTo(2.0);
        assertThat(out.getExceptions()).isEmpty();
        assertThat(out.getWarnings()).extracting(AttendanceRegisterDTO.Warning::getType)
                .containsExactly(AttendanceRegisterDTO.DATES_NOT_RECORDED);
    }
}
