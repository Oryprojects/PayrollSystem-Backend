package com.ofps.service;

import com.ofps.dto.payroll.DepartmentPayrollSummaryDTO;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link PayrollComputationService#getDepartmentSummary(UUID)} feeds the Manager Panel's
 * Department Payroll Summary page — it must aggregate the SAME per-employee numbers the
 * payroll register already shows (single source of truth, CLAUDE.md §6.1/§15), grouped by
 * {@code Employee.department}.
 */
class PayrollComputationServiceTest {

    private static final UUID RUN_ID = UUID.randomUUID();

    private PayrollComputationService svc;
    private PayrollRecordRepository recordRepository;
    private EmployeeRepository employeeRepo;

    @BeforeEach
    void setUp() {
        recordRepository = mock(PayrollRecordRepository.class);
        employeeRepo = mock(EmployeeRepository.class);
        PayrollRunRepository runRepository = mock(PayrollRunRepository.class);
        PayrollRunService runService = mock(PayrollRunService.class);
        // previousRunNetByEmployee swallows failures internally — an unmocked getActiveRun
        // throwing is fine, it just means no month-on-month comparison is attached.
        when(runService.getActiveRun(RUN_ID)).thenThrow(new RuntimeException("no active run in this test"));

        svc = new PayrollComputationService();
        ReflectionTestUtils.setField(svc, "recordRepository", recordRepository);
        ReflectionTestUtils.setField(svc, "employeeRepo", employeeRepo);
        ReflectionTestUtils.setField(svc, "runRepository", runRepository);
        ReflectionTestUtils.setField(svc, "runService", runService);
    }

    private PayrollRecord record(String empId, BigDecimal gross, BigDecimal deductions,
                                  BigDecimal net, BigDecimal lopAmount, double lopDays) {
        PayrollRecord r = new PayrollRecord();
        r.setEmployeeId(empId);
        r.setGrossEarnings(gross);
        r.setTotalDeductions(deductions);
        r.setNetPay(net);
        r.setLopAmount(lopAmount);
        r.setLopDays(lopDays);
        return r;
    }

    private Employee employee(String empId, String name, String department) {
        Employee e = new Employee();
        e.setEmployeeId(empId);
        e.setName(name);
        e.setDepartment(department);
        return e;
    }

    @Test
    @DisplayName("aggregates headcount, gross, deductions, net and LOP per department")
    void getDepartmentSummary_aggregatesByDepartment() {
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of(
                record("EMP-1", new BigDecimal("50000"), new BigDecimal("8000"), new BigDecimal("42000"), BigDecimal.ZERO, 0),
                record("EMP-2", new BigDecimal("60000"), new BigDecimal("9500"), new BigDecimal("50500"), new BigDecimal("1000"), 1),
                record("EMP-3", new BigDecimal("45000"), new BigDecimal("7000"), new BigDecimal("38000"), BigDecimal.ZERO, 0)
        ));
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", "A", "Engineering")));
        when(employeeRepo.findByEmployeeId("EMP-2")).thenReturn(Optional.of(employee("EMP-2", "B", "Engineering")));
        when(employeeRepo.findByEmployeeId("EMP-3")).thenReturn(Optional.of(employee("EMP-3", "C", "Sales")));

        List<DepartmentPayrollSummaryDTO> summary = svc.getDepartmentSummary(RUN_ID);

        assertThat(summary).hasSize(2);
        DepartmentPayrollSummaryDTO engineering = summary.stream()
                .filter(d -> d.getDepartment().equals("Engineering")).findFirst().orElseThrow();
        assertThat(engineering.getEmployeeCount()).isEqualTo(2);
        assertThat(engineering.getTotalGross()).isEqualByComparingTo("110000.00");
        assertThat(engineering.getTotalDeductions()).isEqualByComparingTo("17500.00");
        assertThat(engineering.getTotalNet()).isEqualByComparingTo("92500.00");
        assertThat(engineering.getTotalLopAmount()).isEqualByComparingTo("1000.00");
        assertThat(engineering.getTotalLopDays()).isEqualTo(1);

        DepartmentPayrollSummaryDTO sales = summary.stream()
                .filter(d -> d.getDepartment().equals("Sales")).findFirst().orElseThrow();
        assertThat(sales.getEmployeeCount()).isEqualTo(1);
        assertThat(sales.getTotalNet()).isEqualByComparingTo("38000.00");
    }

    @Test
    @DisplayName("limited to the given employees: totals only count them (manager's direct reports)")
    void getDepartmentSummary_limitedToGivenEmployees() {
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of(
                record("EMP-1", new BigDecimal("50000"), new BigDecimal("8000"), new BigDecimal("42000"), BigDecimal.ZERO, 0),
                record("EMP-2", new BigDecimal("60000"), new BigDecimal("9500"), new BigDecimal("50500"), BigDecimal.ZERO, 0)
        ));
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", "A", "Engineering")));
        when(employeeRepo.findByEmployeeId("EMP-2")).thenReturn(Optional.of(employee("EMP-2", "B", "Engineering")));

        List<DepartmentPayrollSummaryDTO> summary = svc.getDepartmentSummary(RUN_ID, java.util.Set.of("EMP-1"));

        assertThat(summary).hasSize(1);
        assertThat(summary.get(0).getEmployeeCount()).isEqualTo(1);
        assertThat(summary.get(0).getTotalNet()).isEqualByComparingTo("42000.00");
        assertThat(svc.getDepartmentSummary(RUN_ID, java.util.Set.of())).isEmpty();
    }

    @Test
    @DisplayName("returns an empty list for a run with no records")
    void getDepartmentSummary_emptyRunReturnsEmptyList() {
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of());

        List<DepartmentPayrollSummaryDTO> summary = svc.getDepartmentSummary(RUN_ID);

        assertThat(summary).isEmpty();
    }

    @Test
    @DisplayName("a missing employee record falls back to the register's own placeholder")
    void getDepartmentSummary_missingEmployeeUsesRegisterPlaceholder() {
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of(
                record("EMP-9", new BigDecimal("30000"), new BigDecimal("5000"), new BigDecimal("25000"), BigDecimal.ZERO, 0)
        ));
        when(employeeRepo.findByEmployeeId("EMP-9")).thenReturn(Optional.empty());

        List<DepartmentPayrollSummaryDTO> summary = svc.getDepartmentSummary(RUN_ID);

        // getPayrollRegister() already fills in "—" for a record with no matching employee;
        // this just confirms the aggregation doesn't crash or silently drop that row.
        assertThat(summary).hasSize(1);
        assertThat(summary.get(0).getDepartment()).isEqualTo("—");
        assertThat(summary.get(0).getEmployeeCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("the register flags the first month on a revised salary, for Admin to see, and only for the person it belongs to")
    void getPayrollRegister_flagsTheFirstRevisedMonth() {
        PayrollRun run = new PayrollRun();
        run.setId(RUN_ID);
        run.setCycleStart(java.time.LocalDate.of(2026, 8, 21));
        PayrollRunRepository runs = (PayrollRunRepository) ReflectionTestUtils.getField(svc, "runRepository");
        when(runs.findById(RUN_ID)).thenReturn(Optional.of(run));
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of(
                record("EMP-1", new BigDecimal("75000"), new BigDecimal("8000"), new BigDecimal("67000"), BigDecimal.ZERO, 0),
                record("EMP-2", new BigDecimal("60000"), new BigDecimal("9500"), new BigDecimal("50500"), BigDecimal.ZERO, 0)));
        when(employeeRepo.findAll()).thenReturn(List.of(employee("EMP-1", "A", "Engineering"), employee("EMP-2", "B", "Engineering")));
        SalaryRevisedMarker marker = org.mockito.Mockito.mock(SalaryRevisedMarker.class);
        SalaryRevisedMarker.Revised revised = new SalaryRevisedMarker.Revised("SEP 2026", new BigDecimal("60000"),
                new BigDecimal("75000"), false, null, null);
        when(marker.forRun(org.mockito.ArgumentMatchers.eq(run), org.mockito.ArgumentMatchers.any())).thenReturn(java.util.Map.of("EMP-1", revised));
        ReflectionTestUtils.setField(svc, "salaryRevisedMarker", marker);

        List<com.ofps.dto.payroll.PayrollRegisterRowDTO> rows = svc.getPayrollRegister(RUN_ID);

        assertThat(rows).extracting(com.ofps.dto.payroll.PayrollRegisterRowDTO::getEmployeeId).containsExactly("EMP-1", "EMP-2");
        assertThat(rows.get(0).getSalaryRevised()).isEqualTo(revised);
        assertThat(rows.get(1).getSalaryRevised()).isNull();
    }

    @Test
    @DisplayName("the register carries the employer contributions beside the pay, without touching gross or net")
    void getPayrollRegister_carriesEmployerContributionsApart() {
        PayrollRecord rec = record("EMP-1", new BigDecimal("30000"), new BigDecimal("2000"), new BigDecimal("28000"), BigDecimal.ZERO, 0);
        rec.setEmployerPf(new BigDecimal("1440.00"));
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of(rec));
        when(employeeRepo.findAll()).thenReturn(List.of(employee("EMP-1", "A", "Engineering")));

        com.ofps.dto.payroll.PayrollRegisterRowDTO row = svc.getPayrollRegister(RUN_ID).get(0);

        assertThat(row.getEmployerPf()).isEqualByComparingTo("1440.00");
        assertThat(row.getEmployerEsi()).isEqualByComparingTo("0");
        assertThat(row.getGrossEarnings()).isEqualByComparingTo("30000");
        assertThat(row.getNetPay()).isEqualByComparingTo("28000");
    }

    @Test
    @DisplayName("an employee found with a blank department falls back to 'Unassigned'")
    void getDepartmentSummary_blankDepartmentFallsBackToUnassigned() {
        when(recordRepository.findByRunId(RUN_ID)).thenReturn(List.of(
                record("EMP-8", new BigDecimal("30000"), new BigDecimal("5000"), new BigDecimal("25000"), BigDecimal.ZERO, 0)
        ));
        when(employeeRepo.findByEmployeeId("EMP-8")).thenReturn(Optional.of(employee("EMP-8", "D", null)));

        List<DepartmentPayrollSummaryDTO> summary = svc.getDepartmentSummary(RUN_ID);

        assertThat(summary).hasSize(1);
        assertThat(summary.get(0).getDepartment()).isEqualTo("Unassigned");
    }
}
