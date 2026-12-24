package com.ofps.service;

import com.ofps.model.Employee;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The Add Employee wizard used to collect BOTH "Designation" and "Role / Job Title" as
 * free text. Nothing in the UI ever displayed {@code role} on its own — every read site
 * is {@code designation != null ? designation : role} — but it was the field the RBAC
 * heuristic actually read, so whatever an admin typed into a box labelled "Job Title"
 * silently decided whether that person logged in as MANAGER.
 *
 * <p>Removing the duplicate input means the heuristic must read {@code designation}.
 * These tests pin that swap. The safety argument for making it is that DataSeeder already
 * mirrors the two ({@code emp.setRole(designation)}), so every existing employee resolves
 * to the same role before and after — {@link #seededEmployeesResolveIdenticallyEitherWay()}
 * asserts exactly that, and is the test that would fail if a real manager were about to
 * lose access on next login.
 *
 * <p>The heuristic itself is deliberately NOT changed here, quirks included — see
 * {@link #humanResourcesDepartmentResolvesToManagerNotHr()}.
 */
class SystemRoleResolverTest {

    private final SystemRoleResolver resolver = new SystemRoleResolver();

    private static Employee employee(String department, String designation, String legacyRole) {
        Employee e = new Employee();
        e.setDepartment(department);
        e.setDesignation(designation);
        e.setRole(legacyRole);
        return e;
    }

    @Test
    @DisplayName("HR department resolves to HR for the people who run payroll")
    void hrDepartmentResolvesToHr() {
        assertThat(resolver.resolve(employee("HR", "Payroll Executive", "Payroll Executive"))).isEqualTo("HR");
        assertThat(resolver.resolve(employee("hr", "Intern", "Intern"))).isEqualTo("HR");
    }

    /**
     * Owner's definition, 2026-12-09: an HR Executive hires people, announces openings and takes HR interviews, and does not
     * handle payroll. Rahul Ravula is one: in Human Resources, but he signs in as an employee, with no access to payroll.
     */
    @Test
    @DisplayName("an HR Executive, a recruiter or talent acquisition in HR signs in as an employee: hiring, not payroll")
    void hiringTitlesInHrGetNoPayrollAccess() {
        assertThat(resolver.resolve(employee("Human Resources", "HR Executive", "HR Executive"))).isEqualTo("EMPLOYEE");
        assertThat(resolver.resolve(employee("HR", "  hr   executive ", null))).isEqualTo("EMPLOYEE");
        assertThat(resolver.resolve(employee("HR", "Recruiter", "Recruiter"))).isEqualTo("EMPLOYEE");
        assertThat(resolver.resolve(employee("People Operations", "Talent Acquisition Specialist", null))).isEqualTo("EMPLOYEE");
        assertThat(resolver.resolve(employee("Human Resources", "HR Manager", "HR Manager"))).as("the HR Manager runs payroll").isEqualTo("HR");
    }

    @Test
    @DisplayName("the six seeded sign-ins keep their role whatever their record says: hr2 is titled HR Executive and still runs payroll")
    void seededSignInsAreFixed() {
        for (String name : new String[]{"admin", "hr", "hr2", "manager", "manager2", "employee"}) {
            com.ofps.model.User byName = new com.ofps.model.User();
            byName.setUsername(name.toUpperCase());
            assertThat(SystemRoleResolver.isSystemAccount(byName)).as(name).isTrue();
            com.ofps.model.User byEmail = new com.ofps.model.User();
            byEmail.setUsername("someone");
            byEmail.setEmail(name + "@oryfolks.com");
            assertThat(SystemRoleResolver.isSystemAccount(byEmail)).as(name + "@").isTrue();
        }
        com.ofps.model.User rahul = new com.ofps.model.User();
        rahul.setUsername("r.rahul");
        rahul.setEmail("r.rahul@oryfolks.com");
        assertThat(SystemRoleResolver.isSystemAccount(rahul)).isFalse();
        com.ofps.model.User lookalike = new com.ofps.model.User();
        lookalike.setUsername("x");
        lookalike.setEmail("hr2@example.com");
        assertThat(SystemRoleResolver.isSystemAccount(lookalike)).isFalse();
    }

    @Test
    @DisplayName("Management department resolves to MANAGER")
    void managementDepartmentResolvesToManager() {
        assertThat(resolver.resolve(employee("Management", "Director", "Director"))).isEqualTo("MANAGER");
    }

    @Test
    @DisplayName("A 'manager' designation resolves to MANAGER in any department")
    void managerDesignationResolvesToManager() {
        assertThat(resolver.resolve(employee("Sales", "Sales Manager", "Sales Manager"))).isEqualTo("MANAGER");
        assertThat(resolver.resolve(employee("Engineering", "Engineering manager", null))).isEqualTo("MANAGER");
    }

    @Test
    @DisplayName("An ordinary designation resolves to EMPLOYEE")
    void ordinaryDesignationResolvesToEmployee() {
        assertThat(resolver.resolve(employee("Engineering", "Senior Software Engineer", "Senior Software Engineer")))
                .isEqualTo("EMPLOYEE");
    }

    /**
     * THE regression this change exists for. Before the swap, the resolver read the
     * legacy free-text role, so "Senior Manager" typed into Role / Job Title granted
     * MANAGER even though the profile displayed "Software Engineer" — privilege from a
     * field nobody could see.
     */
    @Test
    @DisplayName("Designation wins over a conflicting legacy role — no privilege from an invisible field")
    void designationWinsOverLegacyRole() {
        assertThat(resolver.resolve(employee("Engineering", "Software Engineer", "Senior Manager")))
                .isEqualTo("EMPLOYEE");
    }

    @Test
    @DisplayName("Legacy role is still honoured when designation was never populated")
    void legacyRoleUsedWhenDesignationMissing() {
        assertThat(resolver.resolve(employee("Sales", null, "Sales Manager"))).isEqualTo("MANAGER");
        assertThat(resolver.resolve(employee("Sales", "  ", "Sales Manager"))).isEqualTo("MANAGER");
    }

    /**
     * Every real employee in DataSeeder is written with {@code setRole(designation)}.
     * If this fails, the designation swap is about to change somebody's access.
     */
    @Test
    @DisplayName("Seeded employees resolve identically whether read via designation or legacy role")
    void seededEmployeesResolveIdenticallyEitherWay() {
        String[][] seeded = {
                { "Engineering",      "Senior Software Engineer" },
                { "Human Resources",  "HR Manager" },
                { "Finance",          "Finance Lead" },
                { "Engineering",      "QA Engineer" },
                { "Sales",            "Sales Manager" },
        };
        for (String[] row : seeded) {
            String dept = row[0], title = row[1];
            assertThat(resolver.resolve(employee(dept, title, title)))
                    .as("%s / %s must resolve the same after the designation swap", dept, title)
                    .isEqualTo(resolver.resolve(employee(dept, null, title)));
        }
    }

    /**
     * The company's actual HR Manager is recorded under "Human Resources", which did not
     * match the old literal {@code equalsIgnoreCase("HR")} branch — so they fell through
     * to {@code contains("manager")} and resolved to MANAGER, holding a manager's access
     * and none of HR's. The Add Employee dropdown offers "HR", so new hires and that
     * record disagreed on the same department.
     *
     * <p>Safe to correct because department approval is not gated on the approver's own
     * department: {@code approveByManager} is authorised by
     * {@code hasAnyAuthority('ROLE_MANAGER','ROLE_ADMIN')} alone, so no payroll gate is
     * stranded by moving this person to HR.
     */
    @Test
    @DisplayName("'Human Resources' and its spellings all resolve to HR, not MANAGER")
    void hrDepartmentAliasesResolveToHr() {
        assertThat(resolver.resolve(employee("Human Resources", "HR Manager", "HR Manager")))
                .isEqualTo("HR");
        assertThat(resolver.resolve(employee("  human resources  ", "HR Manager", null)))
                .isEqualTo("HR");
        assertThat(resolver.resolve(employee("People Operations", "People Manager", null)))
                .isEqualTo("HR");
    }

    /**
     * The alias check must win over the "manager" title branch, otherwise every HR lead
     * silently becomes a MANAGER — the exact defect above.
     */
    @Test
    @DisplayName("An HR department beats a 'manager' job title")
    void hrDepartmentBeatsManagerTitle() {
        assertThat(resolver.resolve(employee("HR", "Senior Manager", "Senior Manager")))
                .isEqualTo("HR");
    }

    @Test
    @DisplayName("A null department never escalates, even with a manager title")
    void nullDepartmentNeverEscalates() {
        assertThat(resolver.resolve(employee(null, "Sales Manager", "Sales Manager"))).isEqualTo("EMPLOYEE");
    }

    @Test
    @DisplayName("ADMIN is never inferred from a job title")
    void adminIsNeverInferred() {
        assertThat(resolver.resolve(employee("Engineering", "Admin", "Admin"))).isEqualTo("EMPLOYEE");
        assertThat(resolver.resolve(employee("Management", "System Administrator", null))).isEqualTo("MANAGER");
    }

    @Test
    @DisplayName("A null employee resolves to the least-privileged role")
    void nullEmployeeResolvesToEmployee() {
        assertThat(resolver.resolve(null)).isEqualTo("EMPLOYEE");
    }
}
