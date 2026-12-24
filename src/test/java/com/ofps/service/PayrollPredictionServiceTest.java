package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.PtSlabRepository;
import com.ofps.repository.SalaryComponentRepository;
import com.ofps.repository.TaxDeclarationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The two guarantees the explainable forecast sells to a skeptic:
 *   1. ENGINE PARITY — the per-employee forecast equals what the REAL payroll
 *      engine (computeCoreFromCtc) produces for the same inputs.
 *   2. EXACT RECONCILIATION — baseline + joiners + exits + existing-staff
 *      changes + residual == forecast, to the rupee.
 * Pure unit test: real PayrollService math, mocked repositories.
 */
class PayrollPredictionServiceTest {

    private PayrollPredictionService svc;
    private com.ofps.repository.CompensationRequestRepository compRequests;
    private PayrollService payroll;
    private EmployeeRepository empRepo;
    private AttendanceRecordRepository attRepo;
    private PayrollRunRepository runRepo;
    private PayslipRepository payslipRepo;

    private Employee existing;   // was in the baseline run
    private Employee joiner;     // not in the baseline run

    @BeforeEach
    void setUp() {
        // Real engine with empty-config mocks (defaults: 40% basic, PF cap, AP PT, new-regime TDS)
        SalaryComponentRepository compRepo = mock(SalaryComponentRepository.class);
        CompanySettingsRepository settingsRepo = mock(CompanySettingsRepository.class);
        TaxDeclarationRepository taxDeclRepo = mock(TaxDeclarationRepository.class);
        PtSlabRepository ptSlabRepo = mock(PtSlabRepository.class);
        when(compRepo.findAll()).thenReturn(List.of());
        when(settingsRepo.findAll()).thenReturn(List.of());
        when(taxDeclRepo.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        when(ptSlabRepo.findMatchingSlab(anyString(), anyString(), any())).thenReturn(Optional.empty());

        payroll = new PayrollService();
        ReflectionTestUtils.setField(payroll, "salaryComponentRepository", compRepo);
        ReflectionTestUtils.setField(payroll, "companySettingsRepository", settingsRepo);
        ReflectionTestUtils.setField(payroll, "taxDeclarationRepository", taxDeclRepo);
        ReflectionTestUtils.setField(payroll, "ptSlabService", new PtSlabService(ptSlabRepo, org.mockito.Mockito.mock(com.ofps.service.TaxYearLockService.class), org.mockito.Mockito.mock(com.ofps.service.TaxAuditService.class)));
        ReflectionTestUtils.setField(payroll, "taxCalculationService", new TaxCalculationService());

        empRepo = mock(EmployeeRepository.class);
        attRepo = mock(AttendanceRecordRepository.class);
        runRepo = mock(PayrollRunRepository.class);
        payslipRepo = mock(PayslipRepository.class);

        svc = new PayrollPredictionService();
        ReflectionTestUtils.setField(svc, "employeeRepository", empRepo);
        ReflectionTestUtils.setField(svc, "attendanceRecordRepository", attRepo);
        ReflectionTestUtils.setField(svc, "payrollRunRepository", runRepo);
        ReflectionTestUtils.setField(svc, "payslipRepository", payslipRepo);
        ReflectionTestUtils.setField(svc, "payrollService", payroll);
        compRequests = mock(com.ofps.repository.CompensationRequestRepository.class);
        ReflectionTestUtils.setField(svc, "compensationResolver", new CompensationResolver(compRequests));
        ReflectionTestUtils.setField(svc, "payPeriodCalculator", new PayPeriodCalculator());

        existing = emp("EMP-1", "Asha", 1_200_000);
        joiner   = emp("EMP-2", "Ravi",   900_000);
        when(empRepo.findByStatus("Active")).thenReturn(List.of(existing, joiner));
        when(attRepo.findByDateRange(any(), any()))
                .thenReturn(List.of()); // no attendance history → predicted LOP 0

        // Baseline: one processed June 2026 run containing only EMP-1
        PayrollRun june = new PayrollRun();
        june.setMonth("June");
        june.setYear(2026);
        june.setStatus(PayrollRunStatus.PAID);
        june.setTotalNetPay(Money.of("70000"));
        when(runRepo.findAll()).thenReturn(List.of(june));

        Payslip baseSlip = new Payslip();
        baseSlip.setEmployeeId("EMP-1");
        baseSlip.setEmployeeName("Asha");
        baseSlip.setNetSalary(Money.of("70000"));
        baseSlip.setLop(Money.zero());
        when(payslipRepo.findByMonthAndYear("June", 2026)).thenReturn(List.of(baseSlip));
    }

    /** The forecast reads the whole window in ONE query and groups it by employee: {@code perEmployee} rows each. */
    private static List<com.ofps.model.AttendanceRecord> history(String status, int perEmployee) {
        List<com.ofps.model.AttendanceRecord> out = new java.util.ArrayList<>();
        for (String id : List.of("EMP-1", "EMP-2")) {
            for (int i = 0; i < perEmployee; i++) {
                com.ofps.model.AttendanceRecord r = new com.ofps.model.AttendanceRecord();
                r.setEmployeeId(id);
                r.setStatus(status);
                out.add(r);
            }
        }
        return out;
    }

    private Employee emp(String id, String name, double annualCtc) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(name);
        e.setStatus("Active");
        e.setIsDeleted(false);
        e.setAnnualCtc(BigDecimal.valueOf(annualCtc));
        e.setTaxRegime("NEW_REGIME");
        return e;
    }

    @Test
    @DisplayName("ENGINE PARITY: each forecast line equals the real payroll engine's output")
    void perEmployeeForecast_matchesRealEngine() {
        Map<String, Object> res = svc.predictPayroll("August", 2026);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) res.get("perEmployee");
        assertThat(rows).hasSize(2);

        for (Map<String, Object> row : rows) {
            Employee e = row.get("employeeId").equals("EMP-1") ? existing : joiner;
            BigDecimal monthlyCtc = Money.of(e.getAnnualCtc()
                    .divide(BigDecimal.valueOf(12), Money.MC));
            PayrollService.CoreComputation core = payroll.computeCoreFromCtc(
                    e, monthlyCtc, BigDecimal.ZERO, 31, 8, 2026);
            long expectedNet = Math.round(
                    Money.dbl(core.grossEarnings) - Money.dbl(core.statutoryDeductions));
            assertThat(((Number) row.get("predictedNet")).longValue())
                    .as("net for %s must equal the live engine's math", e.getEmployeeId())
                    .isEqualTo(expectedNet);
            assertThat(((Number) row.get("pf")).longValue())
                    .isEqualTo(Math.round(Money.dbl(core.pf)));
        }
    }

    /** The August 2026 cycle is 21-Jul..20-Aug (31 days). */
    private void useAugustCycle() {
        PayPeriodCalculator calc = mock(PayPeriodCalculator.class);
        when(calc.getPayPeriodStart(8, 2026)).thenReturn(java.time.LocalDate.of(2026, 7, 21));
        when(calc.getPayPeriodEnd(8, 2026)).thenReturn(java.time.LocalDate.of(2026, 8, 20));
        ReflectionTestUtils.setField(payroll, "payPeriodCalculator", calc);
    }

    @Test
    @DisplayName("A joiner mid-way through the target cycle is forecast for the days employed, like the real run (20/31)")
    void joinerMidCycle_isForecastForTheDaysEmployed() {
        useAugustCycle();
        joiner.setJoinDate(java.time.LocalDate.of(2026, 8, 1));            // 20 of the 31 days

        Map<String, Object> res = svc.predictPayroll("August", 2026);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) res.get("perEmployee");
        Map<String, Object> joinerRow = rows.stream().filter(r -> "EMP-2".equals(r.get("employeeId"))).findFirst().orElseThrow();
        Map<String, Object> existingRow = rows.stream().filter(r -> "EMP-1".equals(r.get("employeeId"))).findFirst().orElseThrow();
        assertThat(((Number) joinerRow.get("monthlyGross")).longValue()).isEqualTo(48_387L);     // 75,000 x 20/31
        assertThat(((Number) existingRow.get("monthlyGross")).longValue()).isEqualTo(100_000L);  // unchanged
    }

    @Test
    @DisplayName("Someone who joins after the target cycle ends, or left before it began, is not in that forecast")
    void notEmployedInTheTargetCycle_isLeftOut() {
        useAugustCycle();
        joiner.setJoinDate(java.time.LocalDate.of(2026, 8, 21));           // the day after the cycle ends

        Map<String, Object> res = svc.predictPayroll("August", 2026);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) res.get("perEmployee");
        assertThat(rows).extracting(r -> r.get("employeeId")).containsExactly("EMP-1");
        assertThat(((Number) res.get("totalEmployees")).intValue()).isEqualTo(1);
    }

    @Test
    @DisplayName("EXACT RECONCILIATION: the DISPLAYED waterfall rows sum to the forecast, to the rupee")
    void driverWaterfall_reconcilesExactly() {
        Map<String, Object> res = svc.predictPayroll("August", 2026);

        @SuppressWarnings("unchecked")
        Map<String, Object> d = (Map<String, Object>) res.get("drivers");
        assertThat(d).isNotNull();
        assertThat(d.get("baselineLabel")).isEqualTo("June 2026");

        long baseline = num(d.get("baselineNet"));
        long joiners  = num(((Map<?, ?>) d.get("newJoiners")).get("amount"));
        long exits    = num(((Map<?, ?>) d.get("exits")).get("amount"));
        long existingDelta = num(((Map<?, ?>) d.get("existingStaffChanges")).get("amount"));
        long residual = num(d.get("baselineReconciliation"));
        long forecast = num(d.get("forecastNet"));

        // EXACT — the residual is computed on the rounded (displayed) figures,
        // so what the reader sees always sums precisely. No ±1 rounding wiggle.
        assertThat(baseline + joiners + exits + existingDelta + residual)
                .as("displayed waterfall rows must sum EXACTLY to the displayed forecast")
                .isEqualTo(forecast);

        // Ravi is a new joiner (no June payslip); Asha is existing staff.
        assertThat(((Map<?, ?>) d.get("newJoiners")).get("count")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<String> joinerNames = (List<String>) ((Map<?, ?>) d.get("newJoiners")).get("names");
        assertThat(joinerNames).contains("Ravi");
        assertThat(res.get("predictedTotalNetPay")).isEqualTo(forecast);
    }

    @Test
    @DisplayName("LOP model honours the paid-leave contract: 'Absent' never predicts a pay cut; 'LOP' does")
    void lopModel_absentIsPaidLeave() {
        // 6 Absent days over the window → the real run would NOT deduct → predicted LOP 0.
        com.ofps.model.AttendanceRecord absent = new com.ofps.model.AttendanceRecord();
        absent.setStatus("Absent");
        when(attRepo.findByDateRange(any(), any())).thenReturn(history("Absent", 6));

        Map<String, Object> res = svc.predictPayroll("August", 2026);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) res.get("perEmployee");
        assertThat(rows).allSatisfy(r -> {
            assertThat(((Number) r.get("predictedLopDays")).intValue())
                    .as("Absent = allocated paid leave — must not be forecast as LOP").isZero();
            assertThat(((Number) r.get("lopAmount")).longValue()).isZero();
        });

        // 6 explicit LOP days over 3 months → avg 2 LOP days predicted, with a real amount.
        com.ofps.model.AttendanceRecord lop = new com.ofps.model.AttendanceRecord();
        lop.setStatus("LOP");
        when(attRepo.findByDateRange(any(), any())).thenReturn(history("LOP", 6));

        Map<String, Object> res2 = svc.predictPayroll("August", 2026);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows2 = (List<Map<String, Object>>) res2.get("perEmployee");
        assertThat(rows2).allSatisfy(r -> {
            assertThat(((Number) r.get("predictedLopDays")).intValue()).isEqualTo(2);
            assertThat(((Number) r.get("lopAmount")).longValue()).isPositive();
        });
    }

    @Test
    @DisplayName("A raise approved for a LATER cycle does not lift this cycle's forecast (the CTC that applied to the cycle is used)")
    void aRaiseEffectiveAfterTheForecastCycle_doesNotLiftIt() {
        existing.setAnnualCtc(new BigDecimal("1500000"));                    // the employee row already carries the raise
        com.ofps.model.CompensationRequest raise = new com.ofps.model.CompensationRequest();
        raise.setKind(com.ofps.model.CompensationRequest.Kind.INCREMENT);
        raise.setOldAnnualCtc(new BigDecimal("1200000"));
        raise.setNewAnnualCtc(new BigDecimal("1500000"));
        raise.setEffectiveFrom(java.time.LocalDate.of(2026, 8, 21));         // from the SEPTEMBER pay cycle
        when(compRequests.firstApprovedIncrementAfter("EMP-1", java.time.LocalDate.of(2026, 7, 21)))
                .thenReturn(Optional.of(raise));                             // the August cycle opens 21-Jul: before the raise

        Map<String, Object> res = svc.predictPayroll("August", 2026);

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) res.get("perEmployee");
        Map<String, Object> asha = rows.stream().filter(r -> "EMP-1".equals(r.get("employeeId"))).findFirst().orElseThrow();
        assertThat(((Number) asha.get("monthlyGross")).longValue()).isEqualTo(100_000L);     // 1,200,000 / 12, not 1,500,000 / 12
    }

    @Test
    @DisplayName("Per-employee row math closes: Gross − PF − ESI − PT − TDS − LOP = Net")
    void perEmployeeRow_identityCloses() {
        Map<String, Object> res = svc.predictPayroll("August", 2026);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) res.get("perEmployee");
        for (Map<String, Object> r : rows) {
            long lhs = num(r.get("monthlyGross")) - num(r.get("pf")) - num(r.get("esi"))
                    - num(r.get("pt")) - num(r.get("tds")) - num(r.get("lopAmount"));
            assertThat(lhs)
                    .as("row identity for %s (a reader must be able to verify by hand)", r.get("employeeId"))
                    .isCloseTo(num(r.get("predictedNet")), org.assertj.core.data.Offset.offset(1L));
            assertThat(r.get("taxRegime")).isIn("OLD", "NEW");
        }
    }

    @Test
    @DisplayName("Baseline falls back to the LATEST processed run, never a phantom ₹0 month")
    void baseline_isLatestProcessedRun() {
        Map<String, Object> res = svc.predictPayroll("August", 2026);
        @SuppressWarnings("unchecked")
        Map<String, Object> comp = (Map<String, Object>) res.get("comparedToLastMonth");
        // July 2026 has no run — the comparison must anchor to June, not report vs 0.
        assertThat(comp.get("baselineLabel")).isEqualTo("June 2026 (last processed)");
        assertThat(num(comp.get("lastMonthNetPay"))).isEqualTo(70000L);
        assertThat(comp.get("trend")).isIn("UP", "DOWN", "SAME");
    }

    @Test
    @DisplayName("Confidence is honest: bounded 30–95 with concrete reasons")
    void confidence_isBoundedWithReasons() {
        Map<String, Object> res = svc.predictPayroll("August", 2026);
        @SuppressWarnings("unchecked")
        Map<String, Object> conf = (Map<String, Object>) res.get("confidence");
        int score = ((Number) conf.get("score")).intValue();
        assertThat(score).isBetween(30, 95);
        assertThat((List<?>) conf.get("reasons")).isNotEmpty();
        // 5 methodology steps, not 6 — the loan-schedule forecast step was removed along
        // with the rest of the Loan/Advance feature (2026-09-02).
        assertThat(res.get("methodology")).asList().hasSize(5);
    }

    private long num(Object o) { return ((Number) o).longValue(); }
}
