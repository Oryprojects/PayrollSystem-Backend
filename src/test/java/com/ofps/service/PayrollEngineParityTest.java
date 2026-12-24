package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.PtSlabRepository;
import com.ofps.repository.SalaryComponentRepository;
import com.ofps.repository.TaxDeclarationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collections;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Engine-parity guard. The AdminPayrollRun path ({@link PayrollService#generatePayslipForEmployee})
 * and the 8-step wizard "Run" ({@code PayrollComputationService.computeRecord}) must produce
 * IDENTICAL numbers for the same employee+cycle — because both now delegate to the single
 * {@link PayrollService#computeCore} engine. This test drives BOTH paths for one sample
 * employee with mocked repositories (no Spring/DB/Docker) and asserts every line agrees.
 */
class PayrollEngineParityTest {

    private static final String EMP   = "EMP-PARITY-1";
    private static final String MONTH = "March";
    private static final int    YEAR  = 2026;
    private static final double GROSS = 86_000.0;

    private PayrollService payrollService;          // AdminPayrollRun path
    private PayrollComputationService wizard;        // 8-step wizard "Run" path
    private EmployeeRepository employeeRepository;
    private CompanySettingsRepository companySettingsRepo;

    @BeforeEach
    void setUp() {
        // ── Shared collaborators ──────────────────────────────────────────────
        employeeRepository                              = mock(EmployeeRepository.class);
        SalaryComponentRepository salaryComponentRepo   = mock(SalaryComponentRepository.class);
        companySettingsRepo                             = mock(CompanySettingsRepository.class);
        TaxDeclarationRepository taxDeclarationRepo     = mock(TaxDeclarationRepository.class);
        PtSlabRepository ptSlabRepository               = mock(PtSlabRepository.class);
        PayslipRepository payslipRepository             = mock(PayslipRepository.class);
        AttendanceRecordRepository attendanceRecordRepo = mock(AttendanceRecordRepository.class);
        PayPeriodCalculator payPeriodCalculator         = mock(PayPeriodCalculator.class);
        CycleCalculatorService cycleCalculatorService   = mock(CycleCalculatorService.class);
        SalaryDayCalculator salaryDayCalculator         = mock(SalaryDayCalculator.class);

        TaxCalculationService taxCalculationService     = new TaxCalculationService();
        PtSlabService ptSlabService                     = new PtSlabService(ptSlabRepository, org.mockito.Mockito.mock(com.ofps.service.TaxYearLockService.class), org.mockito.Mockito.mock(com.ofps.service.TaxAuditService.class));

        Employee emp = new Employee();
        emp.setEmployeeId(EMP);
        emp.setName("Parity Sample");
        emp.setSalary(BigDecimal.valueOf(GROSS));
        emp.setTaxRegime("NEW_REGIME");
        emp.setStatus("Active");

        when(employeeRepository.findByEmployeeId(EMP)).thenReturn(Optional.of(emp));
        when(salaryComponentRepo.findAll()).thenReturn(Collections.emptyList()); // → default %
        when(companySettingsRepo.findAll()).thenReturn(Collections.emptyList());  // → ceiling TRUE (policy default)
        when(taxDeclarationRepo.findByEmployeeIdAndFinancialYear(eq(EMP), anyString()))
                .thenReturn(Optional.empty());
        when(ptSlabRepository.findMatchingSlab(anyString(), anyString(), any()))
                .thenReturn(Optional.empty()); // → hardcoded AP fallback (gross 86k → ₹200)

        // generatePayslipForEmployee collaborators (full-month active employee, no LOP, no loan)
        when(payPeriodCalculator.getPayPeriodStart(3, YEAR)).thenReturn(LocalDate.of(2026, 2, 26));
        when(payPeriodCalculator.getPayPeriodEnd(3, YEAR)).thenReturn(LocalDate.of(2026, 3, 25));
        when(payPeriodCalculator.getActualWorkingDays(eq(3), eq(YEAR), any())).thenReturn(26);
        when(cycleCalculatorService.calculateCycleDays(3, YEAR)).thenReturn(28);
        when(cycleCalculatorService.calculateWorkingDays(eq(3), eq(YEAR), anyList())).thenReturn(24);
        when(salaryDayCalculator.calculateSalaryDay(eq(3), eq(YEAR), anyList()))
                .thenReturn(LocalDate.of(2026, 3, 31));
        when(attendanceRecordRepo.findByEmployeeId(EMP)).thenReturn(Collections.emptyList());
        when(attendanceRecordRepo.findByEmployeeIdAndAttendanceDateBetween(eq(EMP), any(), any()))
                .thenReturn(Collections.emptyList());
        when(payslipRepository.findByEmployeeIdAndMonthAndYear(EMP, MONTH, YEAR))
                .thenReturn(Optional.empty());
        when(payslipRepository.save(any(Payslip.class))).thenAnswer(inv -> inv.getArgument(0));

        payrollService = new PayrollService();
        ReflectionTestUtils.setField(payrollService, "payslipRepository", payslipRepository);
        ReflectionTestUtils.setField(payrollService, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(payrollService, "attendanceRecordRepository", attendanceRecordRepo);
        ReflectionTestUtils.setField(payrollService, "payPeriodCalculator", payPeriodCalculator);
        ReflectionTestUtils.setField(payrollService, "companySettingsRepository", companySettingsRepo);
        ReflectionTestUtils.setField(payrollService, "cycleCalculatorService", cycleCalculatorService);
        ReflectionTestUtils.setField(payrollService, "salaryDayCalculator", salaryDayCalculator);
        ReflectionTestUtils.setField(payrollService, "salaryComponentRepository", salaryComponentRepo);
        ReflectionTestUtils.setField(payrollService, "ptSlabService", ptSlabService);
        ReflectionTestUtils.setField(payrollService, "taxCalculationService", taxCalculationService);
        ReflectionTestUtils.setField(payrollService, "taxDeclarationRepository", taxDeclarationRepo);

        wizard = new PayrollComputationService();
        ReflectionTestUtils.setField(wizard, "employeeRepo", employeeRepository);
        ReflectionTestUtils.setField(wizard, "payrollService", payrollService);
        ReflectionTestUtils.setField(wizard, "compensationResolver",
                new CompensationResolver(org.mockito.Mockito.mock(com.ofps.repository.CompensationRequestRepository.class)));
    }

    @Test
    @DisplayName("Wizard engine — fixed %-of-gross split (REDESIGN.md §3.1), no CTC carve-out")
    void wizardEngineSplitsCorrectly() {
        // QA bug RUN-012 golden numbers: monthly gross ₹86,000, default structure
        // (no DB rows): Basic 40% / HRA 20% / Conv 11.25% / Medical 6.25% / Special = balance,
        // ALL of monthly gross — never of Basic, never carved down by employer PF.
        java.math.BigDecimal monthlyGross = new java.math.BigDecimal("86000.00");
        Employee emp = new Employee();
        emp.setEmployeeId(EMP);
        emp.setName("Gross Sample");
        emp.setTaxRegime("NEW_REGIME");
        emp.setStatus("Active");

        PayrollService.CoreComputation c = payrollService.computeCoreFromCtc(
                emp, monthlyGross, java.math.BigDecimal.ZERO, 31, 3, YEAR);

        // ── Earnings split — every component is a % of the FULL monthly gross ──
        assertThat(c.basic).isEqualByComparingTo("34400.00");    // 40% of gross
        assertThat(c.hra).isEqualByComparingTo("17200.00");      // 20% of gross
        assertThat(c.conveyance).isEqualByComparingTo("9675.00"); // 11.25% of gross
        assertThat(c.medical).isEqualByComparingTo("5375.00");   // 6.25% of gross
        assertThat(c.specialAllowance).isEqualByComparingTo("19350.00"); // 22.5% balancing

        // ── The stored monthly figure IS the gross — no CTC carve-out ────────
        assertThat(c.grossEarnings).isEqualByComparingTo(monthlyGross);
        assertThat(c.monthlyGross).isEqualByComparingTo(monthlyGross);

        // ── Employer PF is informational-only, never subtracted ──
        assertThat(c.employerPf).isEqualByComparingTo("1800.00");   // 12% × min(Basic,15k)

        // ── Earnings sum back to gross exactly ────────────────────────────────
        assertThat(c.basic.add(c.hra).add(c.conveyance).add(c.medical)
                        .add(c.specialAllowance).add(c.da))
                .isEqualByComparingTo(c.grossEarnings);

        // ── Employee deductions match the tester's expected payslip exactly ──
        assertThat(c.pf).isEqualByComparingTo("1800.00");             // capped
        assertThat(c.esi).isEqualByComparingTo("0.00");                // policy: zero
        assertThat(c.professionalTax).isEqualByComparingTo("200.00");  // AP slab, gross > 20k
        assertThat(c.lop).isEqualByComparingTo("0.00");                // no LOP days
    }

    @Test
    @DisplayName("SET-006: probationary employee gets PF = 0 through the wizard engine too")
    void probationEmployee_pfIsZeroThroughWizard() {
        java.math.BigDecimal monthlyGross = new java.math.BigDecimal("86000.00");
        Employee emp = new Employee();
        emp.setEmployeeId(EMP);
        emp.setName("Probation Sample");
        emp.setTaxRegime("NEW_REGIME");
        emp.setStatus("Probation");

        PayrollService.CoreComputation c = payrollService.computeCoreFromCtc(
                emp, monthlyGross, java.math.BigDecimal.ZERO, 31, 3, YEAR);

        // Settings default (pfDuringProbation=false) — no CompanySettings row in this
        // test, and isPfDuringProbationEnabled() defaults to false when none exists.
        assertThat(c.pf).isEqualByComparingTo("0.00");
        // PT-during-probation defaults to TRUE — unaffected unless explicitly toggled off.
        assertThat(c.professionalTax).isEqualByComparingTo("200.00");
        assertThat(c.basic).isEqualByComparingTo("34400.00");
    }

    private Employee activeWithType(String employmentType) {
        Employee emp = new Employee();
        emp.setEmployeeId(EMP);
        emp.setName("PF Eligibility Sample");
        emp.setTaxRegime("NEW_REGIME");
        emp.setStatus("Active");
        emp.setEmploymentType(employmentType);
        return emp;
    }

    @Test
    @DisplayName("BuG-003: an Intern gets PF = 0 by default (not PF-eligible unless the company opts interns in)")
    void intern_pfIsZeroByDefault() {
        PayrollService.CoreComputation c = payrollService.computeCoreFromCtc(
                activeWithType("Intern"), new java.math.BigDecimal("86000.00"), java.math.BigDecimal.ZERO, 31, 3, YEAR);
        assertThat(c.pf).isEqualByComparingTo("0.00");
        assertThat(c.employerPf).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("BuG-003: Settings › PF For Interns ON restores PF for an Intern")
    void intern_pfAppliesWhenCompanyOptsIn() {
        com.ofps.model.CompanySettings settings = new com.ofps.model.CompanySettings();
        settings.setPfForInterns(true);
        when(companySettingsRepo.findAll()).thenReturn(java.util.List.of(settings));
        PayrollService.CoreComputation c = payrollService.computeCoreFromCtc(
                activeWithType("Intern"), new java.math.BigDecimal("86000.00"), java.math.BigDecimal.ZERO, 31, 3, YEAR);
        assertThat(c.pf).isEqualByComparingTo("1800.00");
    }

    @Test
    @DisplayName("BuG-003: a Full-Time employee is unaffected by the intern rule")
    void fullTime_pfStillApplies() {
        PayrollService.CoreComputation c = payrollService.computeCoreFromCtc(
                activeWithType("Full-Time"), new java.math.BigDecimal("86000.00"), java.math.BigDecimal.ZERO, 31, 3, YEAR);
        assertThat(c.pf).isEqualByComparingTo("1800.00");
    }

    private Employee titled(String employmentType, String designation) {
        Employee emp = activeWithType(employmentType);
        emp.setDesignation(designation);
        return emp;
    }

    @Test
    @DisplayName("BuG-003: an employee titled Intern is not charged PF just because their type is still the default Full-Time")
    void internByDesignation_pfIsZeroEvenThoughTheTypeIsFullTime() {
        // The employee seeded as "Intern" was stored as Full-Time (the seeder reset the type on every start), so payroll
        // charged her PF although nothing on her record said she was anything but an intern.
        for (String type : new String[]{"Full-Time", null, ""}) {
            PayrollService.CoreComputation c = payrollService.computeCoreFromCtc(
                    titled(type, "Intern"), new java.math.BigDecimal("86000.00"), java.math.BigDecimal.ZERO, 31, 3, YEAR);
            assertThat(c.pf).as("PF for type '%s'", type).isEqualByComparingTo("0.00");
            assertThat(c.employerPf).as("employer PF for type '%s'", type).isEqualByComparingTo("0.00");
        }
    }

    @Test
    @DisplayName("BuG-003: PF For Interns ON also restores PF for an employee titled Intern")
    void internByDesignation_pfAppliesWhenCompanyOptsIn() {
        com.ofps.model.CompanySettings settings = new com.ofps.model.CompanySettings();
        settings.setPfForInterns(true);
        when(companySettingsRepo.findAll()).thenReturn(java.util.List.of(settings));
        PayrollService.CoreComputation c = payrollService.computeCoreFromCtc(
                titled("Full-Time", "Software Intern"), new java.math.BigDecimal("86000.00"), java.math.BigDecimal.ZERO, 31, 3, YEAR);
        assertThat(c.pf).isEqualByComparingTo("1800.00");
    }

    @Test
    @DisplayName("BuG-003: an employment type someone chose beats the designation, and 'Internal Auditor' is not an intern")
    void aChosenTypeAndAnUnrelatedTitleAreLeftAlone() {
        PayrollService.CoreComputation contract = payrollService.computeCoreFromCtc(
                titled("Contract", "Intern"), new java.math.BigDecimal("86000.00"), java.math.BigDecimal.ZERO, 31, 3, YEAR);
        assertThat(contract.pf).isEqualByComparingTo("1800.00");
        PayrollService.CoreComputation auditor = payrollService.computeCoreFromCtc(
                titled("Full-Time", "Internal Auditor"), new java.math.BigDecimal("86000.00"), java.math.BigDecimal.ZERO, 31, 3, YEAR);
        assertThat(auditor.pf).isEqualByComparingTo("1800.00");
    }

    @Test
    @DisplayName("Probation Policy › PT During Probation OFF also zeroes PT for a probationer")
    void probationEmployee_ptZeroWhenToggledOff() {
        com.ofps.model.CompanySettings settings = new com.ofps.model.CompanySettings();
        settings.setPtDuringProbation(false);
        when(companySettingsRepo.findAll()).thenReturn(java.util.List.of(settings));

        java.math.BigDecimal monthlyGross = new java.math.BigDecimal("86000.00");
        Employee emp = new Employee();
        emp.setEmployeeId(EMP);
        emp.setName("Probation Sample");
        emp.setTaxRegime("NEW_REGIME");
        emp.setStatus("Probation");

        PayrollService.CoreComputation c = payrollService.computeCoreFromCtc(
                emp, monthlyGross, java.math.BigDecimal.ZERO, 31, 3, YEAR);

        assertThat(c.professionalTax).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("ENGINE PARITY: the 8-step wizard \"Run\" produces IDENTICAL numbers to the "
            + "AdminPayrollRun path for the same employee + cycle")
    void wizardAndAdminPathAgreeExactly() {
        // Employee master must satisfy the real data contract: annualCtc = salary × 12
        // (see AddEmployeeWizard "Auto-calculated (12× gross)") — both paths then read
        // the SAME effective monthly gross.
        Employee emp = new Employee();
        emp.setEmployeeId(EMP);
        emp.setName("Parity Sample");
        emp.setSalary(BigDecimal.valueOf(GROSS));
        emp.setAnnualCtc(BigDecimal.valueOf(GROSS * 12));
        emp.setTaxRegime("NEW_REGIME");
        emp.setStatus("Active");
        when(employeeRepository.findByEmployeeId(EMP)).thenReturn(Optional.of(emp));

        Payslip adminSlip = payrollService.generatePayslipForEmployee(EMP, MONTH, YEAR, 0, 0);

        PayrollRun run = new PayrollRun();
        run.setMonth(MONTH);
        run.setYear(YEAR);
        PayrollAttendanceRecord att = new PayrollAttendanceRecord();
        att.setEmployeeId(EMP);
        att.setLopDays(0.0);
        PayrollRecord wizardRec = wizard.computeRecord(run, att, "CALENDAR_DAYS", 28);

        assertThat(wizardRec.getBasic()).isEqualByComparingTo(adminSlip.getBasicSalary());
        assertThat(wizardRec.getHra()).isEqualByComparingTo(adminSlip.getHra());
        assertThat(wizardRec.getConveyance()).isEqualByComparingTo(adminSlip.getConvenienceAllowance());
        assertThat(wizardRec.getMedical()).isEqualByComparingTo(adminSlip.getMedicalAllowance());
        assertThat(wizardRec.getSpecialAllowance()).isEqualByComparingTo(adminSlip.getSpecialAllowance());
        assertThat(wizardRec.getGrossEarnings()).isEqualByComparingTo(adminSlip.getGrossSalary());
        assertThat(wizardRec.getPf()).isEqualByComparingTo(adminSlip.getPf());
        assertThat(wizardRec.getProfessionalTax()).isEqualByComparingTo(adminSlip.getProfessionalTax());
        assertThat(wizardRec.getEsi()).isEqualByComparingTo(adminSlip.getEsi());
        assertThat(wizardRec.getTds()).isEqualByComparingTo(adminSlip.getTds());
        assertThat(wizardRec.getNetPay()).isEqualByComparingTo(adminSlip.getNetSalary());
    }
}
