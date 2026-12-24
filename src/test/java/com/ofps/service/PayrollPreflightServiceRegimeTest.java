package com.ofps.service;

import com.ofps.model.AttendancePeriod;
import com.ofps.model.Employee;
import com.ofps.repository.AttendancePeriodRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.TaxDeclarationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A regime on file that is neither OLD_REGIME nor NEW_REGIME (a legacy "Old" typed on the employee form) is taxed as the
 * New Regime. Changing how those rows are read would silently change TDS, so the preflight says so and points HR at the
 * regime change that fixes it.
 */
class PayrollPreflightServiceRegimeTest {

    private PayrollPreflightService svc;
    private EmployeeRepository employeeRepository;

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        AttendancePeriodRepository periods = mock(AttendancePeriodRepository.class);
        AttendancePeriod approved = new AttendancePeriod();
        approved.setStatus("APPROVED");
        when(periods.findByPayMonthAndPayYear("October", 2026)).thenReturn(Optional.of(approved));

        svc = new PayrollPreflightService();
        ReflectionTestUtils.setField(svc, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(svc, "taxDeclarationRepository", mock(TaxDeclarationRepository.class));
        ReflectionTestUtils.setField(svc, "attendancePeriodRepository", periods);
    }

    private Employee employee(String id, String regime) {
        Employee e = new Employee();
        e.setId(1L);
        e.setEmployeeId(id);
        e.setName("Name " + id);
        e.setStatus("Active");
        e.setSalary(new BigDecimal("75000"));
        e.setTaxRegime(regime);
        e.setBankAccountNumber("123456789012");
        e.setIfscCode("HDFC0001234");
        e.setPanNumber("ABCDE1234F");
        e.setUan("100200300400");
        return e;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> warnings() {
        return (List<Map<String, Object>>) svc.runPreflight("October", 2026).get("warnings");
    }

    @Test
    @DisplayName("a legacy 'Old' on file is warned about, naming the value and what payroll will do with it")
    void legacyOld_isWarnedAbout() {
        when(employeeRepository.findByStatus("Active")).thenReturn(List.of(employee("EMP-1", "Old")));

        List<Map<String, Object>> w = warnings();

        assertThat(w).extracting(m -> m.get("code")).contains("TAX_REGIME_UNRECOGNISED");
        Map<String, Object> issue = w.stream().filter(m -> "TAX_REGIME_UNRECOGNISED".equals(m.get("code"))).findFirst().orElseThrow();
        assertThat(issue.get("employeeId")).isEqualTo("EMP-1");
        assertThat((String) issue.get("message")).contains("'Old'").contains("New Regime").contains("regime change");
    }

    @Test
    @DisplayName("canonical regimes, and a regime not set at all, raise no such warning")
    void canonicalAndUnset_areNotWarnedAbout() {
        when(employeeRepository.findByStatus("Active")).thenReturn(List.of(
                employee("EMP-1", "OLD_REGIME"), employee("EMP-2", "NEW_REGIME"), employee("EMP-3", null)));

        assertThat(warnings()).extracting(m -> m.get("code")).doesNotContain("TAX_REGIME_UNRECOGNISED");
    }
}
