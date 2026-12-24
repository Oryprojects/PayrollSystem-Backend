package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.dto.EmployeePayUpdateView;
import com.ofps.dto.EmployeeSalaryRevisionView;
import com.ofps.model.Employee;
import com.ofps.model.SalaryRevision;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.EmployeePayUpdatesService;
import com.ofps.service.SalaryRevisionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Employees may only ever see their OWN salary history — identity is resolved
 *  from the JWT principal, never a path/query employeeId (CLAUDE.md §5). */
class EmployeeSalaryHistoryControllerTest {

    private EmployeeSalaryHistoryController controller;
    private UserRepository userRepo;
    private EmployeeRepository empRepo;
    private SalaryRevisionService salaryRevisionService;
    private EmployeePayUpdatesService payUpdatesService;

    @BeforeEach
    void setUp() {
        controller = new EmployeeSalaryHistoryController();
        userRepo = mock(UserRepository.class);
        empRepo = mock(EmployeeRepository.class);
        salaryRevisionService = mock(SalaryRevisionService.class);
        ReflectionTestUtils.setField(controller, "userRepository", userRepo);
        ReflectionTestUtils.setField(controller, "employeeRepository", empRepo);
        ReflectionTestUtils.setField(controller, "salaryRevisionService", salaryRevisionService);
        payUpdatesService = mock(EmployeePayUpdatesService.class);
        ReflectionTestUtils.setField(controller, "payUpdatesService", payUpdatesService);
        // every month's payslip counts as out here: what is under test is whose history it is and what it says
        com.ofps.service.EmployeePayNews news = org.mockito.Mockito.mock(com.ofps.service.EmployeePayNews.class);
        org.mockito.Mockito.when(news.isOut(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any())).thenReturn(true);
        ReflectionTestUtils.setField(controller, "payNews", news);
    }

    @Test
    void unauthenticatedGetsEmptyList() {
        ResponseEntity<ApiResponse<List<EmployeeSalaryRevisionView>>> resp = controller.myHistory(null);
        assertThat(resp.getBody().getData()).isEmpty();
    }

    @Test
    void employeeSeesOnlyOwnHistory() {
        User user = new User();
        user.setUsername("empA");
        user.setEmail("empA@oryfolks.com");
        Employee emp = new Employee();
        emp.setEmployeeId("EMP-001");
        emp.setEmail("empA@oryfolks.com");

        SalaryRevision rev = new SalaryRevision();
        rev.setId(9L);
        rev.setEmployeeId("EMP-001");
        rev.setReason("Annual revision");

        when(userRepo.findByUsername("empA")).thenReturn(Optional.of(user));
        when(empRepo.findByEmail("empA@oryfolks.com")).thenReturn(Optional.of(emp));
        when(salaryRevisionService.listForEmployee("EMP-001")).thenReturn(List.of(rev));

        Principal principal = () -> "empA";
        ResponseEntity<ApiResponse<List<EmployeeSalaryRevisionView>>> resp = controller.myHistory(principal);

        assertThat(resp.getBody().getData()).hasSize(1);
        assertThat(resp.getBody().getData().get(0).id()).isEqualTo(9L);
        assertThat(resp.getBody().getData().get(0).title()).isEqualTo("Annual revision");
        // the lookup was for THIS employee, resolved from the principal
        org.mockito.Mockito.verify(salaryRevisionService).listForEmployee("EMP-001");
    }

    @Test
    void anApprovedRaiseCarriesNothingOfTheReasonTheManagerGaveHr() {
        User user = new User();
        user.setUsername("empA");
        user.setEmail("empA@oryfolks.com");
        Employee emp = new Employee();
        emp.setEmployeeId("EMP-001");
        SalaryRevision raise = new SalaryRevision();
        raise.setId(10L);
        raise.setSource(SalaryRevision.SOURCE_INCREMENT);
        raise.setRequestId(41L);
        raise.setEffectiveFrom(java.time.LocalDate.of(2026, 10, 21));
        raise.setReason("Keeps threatening to leave; matching a competing offer");
        raise.setChangedBy("hr.priya");
        when(userRepo.findByUsername("empA")).thenReturn(Optional.of(user));
        when(empRepo.findByEmail("empA@oryfolks.com")).thenReturn(Optional.of(emp));
        when(salaryRevisionService.listForEmployee("EMP-001")).thenReturn(List.of(raise));

        List<EmployeeSalaryRevisionView> shown = controller.myHistory(() -> "empA").getBody().getData();

        assertThat(shown).singleElement().satisfies(v -> {
            assertThat(v.title()).isEqualTo("Salary increment");
            assertThat(v.effectiveMonth()).isEqualTo("NOV 2026");
            assertThat(v.toString()).doesNotContain("threatening").doesNotContain("competing offer");
        });
    }

    // ── Pay Updates: the same rule, identity from the token and never from a parameter ──────────────────────

    @Test
    void payUpdatesWithoutALoginAreEmpty() {
        assertThat(controller.myPayUpdates(null).getBody().getData()).isEmpty();
        org.mockito.Mockito.verifyNoInteractions(payUpdatesService);
    }

    @Test
    void payUpdatesAreOnlyTheCallersOwn() {
        User user = new User();
        user.setUsername("empA");
        user.setEmail("empA@oryfolks.com");
        Employee emp = new Employee();
        emp.setEmployeeId("EMP-001");
        EmployeePayUpdateView bonus = EmployeePayUpdateView.of(EmployeeSalaryRevisionView.of(new SalaryRevision()));
        when(userRepo.findByUsername("empA")).thenReturn(Optional.of(user));
        when(empRepo.findByEmail("empA@oryfolks.com")).thenReturn(Optional.of(emp));
        when(payUpdatesService.forEmployee("EMP-001")).thenReturn(List.of(bonus));

        List<EmployeePayUpdateView> shown = controller.myPayUpdates(() -> "empA").getBody().getData();

        assertThat(shown).containsExactly(bonus);
        org.mockito.Mockito.verify(payUpdatesService).forEmployee("EMP-001");
    }

    @Test
    void aLoginWithNoEmployeeRecordHasNoPayUpdates() {
        User user = new User();
        user.setUsername("ghost");
        user.setEmail("ghost@oryfolks.com");
        when(userRepo.findByUsername("ghost")).thenReturn(Optional.of(user));
        when(empRepo.findByEmail("ghost@oryfolks.com")).thenReturn(Optional.empty());

        assertThat(controller.myPayUpdates(() -> "ghost").getBody().getData()).isEmpty();
        org.mockito.Mockito.verifyNoInteractions(payUpdatesService);
    }
}
