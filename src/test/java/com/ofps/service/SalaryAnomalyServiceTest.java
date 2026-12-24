package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.Payslip;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA bugs found 2026-08-21 during Admin Dashboard testing of the Anomaly Radar:
 *
 * 1. The new-regime "Missing TDS" rebate threshold was a stale ₹7,00,000, while the real
 *    engine (TaxCalculationService.newRegimeTax) uses the FY 2025-26 §87A rebate ceiling of
 *    ₹12,00,000 — an employee legitimately paying ₹0 TDS between ₹7L-₹12L taxable income was
 *    falsely flagged as a CRITICAL "Section 192 violation."
 * 2. When no PayrollRun exists yet for the requested month/year, the service used to fall
 *    back to "the latest run overall" (e.g. last month's PAID run) to decide
 *    payrollFinalized/payrollComputed — flooding every active employee with a false
 *    "Missing Payslip" warning before that month's payroll had even been initiated.
 */
class SalaryAnomalyServiceTest {

    private SalaryAnomalyService service;
    private EmployeeRepository employeeRepository;
    private PayslipRepository payslipRepository;
    private PayrollRunRepository payrollRunRepository;
    private PayrollRecordRepository recordRepository;

    private Employee activeEmployee(String id, String name) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(name);
        e.setStatus("Active");
        return e;
    }

    private Payslip payslip(String empId, String regime, double annualTaxable, double tds, double net) {
        Payslip p = new Payslip();
        p.setEmployeeId(empId);
        p.setTaxRegime(regime);
        p.setAnnualTaxableIncome(BigDecimal.valueOf(annualTaxable));
        p.setTds(BigDecimal.valueOf(tds));
        p.setNetSalary(BigDecimal.valueOf(net));
        p.setGrossSalary(BigDecimal.valueOf(net + tds));
        p.setPf(BigDecimal.ZERO);
        p.setEsi(BigDecimal.ZERO);
        p.setLopDays(0.0);
        return p;
    }

    private void wire(List<Employee> activeEmployees, List<Payslip> currentPayslips,
            Optional<PayrollRun> runForPeriod, List<PayrollRun> allRuns) {
        employeeRepository = mock(EmployeeRepository.class);
        when(employeeRepository.findByStatus("Active")).thenReturn(activeEmployees);

        payslipRepository = mock(PayslipRepository.class);
        when(payslipRepository.findByMonthAndYear("August", 2026)).thenReturn(currentPayslips);
        when(payslipRepository.findByMonthAndYear("July", 2026)).thenReturn(List.of());

        payrollRunRepository = mock(PayrollRunRepository.class);
        when(payrollRunRepository.findByMonthAndYear("August", 2026)).thenReturn(runForPeriod);
        when(payrollRunRepository.findAllOrderByYearDesc()).thenReturn(allRuns);

        recordRepository = mock(PayrollRecordRepository.class);
        when(recordRepository.findByRunId(org.mockito.ArgumentMatchers.any())).thenReturn(List.of());

        service = new SalaryAnomalyService();
        ReflectionTestUtils.setField(service, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(service, "payslipRepository", payslipRepository);
        ReflectionTestUtils.setField(service, "payrollRunRepository", payrollRunRepository);
        ReflectionTestUtils.setField(service, "recordRepository", recordRepository);
    }

    @SuppressWarnings("unchecked")
    private List<String> anomalyTypesFor(Map<String, Object> result, String empId) {
        List<Map<String, Object>> anomalies = (List<Map<String, Object>>) result.get("anomalies");
        return anomalies.stream()
                .filter(a -> empId.equals(a.get("employeeId")))
                .map(a -> (String) a.get("anomalyType"))
                .toList();
    }

    @Test
    void newRegimeZeroTds_betweenSevenAndTwelveLakh_isNotFlagged() {
        Employee emp = activeEmployee("EMP-1", "Asha");
        Payslip slip = payslip("EMP-1", "NEW_REGIME", 900_000.0, 0.0, 75_000.0); // 9L taxable, legitimately ₹0 TDS
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        run.setStatus(PayrollRunStatus.PAID);
        wire(List.of(emp), List.of(slip), Optional.of(run), List.of(run));

        Map<String, Object> result = service.fetchAnomalies("August", 2026);

        assertThat(anomalyTypesFor(result, "EMP-1")).doesNotContain("Missing TDS");
    }

    @Test
    void newRegimeZeroTds_aboveTwelveLakh_isStillFlagged() {
        Employee emp = activeEmployee("EMP-2", "Ravi");
        Payslip slip = payslip("EMP-2", "NEW_REGIME", 1_300_000.0, 0.0, 100_000.0); // 13L taxable, ₹0 TDS is a real violation
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        run.setStatus(PayrollRunStatus.PAID);
        wire(List.of(emp), List.of(slip), Optional.of(run), List.of(run));

        Map<String, Object> result = service.fetchAnomalies("August", 2026);

        assertThat(anomalyTypesFor(result, "EMP-2")).contains("Missing TDS");
    }

    @Test
    void noRunForRequestedPeriod_doesNotBorrowAnUnrelatedRunAndFloodMissingPayslip() {
        Employee emp = activeEmployee("EMP-3", "Kiran");
        // Last month's run is PAID, but nothing exists yet for the requested month (August).
        PayrollRun lastMonthRun = new PayrollRun();
        lastMonthRun.setId(UUID.randomUUID());
        lastMonthRun.setMonth("July");
        lastMonthRun.setYear(2026);
        lastMonthRun.setStatus(PayrollRunStatus.PAID);

        wire(List.of(emp), List.of(), Optional.empty(), List.of(lastMonthRun));

        Map<String, Object> result = service.fetchAnomalies("August", 2026);

        assertThat(anomalyTypesFor(result, "EMP-3"))
                .doesNotContain("Missing Payslip", "Missing Payroll Record");
        assertThat(result.get("criticalCount")).isEqualTo(0);
        assertThat(result.get("warningCount")).isEqualTo(0);
    }
}
