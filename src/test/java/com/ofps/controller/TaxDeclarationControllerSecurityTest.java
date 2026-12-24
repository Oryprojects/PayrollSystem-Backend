package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.TaxDeclaration;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.TaxCalculationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA bugs found 2026-08-21 during Employee Tax Declaration testing:
 *
 * 1. POST /api/tax-declaration/calculate only required isAuthenticated() — unlike every
 *    other endpoint in this controller (getDeclaration, saveDeclaration, regimeStatus, all
 *    correctly gated on @authz.isSelf(...) or HR/ADMIN) — so any logged-in employee could
 *    POST an arbitrary (sequential, enumerable) employeeId and get that other employee's
 *    exact annual gross salary + TDS breakdown back in the response.
 *
 * 2. saveDeclaration() floored declared deduction amounts at nothing but null — a negative
 *    value bypassed the client-side HTML min={0} via a direct API call and flowed straight
 *    into the stored declaration (and from there into TaxCalculationService's totals).
 */
class TaxDeclarationControllerSecurityTest {

    private TaxDeclarationController ctrl;
    private EmployeeRepository empRepo;
    private TaxDeclarationRepository taxRepo;
    private AuthorizationService authz;

    @BeforeEach
    void setUp() {
        empRepo = mock(EmployeeRepository.class);
        taxRepo = mock(TaxDeclarationRepository.class);
        authz = mock(AuthorizationService.class);

        ctrl = new TaxDeclarationController();
        ReflectionTestUtils.setField(ctrl, "empRepo", empRepo);
        ReflectionTestUtils.setField(ctrl, "taxRepo", taxRepo);
        ReflectionTestUtils.setField(ctrl, "taxService", new TaxCalculationService());
        ReflectionTestUtils.setField(ctrl, "authz", authz);
    }

    private Employee employee(String empId, double monthlyGross) {
        Employee e = new Employee();
        e.setEmployeeId(empId);
        e.setSalary(BigDecimal.valueOf(monthlyGross));
        return e;
    }

    @Test
    @DisplayName("An employee cannot preview another employee's tax calculation (IDOR)")
    void calculate_refusesAnotherEmployeesId() {
        when(empRepo.findByEmployeeId("EMP-VICTIM")).thenReturn(Optional.of(employee("EMP-VICTIM", 500_000.0)));
        Authentication caller = new UsernamePasswordAuthenticationToken("attacker", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")));
        when(authz.isSelf(caller, "EMP-VICTIM")).thenReturn(false);
        when(authz.hasAnyRole(caller, "HR", "ADMIN")).thenReturn(false);

        ResponseEntity<?> resp = ctrl.calculate(Map.of(
                "employeeId", "EMP-VICTIM",
                "regime", "NEW_REGIME",
                "annualGross", 0
        ), caller);

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
    }

    @Test
    @DisplayName("An employee CAN preview their own tax calculation")
    void calculate_allowsOwnEmployeeId() {
        when(empRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", 100_000.0)));
        Authentication caller = new UsernamePasswordAuthenticationToken("asha", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")));
        when(authz.isSelf(caller, "EMP-1")).thenReturn(true);

        ResponseEntity<?> resp = ctrl.calculate(Map.of(
                "employeeId", "EMP-1",
                "regime", "NEW_REGIME",
                "annualGross", 0
        ), caller);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("HR can preview any employee's tax calculation")
    void calculate_allowsHrForAnyEmployeeId() {
        when(empRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(employee("EMP-1", 100_000.0)));
        Authentication hr = new UsernamePasswordAuthenticationToken("hr1", "pw",
                List.of(new SimpleGrantedAuthority("ROLE_HR")));
        when(authz.isSelf(hr, "EMP-1")).thenReturn(false);
        when(authz.hasAnyRole(hr, "HR", "ADMIN")).thenReturn(true);

        ResponseEntity<?> resp = ctrl.calculate(Map.of(
                "employeeId", "EMP-1",
                "regime", "NEW_REGIME",
                "annualGross", 0
        ), hr);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    @DisplayName("saveDeclaration refuses a negative declared amount (it used to floor it silently) and stores nothing")
    void saveDeclaration_refusesNegativeAmounts() {
        Employee e = employee("EMP-1", 100_000.0);
        e.setTaxRegime("OLD_REGIME");
        when(empRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(e));
        when(taxRepo.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());

        TaxDeclaration incoming = new TaxDeclaration();
        incoming.setRegime("OLD_REGIME");
        incoming.setSection80c(BigDecimal.valueOf(-50000));

        ResponseEntity<?> resp = ctrl.saveDeclaration("EMP-1", incoming);

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat(String.valueOf(resp.getBody())).contains("Investment amount cannot be negative");
        org.mockito.Mockito.verify(taxRepo, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any(TaxDeclaration.class));
    }

    @Test
    @DisplayName("BUG-006: a confirmed save moves 'Last saved' even when the values are unchanged")
    void saveDeclaration_stampsUpdatedAtOnEverySuccessfulSave() {
        Employee e = employee("EMP-1", 100_000.0);
        e.setTaxRegime("OLD_REGIME");
        when(empRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(e));
        TaxDeclaration existing = new TaxDeclaration();
        existing.setEmployeeId("EMP-1");
        existing.setRegime("OLD_REGIME");
        existing.setSection80c(BigDecimal.valueOf(100000));
        java.time.LocalDateTime old = java.time.LocalDateTime.of(2020, 1, 1, 9, 0);
        existing.setUpdatedAt(old);
        when(taxRepo.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.of(existing));
        when(taxRepo.save(org.mockito.ArgumentMatchers.any(TaxDeclaration.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        TaxDeclaration incoming = new TaxDeclaration();      // identical figures to what is stored
        incoming.setRegime("OLD_REGIME");
        incoming.setSection80c(BigDecimal.valueOf(100000));
        ResponseEntity<?> resp = ctrl.saveDeclaration("EMP-1", incoming);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(((TaxDeclaration) resp.getBody()).getUpdatedAt()).isAfter(old);
    }

    @Test
    @DisplayName("BUG-006: updatedAt/declaredAt are serialised as zoned instants, not bare local times")
    void timestampsSerialiseWithAnExplicitZone() throws Exception {
        java.util.TimeZone original = java.util.TimeZone.getDefault();
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Kolkata"));
            TaxDeclaration d = new TaxDeclaration();
            d.setUpdatedAt(java.time.LocalDateTime.of(2026, 9, 24, 10, 5, 0));
            d.setDeclaredAt(java.time.LocalDateTime.of(2026, 9, 24, 10, 5, 0));

            String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(d);

            // 10:05 server-local (IST here) is 04:35 UTC; a bare "10:05" would be shown shifted.
            assertThat(json).contains("\"updatedAt\":\"2026-09-24T04:35:00Z\"");
            assertThat(json).contains("\"declaredAt\":\"2026-09-24T04:35:00Z\"");
        } finally {
            java.util.TimeZone.setDefault(original);
        }
    }
}
