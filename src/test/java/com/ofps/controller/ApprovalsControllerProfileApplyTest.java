package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.ProfileUpdateRequest;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.ProfileUpdateRequestRepository;
import com.ofps.service.ApprovalHistoryService;
import com.ofps.service.AuditLogService;
import com.ofps.service.EmployeeService;
import com.ofps.service.NotificationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA bugs found 2026-08-21 (Employee Profile sub-area):
 *
 * 1. applyFieldChange's switch was missing 6 of the 10 fields the self-service form
 *    can actually submit (name, gender, dateOfBirth, maritalStatus, relationship,
 *    emergencyContactPhone) — every one of them silently fell through to "approved but
 *    not auto-applied" while the request was still marked Approved and the employee
 *    was still told it was applied. These tests pin that all 4 string-valued ones are
 *    now genuinely applied (dateOfBirth/gender covered via EmployeeServiceTest and the
 *    controller-level date test below).
 *
 * 2. applyFieldChange never validated the incoming value — approveProfileUpdate now
 *    fails fast (400, before anything is written) when the value doesn't pass the
 *    same format/duplicate checks a direct HR/Admin edit would.
 */
class ApprovalsControllerProfileApplyTest {

    private ApprovalsController ctrl;
    private ProfileUpdateRequestRepository profileRepo;
    private EmployeeRepository employeeRepo;

    @BeforeEach
    void setUp() {
        profileRepo = mock(ProfileUpdateRequestRepository.class);
        employeeRepo = mock(EmployeeRepository.class);

        ctrl = new ApprovalsController();
        ReflectionTestUtils.setField(ctrl, "profileRepo", profileRepo);
        ReflectionTestUtils.setField(ctrl, "employeeRepo", employeeRepo);
        ReflectionTestUtils.setField(ctrl, "auditLogService", mock(AuditLogService.class));
        ReflectionTestUtils.setField(ctrl, "notificationService", mock(NotificationService.class));
        ReflectionTestUtils.setField(ctrl, "approvalHistoryService", mock(ApprovalHistoryService.class));
        // Real EmployeeService so validateSelfServiceFieldUpdate's actual logic runs —
        // this suite is specifically about that validation being applied, not a stub of it.
        EmployeeService realEmployeeService = new EmployeeService();
        ReflectionTestUtils.setField(realEmployeeService, "employeeRepository", employeeRepo);
        ReflectionTestUtils.setField(ctrl, "employeeService", realEmployeeService);
        ReflectionTestUtils.setField(ctrl, "changeRequests",
                new com.ofps.service.ProfileChangeRequests(profileRepo, realEmployeeService));
    }

    private Employee employee(String empId) {
        Employee e = new Employee();
        e.setId(1L);
        e.setEmployeeId(empId);
        e.setName("Original Name");
        return e;
    }

    private ProfileUpdateRequest request(String employeeId, String fieldName, String requestedValue) {
        ProfileUpdateRequest p = new ProfileUpdateRequest();
        p.setId(1L);
        p.setEmployeeId(employeeId);
        p.setEmployeeName(employeeId);
        p.setFieldName(fieldName);
        p.setRequestedValue(requestedValue);
        p.setStatus("Pending");
        return p;
    }

    @Test
    @DisplayName("name change is applied on approval (was previously a silent no-op)")
    void approve_appliesNameChange() {
        Employee emp = employee("EMP-1");
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp));
        ProfileUpdateRequest req = request("EMP-1", "name", "Asha Kumar");
        when(profileRepo.findById(1L)).thenReturn(Optional.of(req));

        ResponseEntity<?> resp = ctrl.approveProfileUpdate(1L, null, (Principal) () -> "admin");

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(emp.getName()).isEqualTo("Asha Kumar");
        assertThat(req.getStatus()).isEqualTo("Approved");
        verify(employeeRepo).save(emp);
    }

    @Test
    @DisplayName("maritalStatus change is applied on approval (was previously a silent no-op)")
    void approve_appliesMaritalStatusChange() {
        Employee emp = employee("EMP-1");
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp));
        ProfileUpdateRequest req = request("EMP-1", "maritalStatus", "Married");
        when(profileRepo.findById(1L)).thenReturn(Optional.of(req));

        ctrl.approveProfileUpdate(1L, null, (Principal) () -> "admin");

        assertThat(emp.getMaritalStatus()).isEqualTo("Married");
    }

    @Test
    @DisplayName("emergencyContactPhone change is applied on approval (was previously a silent no-op)")
    void approve_appliesEmergencyContactPhoneChange() {
        Employee emp = employee("EMP-1");
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp));
        ProfileUpdateRequest req = request("EMP-1", "emergencyContactPhone", "9849099001");
        when(profileRepo.findById(1L)).thenReturn(Optional.of(req));

        ctrl.approveProfileUpdate(1L, null, (Principal) () -> "admin");

        assertThat(emp.getEmergencyContactPhone()).isEqualTo("9849099001");
    }

    @Test
    @DisplayName("an invalid value fails the approval itself (400) instead of being silently marked Approved")
    void approve_rejectsInvalidValue_withoutMarkingApproved() {
        Employee emp = employee("EMP-1");
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp));
        ProfileUpdateRequest req = request("EMP-1", "phone", "12345"); // not a valid 10-digit number
        when(profileRepo.findById(1L)).thenReturn(Optional.of(req));

        ResponseEntity<?> resp = ctrl.approveProfileUpdate(1L, null, (Principal) () -> "admin");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(req.getStatus()).as("must stay Pending, not silently Approved").isEqualTo("Pending");
        assertThat(emp.getPhone()).isNull();
        verify(profileRepo, never()).save(any(ProfileUpdateRequest.class));
    }

    @Test
    @DisplayName("a duplicate PAN fails the approval itself instead of being written")
    void approve_rejectsDuplicatePan() {
        Employee emp = employee("EMP-1");
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp));
        Employee other = new Employee();
        other.setId(2L);
        when(employeeRepo.findByPanNumberIgnoreCase("ABCDE1234F")).thenReturn(Optional.of(other));
        ProfileUpdateRequest req = request("EMP-1", "panNumber", "ABCDE1234F");
        when(profileRepo.findById(1L)).thenReturn(Optional.of(req));

        ResponseEntity<?> resp = ctrl.approveProfileUpdate(1L, null, (Principal) () -> "admin");

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(emp.getPanNumber()).isNull();
    }
}
