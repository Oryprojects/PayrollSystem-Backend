package com.ofps.common;

import com.ofps.common.EmployeeTemplate.Column;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The shared column list, the choices and the CTC rule behind the bulk upload template and the upload itself. */
class EmployeeTemplateColumnsTest {

    @Test
    void everyFieldHasOneColumnAndNoHeadingIsReadAsTwoFields() {
        assertThat(EmployeeTemplate.COLUMNS).extracting(Column::field).containsExactly(EmployeeTemplate.Field.values());
        Map<String, EmployeeTemplate.Field> owner = new HashMap<>();
        for (Column c : EmployeeTemplate.COLUMNS) {
            assertThat(c.keys().get(0)).as("the template's own heading is read back").isEqualTo(EmployeeTemplate.key(c.heading()));
            for (String k : c.keys()) {
                assertThat(owner.put(k, c.field())).as("'%s' belongs to one field only", k).isNull();
            }
        }
    }

    @Test
    void headingsAreReadWithoutTheirHints() {
        assertThat(EmployeeTemplate.key("Date of Joining * (DD/MM/YYYY)")).isEqualTo("date of joining");
        assertThat(EmployeeTemplate.key("Salary (₹)")).isEqualTo("salary");
        assertThat(EmployeeTemplate.key("Variable Pay %")).isEqualTo("variable pay");
        assertThat(EmployeeTemplate.column(EmployeeTemplate.Field.ANNUAL_CTC).label()).isEqualTo("Annual CTC");
    }

    @Test
    void columnLetters() {
        assertThat(EmployeeTemplate.letter(0)).isEqualTo("A");
        assertThat(EmployeeTemplate.letter(25)).isEqualTo("Z");
        assertThat(EmployeeTemplate.letter(26)).isEqualTo("AA");
        assertThat(EmployeeTemplate.letter(38)).isEqualTo("AM");
    }

    @Test
    void theCtcIsTheAddEmployeeFormsFigure() {
        // annualCtcFor(gross) in frontend/src/utils/salaryStructure.js: (gross + employer PF + 1,000) x 12, PF 12% of a Basic
        // of 40% capped at 15,000
        long[][] formFigures = {
            {5000, 74880}, {10000, 137760}, {12000, 162912}, {15000, 200640}, {20000, 263520}, {25000, 326400},
            {30000, 389280}, {35000, 452160}, {42000, 537600}, {55000, 693600}, {75000, 933600}, {95000, 1173600},
            {100000, 1233600}, {150000, 1833600}, {250000, 3033600},
        };
        for (long[] f : formFigures) {
            assertThat(SalaryStructure.annualCtcFor(BigDecimal.valueOf(f[0]))).as("gross %d", f[0])
                    .isEqualByComparingTo(BigDecimal.valueOf(f[1]));
            assertThat(SalaryStructure.monthlyGrossFor(BigDecimal.valueOf(f[1]), true)).as("and back, gross %d", f[0])
                    .isEqualByComparingTo(BigDecimal.valueOf(f[0]));
        }
        assertThat(SalaryStructure.annualCtcFor(null)).isNull();
        assertThat(SalaryStructure.annualCtcFor(BigDecimal.ZERO)).isNull();
    }

    @Test
    void choicesForgiveCaseAndSpacesButGuessNothing() {
        assertThat(EmployeeChoices.canonical(EmployeeChoices.STATES, "  andhra   PRADESH ")).isEqualTo("Andhra Pradesh");
        assertThat(EmployeeChoices.canonical(EmployeeChoices.STATES, "Tamilnadu")).isNull();
        assertThat(EmployeeChoices.canonical(EmployeeChoices.BLOOD_GROUPS, "ab+")).isEqualTo("AB+");
        assertThat(EmployeeChoices.canonical(EmployeeChoices.GENDERS, null)).isNull();
    }

    @Test
    void lengthsAreReadAsTheFormWritesThem() {
        assertThat(EmployeeChoices.months("6 months", EmploymentPeriods.PROBATION_MONTHS)).isEqualTo(6);
        assertThat(EmployeeChoices.months("1 month", EmploymentPeriods.PROBATION_MONTHS)).isEqualTo(1);
        assertThat(EmployeeChoices.months("12", EmploymentPeriods.PROBATION_MONTHS)).isEqualTo(12);
        assertThat(EmployeeChoices.months("Not applicable", EmploymentPeriods.PROBATION_MONTHS)).isZero();
        assertThat(EmployeeChoices.months("Not applicable", EmploymentPeriods.INTERNSHIP_MONTHS)).as("an internship always has a length").isNull();
        assertThat(EmployeeChoices.months("5 months", EmploymentPeriods.PROBATION_MONTHS)).isNull();
        assertThat(EmployeeChoices.monthsLabels(EmploymentPeriods.PROBATION_MONTHS))
                .containsExactly("Not applicable", "1 month", "2 months", "3 months", "6 months", "9 months", "12 months");
    }
}
