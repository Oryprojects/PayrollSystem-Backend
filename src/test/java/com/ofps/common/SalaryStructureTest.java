package com.ofps.common;

import com.ofps.model.Employee;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** The company's CTC rule (owner, 2026-12-10): CTC = (Monthly Gross + employer PF + Rs 1,000 health insurance) x 12. */
class SalaryStructureTest {

    @AfterEach
    void defaults() {
        SalaryStructure.bindPolicy(null);
    }

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private static Employee of(String type, String designation) {
        Employee e = new Employee();
        e.setEmploymentType(type);
        e.setDesignation(designation);
        return e;
    }

    @Test
    @DisplayName("above the PF ceiling the company adds 1,800 PF and 1,000 insurance: 97,200 a month is 12,00,000 a year, and back")
    void aboveTheCeiling() {
        assertThat(SalaryStructure.employerPf(d("97200"), true)).isEqualByComparingTo("1800");
        assertThat(SalaryStructure.annualCtcFor(d("97200"))).isEqualByComparingTo("1200000");
        assertThat(SalaryStructure.monthlyGrossFor(d("1200000"), true)).isEqualByComparingTo("97200");
    }

    @Test
    @DisplayName("below the ceiling PF is 12% of a 40% Basic: 15,000 a month adds 720")
    void belowTheCeiling() {
        assertThat(SalaryStructure.employerPf(d("15000"), true)).isEqualByComparingTo("720");
        assertThat(SalaryStructure.annualCtcFor(d("15000"))).isEqualByComparingTo("200640");
        assertThat(SalaryStructure.monthlyGrossFor(d("200640"), true)).isEqualByComparingTo("15000");
    }

    @Test
    @DisplayName("a round CTC gives the largest whole-rupee gross that fits in it, never a rupee over: 5,00,000 is 38,866")
    void aRoundCtc() {
        assertThat(SalaryStructure.monthlyGrossFor(d("500000"), true)).isEqualByComparingTo("38866");
        assertThat(SalaryStructure.annualCtcFor(d("38866"))).isLessThanOrEqualTo(d("500000"));
        assertThat(SalaryStructure.annualCtcFor(d("38867"))).isGreaterThan(d("500000"));
        assertThat(SalaryStructure.agrees(null, d("38866"), d("500000"))).isTrue();
        assertThat(SalaryStructure.agrees(null, d("41666.67"), d("500000"))).as("CTC / 12 is not the gross any more").isFalse();
    }

    @Test
    @DisplayName("an intern has no PF unless Settings give interns PF; so no health insurance either")
    void interns() {
        Employee intern = of("Intern", "Software Intern");
        assertThat(SalaryStructure.pfApplies(intern)).isFalse();
        assertThat(SalaryStructure.annualCtcFor(intern, d("15000"))).isEqualByComparingTo("180000");
        assertThat(SalaryStructure.monthlyGrossFor(intern, d("200000"))).isEqualByComparingTo("16666");

        SalaryStructure.bindPolicy(() -> new SalaryStructure.Policy(true, true));
        assertThat(SalaryStructure.pfApplies(intern)).isTrue();
        assertThat(SalaryStructure.pfApplies(of("Full-Time", "Developer"))).isTrue();
    }

    @Test
    @DisplayName("with the statutory ceiling switched off in Settings, PF is 12% of the whole Basic")
    void ceilingOff() {
        SalaryStructure.bindPolicy(() -> new SalaryStructure.Policy(false, false));
        assertThat(SalaryStructure.employerPf(d("97200"), true)).isEqualByComparingTo("4666");   // 12% of 38,880
        assertThat(SalaryStructure.monthlyGrossFor(SalaryStructure.annualCtcFor(d("97200")), true)).isEqualByComparingTo("97200");
    }

    @Test
    @DisplayName("Settings that cannot be read fall back to the company defaults rather than failing a save")
    void unreadableSettings() {
        SalaryStructure.bindPolicy(() -> { throw new IllegalStateException("no database"); });
        assertThat(SalaryStructure.policy()).isEqualTo(SalaryStructure.Policy.DEFAULT);
        assertThat(SalaryStructure.annualCtcFor(d("97200"))).isEqualByComparingTo("1200000");
    }

    @Test
    @DisplayName("no gross, no CTC; a CTC below the insurance alone leaves no gross")
    void nothing() {
        assertThat(SalaryStructure.annualCtcFor(null)).isNull();
        assertThat(SalaryStructure.monthlyGrossFor(null, true)).isNull();
        assertThat(SalaryStructure.monthlyGrossFor(d("6000"), true)).isEqualByComparingTo("0");
    }
}
