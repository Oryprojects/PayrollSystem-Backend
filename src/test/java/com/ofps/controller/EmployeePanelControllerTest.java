package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.User;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.PtSlabRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.PayPeriodCalculator;
import com.ofps.service.PayrollService;
import com.ofps.service.PtSlabService;
import com.ofps.service.TaxCalculationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA bug TAX-004 landmine (RC-3): before an employee's first payslip exists, the
 * dashboard "estimated net salary" used to compute TDS via
 * {@code PayrollService.calculateMonthlyTDS} — a hardcoded Old-Regime-only duplicate
 * that ignored the employee's actual declared regime entirely. It now goes through the
 * SAME {@link TaxCalculationService} the real payslip engine
 * ({@code PayrollService.computeCore}) uses. These tests prove the dashboard estimate
 * matches TaxCalculationService directly — for New Regime, Old Regime, and no declared
 * regime — so the duplicate can be safely deleted.
 */
class EmployeePanelControllerTest {

    private EmployeePanelController ctrl;
    private UserRepository userRepo;
    private EmployeeRepository empRepo;
    private PayrollAttendanceRecordRepository parRepo;
    private PayslipRepository payslipRepo;
    private TaxDeclarationRepository taxDeclRepo;
    private TaxCalculationService taxCalculationService;
    private PayrollService payrollService;

    private PayrollRunRepository runRepo;

    @BeforeEach
    void setUp() {
        userRepo = mock(UserRepository.class);
        empRepo = mock(EmployeeRepository.class);
        parRepo = mock(PayrollAttendanceRecordRepository.class);
        payslipRepo = mock(PayslipRepository.class);
        taxDeclRepo = mock(TaxDeclarationRepository.class);
        taxCalculationService = new TaxCalculationService();

        CompanySettingsRepository settingsRepo = mock(CompanySettingsRepository.class);
        when(settingsRepo.findAll()).thenReturn(List.of());
        when(settingsRepo.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());
        PtSlabRepository ptSlabRepo = mock(PtSlabRepository.class);
        when(ptSlabRepo.findMatchingSlab(anyString(), anyString(), any())).thenReturn(Optional.empty());

        payrollService = new PayrollService();
        ReflectionTestUtils.setField(payrollService, "companySettingsRepository", settingsRepo);
        ReflectionTestUtils.setField(payrollService, "ptSlabService", new PtSlabService(ptSlabRepo, org.mockito.Mockito.mock(com.ofps.service.TaxYearLockService.class), org.mockito.Mockito.mock(com.ofps.service.TaxAuditService.class)));
        ReflectionTestUtils.setField(payrollService, "taxCalculationService", taxCalculationService);
        ReflectionTestUtils.setField(payrollService, "taxDeclarationRepository", taxDeclRepo);

        ctrl = new EmployeePanelController();
        ReflectionTestUtils.setField(ctrl, "userRepository", userRepo);
        ReflectionTestUtils.setField(ctrl, "employeeRepository", empRepo);
        ReflectionTestUtils.setField(ctrl, "payrollAttendanceRecordRepository", parRepo);
        runRepo = mock(PayrollRunRepository.class);
        ReflectionTestUtils.setField(ctrl, "payrollRunRepository", runRepo);
        ReflectionTestUtils.setField(ctrl, "payrollRecordRepository", mock(com.ofps.repository.PayrollRecordRepository.class));
        ReflectionTestUtils.setField(ctrl, "payslipRepository", payslipRepo);
        ReflectionTestUtils.setField(ctrl, "payrollService", payrollService);
        ReflectionTestUtils.setField(ctrl, "payNews", com.ofps.service.PayNewsFixture.of(payslipRepo, null));
        ReflectionTestUtils.setField(ctrl, "payPeriodCalculator", new PayPeriodCalculator());
        ReflectionTestUtils.setField(ctrl, "taxCalculationService", taxCalculationService);
        ReflectionTestUtils.setField(ctrl, "taxDeclarationRepository", taxDeclRepo);
    }

    private Employee employee(String regime, double monthlyGross) {
        Employee e = new Employee();
        e.setEmployeeId("EMP-1");
        e.setName("Asha");
        e.setEmail("asha@oryfolks.com");
        e.setSalary(BigDecimal.valueOf(monthlyGross));
        e.setTaxRegime(regime);
        return e;
    }

    private void asPrincipal(Employee employee) {
        User u = new User();
        u.setUsername("asha");
        u.setEmail(employee.getEmail());
        u.setPassword("hash");
        when(userRepo.findByUsername("asha")).thenReturn(Optional.of(u));
        when(empRepo.findByEmail(employee.getEmail())).thenReturn(Optional.of(employee));
        when(payslipRepo.findByEmployeeId(employee.getEmployeeId())).thenReturn(new java.util.ArrayList<>());
        when(parRepo.findByEmployeeIdAndDeletedFalse(employee.getEmployeeId())).thenReturn(List.of());
        when(taxDeclRepo.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> stats() {
        ResponseEntity<?> resp = ctrl.getDashboardStats((Principal) () -> "asha");
        return (Map<String, Object>) resp.getBody();
    }

    /** Independently reproduces the estimate the controller SHOULD produce, via the
     *  same TaxCalculationService/PayrollService calls, for comparison. */
    private double expectedNetSalary(String regime, double monthlyGross) {
        double annualBasic = Math.round(monthlyGross * 0.40) * 12.0;
        double annualHra   = Math.round(monthlyGross * 0.20) * 12.0;
        String effectiveRegime = regime != null ? regime : "NEW_REGIME";
        var taxResult = taxCalculationService.calculate(
                monthlyGross * 12, effectiveRegime, null, annualBasic, annualHra);
        double tds = taxResult.getMonthlyTds().doubleValue();
        double pf = payrollService.calculatePF(
                BigDecimal.valueOf(Math.round(monthlyGross * 0.40)), BigDecimal.ZERO, true).doubleValue();
        double pt = payrollService.calculateProfessionalTax(BigDecimal.valueOf(monthlyGross)).doubleValue();
        return monthlyGross - pf - pt - tds;
    }

    // QA bug found 2026-08-21 (UAT, Final Phase): the dashboard's "Current Pay Period"
    // card used to show attendanceThisMonth's present/absent counts under THIS period's
    // label unconditionally — attendanceThisMonth is really "the latest LOCKED cycle,"
    // which on day one of a brand-new period is still last month's data. Exposing the
    // current period's own month/year here lets the frontend detect that mismatch and
    // avoid showing stale data under a new period's label.
    @Test
    @DisplayName("payPeriodInfo exposes the current period's own month and year")
    void payPeriodInfo_exposesCurrentPeriodMonthAndYear() {
        Employee e = employee("NEW_REGIME", 100_000.0);
        asPrincipal(e);

        @SuppressWarnings("unchecked")
        Map<String, Object> periodInfo = (Map<String, Object>) stats().get("payPeriodInfo");

        assertThat(periodInfo.get("month")).isNotNull();
        assertThat(periodInfo.get("year")).isNotNull();
        // Sanity: month must be a real month name (matches java.time.Month), not a number —
        // this throws (failing the test) if it isn't.
        java.time.Month.valueOf(String.valueOf(periodInfo.get("month")).toUpperCase());
    }

    @Test
    @DisplayName("New-Regime employee, no payslips yet: dashboard TDS matches TaxCalculationService directly")
    void newRegimeEmployee_estimateMatchesTaxCalculationService() {
        Employee e = employee("NEW_REGIME", 100_000.0);
        asPrincipal(e);

        Map<String, Object> body = stats();

        assertThat((Double) body.get("netSalary")).isEqualTo(expectedNetSalary("NEW_REGIME", 100_000.0));
    }

    @Test
    @DisplayName("Old-Regime employee, no payslips yet: dashboard TDS matches TaxCalculationService, not the old hardcoded estimate")
    void oldRegimeEmployee_estimateMatchesTaxCalculationService() {
        Employee e = employee("OLD_REGIME", 200_000.0);
        asPrincipal(e);

        Map<String, Object> body = stats();

        double actual = (Double) body.get("netSalary");
        assertThat(actual).isEqualTo(expectedNetSalary("OLD_REGIME", 200_000.0));

        // The pre-fix duplicate always applied Old-Regime slabs regardless of the
        // employee's actual regime, so for an OLD_REGIME employee the two happen to
        // agree on which slabs apply — the meaningful proof is the NEW_REGIME case
        // above, where the old code was provably wrong. This case guards that the old
        // regime path, which the legacy method also handled, still lines up exactly
        // with the real engine (annual projection, §87A rebate, standard deduction).
        assertThat(actual).isGreaterThan(0);
    }

    @Test
    @DisplayName("No declared regime defaults to NEW_REGIME, matching the real payslip engine's default")
    void nullRegime_defaultsToNewRegimeLikeTheRealEngine() {
        Employee e = employee(null, 150_000.0);
        asPrincipal(e);

        Map<String, Object> body = stats();

        assertThat((Double) body.get("netSalary")).isEqualTo(expectedNetSalary(null, 150_000.0));
    }

    @Test
    @DisplayName("New-Regime high earner: estimate is materially different from what the old hardcoded Old-Regime estimate would have shown")
    void newRegimeHighEarner_divergesFromLegacyOldRegimeOnlyEstimate() {
        // ₹300,000/month = ₹36L/year. New Regime (correct): 15%/20%/25%/30% slab tax minus
        // no rebate (>12L). Old-Regime-only legacy formula (the bug) capped at 30% above just
        // ₹10L with a flat ₹50,000 standard deduction — a materially different, wrong number
        // for a New Regime employee. This is exactly the QA bug TAX-004 scenario.
        Employee e = employee("NEW_REGIME", 300_000.0);
        asPrincipal(e);

        Map<String, Object> body = stats();
        double actualNet = (Double) body.get("netSalary");

        // Reproduce the OLD (deleted) calculateMonthlyTDS formula by hand to prove the
        // fixed estimate no longer matches it.
        double annualSalary = 300_000.0 * 12;
        double taxableIncome = Math.max(0, annualSalary - 50_000.0);
        double tax = 0;
        double rem = taxableIncome;
        if (rem > 1_000_000) { tax += (rem - 1_000_000) * 0.30; rem = 1_000_000; }
        if (rem > 500_000)   { tax += (rem - 500_000) * 0.20;   rem = 500_000; }
        if (rem > 250_000)   { tax += (rem - 250_000) * 0.05; }
        double legacyMonthlyTds = Math.round((tax * 1.04) / 12.0);
        double legacyPf = payrollService.calculatePF(
                BigDecimal.valueOf(Math.round(300_000.0 * 0.40)), BigDecimal.ZERO, true).doubleValue();
        double legacyPt = payrollService.calculateProfessionalTax(BigDecimal.valueOf(300_000.0)).doubleValue();
        double legacyNet = 300_000.0 - legacyPf - legacyPt - legacyMonthlyTds;

        assertThat(actualNet).isEqualTo(expectedNetSalary("NEW_REGIME", 300_000.0));
        assertThat(actualNet).isNotEqualTo(legacyNet);
    }

    // ── BUG-012: the KPI cards share one period ─────────────────────────────────────────────────
    private com.ofps.model.Payslip slip(String month, int year, double net, int workingDays, double lop) {
        com.ofps.model.Payslip p = new com.ofps.model.Payslip();
        p.setEmployeeId("EMP-1");
        p.setMonth(month);
        p.setYear(year);
        p.setNetSalary(BigDecimal.valueOf(net));
        p.setGrossSalary(BigDecimal.valueOf(net + 5000));
        p.setWorkingDays(workingDays);
        p.setLopDays(lop);
        p.setStatus("Locked");
        p.setPayDate(java.time.LocalDate.of(year, java.time.Month.valueOf(month.toUpperCase()).getValue(), 28));
        return p;
    }

    @Test
    @DisplayName("BUG-012: Net Pay and the attendance KPIs use the same month (latest payslip) and say which")
    @SuppressWarnings("unchecked")
    void kpiCardsShareTheLatestPayslipMonth() {
        Employee e = employee("NEW_REGIME", 60000);
        asPrincipal(e);
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", com.ofps.model.Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(new java.util.ArrayList<>(List.of(slip("May", 2026, 41000, 21, 1), slip("August", 2026, 52000, 23, 0))));

        Map<String, Object> stats = stats();
        Map<String, Object> kpi = (Map<String, Object>) stats.get("kpiAttendance");
        Map<String, Object> netPeriod = (Map<String, Object>) stats.get("netPayPeriod");

        assertThat(kpi.get("month")).isEqualTo("August");              // was May for attendance, August for Net Pay
        assertThat(kpi.get("year")).isEqualTo("2026");
        assertThat(kpi.get("presentDays")).isEqualTo(23.0);
        assertThat(kpi.get("lopDays")).isEqualTo(0.0);
        assertThat(kpi.get("paidLeaveDays")).isNull();                  // a payslip has no paid-leave count: "—", not 0
        assertThat(netPeriod.get("month")).isEqualTo("August");
        assertThat(netPeriod.get("estimated")).isEqualTo(false);
        assertThat(netPeriod.get("sameAsAttendance")).isEqualTo(true);
        assertThat(stats.get("netSalary")).isEqualTo(52000.0);
    }

    @Test
    @DisplayName("BUG-012: newer locked attendance than the latest payslip: the cards still share the payslip month; the current-period card keeps the newest attendance")
    @SuppressWarnings("unchecked")
    void newerAttendanceDoesNotSplitTheKpiCards() {
        Employee e = employee("NEW_REGIME", 60000);
        asPrincipal(e);
        when(payslipRepo.findByEmployeeIdAndStatusIn("EMP-1", com.ofps.model.Payslip.EMPLOYEE_VISIBLE_STATUSES))
                .thenReturn(new java.util.ArrayList<>(List.of(slip("August", 2026, 52000, 23, 0))));
        java.util.UUID runId = java.util.UUID.randomUUID();
        com.ofps.model.PayrollRun sep = new com.ofps.model.PayrollRun();
        sep.setId(runId);
        sep.setMonth("September");
        sep.setYear(2026);
        sep.setStatus(com.ofps.model.PayrollRunStatus.ATTENDANCE_LOCKED);
        sep.setCycleEnd(java.time.LocalDate.of(2026, 9, 20));
        com.ofps.model.PayrollAttendanceRecord par = new com.ofps.model.PayrollAttendanceRecord();
        par.setRunId(runId);
        par.setEmployeeId("EMP-1");
        par.setPresentDays(18.0);
        par.setAbsentDays(1.0);
        par.setLopDays(1.0);
        when(parRepo.findByEmployeeIdAndDeletedFalse("EMP-1")).thenReturn(List.of(par));
        when(runRepo.findById(runId)).thenReturn(Optional.of(sep));
        when(runRepo.findAllById(org.mockito.ArgumentMatchers.<Iterable<java.util.UUID>>any()))
                .thenReturn(java.util.List.of(sep));

        Map<String, Object> stats = stats();

        assertThat(((Map<String, Object>) stats.get("kpiAttendance")).get("month")).isEqualTo("August");
        assertThat(((Map<String, Object>) stats.get("netPayPeriod")).get("month")).isEqualTo("August");
        assertThat(((Map<String, Object>) stats.get("attendanceThisMonth")).get("month")).isEqualTo("September");
    }

    @Test
    @DisplayName("BUG-012: no payslip yet (Net Pay is an estimate): flagged as estimated, attendance month stands alone")
    @SuppressWarnings("unchecked")
    void noPayslipMeansEstimatedNetPay() {
        Employee e = employee("NEW_REGIME", 60000);
        asPrincipal(e);

        Map<String, Object> netPeriod = (Map<String, Object>) stats().get("netPayPeriod");

        assertThat(netPeriod.get("estimated")).isEqualTo(true);
        assertThat(netPeriod).doesNotContainKey("month");
    }
}
