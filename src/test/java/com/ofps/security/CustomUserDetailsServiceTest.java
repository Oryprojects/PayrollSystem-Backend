package com.ofps.security;

import com.ofps.model.Employee;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A login is disabled when the person has LEFT (status Terminated / Absconded / Deceased) or HR
 * has REMOVED the employee record (Draft Box). Nothing else switches an account off — ADMIN is
 * exempt, Notice Period / On Leave still have access, an unknown or missing status never locks
 * anyone out, and an account with no employee record is untouched.
 */
class CustomUserDetailsServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private CustomUserDetailsService service;

    @BeforeEach
    void setUp() {
        service = new CustomUserDetailsService();
        ReflectionTestUtils.setField(service, "userRepository", users);
        ReflectionTestUtils.setField(service, "employeeRepository", employees);
    }

    private User account(Role role) {
        User u = new User();
        u.setUsername("jdoe");
        u.setEmail("jdoe@oryfolks.com");
        u.setPassword("$hash");
        u.setRole(role);
        when(users.findByUsernameIgnoreCase("jdoe")).thenReturn(Optional.of(u));
        return u;
    }

    private void employeeRecord(Boolean isDeleted, String status) {
        Employee e = new Employee();
        e.setEmail("jdoe@oryfolks.com");
        e.setIsDeleted(isDeleted);
        e.setStatus(status);
        when(employees.findByEmail("jdoe@oryfolks.com")).thenReturn(Optional.of(e));
    }

    @Test
    void anActiveEmployeeIsEnabled() {
        account(Role.EMPLOYEE);
        employeeRecord(false, "Active");

        UserDetails details = service.loadUserByUsername("jdoe");

        assertThat(details.isEnabled()).isTrue();
        assertThat(details.getAuthorities()).extracting("authority").containsExactly("ROLE_EMPLOYEE");
    }

    @Test
    void aRemovedEmployeeIsDisabledButStillLoadsSoTheChainCanAnswer401() {
        account(Role.EMPLOYEE);
        employeeRecord(true, "Active");

        assertThat(service.loadUserByUsername("jdoe").isEnabled()).isFalse();
    }

    @Test
    void removalDisablesHrAndManagerLoginsToo() {
        for (Role role : new Role[] { Role.HR, Role.MANAGER }) {
            org.mockito.Mockito.reset(users, employees);
            account(role);
            employeeRecord(true, "Active");

            assertThat(service.loadUserByUsername("jdoe").isEnabled()).as(role.name()).isFalse();
        }
    }

    @Test
    void anAdminIsNeverDisabledThisWayAndTheEmployeeRecordIsNotEvenConsulted() {
        account(Role.ADMIN);

        assertThat(service.loadUserByUsername("jdoe").isEnabled()).isTrue();
        verify(employees, never()).findByEmail(org.mockito.ArgumentMatchers.anyString());
    }

    private boolean readOnly() {
        return service.loadUserByUsername("jdoe").getAuthorities().stream()
                .anyMatch(a -> LeaverAccess.AUTHORITY.equals(a.getAuthority()));
    }

    @Test
    void someoneWhoLeftKeepsAReadOnlySignIn() {
        // Owner's decision 2026-12-13: payslips and HR's documents stay reachable after leaving.
        for (String status : new String[] { "Terminated", "Absconded" }) {
            org.mockito.Mockito.reset(users, employees);
            account(Role.EMPLOYEE);
            employeeRecord(false, status);

            assertThat(service.loadUserByUsername("jdoe").isEnabled()).as(status).isTrue();
            assertThat(readOnly()).as(status).isTrue();
        }
    }

    @Test
    void theDeceasedAndTheRemovedGetNothing() {
        account(Role.EMPLOYEE);
        employeeRecord(false, "Deceased");
        assertThat(service.loadUserByUsername("jdoe").isEnabled()).isFalse();

        org.mockito.Mockito.reset(users, employees);
        account(Role.EMPLOYEE);
        employeeRecord(true, "Terminated");
        assertThat(service.loadUserByUsername("jdoe").isEnabled()).isFalse();
    }

    @Test
    void theStatusMatchIgnoresCaseAndStraySpaces() {
        for (String status : new String[] { "terminated", "TERMINATED", "  Terminated ", "absconded" }) {
            org.mockito.Mockito.reset(users, employees);
            account(Role.EMPLOYEE);
            employeeRecord(false, status);

            assertThat(readOnly()).as(status).isTrue();
        }
    }

    @Test
    void everyoneStillEmployedKeepsAccess() {
        for (String status : new String[] { "Active", "Probation", "Notice Period", "On Leave" }) {
            org.mockito.Mockito.reset(users, employees);
            account(Role.EMPLOYEE);
            employeeRecord(false, status);

            assertThat(service.loadUserByUsername("jdoe").isEnabled()).as(status).isTrue();
        }
    }

    @Test
    void anUnknownBlankOrMissingStatusNeverLocksAnyoneOut() {
        // Employee.status is free text; only the explicit exit statuses count.
        for (String status : new String[] { "Intern", "Resigned?", "", "   ", null }) {
            org.mockito.Mockito.reset(users, employees);
            account(Role.EMPLOYEE);
            employeeRecord(false, status);

            assertThat(service.loadUserByUsername("jdoe").isEnabled()).as(String.valueOf(status)).isTrue();
        }
    }

    @Test
    void aLeaverWithAnHrOrManagerLoginReadsOnlyTheirOwnPayAndKeepsNeitherRole() {
        for (Role role : new Role[] { Role.HR, Role.MANAGER }) {
            org.mockito.Mockito.reset(users, employees);
            account(role);
            employeeRecord(false, "Terminated");

            org.springframework.security.core.userdetails.UserDetails details = service.loadUserByUsername("jdoe");

            assertThat(details.isEnabled()).as(role.name()).isTrue();
            assertThat(readOnly()).as(role.name()).isTrue();
            assertThat(details.getAuthorities()).extracting(Object::toString).as(role.name())
                    .contains("ROLE_EMPLOYEE").doesNotContain("ROLE_HR", "ROLE_MANAGER");
        }
    }

    @Test
    void anAdminKeepsAccessEvenIfTheirOwnEmployeeRecordSaysTerminated() {
        account(Role.ADMIN);
        // (never consulted for an admin — a wrong status must not lock the system out of its administrators)

        assertThat(service.loadUserByUsername("jdoe").isEnabled()).isTrue();
        verify(employees, never()).findByEmail(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void anAccountWithNoEmployeeRecordStaysEnabled() {
        account(Role.EMPLOYEE);
        when(employees.findByEmail("jdoe@oryfolks.com")).thenReturn(Optional.empty());

        assertThat(service.loadUserByUsername("jdoe").isEnabled()).isTrue();
    }

    @Test
    void aNullDeletedFlagCountsAsNotDeleted() {
        account(Role.EMPLOYEE);
        employeeRecord(null, "Active");

        assertThat(service.loadUserByUsername("jdoe").isEnabled()).isTrue();
    }

    @Test
    void lookupByEmailStillWorks() {
        User u = new User();
        u.setUsername("jdoe"); u.setEmail("jdoe@oryfolks.com"); u.setPassword("$hash"); u.setRole(Role.EMPLOYEE);
        when(users.findByUsernameIgnoreCase("jdoe@oryfolks.com")).thenReturn(Optional.empty());
        when(users.findByEmailIgnoreCase("jdoe@oryfolks.com")).thenReturn(Optional.of(u));
        when(employees.findByEmail("jdoe@oryfolks.com")).thenReturn(Optional.empty());

        assertThat(service.loadUserByUsername("jdoe@oryfolks.com").getUsername()).isEqualTo("jdoe");
    }

    @Test
    void anUnknownUserIsStillNotFound() {
        when(users.findByUsernameIgnoreCase("ghost")).thenReturn(Optional.empty());
        when(users.findByEmailIgnoreCase("ghost")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.loadUserByUsername("ghost")).isInstanceOf(UsernameNotFoundException.class);
    }

    // ── What Spring's real login check does with it ──────────────────────────

    private DaoAuthenticationProvider provider(String rawPassword) {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
        DaoAuthenticationProvider p = new DaoAuthenticationProvider();
        p.setUserDetailsService(username -> {
            UserDetails d = service.loadUserByUsername(username);
            return org.springframework.security.core.userdetails.User.withUserDetails(d)
                    .password(encoder.encode(rawPassword)).build();
        });
        p.setPasswordEncoder(encoder);
        return p;
    }

    @Test
    void aRemovedEmployeeCannotLogInEvenWithTheCorrectPassword() {
        account(Role.EMPLOYEE);
        employeeRecord(true, "Active");

        assertThatThrownBy(() -> provider("S3cret!pass").authenticate(
                new UsernamePasswordAuthenticationToken("jdoe", "S3cret!pass")))
                .isInstanceOf(DisabledException.class);
    }

    @Test
    void aTerminatedEmployeeSignsInReadOnly() {
        account(Role.EMPLOYEE);
        employeeRecord(false, "Terminated");

        Authentication result = provider("S3cret!pass").authenticate(
                new UsernamePasswordAuthenticationToken("jdoe", "S3cret!pass"));

        assertThat(result.getAuthorities()).anyMatch(a -> LeaverAccess.AUTHORITY.equals(a.getAuthority()));
    }

    @Test
    void anActiveEmployeeCanStillLogIn() {
        account(Role.EMPLOYEE);
        employeeRecord(false, "Active");

        Authentication result = provider("S3cret!pass").authenticate(
                new UsernamePasswordAuthenticationToken("jdoe", "S3cret!pass"));

        assertThat(result.isAuthenticated()).isTrue();
    }

}
