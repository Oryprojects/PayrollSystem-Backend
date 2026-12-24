package com.ofps.controller;

import com.ofps.dto.EmployeeAttendanceDaysDTO;
import com.ofps.model.Employee;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.EmployeeAttendanceDaysService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** GET /api/employee/attendance/days: own data only, a real month, and the service does the rest. */
class EmployeePanelControllerAttendanceDaysTest {

    private EmployeePanelController ctrl;
    private EmployeeAttendanceDaysService service;
    private Employee asha;

    @BeforeEach
    void setUp() {
        UserRepository userRepo = mock(UserRepository.class);
        EmployeeRepository empRepo = mock(EmployeeRepository.class);
        service = mock(EmployeeAttendanceDaysService.class);

        ctrl = new EmployeePanelController();
        ReflectionTestUtils.setField(ctrl, "userRepository", userRepo);
        ReflectionTestUtils.setField(ctrl, "employeeRepository", empRepo);
        ReflectionTestUtils.setField(ctrl, "attendanceDaysService", service);

        asha = new Employee();
        asha.setEmployeeId("EMP-1");
        asha.setEmail("asha@oryfolks.com");
        User u = new User();
        u.setUsername("asha");
        u.setEmail(asha.getEmail());
        when(userRepo.findByUsername("asha")).thenReturn(Optional.of(u));
        when(empRepo.findByEmail(asha.getEmail())).thenReturn(Optional.of(asha));
    }

    private Principal principal(String name) {
        return () -> name;
    }

    @Test
    @DisplayName("answers with the signed-in employee's own month")
    void returnsTheCallersMonth() {
        EmployeeAttendanceDaysDTO dto = EmployeeAttendanceDaysDTO.unavailable(EmployeeAttendanceDaysDTO.NOT_RECORDED, "June", 2026);
        when(service.view(asha, 6, 2026)).thenReturn(dto);

        ResponseEntity<?> resp = ctrl.getAttendanceDays(principal("asha"), 6, 2026);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(resp.getBody()).isSameAs(dto);
    }

    @Test
    @DisplayName("no employee profile behind the login: 404, and the service is not asked")
    void unknownEmployee() {
        ResponseEntity<?> resp = ctrl.getAttendanceDays(principal("ghost"), 6, 2026);

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("a month outside 1-12 is a 400")
    void badMonth() {
        assertThat(ctrl.getAttendanceDays(principal("asha"), 0, 2026).getStatusCode().value()).isEqualTo(400);
        assertThat(ctrl.getAttendanceDays(principal("asha"), 13, 2026).getStatusCode().value()).isEqualTo(400);
        verify(service, org.mockito.Mockito.never()).view(any(), anyInt(), anyInt());
    }
}
