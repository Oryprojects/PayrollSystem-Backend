package com.ofps.service;

import com.ofps.model.Employee;
import org.springframework.stereotype.Component;

/**
 * Maps an employee's department + job title onto the system RBAC role.
 *
 * <p>Single source of truth. This heuristic used to be copy-pasted into
 * {@link AuthService} (login self-repair) and {@link EmployeeService} (account
 * provisioning), and the two copies had already drifted: the provisioning copy
 * granted MANAGER on job title alone, while the login copy ignored the title
 * entirely when department was null. A null-department "manager" was therefore
 * provisioned as MANAGER and then demoted to EMPLOYEE on first login. Login is
 * the behaviour that actually persists, so it is the one kept here.
 *
 * <p>Reads {@code designation} — the field the UI collects and displays. The
 * legacy {@code role} column was a second free-text input for the same concept
 * that fed this heuristic invisibly (typing "Senior Manager" into it granted
 * MANAGER while the profile showed designation), and now serves only as a
 * fallback for records written before designation was populated. DataSeeder
 * already mirrors the two, so every existing employee resolves identically.
 */
@Component
public class SystemRoleResolver {

    public static final String HR = "HR";
    public static final String MANAGER = "MANAGER";
    public static final String EMPLOYEE = "EMPLOYEE";

    /**
     * Department spellings that all mean the HR function.
     *
     * <p>Matching the literal "HR" alone was wrong in practice: the Add Employee
     * dropdown offers "HR", but the company's actual HR Manager is recorded under
     * "Human Resources". They fell through to the {@code contains("manager")} branch
     * and resolved to MANAGER, so the person running HR had a manager's access and
     * none of HR's. Aliases are matched case- and space-insensitively.
     */
    private static final java.util.Set<String> HR_DEPARTMENTS = java.util.Set.of(
            "hr", "human resources", "human resource", "humanresources",
            "people", "people ops", "people operations");

    /**
     * HR job titles whose work is hiring, not payroll. Owner's definition, 2026-12-09: an HR Executive hires people, announces
     * openings and takes HR interviews, and does not handle payroll; so in an HR department these titles sign in as an ordinary
     * employee, with no HR (payroll) access. Matched ignoring case and extra spaces.
     */
    private static final java.util.Set<String> HIRING_NOT_PAYROLL_TITLES = java.util.Set.of(
            "hr executive", "human resources executive");

    /** True for an HR title of hiring work: an HR Executive, a recruiter, talent acquisition. */
    static boolean isHiringNotPayroll(String title) {
        if (title == null) return false;
        String t = title.trim().toLowerCase().replaceAll("\\s+", " ");
        return HIRING_NOT_PAYROLL_TITLES.contains(t) || t.contains("recruit") || t.contains("talent acquisition");
    }

    /**
     * The seeded sign-ins whose role is fixed and must never be worked out from a job title: the six accounts DataSeeder
     * enforces at every start (admin, hr, hr2, manager, manager2, employee). One definition, used by the sign-in self-repair and
     * by the edit that keeps a login in step with the job. hr2 and manager2 were missing: hr2's record says "HR Executive", so
     * the sign-in would have taken its payroll access away and the next start given it back.
     */
    private static final java.util.Set<String> SYSTEM_USERNAMES = java.util.Set.of("admin", "hr", "hr2", "manager", "manager2", "employee");

    public static boolean isSystemAccount(com.ofps.model.User user) {
        if (user == null) return false;
        String name = user.getUsername() == null ? "" : user.getUsername().trim().toLowerCase();
        String email = user.getEmail() == null ? "" : user.getEmail().trim().toLowerCase();
        return SYSTEM_USERNAMES.contains(name)
                || (email.endsWith("@oryfolks.com") && SYSTEM_USERNAMES.contains(email.substring(0, email.indexOf('@'))));
    }

    /**
     * @return one of HR / MANAGER / EMPLOYEE — never null, and never ADMIN:
     *         admin is granted explicitly by a seeded account, never inferred
     *         from a job title someone typed into a form.
     */
    public String resolve(Employee employee) {
        if (employee == null) return EMPLOYEE;

        String dept = employee.getDepartment();
        if (dept == null) return EMPLOYEE;

        String title = employee.getDesignation() != null && !employee.getDesignation().isBlank()
                ? employee.getDesignation()
                : employee.getRole();

        if (HR_DEPARTMENTS.contains(dept.trim().toLowerCase())) return isHiringNotPayroll(title) ? EMPLOYEE : HR;
        if (dept.trim().equalsIgnoreCase("Management")
                || (title != null && title.toLowerCase().contains("manager"))) return MANAGER;
        return EMPLOYEE;
    }
}
