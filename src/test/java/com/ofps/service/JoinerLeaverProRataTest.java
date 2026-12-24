package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.dto.payroll.PayrollRegisterRowDTO;
import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.CompanyHolidayRepository;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PtSlabRepository;
import com.ofps.repository.SalaryComponentRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.service.calc.LopCalculator;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Someone who joins or leaves part-way through a pay cycle is paid only for the days they were employed, at the same
 * per-day value a loss-of-pay day costs (monthly gross / cycle span). Driven through the real wizard path
 * ({@code PayrollComputationService.computeRecord}) and the real engine, with a real {@link LopCalculator} so the divisor
 * is the 31-day 21-Jul to 20-Aug cycle.
 *
 * <p>Manisha Bathala: gross 15,000, joined 01-Aug-2026, so 20 of the cycle's 31 days: 15,000 x 20 / 31 = 9,677.
 */
class JoinerLeaverProRataTest {

    private static final String MONTH = "August";
    private static final int YEAR = 2026;
    private static final LocalDate CYCLE_START = LocalDate.of(2026, 7, 21);
    private static final LocalDate CYCLE_END = LocalDate.of(2026, 8, 20);   // 31 days

    private PayrollService payroll;
    private PayrollComputationService wizard;
    private EmployeeRepository employeeRepo;

    @BeforeEach
    void setUp() {
        SalaryComponentRepository compRepo = mock(SalaryComponentRepository.class);
        CompanySettingsRepository settingsRepo = mock(CompanySettingsRepository.class);
        TaxDeclarationRepository taxDeclRepo = mock(TaxDeclarationRepository.class);
        PtSlabRepository ptSlabRepo = mock(PtSlabRepository.class);
        when(compRepo.findAll()).thenReturn(List.of());          // default structure: 40 / 20 / 11.25 / 6.25 / balance
        when(settingsRepo.findAll()).thenReturn(List.of());
        when(taxDeclRepo.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        when(ptSlabRepo.findMatchingSlab(anyString(), anyString(), any())).thenReturn(Optional.empty());

        payroll = new PayrollService();
        ReflectionTestUtils.setField(payroll, "salaryComponentRepository", compRepo);
        ReflectionTestUtils.setField(payroll, "companySettingsRepository", settingsRepo);
        ReflectionTestUtils.setField(payroll, "taxDeclarationRepository", taxDeclRepo);
        ReflectionTestUtils.setField(payroll, "ptSlabService", new PtSlabService(ptSlabRepo,
                mock(TaxYearLockService.class), mock(TaxAuditService.class)));
        ReflectionTestUtils.setField(payroll, "taxCalculationService", new TaxCalculationService());
        ReflectionTestUtils.setField(payroll, "lopCalculator",
                new LopCalculator(mock(CompanySettingsRepository.class), mock(CompanyHolidayRepository.class)));

        employeeRepo = mock(EmployeeRepository.class);
        wizard = new PayrollComputationService();
        ReflectionTestUtils.setField(wizard, "employeeRepo", employeeRepo);
        ReflectionTestUtils.setField(wizard, "payrollService", payroll);
        ReflectionTestUtils.setField(wizard, "compensationResolver",
                new CompensationResolver(org.mockito.Mockito.mock(com.ofps.repository.CompensationRequestRepository.class)));
    }

    private Employee emp(String id, double monthlyGross, LocalDate join, LocalDate lastWorkingDay) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(id);
        e.setStatus("Active");
        e.setTaxRegime("NEW_REGIME");
        e.setAnnualCtc(BigDecimal.valueOf(monthlyGross * 12));
        e.setJoinDate(join);
        e.setLastWorkingDay(lastWorkingDay);
        when(employeeRepo.findByEmployeeId(id)).thenReturn(Optional.of(e));
        return e;
    }

    private PayrollRecord compute(Employee e, double lopDays) {
        PayrollRun run = new PayrollRun();
        run.setId(java.util.UUID.randomUUID());
        run.setMonth(MONTH);
        run.setYear(YEAR);
        run.setCycleStart(CYCLE_START);
        run.setCycleEnd(CYCLE_END);
        PayrollAttendanceRecord att = new PayrollAttendanceRecord();
        att.setEmployeeId(e.getEmployeeId());
        att.setLopDays(lopDays);
        att.setPresentDays(20.0);
        return wizard.computeRecord(run, att, "CALENDAR_DAYS", 31);
    }

    @Test
    @DisplayName("Manisha: joined 01-Aug, 20 of the cycle's 31 days -> 15,000 x 20/31 = 9,677, not 15,000")
    void joinerIsPaidOnlyForTheDaysEmployed() {
        PayrollRecord rec = compute(emp("EMP-J", 15_000, LocalDate.of(2026, 8, 1), null), 0);

        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("9677.00");
        assertThat(rec.getLopAmount()).isEqualByComparingTo("0.00");
        // the lines still add up to the gross exactly, every line a whole rupee
        BigDecimal lines = Money.add(Money.add(Money.add(rec.getBasic(), rec.getHra()),
                Money.add(rec.getConveyance(), rec.getMedical())), Money.add(rec.getSpecialAllowance(), rec.getDa()));
        assertThat(lines).isEqualByComparingTo(rec.getGrossEarnings());
        for (BigDecimal line : List.of(rec.getBasic(), rec.getHra(), rec.getConveyance(), rec.getMedical(),
                rec.getSpecialAllowance(), rec.getNetPay(), rec.getPf(), rec.getTotalDeductions())) {
            assertThat(line.stripTrailingZeros().scale()).as("whole rupee: %s", line).isLessThanOrEqualTo(0);
        }
        assertThat(rec.getNetPay()).isEqualByComparingTo(Money.sub(rec.getGrossEarnings(), rec.getTotalDeductions()));
        // PF is 12% of the basic she actually earned (3,871), not of the full-month basic (6,000)
        assertThat(rec.getPf()).isEqualByComparingTo("465.00");
    }

    @Test
    @DisplayName("someone employed the whole cycle is paid in full, exactly as before")
    void fullCycleEmployeeIsUnchanged() {
        PayrollRecord rec = compute(emp("EMP-F", 15_000, LocalDate.of(2025, 1, 6), null), 0);
        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("15000.00");
        assertThat(rec.getBasic()).isEqualByComparingTo("6000.00");
        assertThat(rec.getNetPay()).isEqualByComparingTo("14280.00");   // 15,000 - PF 720
    }

    @Test
    @DisplayName("an employee with no join date on file is paid in full (nothing to cut it by)")
    void noJoinDateMeansFullCycle() {
        PayrollRecord rec = compute(emp("EMP-N", 15_000, null, null), 0);
        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("15000.00");
    }

    @Test
    @DisplayName("a leaver is paid through the last working day, included: 10-Aug -> 21 days = 15,000 x 21/31 = 10,161")
    void leaverIsPaidThroughTheLastWorkingDay() {
        PayrollRecord rec = compute(emp("EMP-L", 15_000, LocalDate.of(2024, 1, 1), LocalDate.of(2026, 8, 10)), 0);
        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("10161.00");
    }

    @Test
    @DisplayName("last working day on the cycle's last day: the whole cycle")
    void lastWorkingDayOnTheLastDayOfTheCycle() {
        PayrollRecord rec = compute(emp("EMP-E", 15_000, LocalDate.of(2024, 1, 1), CYCLE_END), 0);
        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("15000.00");
    }

    @Test
    @DisplayName("loss of pay is still charged at the FULL per-day rate (15,000/31 = 484), on top of the pro-rata")
    void lopRateIsTheFullMonthsRate() {
        Employee joiner = emp("EMP-J", 15_000, LocalDate.of(2026, 8, 1), null);
        PayrollRecord rec = compute(joiner, 1);

        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("9677.00");
        assertThat(rec.getLopAmount()).isEqualByComparingTo("484.00");              // not 9,677/31 = 312
        assertThat(rec.getNetGrossAfterLop()).isEqualByComparingTo("9193.00");       // 9,677 - 484
    }

    @Test
    @DisplayName("register: grossSalary is the gross for the days paid, so grossSalary - LOP = net gross after LOP")
    void registerGrossSalaryDoesNotAddLopBack() {
        Employee joiner = emp("EMP-J", 15_000, LocalDate.of(2026, 8, 1), null);
        PayrollRegisterRowDTO joinerRow = registerRow(joiner, compute(joiner, 1));
        Employee full = emp("EMP-F", 15_000, LocalDate.of(2025, 1, 6), null);
        PayrollRegisterRowDTO fullRow = registerRow(full, compute(full, 1));

        assertThat(joinerRow.getGrossSalary()).isEqualByComparingTo("9677.00");     // 15,000 x 20/31, not 9,677 + 484
        assertThat(fullRow.getGrossSalary()).isEqualByComparingTo("15000.00");      // not 15,000 + 484
        for (PayrollRegisterRowDTO row : List.of(joinerRow, fullRow)) {
            assertThat(Money.sub(row.getGrossSalary(), row.getLopAmount()))
                    .isEqualByComparingTo(row.getNetGrossAfterLop());
        }
    }

    @Test
    @DisplayName("register: the month's gross, the cycle's days and the paid days a row is checked with")
    void registerCarriesTheRateAndTheDays() {
        Employee joiner = emp("EMP-J", 15_000, LocalDate.of(2026, 8, 1), null);
        PayrollRegisterRowDTO row = registerRow(joiner, compute(joiner, 1));

        assertThat(row.getMonthlyGross()).isEqualByComparingTo("15000");
        assertThat(row.getCycleDays()).isEqualTo(31);
        assertThat(row.getPaidDays()).isEqualTo(19.0);                              // 1..20 Aug is 20 days, less 1 LOP
    }

    /** The one register row the API would return for this computed record. */
    private PayrollRegisterRowDTO registerRow(Employee e, PayrollRecord rec) {
        PayrollRecordRepository recordRepo = mock(PayrollRecordRepository.class);
        ReflectionTestUtils.setField(wizard, "recordRepository", recordRepo);
        PayrollRun run = new PayrollRun();
        run.setId(rec.getRunId());
        run.setCycleStart(CYCLE_START);
        run.setCycleEnd(CYCLE_END);
        var runRepo = mock(com.ofps.repository.PayrollRunRepository.class);
        when(runRepo.findById(rec.getRunId())).thenReturn(java.util.Optional.of(run));
        ReflectionTestUtils.setField(wizard, "runRepository", runRepo);
        when(recordRepo.findByRunId(rec.getRunId())).thenReturn(List.of(rec));
        when(employeeRepo.findAll()).thenReturn(List.of(e));
        return wizard.getPayrollRegister(rec.getRunId()).get(0);
    }

    @Test
    @DisplayName("a day before joining costs exactly what a loss-of-pay day costs")
    void aDayNotEmployedIsWorthALopDay() {
        PayrollRecord full = compute(emp("EMP-F", 15_000, LocalDate.of(2025, 1, 6), null), 0);
        PayrollRecord joiner = compute(emp("EMP-J", 15_000, LocalDate.of(2026, 8, 1), null), 0);
        BigDecimal elevenLopDays = Money.lop(new BigDecimal("15000"), 31, new BigDecimal("11"));   // 21-Jul .. 31-Jul

        assertThat(Money.sub(full.getGrossEarnings(), joiner.getGrossEarnings())).isEqualByComparingTo(elevenLopDays);
    }

    @Test
    @DisplayName("tax is projected on the full monthly salary, so a part month does not lower the monthly TDS")
    void tdsIsProjectedOnTheFullMonth() {
        PayrollRecord full = compute(emp("EMP-F", 200_000, LocalDate.of(2025, 1, 6), null), 0);
        PayrollRecord joiner = compute(emp("EMP-J", 200_000, LocalDate.of(2026, 8, 1), null), 0);

        assertThat(full.getTds().signum()).isPositive();
        assertThat(joiner.getTds()).isEqualByComparingTo(full.getTds());
        assertThat(joiner.getGrossEarnings()).isEqualByComparingTo("129032.00");    // 200,000 x 20/31
    }

    @Test
    @DisplayName("engine: employedDays of null, or a full cycle, is identical to the plain computation")
    void nullOrFullEmployedDaysChangeNothing() {
        Employee e = emp("EMP-F", 86_000, LocalDate.of(2025, 1, 6), null);
        BigDecimal ctc = new BigDecimal("86000");
        PayrollService.CoreComputation plain = payroll.computeCoreFromCtc(e, ctc, BigDecimal.ZERO, 31, 8, YEAR);
        PayrollService.CoreComputation withNull = payroll.computeCoreFromCtc(e, ctc, BigDecimal.ZERO, null, 31, 8, YEAR);
        PayrollService.CoreComputation withFull = payroll.computeCoreFromCtc(e, ctc, BigDecimal.ZERO, 31, 31, 8, YEAR);

        for (PayrollService.CoreComputation c : List.of(withNull, withFull)) {
            assertThat(c.grossEarnings).isEqualByComparingTo(plain.grossEarnings);
            assertThat(c.pf).isEqualByComparingTo(plain.pf);
            assertThat(c.professionalTax).isEqualByComparingTo(plain.professionalTax);
            assertThat(c.tds).isEqualByComparingTo(plain.tds);
            assertThat(c.statutoryDeductions).isEqualByComparingTo(plain.statutoryDeductions);
        }
    }

    @Test
    @DisplayName("engine: zero employed days earns nothing")
    void zeroEmployedDaysEarnsNothing() {
        Employee e = emp("EMP-Z", 15_000, LocalDate.of(2026, 8, 25), null);
        PayrollService.CoreComputation c = payroll.computeCoreFromCtc(
                e, new BigDecimal("15000"), BigDecimal.ZERO, 0, 31, 8, YEAR);
        assertThat(c.grossEarnings).isEqualByComparingTo("0.00");
        assertThat(c.basic).isEqualByComparingTo("0.00");
    }
}
