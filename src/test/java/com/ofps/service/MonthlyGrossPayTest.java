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
 * Payroll pays the employee's Monthly Gross. Annual CTC is what the company spends in a year, which may include employer PF and
 * health insurance, so CTC / 12 is not the salary.
 *
 * <p>Found 2026-12-01 on two September joiners: Monthly Gross 15,000, CTC 2,00,000 (15,000 + PF 720 + insurance 947 a month), and
 * the run paid on 16,667, handing the company's contributions to the employee as salary. Cycle 21-Aug to 20-Sep, 31 days; both
 * joined 01-Sep, so 20 days.
 */
class MonthlyGrossPayTest {

    private static final LocalDate CYCLE_START = LocalDate.of(2026, 8, 21);
    private static final LocalDate CYCLE_END = LocalDate.of(2026, 9, 20);

    private PayrollService payroll;
    private PayrollComputationService wizard;
    private EmployeeRepository employeeRepo;
    private CompensationRequestRepository requests;

    @BeforeEach
    void setUp() {
        SalaryComponentRepository components = mock(SalaryComponentRepository.class);
        CompanySettingsRepository settings = mock(CompanySettingsRepository.class);
        TaxDeclarationRepository declarations = mock(TaxDeclarationRepository.class);
        PtSlabRepository slabs = mock(PtSlabRepository.class);
        when(components.findAll()).thenReturn(List.of());
        when(settings.findAll()).thenReturn(List.of());
        when(declarations.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        when(slabs.findMatchingSlab(anyString(), anyString(), any())).thenReturn(Optional.empty());

        payroll = new PayrollService();
        ReflectionTestUtils.setField(payroll, "salaryComponentRepository", components);
        ReflectionTestUtils.setField(payroll, "companySettingsRepository", settings);
        ReflectionTestUtils.setField(payroll, "taxDeclarationRepository", declarations);
        ReflectionTestUtils.setField(payroll, "ptSlabService",
                new PtSlabService(slabs, mock(TaxYearLockService.class), mock(TaxAuditService.class)));
        ReflectionTestUtils.setField(payroll, "taxCalculationService", new TaxCalculationService());
        ReflectionTestUtils.setField(payroll, "lopCalculator",
                new LopCalculator(mock(CompanySettingsRepository.class), mock(CompanyHolidayRepository.class)));

        employeeRepo = mock(EmployeeRepository.class);
        requests = mock(CompensationRequestRepository.class);
        wizard = new PayrollComputationService();
        ReflectionTestUtils.setField(wizard, "employeeRepo", employeeRepo);
        ReflectionTestUtils.setField(wizard, "payrollService", payroll);
        ReflectionTestUtils.setField(wizard, "compensationResolver", new CompensationResolver(requests));
    }

    private Employee employee(String monthlyGross, String annualCtc, LocalDate joined) {
        Employee e = new Employee();
        e.setEmployeeId("EMP-2026-002");
        e.setName("somu");
        e.setStatus("Probation");
        e.setTaxRegime("NEW_REGIME");
        e.setSalary(monthlyGross == null ? null : new BigDecimal(monthlyGross));
        e.setAnnualCtc(annualCtc == null ? null : new BigDecimal(annualCtc));
        e.setJoinDate(joined);
        when(employeeRepo.findByEmployeeId(e.getEmployeeId())).thenReturn(Optional.of(e));
        return e;
    }

    private PayrollRecord september(Employee e, double lopDays) {
        PayrollRun run = new PayrollRun();
        run.setId(UUID.randomUUID());
        run.setMonth("September");
        run.setYear(2026);
        run.setCycleStart(CYCLE_START);
        run.setCycleEnd(CYCLE_END);
        PayrollAttendanceRecord attendance = new PayrollAttendanceRecord();
        attendance.setEmployeeId(e.getEmployeeId());
        attendance.setLopDays(lopDays);
        attendance.setPresentDays(13 - lopDays);
        return wizard.computeRecord(run, attendance, "CALENDAR_DAYS", 31);
    }

    @Test
    @DisplayName("somu: 15,000 x 20/31 = 9,677 gross and net, not 10,753 worked out on CTC / 12")
    void aJoinerIsPaidOnTheirMonthlyGross() {
        PayrollRecord rec = september(employee("15000", "200000", LocalDate.of(2026, 9, 1)), 0);

        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("9677");
        assertThat(rec.getBasic()).isEqualByComparingTo("3871");
        assertThat(rec.getHra()).isEqualByComparingTo("1935");
        assertThat(rec.getConveyance()).isEqualByComparingTo("1089");
        assertThat(rec.getMedical()).isEqualByComparingTo("605");
        assertThat(rec.getSpecialAllowance()).isEqualByComparingTo("2177");
        assertThat(rec.getLopAmount()).isEqualByComparingTo("0");
        assertThat(rec.getNetPay()).isEqualByComparingTo("9677");
    }

    @Test
    @DisplayName("Nitish: the same gross, 2 LOP days at 15,000/31 = 968, net 8,709")
    void lossOfPayIsAlsoAtTheMonthlyGrossRate() {
        PayrollRecord rec = september(employee("15000", "200000", LocalDate.of(2026, 9, 1)), 2);

        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("9677");
        assertThat(rec.getLopAmount()).isEqualByComparingTo("968");
        assertThat(rec.getNetPay()).isEqualByComparingTo("8709");
    }

    @Test
    @DisplayName("an employee with no Annual CTC (bulk upload) is paid their Monthly Gross, not a twelfth of it")
    void noCtcMeansTheMonthlyGross() {
        PayrollRecord rec = september(employee("30000", null, LocalDate.of(2024, 1, 1)), 0);

        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("30000");
    }

    @Test
    void whereCtcIsTwelveTimesTheGrossNothingChanges() {
        PayrollRecord rec = september(employee("86000", "1032000", LocalDate.of(2024, 1, 1)), 0);

        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("86000");
    }

    @Test
    @DisplayName("a month before an approved raise is paid on the Monthly Gross of that time")
    void anEarlierCycleKeepsTheOldGross() {
        // raised from CTC 2,00,000 (gross 15,000) to 2,20,000: the raise scales the gross to 16,500
        Employee e = employee("16500", "220000", LocalDate.of(2024, 1, 1));
        CompensationRequest later = new CompensationRequest();
        later.setOldAnnualCtc(new BigDecimal("200000"));
        later.setNewAnnualCtc(new BigDecimal("220000"));
        when(requests.firstApprovedIncrementAfter(e.getEmployeeId(), CYCLE_START)).thenReturn(Optional.of(later));

        assertThat(september(e, 0).getGrossEarnings()).isEqualByComparingTo("15000");
    }

    @Test
    @DisplayName("a month paid before the CTC rule converts back to its CTC in proportion; a new CTC's gross is the rule's")
    void paidGrossConvertsBackToTheCtc() {
        Employee e = employee("15000", "200000", LocalDate.of(2024, 1, 1));
        PayrollRecord rec = september(e, 0);

        assertThat(IncrementArrearsService.paidAnnualCtc(rec, e, null)).isEqualByComparingTo("200000");
        // a new CTC's gross is the rule's: 2,20,000 is 18,333 a month = 16,539 + 794 PF + 1,000, and back again
        assertThat(CompensationResolver.monthlyGrossForCtc(e, new BigDecimal("220000"))).isEqualByComparingTo("16539");
        assertThat(CompensationResolver.annualCtcForMonthlyGross(e, new BigDecimal("16539"))).isEqualByComparingTo("219996");
    }

    @Test
    @DisplayName("with no Annual CTC the figures stay comparable with currentAnnualCtc, so a raise sees no phantom overpayment")
    void noCtcStaysComparableWithTheCurrentCtc() {
        Employee e = employee("30000", null, LocalDate.of(2024, 1, 1));
        PayrollRecord rec = september(e, 0);

        assertThat(IncrementArrearsService.paidAnnualCtc(rec, e, null))
                .isEqualByComparingTo(CompensationResolver.currentAnnualCtc(e));
        // under the CTC rule a gross and the CTC it gives turn into each other: 30,000 + 1,440 PF + 1,000 = 32,440 a month
        assertThat(CompensationResolver.annualCtcForMonthlyGross(e, new BigDecimal("30000"))).isEqualByComparingTo("389280");
        assertThat(CompensationResolver.monthlyGrossForCtc(e, new BigDecimal("389280"))).isEqualByComparingTo("30000");
    }

    @Test
    @DisplayName("'months of pay' ranges are months of Monthly Gross; ranges that are a share of CTC keep the CTC")
    void rangesUseTheRightBase() {
        Employee e = employee("15000", "200000", null);
        CompensationStructure.PayType skipped = new CompensationStructure.PayType("ARREARS_SKIPPED_SALARY",
                CompensationRequest.Kind.ARREARS, "Skipped salary", CompensationStructure.Basis.MONTHS_OF_PAY,
                new BigDecimal("0.25"), BigDecimal.ONE, 12, true, null);

        CompensationResolver resolver = new CompensationResolver(mock(CompensationRequestRepository.class));
        BigDecimal base = resolver.rangeBase(skipped, e, null);
        assertThat(CompensationStructure.rangeFor(skipped, base).high()).as("a month of the 15,000 actually paid").isEqualByComparingTo("15000");

        CompensationStructure.PayType share = new CompensationStructure.PayType("PERFORMANCE_BONUS",
                CompensationRequest.Kind.BONUS, "Performance bonus", CompensationStructure.Basis.PERCENT_OF_CTC,
                BigDecimal.ONE, BigDecimal.TEN, 1, true, null);
        assertThat(resolver.rangeBase(share, e, null)).isEqualByComparingTo("200000");
    }

    @Test
    @DisplayName("a joiner's record keeps the whole month's gross it was cut from, 15,000, beside the 9,677 earned")
    void theRecordKeepsTheFullMonthGross() {
        PayrollRecord rec = september(employee("15000", "200000", LocalDate.of(2026, 9, 1)), 0);

        assertThat(rec.getGrossEarnings()).isEqualByComparingTo("9677");
        assertThat(rec.getFullMonthGross()).isEqualByComparingTo("15000");
    }

    @Test
    void theTaxScreenUsesTheSameMonthlyGross() {
        assertThat(payroll.monthlyGrossFor(employee("15000", "200000", null))).isEqualByComparingTo("15000");
        assertThat(payroll.monthlyGrossFor(employee(null, "180000", null))).isEqualByComparingTo("15000");
    }
}
