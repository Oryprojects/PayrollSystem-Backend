package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.UserRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.PayPeriodCalculator;
import com.ofps.service.SalaryRevisedMarker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA bug found 2026-08-21 during Employee Dashboard testing: self-service payslip
 * endpoints (getMyPayslips, getPayslipById, getPayslipPdf's employee branch) queried
 * payslips with NO status filter, contradicting the documented contract stated in three
 * separate places elsewhere in the codebase (PayrollComputationController,
 * PayrollPayslipBatchService, PayrollFinalizeService): "employee self-service shows ONLY
 * Locked payslips." A run reaches "Generated" status at wizard step 7 (APPROVED), well
 * before PAYMENT_INITIATED/PAID — an employee could see next month's Net Pay before
 * payment was even confirmed, and the snapshot wasn't even guaranteed final
 * (generateForRun is documented idempotent and refreshes unlocked snapshots on re-run).
 */
class PayslipControllerSelfServiceLockTest {

    private PayslipController ctrl;
    private EmployeeRepository employeeRepository;
    private UserRepository userRepository;
    private PayslipRepository payslipRepository;
    private AuthorizationService authz;
    private SalaryRevisedMarker marker;

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        userRepository = mock(UserRepository.class);
        payslipRepository = mock(PayslipRepository.class);
        authz = mock(AuthorizationService.class);

        ctrl = new PayslipController();
        ReflectionTestUtils.setField(ctrl, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(ctrl, "userRepository", userRepository);
        ReflectionTestUtils.setField(ctrl, "payslipRepository", payslipRepository);
        ReflectionTestUtils.setField(ctrl, "authz", authz);
        marker = mock(SalaryRevisedMarker.class);
        ReflectionTestUtils.setField(ctrl, "salaryRevisedMarker", marker);
        ReflectionTestUtils.setField(ctrl, "payPeriodCalculator", new PayPeriodCalculator());

        User user = new User();
        user.setUsername("employee1");
        user.setEmail("employee1@oryfolks.com");
        when(userRepository.findByUsername("employee1")).thenReturn(Optional.of(user));

        Employee emp = new Employee();
        emp.setEmployeeId("EMP-1");
        emp.setName("Asha");
        when(employeeRepository.findByEmail("employee1@oryfolks.com")).thenReturn(Optional.of(emp));
    }

    private Principal principal() {
        return () -> "employee1";
    }

    @Test
    void getMyPayslips_queriesOnlyFinalStatuses_LockedAndPaid() {
        when(payslipRepository.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of());

        ResponseEntity<List<Payslip>> resp = ctrl.getMyPayslips(principal());

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        org.mockito.Mockito.verify(payslipRepository).findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES);
        org.mockito.Mockito.verify(payslipRepository, org.mockito.Mockito.never()).findByEmployeeId(any());
    }

    private Payslip locked(long id, String month, int year) {
        Payslip p = new Payslip();
        p.setId(id);
        p.setEmployeeId("EMP-1");
        p.setStatus("Locked");
        p.setMonth(month);
        p.setYear(year);
        return p;
    }

    @Test
    @DisplayName("the first month on a revised salary says so on the payslip list, and no other month does")
    void getMyPayslips_marksTheFirstRevisedMonthOnly() {
        Payslip sep = locked(2L, "SEPTEMBER", 2026);
        Payslip oct = locked(3L, "OCTOBER", 2026);
        when(payslipRepository.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES)).thenReturn(List.of(sep, oct));
        SalaryRevisedMarker.Revised revised = new SalaryRevisedMarker.Revised("SEP 2026", new java.math.BigDecimal("60000"),
                new java.math.BigDecimal("75000"), false, null, null);
        when(marker.firstMonthsOf("EMP-1")).thenReturn(java.util.Map.of(java.time.LocalDate.of(2026, 8, 21), revised));

        List<Payslip> body = ctrl.getMyPayslips(principal()).getBody();

        assertThat(body).hasSize(2);
        assertThat(body.stream().filter(p -> p.getId() == 2L).findFirst().orElseThrow().getSalaryRevised()).isEqualTo(revised);
        assertThat(body.stream().filter(p -> p.getId() == 3L).findFirst().orElseThrow().getSalaryRevised()).isNull();
    }

    @Test
    @DisplayName("the payslip opened for that month carries the same note")
    @SuppressWarnings("unchecked")
    void getMyPayslipDetail_carriesTheNote() {
        when(payslipRepository.findByEmployeeIdAndStatusIn("EMP-1", Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(List.of(locked(2L, "SEPTEMBER", 2026), locked(3L, "OCTOBER", 2026)));
        SalaryRevisedMarker.Revised revised = new SalaryRevisedMarker.Revised("SEP 2026", null, null, true, "Intern", "Engineer");
        when(marker.firstMonthsOf("EMP-1")).thenReturn(java.util.Map.of(java.time.LocalDate.of(2026, 8, 21), revised));

        java.util.Map<String, Object> sep = (java.util.Map<String, Object>) ctrl.getMyPayslipDetail(2026, "9", principal()).getBody();
        java.util.Map<String, Object> oct = (java.util.Map<String, Object>) ctrl.getMyPayslipDetail(2026, "10", principal()).getBody();

        assertThat(sep.get("salaryRevised")).isEqualTo(revised);
        assertThat(oct.get("salaryRevised")).isNull();
    }

    @Test
    void getMyPayslips_finalStatusesAreExactlyLockedAndPaid() {
        // BUG-004: seeded months carry status PAID; they must reach the employee, Generated must not.
        assertThat(Payslip.EMPLOYEE_VISIBLE_STATUSES).containsExactly("Locked", "PAID");
        assertThat(Payslip.isEmployeeVisible("Locked")).isTrue();
        assertThat(Payslip.isEmployeeVisible("PAID")).isTrue();
        assertThat(Payslip.isEmployeeVisible("Generated")).isFalse();
        assertThat(Payslip.isEmployeeVisible("Invalid - No Salary Configured")).isFalse();
        assertThat(Payslip.isEmployeeVisible(null)).isFalse();
    }

    @Test
    void getPayslipById_servesAPaidPayslip() {
        Payslip paid = new Payslip();
        paid.setId(6L);
        paid.setEmployeeId("EMP-1");
        paid.setStatus("PAID");
        when(payslipRepository.findById(6L)).thenReturn(Optional.of(paid));

        ResponseEntity<?> resp = ctrl.getPayslipById(6L, principal());

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void getPayslipById_refusesAnUnlockedGeneratedPayslip() {
        Payslip generated = new Payslip();
        generated.setId(5L);
        generated.setEmployeeId("EMP-1");
        generated.setStatus("Generated");
        when(payslipRepository.findById(5L)).thenReturn(Optional.of(generated));

        ResponseEntity<?> resp = ctrl.getPayslipById(5L, principal());

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void getPayslipById_allowsALockedPayslip() {
        Payslip locked = new Payslip();
        locked.setId(6L);
        locked.setEmployeeId("EMP-1");
        locked.setStatus("Locked");
        when(payslipRepository.findById(6L)).thenReturn(Optional.of(locked));

        ResponseEntity<?> resp = ctrl.getPayslipById(6L, principal());

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
    }

    @Test
    void getPayslipPdf_refusesAnEmployeeDownloadingAnUnlockedPayslip() throws Exception {
        when(payslipRepository.findByEmployeeIdAndMonthAndYear("EMP-1", "August", 2026))
                .thenReturn(Optional.of(unlockedSlip()));
        Authentication employeeAuth = new UsernamePasswordAuthenticationToken("employee1", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")));
        when(authz.hasAnyRole(employeeAuth, "HR", "ADMIN")).thenReturn(false);

        ResponseEntity<byte[]> resp = ctrl.getPayslipPdf("EMP-1", "August", 2026, principal(), employeeAuth, null);

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    void getPayslipPdf_hrIsNotRestrictedToLockedPayslips() throws Exception {
        // HR previewing before locking is a legitimate, existing use case — must not
        // regress. No payslipRepository stub needed for the lookup since the HR branch
        // skips the lock check entirely and goes straight to PDF generation (which would
        // throw here since payslipPdfService isn't wired — that's fine, it proves the
        // lock check itself was bypassed for HR, which is the property under test).
        Authentication hrAuth = new UsernamePasswordAuthenticationToken("hr1", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_HR")));
        when(authz.hasAnyRole(hrAuth, "HR", "ADMIN")).thenReturn(true);

        ResponseEntity<byte[]> resp = ctrl.getPayslipPdf("EMP-1", "August", 2026, principal(), hrAuth, null);

        // 404 would mean the lock-gate fired; HR must instead reach the (failing, since
        // payslipPdfService is null) generation call, which the controller catches as 500.
        assertThat(resp.getStatusCode().value()).isEqualTo(500);
        org.mockito.Mockito.verify(payslipRepository, org.mockito.Mockito.never())
                .findByEmployeeIdAndMonthAndYear(any(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    private Payslip unlockedSlip() {
        Payslip p = new Payslip();
        p.setEmployeeId("EMP-1");
        p.setStatus("Generated");
        return p;
    }
}
