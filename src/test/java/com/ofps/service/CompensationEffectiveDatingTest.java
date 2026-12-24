package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.CompanyHolidayRepository;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PtSlabRepository;
import com.ofps.repository.SalaryComponentRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.service.calc.LopCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * An approved increment changes the employee row at once but takes effect from its own pay cycle. Driven through the real pay-run
 * path ({@code PayrollComputationService.computeRecord}) and the real engine, so what is asserted is the gross a cycle is actually
 * computed at: a cycle that opened before the raise still pays the old CTC (the one still open, or an old month being
 * reprocessed), the effective cycle and every later one pay the new.
 *
 * <p>Priya: 720,000 -> 900,000 a year (60,000 -> 75,000 a month) from the SEPTEMBER 2026 pay cycle (opens 21-Aug).
 */
class CompensationEffectiveDatingTest {

    private static final LocalDate RAISE_EFFECTIVE = LocalDate.of(2026, 8, 21);

    private PayrollComputationService wizard;
    private Employee priya;

    @BeforeEach
    void setUp() {
        SalaryComponentRepository compRepo = mock(SalaryComponentRepository.class);
        CompanySettingsRepository settingsRepo = mock(CompanySettingsRepository.class);
        TaxDeclarationRepository taxDeclRepo = mock(TaxDeclarationRepository.class);
        PtSlabRepository ptSlabRepo = mock(PtSlabRepository.class);
        when(compRepo.findAll()).thenReturn(List.of());
        when(settingsRepo.findAll()).thenReturn(List.of());
        when(taxDeclRepo.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        when(ptSlabRepo.findMatchingSlab(anyString(), anyString(), any())).thenReturn(Optional.empty());

        PayrollService payroll = new PayrollService();
        ReflectionTestUtils.setField(payroll, "salaryComponentRepository", compRepo);
        ReflectionTestUtils.setField(payroll, "companySettingsRepository", settingsRepo);
        ReflectionTestUtils.setField(payroll, "taxDeclarationRepository", taxDeclRepo);
        ReflectionTestUtils.setField(payroll, "ptSlabService", new PtSlabService(ptSlabRepo,
                mock(TaxYearLockService.class), mock(TaxAuditService.class)));
        ReflectionTestUtils.setField(payroll, "taxCalculationService", new TaxCalculationService());
        ReflectionTestUtils.setField(payroll, "lopCalculator",
                new LopCalculator(mock(CompanySettingsRepository.class), mock(CompanyHolidayRepository.class)));

        priya = new Employee();
        priya.setEmployeeId("EMP-P");
        priya.setName("Priya");
        priya.setStatus("Active");
        priya.setTaxRegime("NEW_REGIME");
        priya.setJoinDate(LocalDate.of(2024, 1, 1));
        priya.setAnnualCtc(new BigDecimal("900000"));        // the row already carries the raise
        priya.setSalary(new BigDecimal("75000"));
        EmployeeRepository employeeRepo = mock(EmployeeRepository.class);
        when(employeeRepo.findByEmployeeId("EMP-P")).thenReturn(Optional.of(priya));

        // the approved increment, answered the way the repository does: earliest approved increment effective AFTER the cycle opened
        CompensationRequest raise = new CompensationRequest();
        raise.setKind(CompensationRequest.Kind.INCREMENT);
        raise.setOldAnnualCtc(new BigDecimal("720000"));
        raise.setNewAnnualCtc(new BigDecimal("900000"));
        raise.setEffectiveFrom(RAISE_EFFECTIVE);
        CompensationRequestRepository requests = mock(CompensationRequestRepository.class);
        when(requests.firstApprovedIncrementAfter(ArgumentMatchers.eq("EMP-P"), any(LocalDate.class)))
                .thenAnswer(i -> RAISE_EFFECTIVE.isAfter(i.getArgument(1)) ? Optional.of(raise) : Optional.empty());

        wizard = new PayrollComputationService();
        ReflectionTestUtils.setField(wizard, "employeeRepo", employeeRepo);
        ReflectionTestUtils.setField(wizard, "payrollService", payroll);
        ReflectionTestUtils.setField(wizard, "compensationResolver", new CompensationResolver(requests));
    }

    private PayrollRecord computeCycle(String month, int year, LocalDate start, LocalDate end, double lopDays) {
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        run.setMonth(month);
        run.setYear(year);
        run.setCycleStart(start);
        run.setCycleEnd(end);
        PayrollAttendanceRecord att = new PayrollAttendanceRecord();
        att.setEmployeeId("EMP-P");
        att.setLopDays(lopDays);
        att.setPresentDays(20.0);
        int calDays = (int) java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1;
        return wizard.computeRecord(run, att, "CALENDAR_DAYS", calDays);
    }

    private PayrollRecord august(double lop)    { return computeCycle("August", 2026, LocalDate.of(2026, 7, 21), LocalDate.of(2026, 8, 20), lop); }
    private PayrollRecord september(double lop) { return computeCycle("September", 2026, LocalDate.of(2026, 8, 21), LocalDate.of(2026, 9, 20), lop); }
    private PayrollRecord october(double lop)   { return computeCycle("October", 2026, LocalDate.of(2026, 9, 21), LocalDate.of(2026, 10, 20), lop); }

    @Test
    @DisplayName("the cycle before the effective cycle is computed at the OLD CTC even though the employee row already has the new one")
    void cycleBeforeTheRaise_paysTheOldCtc() {
        PayrollRecord rec = august(0);
        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("60000.00");        // 720,000 / 12
        assertThat(rec.getBasic()).isEqualByComparingTo("24000.00");
    }

    @Test
    @DisplayName("the effective cycle is computed at the NEW CTC")
    void effectiveCycle_paysTheNewCtc() {
        PayrollRecord rec = september(0);
        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("75000.00");        // 900,000 / 12
        assertThat(rec.getBasic()).isEqualByComparingTo("30000.00");
    }

    @Test
    @DisplayName("every cycle after the effective one stays on the new CTC")
    void laterCycle_paysTheNewCtc() {
        assertThat(october(0).getGrossEarnings()).isEqualByComparingTo("75000.00");
    }

    @Test
    @DisplayName("reprocessing an old month after the raise gives the same figures as when it was first run")
    void reprocessingAnOldMonth_isUnchangedByALaterRaise() {
        PayrollRecord first = august(0);
        PayrollRecord again = august(0);
        assertThat(again.getGrossEarnings()).isEqualByComparingTo(first.getGrossEarnings());
        assertThat(again.getNetPay()).isEqualByComparingTo(first.getNetPay());
        assertThat(again.getTds()).isEqualByComparingTo(first.getTds());
    }

    @Test
    @DisplayName("LOP in a cycle before the raise is worked out on the old CTC, not the new")
    void lopBeforeTheRaise_usesTheOldCtc() {
        // 2 LOP days in the 31-day August cycle: 60,000 / 31 x 2 = 3,871 (on the new CTC it would be 4,839)
        PayrollRecord rec = august(2);
        assertThat(rec.getLopAmount()).isEqualByComparingTo("3871.00");
    }

    @Test
    @DisplayName("an override for one run still wins over the resolved CTC (correction engine, unchanged)")
    void ctcOverrideStillWins() {
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        run.setMonth("August");
        run.setYear(2026);
        run.setCycleStart(LocalDate.of(2026, 7, 21));
        run.setCycleEnd(LocalDate.of(2026, 8, 20));
        PayrollAttendanceRecord att = new PayrollAttendanceRecord();
        att.setEmployeeId("EMP-P");
        att.setLopDays(0.0);
        PayrollRecord rec = wizard.computeRecord(run, att, "CALENDAR_DAYS", 31, new BigDecimal("50000"));
        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("50000.00");
    }
}
