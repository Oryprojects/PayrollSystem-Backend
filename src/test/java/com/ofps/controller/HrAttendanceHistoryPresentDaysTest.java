package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.service.PayPeriodCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * GAP-A on the HR employee profile: a month rebuilt from a seeded payslip keeps the pay MONTH's length in
 * {@code workingDays} (31), so "present" came out as 31 - LOP = 29 beside 21 working days, while the employee panel
 * and the HR attendance review said 19. The label stays "Present Days" - it is present days - so the number must be.
 */
class HrAttendanceHistoryPresentDaysTest {

    private HRController ctrl;
    private PayslipRepository payslipRepository;
    private PayPeriodCalculator calc;

    @BeforeEach
    void setUp() {
        EmployeeRepository employeeRepository = mock(EmployeeRepository.class);
        payslipRepository = mock(PayslipRepository.class);
        PayrollAttendanceRecordRepository par = mock(PayrollAttendanceRecordRepository.class);
        calc = mock(PayPeriodCalculator.class);

        ctrl = new HRController();
        ReflectionTestUtils.setField(ctrl, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(ctrl, "payslipRepository", payslipRepository);
        ReflectionTestUtils.setField(ctrl, "payrollAttendanceRecordRepository", par);
        ReflectionTestUtils.setField(ctrl, "payrollRunRepository", mock(PayrollRunRepository.class));
        ReflectionTestUtils.setField(ctrl, "payPeriodCalculator", calc);

        Employee emp = new Employee();
        emp.setEmployeeId("EMP-1");
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp));
        when(par.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of());
    }

    private Payslip seeded(String month, int workingDays, double lop) {
        Payslip p = new Payslip();
        p.setEmployeeId("EMP-1");
        p.setMonth(month);
        p.setYear(2026);
        p.setWorkingDays(workingDays);
        p.setLopDays(lop);
        p.setStatus("PAID");
        return p;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> history() {
        return (List<Map<String, Object>>) ctrl.getEmployeeAttendanceHistory("EMP-1").getBody();
    }

    @Test
    @DisplayName("a seeded month's present days never exceed the cycle's working days: 31 - 2 LOP shows 19 of 21, not 29")
    void seededPayslipPresentIsCappedToWorkingDays() {
        when(calc.workingDaysOf("May", 2026)).thenReturn(21);
        when(payslipRepository.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(List.of(seeded("May", 31, 2.0)));

        Map<String, Object> row = history().get(0);

        assertThat(row.get("presentDays")).isEqualTo(19.0);
        assertThat(row.get("lopDays")).isEqualTo(2.0);
        assertThat(row).doesNotContainKey("absentDays");        // paid leave unknown for a payslip-built month
    }

    @Test
    @DisplayName("a payslip whose figure already fits within the working days is shown as it is")
    void presentBelowTheWorkingDaysIsLeftAlone() {
        when(calc.workingDaysOf("May", 2026)).thenReturn(21);
        when(payslipRepository.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(List.of(seeded("May", 20, 1.0)));      // 19 present already fits in 21

        assertThat(history().get(0).get("presentDays")).isEqualTo(19.0);
    }

    @Test
    @DisplayName("when the working days of the month are unknown the stored figure is shown unchanged (no cap, no crash)")
    void unknownWorkingDays_leaveTheFigure() {
        when(calc.workingDaysOf("May", 2026)).thenReturn(0);
        when(payslipRepository.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(List.of(seeded("May", 31, 2.0)));

        assertThat(history().get(0).get("presentDays")).isEqualTo(29.0);
    }
}
