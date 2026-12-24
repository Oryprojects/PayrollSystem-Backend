package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.Employee;
import com.ofps.model.NotificationPreference;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.NotificationPreferenceRepository;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationPreferenceControllerTest {

    private NotificationPreferenceController controller;
    private UserRepository userRepo;
    private EmployeeRepository empRepo;
    private NotificationPreferenceRepository prefRepo;

    @BeforeEach
    void setUp() {
        controller = new NotificationPreferenceController();
        userRepo = mock(UserRepository.class);
        empRepo = mock(EmployeeRepository.class);
        prefRepo = mock(NotificationPreferenceRepository.class);
        ReflectionTestUtils.setField(controller, "userRepository", userRepo);
        ReflectionTestUtils.setField(controller, "employeeRepository", empRepo);
        ReflectionTestUtils.setField(controller, "preferenceRepository", prefRepo);
    }

    private Principal principalFor(String username) { return () -> username; }

    private void wireEmployee(String username, String employeeId) {
        User user = new User();
        user.setUsername(username);
        user.setEmail(username + "@oryfolks.com");
        Employee emp = new Employee();
        emp.setEmployeeId(employeeId);
        emp.setEmail(username + "@oryfolks.com");
        when(userRepo.findByUsername(username)).thenReturn(Optional.of(user));
        when(empRepo.findByEmail(username + "@oryfolks.com")).thenReturn(Optional.of(emp));
    }

    // Only categories with a real employee-facing notify() call site are exposed —
    // see NotificationPreferenceController.EMPLOYEE_FACING_CATEGORIES. The rest of the
    // enum (PAY_RUN_COMPLETION, ATTENDANCE_SYNCED, ATTENDANCE_APPROVED, SYNC_FAILURE,
    // PAYROLL_PROCESSED, DAILY_REMINDERS, GENERAL) either never fires for an employee or
    // is the internal catch-all, so it's excluded from the employee-facing list/updates.
    @Test
    void getMineDefaultsEmployeeFacingCategoriesToEnabledWhenNoRowsExist() {
        wireEmployee("empA", "EMP-001");
        when(prefRepo.findByEmployeeId("EMP-001")).thenReturn(List.of());

        ResponseEntity<ApiResponse<List<Map<String, Object>>>> resp = controller.getMine(principalFor("empA"));

        List<Map<String, Object>> data = resp.getBody().getData();
        assertThat(data).extracting(m -> m.get("category")).containsExactlyInAnyOrder(
                "APPROVAL_REQUESTS", "TAX_FILING_REMINDERS", "PAYSLIP_GENERATED");
        assertThat(data).allSatisfy(m -> assertThat(m.get("enabled")).isEqualTo(true));
    }

    @Test
    void getMineReflectsSavedOverride() {
        wireEmployee("empA", "EMP-001");
        NotificationPreference off = new NotificationPreference();
        off.setEmployeeId("EMP-001");
        off.setCategory(Category.PAYSLIP_GENERATED);
        off.setEnabled(false);
        when(prefRepo.findByEmployeeId("EMP-001")).thenReturn(List.of(off));

        var data = controller.getMine(principalFor("empA")).getBody().getData();

        Map<String, Object> row = data.stream()
                .filter(m -> m.get("category").equals("PAYSLIP_GENERATED")).findFirst().orElseThrow();
        assertThat(row.get("enabled")).isEqualTo(false);
    }

    @Test
    void updateMineUpsertsForCallingEmployeeOnly() {
        wireEmployee("empA", "EMP-001");
        when(prefRepo.findByEmployeeIdAndCategory("EMP-001", Category.PAYSLIP_GENERATED)).thenReturn(Optional.empty());

        NotificationPreferenceController.PreferenceUpdate u = new NotificationPreferenceController.PreferenceUpdate();
        u.category = "PAYSLIP_GENERATED";
        u.enabled = false;

        controller.updateMine(List.of(u), principalFor("empA"));

        verify(prefRepo).save(any(NotificationPreference.class));
    }

    @Test
    void updateMineIgnoresNonEmployeeFacingCategory() {
        wireEmployee("empA", "EMP-001");

        NotificationPreferenceController.PreferenceUpdate u = new NotificationPreferenceController.PreferenceUpdate();
        u.category = "DAILY_REMINDERS"; // not employee-togglable — has no notify() trigger
        u.enabled = false;

        controller.updateMine(List.of(u), principalFor("empA"));

        verify(prefRepo, org.mockito.Mockito.never()).save(any(NotificationPreference.class));
    }

    @Test
    void crossEmployeeIsolation_unauthenticatedGetsEmptyList() {
        ResponseEntity<ApiResponse<List<Map<String, Object>>>> resp = controller.getMine(null);
        assertThat(resp.getBody().getData()).isEmpty();
    }
}
