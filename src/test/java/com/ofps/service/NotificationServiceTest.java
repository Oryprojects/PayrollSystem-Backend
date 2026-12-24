package com.ofps.service;

import com.ofps.model.CompanySettings;
import com.ofps.model.Employee;
import com.ofps.model.Notification;
import com.ofps.model.NotificationPreference;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.NotificationPreferenceRepository;
import com.ofps.repository.NotificationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A notification fires only when BOTH the company-wide switch AND the recipient's
 * own preference are enabled. A missing preference row must default to enabled —
 * otherwise every employee is silently muted until they open Settings once.
 */
@ExtendWith(MockitoExtension.class)
class NotificationServiceTest {

    @Mock private NotificationRepository notificationRepository;
    @Mock private NotificationPreferenceRepository preferenceRepository;
    @Mock private CompanySettingsRepository companySettingsRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private com.ofps.repository.UserRepository userRepository;

    @InjectMocks private NotificationService service;

    private Employee employee() {
        Employee e = new Employee();
        e.setEmployeeId("EMP-001");
        e.setEmail("emp1@oryfolks.com");
        return e;
    }

    private CompanySettings settingsWith(boolean approvalRequests) {
        CompanySettings s = new CompanySettings();
        s.setApprovalRequests(approvalRequests);
        return s;
    }

    @Test
    void firesWhenCompanyOnAndPreferenceOn() {
        when(employeeRepository.findByEmployeeId("EMP-001")).thenReturn(Optional.of(employee()));
        when(companySettingsRepository.findFirstByOrderByIdDesc()).thenReturn(Optional.of(settingsWith(true)));
        when(preferenceRepository.findByEmployeeIdAndCategory("EMP-001", Category.APPROVAL_REQUESTS))
                .thenReturn(Optional.of(prefRow(true)));

        service.notify("EMP-001", Category.APPROVAL_REQUESTS, "t", "m", "info", "1");

        verify(notificationRepository).save(any(Notification.class));
    }

    @Test
    void skippedWhenCompanyOnButPreferenceOff() {
        when(employeeRepository.findByEmployeeId("EMP-001")).thenReturn(Optional.of(employee()));
        when(companySettingsRepository.findFirstByOrderByIdDesc()).thenReturn(Optional.of(settingsWith(true)));
        when(preferenceRepository.findByEmployeeIdAndCategory("EMP-001", Category.APPROVAL_REQUESTS))
                .thenReturn(Optional.of(prefRow(false)));

        service.notify("EMP-001", Category.APPROVAL_REQUESTS, "t", "m", "info", "1");

        verify(notificationRepository, never()).save(any());
    }

    @Test
    void skippedWhenCompanySwitchOffEvenIfPreferenceOn() {
        when(employeeRepository.findByEmployeeId("EMP-001")).thenReturn(Optional.of(employee()));
        when(companySettingsRepository.findFirstByOrderByIdDesc()).thenReturn(Optional.of(settingsWith(false)));

        service.notify("EMP-001", Category.APPROVAL_REQUESTS, "t", "m", "info", "1");

        verify(notificationRepository, never()).save(any());
        verify(preferenceRepository, never()).findByEmployeeIdAndCategory(any(), any());
    }

    @Test
    void missingPreferenceRowDefaultsToEnabled() {
        when(employeeRepository.findByEmployeeId("EMP-001")).thenReturn(Optional.of(employee()));
        when(companySettingsRepository.findFirstByOrderByIdDesc()).thenReturn(Optional.of(settingsWith(true)));
        when(preferenceRepository.findByEmployeeIdAndCategory("EMP-001", Category.APPROVAL_REQUESTS))
                .thenReturn(Optional.empty());

        service.notify("EMP-001", Category.APPROVAL_REQUESTS, "t", "m", "info", "1");

        verify(notificationRepository).save(any(Notification.class));
    }

    @Test
    void notifyByEmailIgnoresPerEmployeePreferenceEntirely() {
        when(companySettingsRepository.findFirstByOrderByIdDesc()).thenReturn(Optional.of(settingsWith(true)));

        service.notifyByEmail("manager@oryfolks.com", Category.PAYROLL_PROCESSED, "t", "m", "info", "1");

        verify(notificationRepository).save(any(Notification.class));
        verify(preferenceRepository, never()).findByEmployeeIdAndCategory(any(), any());
        verify(employeeRepository, never()).findByEmployeeId(any());
    }

    @Test
    void notifyByEmailSkippedWhenCompanySwitchOff() {
        when(companySettingsRepository.findFirstByOrderByIdDesc()).thenReturn(Optional.of(settingsWith(false)));

        service.notifyByEmail("manager@oryfolks.com", Category.APPROVAL_REQUESTS, "t", "m", "info", "1");

        verify(notificationRepository, never()).save(any());
    }

    @Test
    void unconfiguredCompanySettingsDefaultsToEnabled() {
        when(employeeRepository.findByEmployeeId("EMP-001")).thenReturn(Optional.of(employee()));
        when(companySettingsRepository.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());
        when(preferenceRepository.findByEmployeeIdAndCategory("EMP-001", Category.APPROVAL_REQUESTS))
                .thenReturn(Optional.empty());

        service.notify("EMP-001", Category.APPROVAL_REQUESTS, "t", "m", "info", "1");

        verify(notificationRepository).save(any(Notification.class));
    }

    @Test
    void noEmployeeRecordSkipsSilently() {
        when(employeeRepository.findByEmployeeId("GHOST")).thenReturn(Optional.empty());

        service.notify("GHOST", Category.APPROVAL_REQUESTS, "t", "m", "info", "1");

        verify(notificationRepository, never()).save(any());
    }

    @Test
    void adminAlertAddressIsTheOneSetInSettingsOrTheDefault() {
        CompanySettings s = new CompanySettings();
        s.setAdminAlertEmail("owner@oryfolks.com");
        when(companySettingsRepository.findFirstByOrderByIdDesc()).thenReturn(Optional.of(s));
        assertThat(service.adminAlertRecipient()).isEqualTo("owner@oryfolks.com");

        s.setAdminAlertEmail("   ");
        assertThat(service.adminAlertRecipient()).as("blank falls back").isEqualTo("admin@oryfolks.com");

        when(companySettingsRepository.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());
        assertThat(service.adminAlertRecipient()).as("no settings yet").isEqualTo("admin@oryfolks.com");
    }

    private NotificationPreference prefRow(boolean enabled) {
        NotificationPreference p = new NotificationPreference();
        p.setEmployeeId("EMP-001");
        p.setCategory(Category.APPROVAL_REQUESTS);
        p.setEnabled(enabled);
        return p;
    }

    @org.junit.jupiter.api.Nested
    class TheHrTeam {
        private com.ofps.model.User login(String email, com.ofps.model.Role role) {
            com.ofps.model.User u = new com.ofps.model.User();
            u.setEmail(email);
            u.setRole(role);
            return u;
        }

        @Test
        void everyHrLoginIsToldOnceWithTheSettingsAddress() {
            when(companySettingsRepository.findFirstByOrderByIdDesc()).thenReturn(java.util.Optional.empty());
            when(userRepository.findByRole(com.ofps.model.Role.HR)).thenReturn(java.util.List.of(
                    login("HR@oryfolks.com", com.ofps.model.Role.HR), login("hr2@oryfolks.com", com.ofps.model.Role.HR)));

            org.assertj.core.api.Assertions.assertThat(service.hrTeamEmails())
                    .as("the default Settings address and hr@ are the same mailbox: told once")
                    .containsExactly("hr@oryfolks.com", "hr2@oryfolks.com");

            service.notifyHrTeam(Category.APPROVAL_REQUESTS, "Tax regime change requested — X", "m", "info", "7");

            org.mockito.Mockito.verify(notificationRepository, org.mockito.Mockito.times(2)).save(org.mockito.ArgumentMatchers.any());
        }

        @Test
        void theAdminsLikewise() {
            when(companySettingsRepository.findFirstByOrderByIdDesc()).thenReturn(java.util.Optional.empty());
            when(userRepository.findByRole(com.ofps.model.Role.ADMIN)).thenReturn(java.util.List.of(
                    login("owner@oryfolks.com", com.ofps.model.Role.ADMIN)));

            org.assertj.core.api.Assertions.assertThat(service.adminEmails()).containsExactly("admin@oryfolks.com", "owner@oryfolks.com");
        }
    }
}
