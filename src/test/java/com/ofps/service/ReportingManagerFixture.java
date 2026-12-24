package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;

import java.util.List;
import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A real {@link ReportingManagerDirectory} over two managers and an Admin, for tests of the screens that use it. */
public final class ReportingManagerFixture {

    private ReportingManagerFixture() {}

    public static ReportingManagerDirectory directory() {
        UserRepository users = mock(UserRepository.class);
        EmployeeRepository employees = mock(EmployeeRepository.class);
        User one = user("manager@oryfolks.com", "manager", Role.MANAGER);
        User two = user("manager2@oryfolks.com", "manager2", Role.MANAGER);
        User admin = user("admin@oryfolks.com", "admin", Role.ADMIN);
        when(users.findByRole(Role.MANAGER)).thenReturn(List.of(two, one));
        when(users.findByRole(Role.ADMIN)).thenReturn(List.of(admin));
        profile(employees, "manager@oryfolks.com", "EMP-MGR", "Demo Manager");
        profile(employees, "manager2@oryfolks.com", "EMP-MGR2", "Demo Manager Two");
        return new ReportingManagerDirectory(users, employees);
    }

    private static User user(String email, String username, Role role) {
        User u = new User();
        u.setEmail(email);
        u.setUsername(username);
        u.setRole(role);
        return u;
    }

    private static void profile(EmployeeRepository employees, String email, String employeeId, String name) {
        Employee e = new Employee();
        e.setEmail(email);
        e.setEmployeeId(employeeId);
        e.setName(name);
        e.setStatus("Active");
        when(employees.findByEmailIgnoreCase(email)).thenReturn(Optional.of(e));
    }
}
