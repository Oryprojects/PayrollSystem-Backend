package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.repository.CompanySettingsRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** PF follows the probation end date, not the day HR approves the review (owner, 2026-12-14). */
class PfFromProbationEndTest {

    private final PayrollService payroll = new PayrollService();

    private Employee stillOnProbationStatus(LocalDate end) {
        CompanySettingsRepository settings = mock(CompanySettingsRepository.class);
        when(settings.findAll()).thenReturn(List.of());   // defaults: no PF during probation
        ReflectionTestUtils.setField(payroll, "companySettingsRepository", settings);
        Employee e = new Employee();
        e.setDesignation("Software Engineer");
        e.setEmploymentType("Full-Time");
        e.setStatus("Probation");                          // HR has not approved yet
        e.setProbationEndDate(end);
        return e;
    }

    @Test
    @DisplayName("PF starts in the pay month after the month probation ends, although the review is still waiting")
    void startsFromTheEndDate() {
        Employee e = stillOnProbationStatus(LocalDate.of(2027, 3, 10));

        assertThat(payroll.isPfDeductible(e, 2, 2027)).isFalse();
        assertThat(payroll.isPfDeductible(e, 3, 2027)).isFalse();   // the month it ends in
        assertThat(payroll.isPfDeductible(e, 4, 2027)).isTrue();
    }

    @Test
    @DisplayName("an extension moves the start with the new end date")
    void movesWithAnExtension() {
        Employee e = stillOnProbationStatus(LocalDate.of(2027, 5, 31));

        assertThat(payroll.isPfDeductible(e, 4, 2027)).isFalse();
        assertThat(payroll.isPfDeductible(e, 6, 2027)).isTrue();
    }

    @Test
    @DisplayName("with no end date on record the status decides")
    void statusWhenNoDate() {
        Employee e = stillOnProbationStatus(null);

        assertThat(payroll.isPfDeductible(e, 4, 2027)).isFalse();
        e.setStatus("Active");
        assertThat(payroll.isPfDeductible(e, 4, 2027)).isTrue();
    }
}
