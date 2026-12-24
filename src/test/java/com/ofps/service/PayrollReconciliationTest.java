package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.AttendanceRecord;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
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
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The headline guarantee of the BigDecimal migration: a payslip reconciles BY CONSTRUCTION.
 * For an LOP slip (gross ₹86,000, 2 LOP days in a 30-day month → LOP ₹5,733.33), the
 * printed net must equal gross − totalDeductions to the paise, with NO sub-rupee gap —
 * because net is computed at scale 2 with no independent whole-rupee rounding.
 */
class PayrollReconciliationTest {

    private static final String EMP   = "EMP-RECON-1";
    private static final String MONTH = "November";   // 30 calendar days
    private static final int    YEAR  = 2026;
    private static final double GROSS = 86_000.0;

    private PayrollService payrollService;

    @BeforeEach
    void setUp() {
        EmployeeRepository employeeRepository           = mock(EmployeeRepository.class);
        SalaryComponentRepository salaryComponentRepo   = mock(SalaryComponentRepository.class);
        CompanySettingsRepository companySettingsRepo   = mock(CompanySettingsRepository.class);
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
        emp.setName("Reconcile Sample");
        emp.setSalary(BigDecimal.valueOf(GROSS));
        emp.setTaxRegime("NEW_REGIME");
        emp.setStatus("Active");

        when(employeeRepository.findByEmployeeId(EMP)).thenReturn(Optional.of(emp));
        when(salaryComponentRepo.findAll()).thenReturn(List.of());
        when(companySettingsRepo.findAll()).thenReturn(List.of());
        when(taxDeclarationRepo.findByEmployeeIdAndFinancialYear(eq(EMP), anyString()))
                .thenReturn(Optional.empty());
        when(ptSlabRepository.findMatchingSlab(anyString(), anyString(), any()))
                .thenReturn(Optional.empty());

        when(payPeriodCalculator.getPayPeriodStart(11, YEAR)).thenReturn(LocalDate.of(2026, 10, 26));
        when(payPeriodCalculator.getPayPeriodEnd(11, YEAR)).thenReturn(LocalDate.of(2026, 11, 25));
        when(payPeriodCalculator.getActualWorkingDays(eq(11), eq(YEAR), any())).thenReturn(26);
        when(payPeriodCalculator.isWorkingDay(any())).thenReturn(true);
        when(cycleCalculatorService.calculateCycleDays(11, YEAR)).thenReturn(31);
        when(cycleCalculatorService.calculateWorkingDays(eq(11), eq(YEAR), anyList())).thenReturn(26);
        when(salaryDayCalculator.calculateSalaryDay(eq(11), eq(YEAR), anyList()))
                .thenReturn(LocalDate.of(2026, 11, 30));

        // No approved cycle aggregate → fall through to daily Absent records (2 LOP days)
        when(attendanceRecordRepo.findByEmployeeId(EMP)).thenReturn(List.of());
        when(attendanceRecordRepo.findByEmployeeIdAndAttendanceDateBetween(eq(EMP), any(), any()))
                .thenReturn(List.of(
                        absent(LocalDate.of(2026, 11, 2)),
                        absent(LocalDate.of(2026, 11, 3))));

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
    }

    private static AttendanceRecord absent(LocalDate date) {
        AttendanceRecord r = new AttendanceRecord();
        r.setStatus("Absent");
        r.setAttendanceDate(date);
        return r;
    }

    @Test
    @DisplayName("LOP slip reconciles to the paise: net == gross − totalDeductions, no gap")
    void lopSlipReconciles() {
        Payslip slip = payrollService.generatePayslipForEmployee(EMP, MONTH, YEAR, 26, 0);

        // LOP fired: 86000 / 30 × 2 = 5733.33 -> 5733 (whole rupee)
        assertThat(slip.getLopDays()).isEqualTo(2);
        assertThat(slip.getLop()).isEqualByComparingTo("5733.00");

        // Reconciliation BY CONSTRUCTION — exact, NO gap.
        BigDecimal expectedNet = Money.sub(slip.getGrossSalary(), slip.getTotalDeductions());
        assertThat(slip.getNetSalary()).isEqualByComparingTo(expectedNet);

        // And the displayed (scale-2) figures tie out exactly.
        assertThat(slip.getNetSalary().scale()).isEqualTo(2);
        assertThat(Money.add(slip.getNetSalary(), slip.getTotalDeductions()))
                .isEqualByComparingTo(slip.getGrossSalary());

        // Sanity on the documented numbers (REDESIGN §3.2, FY 2025-26):
        //   pf  = min(12% × basic 34,400, 1,800) = 1,800
        //   tds = 0 — annual 10.32L − 75k std = 9.57L taxable ≤ 12L → §87A rebate
        // totalDeductions = 1800 + 0 + 200 + 0 + 5733 = 7733 → net = 78267
        assertThat(slip.getGrossSalary()).isEqualByComparingTo("86000.00");
        assertThat(slip.getTotalDeductions()).isEqualByComparingTo("7733.00");
        assertThat(slip.getNetSalary()).isEqualByComparingTo("78267.00");
    }
}
