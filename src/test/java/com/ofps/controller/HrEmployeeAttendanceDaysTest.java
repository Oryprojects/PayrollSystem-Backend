package com.ofps.controller;

import com.ofps.dto.EmployeeAttendanceDaysDTO;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import com.ofps.service.EmployeeAttendanceDaysService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** HR sees any employee's attendance for a pay month day by day - the same view the employee has, as staff. */
class HrEmployeeAttendanceDaysTest {

    private HRController ctrl;
    private EmployeeRepository employeeRepository;
    private EmployeeAttendanceDaysService days;
    private Employee emp;

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        days = mock(EmployeeAttendanceDaysService.class);
        ctrl = new HRController();
        ReflectionTestUtils.setField(ctrl, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(ctrl, "attendanceDaysService", days);
        emp = new Employee();
        emp.setEmployeeId("EMP-1");
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp));
    }

    @Test
    void returnsTheStaffViewOfTheEmployeesMonth() {
        EmployeeAttendanceDaysDTO dto = new EmployeeAttendanceDaysDTO();
        when(days.view(emp, 6, 2026, true)).thenReturn(dto);

        assertThat(ctrl.getEmployeeAttendanceDays("EMP-1", 6, 2026).getBody()).isSameAs(dto);
    }

    @Test
    void unknownEmployeeIs404_andABadMonthIs400() {
        assertThat(ctrl.getEmployeeAttendanceDays("EMP-404", 6, 2026).getStatusCode().value()).isEqualTo(404);
        assertThat(ctrl.getEmployeeAttendanceDays("EMP-1", 0, 2026).getStatusCode().value()).isEqualTo(400);
        verify(days, never()).view(emp, 0, 2026, true);
    }

    @Test
    void registerEndpointRejectsABadMonth_andReturnsTheServiceResult() {
        com.ofps.service.AttendanceRegisterService register = mock(com.ofps.service.AttendanceRegisterService.class);
        ReflectionTestUtils.setField(ctrl, "attendanceRegisterService", register);
        com.ofps.dto.AttendanceRegisterDTO dto = new com.ofps.dto.AttendanceRegisterDTO();
        when(register.build(6, 2026)).thenReturn(dto);

        assertThat(ctrl.getAttendanceRegister(6, 2026).getBody()).isSameAs(dto);
        assertThat(ctrl.getAttendanceRegister(13, 2026).getStatusCode().value()).isEqualTo(400);
    }
}
