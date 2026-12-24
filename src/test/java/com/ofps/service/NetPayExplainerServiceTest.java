package com.ofps.service;

import com.ofps.model.CompanySettings;
import com.ofps.repository.CompanyHolidayRepository;
import com.ofps.repository.CompanySettingsRepository;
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
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The Statutory tab's "How net pay is calculated" example runs the REAL payroll engine, so these tests pin both the
 * numbers (hand-calculated) and the one identity the page exists to explain: Net Pay = Gross Pay - Total Deductions.
 */
class NetPayExplainerServiceTest {

    /** 28-Oct-2026 is after the 20th, so the example is for the NOV 2026 pay month: cycle 21-Oct to 20-Nov = 31 days. */
    private static final LocalDate TODAY = LocalDate.of(2026, 10, 28);

    private NetPayExplainerService explainer;
    private CompanySettingsRepository settingsRepo;

    @BeforeEach
    void setUp() {
        settingsRepo = mock(CompanySettingsRepository.class);
        SalaryComponentRepository components = mock(SalaryComponentRepository.class);
        TaxDeclarationRepository declarations = mock(TaxDeclarationRepository.class);
        PtSlabRepository ptSlabs = mock(PtSlabRepository.class);
        when(components.findAll()).thenReturn(Collections.emptyList());            // default 40/20/11.25/6.25 split
        when(settingsRepo.findAll()).thenReturn(Collections.emptyList());          // policy defaults
        when(declarations.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        when(ptSlabs.findMatchingSlab(anyString(), anyString(), any())).thenReturn(Optional.empty());   // AP fallback ladder

        PayrollService payroll = new PayrollService();
        ReflectionTestUtils.setField(payroll, "companySettingsRepository", settingsRepo);
        ReflectionTestUtils.setField(payroll, "salaryComponentRepository", components);
        ReflectionTestUtils.setField(payroll, "taxDeclarationRepository", declarations);
        ReflectionTestUtils.setField(payroll, "ptSlabService", new PtSlabService(ptSlabs,
                mock(TaxYearLockService.class), mock(TaxAuditService.class)));
        ReflectionTestUtils.setField(payroll, "taxCalculationService", new TaxCalculationService());
        ReflectionTestUtils.setField(payroll, "lopCalculator",
                new LopCalculator(mock(CompanySettingsRepository.class), mock(CompanyHolidayRepository.class)));

        explainer = new NetPayExplainerService();
        ReflectionTestUtils.setField(explainer, "payrollService", payroll);
        ReflectionTestUtils.setField(explainer, "companySettingsRepository", settingsRepo);
        ReflectionTestUtils.setField(explainer, "incomeTaxConfigService", mock(IncomeTaxConfigService.class));
    }

    private static BigDecimal amount(Map<String, Object> result, String listKey, String code) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = (List<Map<String, Object>>) result.get(listKey);
        return (BigDecimal) lines.stream().filter(l -> code.equals(l.get("code"))).findFirst().orElseThrow().get("amount");
    }

    private static String rule(Map<String, Object> result, String code) {
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> lines = (List<Map<String, Object>>) result.get("deductions");
        return (String) lines.stream().filter(l -> code.equals(l.get("code"))).findFirst().orElseThrow().get("rule");
    }

    private Map<String, Object> explain(String gross, boolean intern, boolean probation, String lopDays) {
        return explainer.explain(new BigDecimal(gross), intern, probation, new BigDecimal(lopDays), TODAY);
    }

    private static void assertNetIsGrossMinusDeductions(Map<String, Object> r) {
        BigDecimal gross = (BigDecimal) r.get("grossPay");
        BigDecimal total = (BigDecimal) r.get("totalDeductions");
        BigDecimal net = (BigDecimal) r.get("netPay");
        assertThat(net).isEqualByComparingTo(gross.subtract(total));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> deductions = (List<Map<String, Object>>) r.get("deductions");
        BigDecimal sum = deductions.stream().map(d -> (BigDecimal) d.get("amount")).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(sum).as("the five deduction lines add up to the total").isEqualByComparingTo(total);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> earnings = (List<Map<String, Object>>) r.get("earnings");
        BigDecimal earned = earnings.stream().map(e -> (BigDecimal) e.get("amount")).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(earned).as("the earning lines add up to the gross").isEqualByComparingTo(gross);
    }

    @Test
    @DisplayName("Full-time employee on 50,000: PF capped at 1,800, PT 200, no ESI, no TDS under the new regime")
    void fullTimeExample() {
        Map<String, Object> r = explain("50000", false, false, "0");

        assertThat(r.get("grossPay")).isEqualTo(new BigDecimal("50000.00"));
        assertThat(amount(r, "earnings", "BASIC")).isEqualByComparingTo("20000");
        assertThat(amount(r, "earnings", "HRA")).isEqualByComparingTo("10000");
        assertThat(amount(r, "earnings", "CONVEYANCE")).isEqualByComparingTo("5625");
        assertThat(amount(r, "earnings", "MEDICAL")).isEqualByComparingTo("3125");
        assertThat(amount(r, "earnings", "SPECIAL")).isEqualByComparingTo("11250");

        assertThat(amount(r, "deductions", "PF")).isEqualByComparingTo("1800");     // 12% of 15,000 wage ceiling
        assertThat(amount(r, "deductions", "ESI")).isEqualByComparingTo("0");
        assertThat(amount(r, "deductions", "PT")).isEqualByComparingTo("200");
        assertThat(amount(r, "deductions", "TDS")).isEqualByComparingTo("0");        // 6L - 75k std deduction is within the 12L rebate
        assertThat(amount(r, "deductions", "LOP")).isEqualByComparingTo("0");
        assertThat(r.get("totalDeductions")).isEqualTo(new BigDecimal("2000.00"));
        assertThat(r.get("netPay")).isEqualTo(new BigDecimal("48000.00"));
        assertNetIsGrossMinusDeductions(r);

        assertThat(rule(r, "PF")).contains("capped at").contains("1,800");
        assertThat(rule(r, "ESI")).contains("switched off by company policy");
    }

    @Test
    @DisplayName("Cycle and pay month: asked after the 20th, the example is for the NEXT pay month")
    void payMonthAndCycle() {
        @SuppressWarnings("unchecked")
        Map<String, Object> inputs = (Map<String, Object>) explain("50000", false, false, "0").get("inputs");
        assertThat(inputs.get("payMonth")).isEqualTo("November 2026");
        assertThat(inputs.get("cycleStart")).isEqualTo("2026-10-21");
        assertThat(inputs.get("cycleEnd")).isEqualTo("2026-11-20");
    }

    @Test
    @DisplayName("BuG-003: an intern pays no PF by default, and the example says why")
    void internHasNoPfByDefault() {
        Map<String, Object> r = explain("50000", true, false, "0");

        assertThat(amount(r, "deductions", "PF")).isEqualByComparingTo("0");
        assertThat(rule(r, "PF")).contains("interns are PF-exempt").contains("PF For Interns is OFF");
        assertThat(r.get("netPay")).isEqualTo(new BigDecimal("49800.00"));          // only PT comes off
        assertNetIsGrossMinusDeductions(r);
    }

    @Test
    @DisplayName("BuG-003: switching 'PF For Interns' ON puts the 1,800 back")
    void internPfWhenCompanyOptsIn() {
        CompanySettings s = new CompanySettings();
        s.setPfForInterns(true);
        when(settingsRepo.findAll()).thenReturn(List.of(s));

        Map<String, Object> r = explain("50000", true, false, "0");

        assertThat(amount(r, "deductions", "PF")).isEqualByComparingTo("1800");
        assertNetIsGrossMinusDeductions(r);
    }

    @Test
    @DisplayName("Probation: no PF by default (policy OFF) but Professional Tax still applies")
    void probationExample() {
        Map<String, Object> r = explain("50000", false, true, "0");

        assertThat(amount(r, "deductions", "PF")).isEqualByComparingTo("0");
        assertThat(rule(r, "PF")).contains("probation").contains("PF During Probation is OFF");
        assertThat(amount(r, "deductions", "PT")).isEqualByComparingTo("200");
        assertNetIsGrossMinusDeductions(r);
    }

    @Test
    @DisplayName("LOP: gross / 31 cycle days x 2 days = 3,225.81, rounded to the whole rupee 3,226")
    void lopDaysReduceNetPay() {
        Map<String, Object> r = explain("50000", false, false, "2");

        assertThat(amount(r, "deductions", "LOP")).isEqualByComparingTo("3226");    // every payslip line is a whole rupee
        assertThat(rule(r, "LOP")).contains("31 cycle days").contains("2 LOP day");
        assertThat(r.get("netPay")).isEqualTo(new BigDecimal("44774.00"));          // 50,000 - 2,000 - 3,226
        @SuppressWarnings("unchecked")
        Map<String, Object> lop = (Map<String, Object>) r.get("lop");
        assertThat(lop.get("cycleDays")).isEqualTo(31);
        assertNetIsGrossMinusDeductions(r);
    }

    @Test
    @DisplayName("A high earner has TDS, and the identity still holds")
    void highEarnerHasTds() {
        Map<String, Object> r = explain("200000", false, false, "0");

        assertThat(amount(r, "deductions", "TDS")).isGreaterThan(BigDecimal.ZERO);
        assertThat(rule(r, "TDS")).contains("New regime").contains("annual tax");
        assertNetIsGrossMinusDeductions(r);
    }

    @Test
    @DisplayName("Employer PF is information only: it is not in Total Deductions or Net Pay")
    void employerContributionsAreNotDeducted() {
        Map<String, Object> r = explain("50000", false, false, "0");

        @SuppressWarnings("unchecked")
        Map<String, Object> employer = (Map<String, Object>) r.get("employer");
        assertThat(employer.get("pf")).isEqualTo(new BigDecimal("1800.00"));
        assertThat(r.get("totalDeductions")).isEqualTo(new BigDecimal("2000.00"));   // employer PF is not in here
    }

    @Test
    @DisplayName("Rejects an impossible salary or LOP days rather than computing nonsense")
    void rejectsInvalidInput() {
        assertThatThrownBy(() -> explain("0", false, false, "0")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> explain("99999999", false, false, "0")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> explain("50000", false, false, "32")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> explain("50000", false, false, "-1")).isInstanceOf(IllegalArgumentException.class);
    }
}
