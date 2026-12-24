package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReportingManagerDirectoryTest {

    private final ReportingManagerDirectory directory = ReportingManagerFixture.directory();

    @Test
    void offersManagersByNameThenAdmins() {
        assertThat(directory.choices()).extracting(ReportingManagerDirectory.Choice::email)
                .containsExactly("manager@oryfolks.com", "manager2@oryfolks.com", "admin@oryfolks.com");
    }

    @Test
    @DisplayName("an e-mail, username, employee ID or name is stored as the manager's login e-mail")
    void anyWayOfNamingAManagerStoresTheirEmail() {
        for (String entered : new String[] {"MANAGER2@oryfolks.com ", "manager2", "emp-mgr2", "demo manager two"}) {
            assertThat(directory.require(entered, "new@oryfolks.com", null)).as(entered).isEqualTo("manager2@oryfolks.com");
        }
    }

    @Test
    void refusesABlankAnUnknownAndTheEmployeeThemselves() {
        for (String blank : new String[] {null, "", "  ", "-"}) {
            assertThatThrownBy(() -> directory.require(blank, "new@oryfolks.com", null))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Reporting Manager is required");
        }
        assertThatThrownBy(() -> directory.require("someone@else.com", "new@oryfolks.com", null))
                .hasMessageContaining("'someone@else.com' is not a manager").hasMessageContaining("manager@oryfolks.com");
        assertThatThrownBy(() -> directory.require("manager@oryfolks.com", "manager@oryfolks.com", null))
                .hasMessageContaining("own reporting manager");
        assertThatThrownBy(() -> directory.require("Demo Manager", "manager@oryfolks.com", null))
                .hasMessageContaining("own reporting manager");
    }

    @Test
    void aManagerWhoHasLeftIsNotOffered() {
        UserRepository users = mock(UserRepository.class);
        EmployeeRepository employees = mock(EmployeeRepository.class);
        User gone = new User();
        gone.setEmail("left@oryfolks.com");
        gone.setRole(Role.MANAGER);
        when(users.findByRole(Role.MANAGER)).thenReturn(List.of(gone));
        Employee profile = new Employee();
        profile.setStatus("Terminated");
        when(employees.findByEmailIgnoreCase("left@oryfolks.com")).thenReturn(Optional.of(profile));

        assertThat(new ReportingManagerDirectory(users, employees).choices()).isEmpty();
    }
}
