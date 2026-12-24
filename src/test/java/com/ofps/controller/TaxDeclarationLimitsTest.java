package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.IncomeTaxDeduction;
import com.ofps.model.TaxDeclaration;
import com.ofps.model.SalaryComponent;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.SalaryComponentRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.service.IncomeTaxConfigService;
import com.ofps.service.PayrollService;
import com.ofps.service.TaxCalculationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * An amount above its section's limit (or a negative one) is REFUSED on save - with the box, the limit and the amount in the message and
 * nothing stored - instead of being saved and quietly counted only up to the limit. The limit is the one the tax uses
 * (TaxCalculationService.declarationLimit), and the page reads the same figures from the limits endpoint.
 */
class TaxDeclarationLimitsTest {

    private TaxDeclarationController ctrl;
    private EmployeeRepository empRepo;
    private TaxDeclarationRepository taxRepo;
    private TaxCalculationService tax;
    private SalaryComponentRepository componentRepo;
    private Employee employee;

    @BeforeEach
    void setUp() {
        empRepo = mock(EmployeeRepository.class);
        taxRepo = mock(TaxDeclarationRepository.class);
        tax = new TaxCalculationService();
        componentRepo = mock(SalaryComponentRepository.class);
        when(componentRepo.findAll()).thenReturn(List.of());          // default structure: basic is 40% of gross
        PayrollService payroll = new PayrollService();
        ReflectionTestUtils.setField(payroll, "salaryComponentRepository", componentRepo);
        ctrl = new TaxDeclarationController();
        ReflectionTestUtils.setField(ctrl, "empRepo", empRepo);
        ReflectionTestUtils.setField(ctrl, "taxRepo", taxRepo);
        ReflectionTestUtils.setField(ctrl, "taxService", tax);
        ReflectionTestUtils.setField(ctrl, "payrollService", payroll);
        employee = new Employee();
        employee.setEmployeeId("EMP-1");
        employee.setSalary(new BigDecimal("75000"));          // basic 3,60,000 a year -> employer NPS limit 36,000
        employee.setTaxRegime("OLD_REGIME");
        when(empRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee));
        when(taxRepo.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        when(taxRepo.save(any(TaxDeclaration.class))).thenAnswer(i -> i.getArgument(0));
    }

    private TaxDeclaration with(String regime, java.util.function.Consumer<TaxDeclaration> fill) {
        TaxDeclaration d = new TaxDeclaration();
        d.setRegime(regime);
        fill.accept(d);
        return d;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> body(ResponseEntity<?> r) {
        return (Map<String, Object>) r.getBody();
    }

    private static BigDecimal rupees(long v) {
        return BigDecimal.valueOf(v);
    }

    private static void set(TaxDeclaration d, String field, BigDecimal v) {
        switch (field) {
            case "section80c" -> d.setSection80c(v);
            case "section80d" -> d.setSection80d(v);
            case "nps80ccd" -> d.setNps80ccd(v);
            case "homeLoanInterest24b" -> d.setHomeLoanInterest24b(v);
            case "section80e" -> d.setSection80e(v);
            case "otherDeductions" -> d.setOtherDeductions(v);
            case "hraRentPaid" -> d.setHraRentPaid(v);
            case "employerNps80ccd2" -> d.setEmployerNps80ccd2(v);
            default -> throw new IllegalArgumentException(field);
        }
    }

    // ── each capped box: at the limit it saves, one rupee above it is refused ────────────────────────────

    @ParameterizedTest(name = "{0}: limit {1}")
    @CsvSource({
            "section80c,150000,Section 80C,'1,50,000','1,50,001'",
            "section80d,25000,Section 80D (health insurance),'25,000','25,001'",
            "nps80ccd,50000,NPS - Section 80CCD(1B),'50,000','50,001'",
            "homeLoanInterest24b,200000,Home loan interest - 24(b),'2,00,000','2,00,001'"})
    @DisplayName("Old regime: at the limit it saves; one rupee above it is refused, naming the box, the limit and the amount, and nothing is stored")
    void oldRegimeCappedBoxes(String field, long limit, String label, String limitText, String enteredText) {
        ResponseEntity<?> atLimit = ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> set(d, field, rupees(limit))));
        assertThat(atLimit.getStatusCode().value()).isEqualTo(200);

        ResponseEntity<?> over = ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> set(d, field, rupees(limit + 1))));

        assertThat(over.getStatusCode().value()).isEqualTo(400);
        String message = (String) body(over).get("message");
        assertThat(message).contains(label + " can be at most ₹" + limitText).contains("you entered ₹" + enteredText)
                .endsWith("Nothing was saved.");
        @SuppressWarnings("unchecked") Map<String, String> errors = (Map<String, String>) body(over).get("errors");
        assertThat(errors).containsOnlyKeys(field);
        verify(taxRepo, org.mockito.Mockito.times(1)).save(any(TaxDeclaration.class));   // only the at-the-limit save above
    }

    // ── rent, 80E and "other deductions": no limit in the law, so held to the employee's own salary ────────

    @ParameterizedTest(name = "{0}: ceiling {1}")
    @CsvSource({
            "hraRentPaid,75000,'Monthly rent paid cannot be more than your monthly salary of ₹75,000 - you entered ₹75,001. Enter one month''s rent.'",
            "section80e,900000,'Education loan interest - 80E cannot be more than your yearly salary of ₹9,00,000 - you entered ₹9,00,001.'",
            "otherDeductions,900000,'Other deductions cannot be more than your yearly salary of ₹9,00,000 - you entered ₹9,00,001.'"})
    @DisplayName("rent (one month's salary), 80E and other deductions (a year's): at the ceiling it saves, one rupee above is refused and nothing is stored")
    void salaryCeilings(String field, long ceiling, String expectedMessage) {
        assertThat(ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> set(d, field, rupees(ceiling)))).getStatusCode().value()).isEqualTo(200);

        ResponseEntity<?> over = ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> set(d, field, rupees(ceiling + 1))));

        assertThat(over.getStatusCode().value()).isEqualTo(400);
        @SuppressWarnings("unchecked") Map<String, String> errors = (Map<String, String>) body(over).get("errors");
        assertThat(errors).containsOnly(Map.entry(field, expectedMessage));
        assertThat((String) body(over).get("message")).isEqualTo(expectedMessage + " Nothing was saved.");
        verify(taxRepo, org.mockito.Mockito.times(1)).save(any(TaxDeclaration.class));   // only the at-the-ceiling save above
    }

    @Test
    @DisplayName("a year's rent typed into the monthly box is caught - it is above a month's salary - and the message says what the box wants")
    void yearlyRentInTheMonthlyBox() {
        ResponseEntity<?> resp = ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> d.setHraRentPaid(rupees(180_000))));    // 15,000 a month x 12

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat((String) body(resp).get("message")).contains("Enter one month's rent.");
    }

    @Test
    @DisplayName("the salary ceilings come from the pay the pay run uses: the Monthly Gross, else a twelfth of the annual CTC")
    @SuppressWarnings("unchecked")
    void salaryCeilings_followThePayRunsPay() {
        employee.setAnnualCtc(new BigDecimal("1200000"));              // the company's cost; the Monthly Gross is 75,000

        Map<String, Object> limits = (Map<String, Object>) body(ctrl.limits("EMP-1")).get("limits");
        assertThat(((Number) limits.get("hraRentPaid")).doubleValue()).isEqualTo(75_000.0);
        assertThat(((Number) limits.get("section80e")).doubleValue()).isEqualTo(900_000.0);
        assertThat(((Number) limits.get("otherDeductions")).doubleValue()).isEqualTo(900_000.0);
        assertThat(ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> d.setHraRentPaid(rupees(75_000)))).getStatusCode().value()).isEqualTo(200);
        assertThat(ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> d.setHraRentPaid(rupees(75_001)))).getStatusCode().value()).isEqualTo(400);

        employee.setSalary(null);                                      // no Monthly Gross: a twelfth of the CTC
        limits = (Map<String, Object>) body(ctrl.limits("EMP-1")).get("limits");
        assertThat(((Number) limits.get("hraRentPaid")).doubleValue()).isEqualTo(100_000.0);
    }

    @Test
    @DisplayName("with no pay on record there is nothing to measure against: the three boxes take any non-negative amount and the limits say so")
    @SuppressWarnings("unchecked")
    void salaryCeilings_noPayOnRecord() {
        employee.setSalary(null);
        employee.setAnnualCtc(null);

        for (String field : new String[]{"hraRentPaid", "section80e", "otherDeductions"}) {
            assertThat(ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> set(d, field, rupees(999_999_999)))).getStatusCode().value()).isEqualTo(200);
        }
        Map<String, Object> resp = body(ctrl.limits("EMP-1"));
        Map<String, Object> limits = (Map<String, Object>) resp.get("limits");
        assertThat(limits).containsEntry("hraRentPaid", null).containsEntry("section80e", null).containsEntry("otherDeductions", null);
        assertThat((Map<String, String>) resp.get("salaryBased")).isEmpty();
    }

    @Test
    @DisplayName("80E is also held to the cap the admin sets for it, whichever is lower: a lower cap is a limit, a higher one leaves the salary ceiling")
    @SuppressWarnings("unchecked")
    void section80e_adminCapAndSalary() {
        IncomeTaxConfigService config = mock(IncomeTaxConfigService.class);
        ReflectionTestUtils.setField(tax, "taxConfigService", config);

        when(config.getDeductions(anyString())).thenReturn(List.of(row("80E", "300000")));      // lower than the 9,00,000 salary
        ResponseEntity<?> overCap = ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> d.setSection80e(rupees(300_001))));
        assertThat(overCap.getStatusCode().value()).isEqualTo(400);
        assertThat((String) body(overCap).get("message")).contains("Education loan interest - 80E can be at most ₹3,00,000 - you entered ₹3,00,001.");
        assertThat(ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> d.setSection80e(rupees(300_000)))).getStatusCode().value()).isEqualTo(200);
        Map<String, Object> resp = body(ctrl.limits("EMP-1"));
        assertThat(((Number) ((Map<String, Object>) resp.get("limits")).get("section80e")).doubleValue()).isEqualTo(300_000.0);
        assertThat((Map<String, String>) resp.get("salaryBased")).doesNotContainKey("section80e");       // it is a limit, not the salary

        when(config.getDeductions(anyString())).thenReturn(List.of(row("80E", "2000000")));     // higher than the salary: the salary ceiling is the lower
        ResponseEntity<?> overSalary = ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> d.setSection80e(rupees(900_001))));
        assertThat(overSalary.getStatusCode().value()).isEqualTo(400);
        assertThat((String) body(overSalary).get("message")).contains("cannot be more than your yearly salary of ₹9,00,000");
        assertThat((Map<String, String>) body(ctrl.limits("EMP-1")).get("salaryBased")).containsEntry("section80e", "YEARLY");

        when(config.getDeductions(anyString())).thenReturn(List.of(row("80E", "900000")));      // equal: it is called a limit
        assertThat((String) body(ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> d.setSection80e(rupees(900_001))))).get("message"))
                .contains("can be at most ₹9,00,000");
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"section80c", "section80d", "nps80ccd", "homeLoanInterest24b", "section80e", "otherDeductions", "hraRentPaid"})
    @DisplayName("Old regime: a negative amount in any box is refused, and nothing is stored")
    void negativeAmountsAreRefused(String field) {
        ResponseEntity<?> resp = ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> set(d, field, rupees(-5000))));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat((String) body(resp).get("message")).contains("Investment amount cannot be negative").contains("you entered -₹5,000");
        verify(taxRepo, never()).save(any(TaxDeclaration.class));
    }

    @Test
    @DisplayName("every offending box is reported at once, so the employee fixes them in one go")
    void everyOffendingBoxIsReported() {
        ResponseEntity<?> resp = ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> {
            d.setSection80c(rupees(200_000));
            d.setSection80d(rupees(40_000));
            d.setHomeLoanInterest24b(rupees(350_000));
            d.setNps80ccd(rupees(50_000));                    // fine
            d.setOtherDeductions(rupees(-1));
        }));

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        @SuppressWarnings("unchecked") Map<String, String> errors = (Map<String, String>) body(resp).get("errors");
        assertThat(errors).containsOnlyKeys("section80c", "section80d", "homeLoanInterest24b", "otherDeductions");
        assertThat((String) body(resp).get("message")).contains("Section 80C").contains("Section 80D").contains("Home loan").contains("Other deductions");
        verify(taxRepo, never()).save(any(TaxDeclaration.class));
    }

    // ── regimes ──────────────────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("only the boxes of the regime the employee is on are checked: stale Old-regime figures do not block a New-regime save, and the other way round")
    void onlyTheBoxesOfTheCurrentRegimeAreChecked() {
        employee.setTaxRegime("NEW_REGIME");
        ResponseEntity<?> newRegime = ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> {
            d.setSection80c(rupees(900_000));                 // hidden under the New regime: ignored by the tax and not offered
            d.setHraRentPaid(rupees(900_000));
            d.setSection80e(rupees(99_000_000));
            d.setOtherDeductions(rupees(99_000_000));
            d.setEmployerNps80ccd2(rupees(20_000));
        }));
        assertThat(newRegime.getStatusCode().value()).isEqualTo(200);

        employee.setTaxRegime("OLD_REGIME");
        ResponseEntity<?> oldRegime = ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> {
            d.setEmployerNps80ccd2(rupees(900_000));          // hidden under the Old regime
            d.setSection80c(rupees(100_000));
        }));
        assertThat(oldRegime.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("New regime: employer NPS above 10% of basic is refused (limit worked out from the employee's salary); at the limit it saves")
    void employerNpsLimit() {
        employee.setTaxRegime("NEW_REGIME");

        assertThat(ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(36_000)))).getStatusCode().value()).isEqualTo(200);
        ResponseEntity<?> over = ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(36_001))));

        assertThat(over.getStatusCode().value()).isEqualTo(400);
        assertThat((String) body(over).get("message")).contains("Employer NPS contribution - 80CCD(2) can be at most ₹36,000").contains("you entered ₹36,001");
    }

    @Test
    @DisplayName("an employee with no salary on record has no employer-NPS limit to check against (the tax engine still caps it)")
    void employerNps_noSalary() {
        employee.setTaxRegime("NEW_REGIME");
        employee.setSalary(null);

        assertThat(ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(500_000)))).getStatusCode().value()).isEqualTo(200);
        assertThat(body(ctrl.limits("EMP-1")).get("limits")).extracting("employerNps80ccd2").isNull();
    }

    @Test
    @DisplayName("the employer-NPS limit is whole rupees rounded down, so an amount at the stated limit is never above the exact 10%")
    void employerNps_roundedDown() {
        employee.setTaxRegime("NEW_REGIME");
        employee.setSalary(new BigDecimal("66666"));          // 10% of basic = 31,999.68

        @SuppressWarnings("unchecked") Map<String, Object> limits = (Map<String, Object>) body(ctrl.limits("EMP-1")).get("limits");
        assertThat(((Number) limits.get("employerNps80ccd2")).doubleValue()).isEqualTo(31_999.0);
        assertThat(ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(31_999)))).getStatusCode().value()).isEqualTo(200);
        assertThat(ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(32_000)))).getStatusCode().value()).isEqualTo(400);
    }

    private SalaryComponent basicShare(String percentage) {
        SalaryComponent c = new SalaryComponent();
        c.setCode("BASIC");
        c.setActive(true);
        c.setPercentage(new BigDecimal(percentage));
        return c;
    }

    @Test
    @DisplayName("the employer-NPS limit is worked out from what the pay run uses: the Monthly Gross, not a twelfth of the annual CTC")
    void employerNps_followsMonthlyGross() {
        employee.setTaxRegime("NEW_REGIME");
        employee.setSalary(new BigDecimal("75000"));            // basic 30,000 -> 3,60,000 a year -> 36,000
        employee.setAnnualCtc(new BigDecimal("1200000"));

        assertThat(ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(36_000)))).getStatusCode().value()).isEqualTo(200);
        assertThat(ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(36_001)))).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    @DisplayName("a zero or missing annual CTC changes nothing: the Monthly Gross is what the pay run uses")
    void employerNps_zeroCtcFallsBackToSalary() {
        employee.setTaxRegime("NEW_REGIME");
        employee.setAnnualCtc(BigDecimal.ZERO);

        assertThat(ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(36_000)))).getStatusCode().value()).isEqualTo(200);
        assertThat(ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(36_001)))).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    @DisplayName("when the salary structure gives basic a different share of gross, the employer-NPS limit follows it (same figure the pay run uses)")
    @SuppressWarnings("unchecked")
    void employerNps_followsConfiguredBasicShare() {
        employee.setTaxRegime("NEW_REGIME");
        when(componentRepo.findAll()).thenReturn(List.of(basicShare("50.00")));      // basic 37,500 of 75,000 -> 4,50,000 a year -> 45,000

        Map<String, Object> limits = (Map<String, Object>) body(ctrl.limits("EMP-1")).get("limits");
        assertThat(((Number) limits.get("employerNps80ccd2")).doubleValue()).isEqualTo(45_000.0);
        assertThat(ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(45_000)))).getStatusCode().value()).isEqualTo(200);
        assertThat(ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(45_001)))).getStatusCode().value()).isEqualTo(400);
    }

    @Test
    @DisplayName("employerNpsLimit: ten per cent of the annual basic, whole rupees rounded down; nothing when there is no basic")
    void employerNpsLimit_rule() {
        assertThat(tax.employerNpsLimit(new BigDecimal("360000"))).isEqualTo(36_000.0);
        assertThat(tax.employerNpsLimit(new BigDecimal("319996.80"))).isEqualTo(31_999.0);
        assertThat(tax.employerNpsLimit(BigDecimal.ZERO)).isNull();
        assertThat(tax.employerNpsLimit(null)).isNull();
        // the tax counts exactly this much: one rupee more is ignored
        double at = tax.calculate(1_200_000, "NEW_REGIME", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(36_000))), 360_000, 240_000).getAnnualTaxableIncome().doubleValue();
        double over = tax.calculate(1_200_000, "NEW_REGIME", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(36_001))), 360_000, 240_000).getAnnualTaxableIncome().doubleValue();
        assertThat(over).isEqualTo(at);
    }

    @Test
    @DisplayName("the regime check comes first: a save under the wrong regime is still the 409 about the regime, not a limit error")
    void regimeGuardComesFirst() {
        ResponseEntity<?> resp = ctrl.saveDeclaration("EMP-1", with("NEW_REGIME", d -> d.setEmployerNps80ccd2(rupees(900_000))));

        assertThat(resp.getStatusCode().value()).isEqualTo(409);
    }

    // ── the limits come from the configured caps, the same ones the tax uses ──────────────────────────────

    @Test
    @DisplayName("limits endpoint: the figures the save enforces - rent, 80E and other deductions are the employee's salary, employer NPS is 10% of basic")
    @SuppressWarnings("unchecked")
    void limitsEndpoint() {
        Map<String, Object> resp = body(ctrl.limits("EMP-1"));
        Map<String, Object> limits = (Map<String, Object>) resp.get("limits");

        assertThat(((Number) limits.get("section80c")).doubleValue()).isEqualTo(150_000.0);
        assertThat(((Number) limits.get("section80d")).doubleValue()).isEqualTo(25_000.0);
        assertThat(((Number) limits.get("nps80ccd")).doubleValue()).isEqualTo(50_000.0);
        assertThat(((Number) limits.get("homeLoanInterest24b")).doubleValue()).isEqualTo(200_000.0);
        assertThat(((Number) limits.get("hraRentPaid")).doubleValue()).isEqualTo(75_000.0);
        assertThat(((Number) limits.get("section80e")).doubleValue()).isEqualTo(900_000.0);
        assertThat(((Number) limits.get("otherDeductions")).doubleValue()).isEqualTo(900_000.0);
        assertThat(((Number) limits.get("employerNps80ccd2")).doubleValue()).isEqualTo(36_000.0);
        assertThat((Map<String, String>) resp.get("salaryBased")).containsOnly(
                Map.entry("hraRentPaid", "MONTHLY"), Map.entry("section80e", "YEARLY"), Map.entry("otherDeductions", "YEARLY"));
        assertThat(resp.get("employerNpsPctOfBasic")).isEqualTo(10);
    }

    private static IncomeTaxDeduction row(String section, String limit) {
        IncomeTaxDeduction d = new IncomeTaxDeduction();
        d.setSection(section);
        d.setLimitAmount(limit == null ? null : new BigDecimal(limit));
        return d;
    }

    @Test
    @DisplayName("when the admin changes a cap in the tax configuration, the save, the limits endpoint and the tax all use the new figure")
    @SuppressWarnings("unchecked")
    void configuredCapsAreTheOnesUsed() {
        IncomeTaxConfigService config = mock(IncomeTaxConfigService.class);
        when(config.getDeductions(anyString())).thenReturn(List.of(row("80C", "200000"), row("80D", "50000"), row("80E", null)));
        ReflectionTestUtils.setField(tax, "taxConfigService", config);

        assertThat(ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> d.setSection80c(rupees(200_000)))).getStatusCode().value()).isEqualTo(200);
        ResponseEntity<?> over = ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> d.setSection80c(rupees(200_001))));
        assertThat(over.getStatusCode().value()).isEqualTo(400);
        assertThat((String) body(over).get("message")).contains("Section 80C can be at most ₹2,00,000");
        assertThat(ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> d.setSection80d(rupees(50_000)))).getStatusCode().value()).isEqualTo(200);
        // a section with no configured row keeps the Finance Act figure
        assertThat(ctrl.saveDeclaration("EMP-1", with("OLD_REGIME", d -> d.setNps80ccd(rupees(50_001)))).getStatusCode().value()).isEqualTo(400);

        Map<String, Object> limits = (Map<String, Object>) body(ctrl.limits("EMP-1")).get("limits");
        assertThat(((Number) limits.get("section80c")).doubleValue()).isEqualTo(200_000.0);
        assertThat(((Number) limits.get("section80d")).doubleValue()).isEqualTo(50_000.0);
        assertThat(((Number) limits.get("nps80ccd")).doubleValue()).isEqualTo(50_000.0);
        // the tax counts at most the same figure
        double taxableAt200k = tax.calculate(900_000, "OLD_REGIME", with("OLD_REGIME", d -> d.setSection80c(rupees(200_000))), 360_000, 180_000).getAnnualTaxableIncome().doubleValue();
        assertThat(taxableAt200k).isEqualTo(650_000.0);       // 9,00,000 - 50,000 standard - 2,00,000
    }

    @Test
    @DisplayName("declarationLimit: the Finance Act figures when nothing is configured, none for 80E or an unknown section, any letter case")
    void declarationLimitFallbacks() {
        assertThat(tax.declarationLimit("80C")).isEqualTo(150_000.0);
        assertThat(tax.declarationLimit("80c")).isEqualTo(150_000.0);
        assertThat(tax.declarationLimit("80D")).isEqualTo(25_000.0);
        assertThat(tax.declarationLimit("80CCD1B")).isEqualTo(50_000.0);
        assertThat(tax.declarationLimit("24B")).isEqualTo(200_000.0);
        assertThat(tax.declarationLimit("80E")).isNull();
        assertThat(tax.declarationLimit("NOPE")).isNull();
    }
}
