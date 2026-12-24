package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.TaxDeclaration;
import com.ofps.model.TaxRegimeChangeRequest;
import com.ofps.model.TaxRegimeHistory;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.AuditLogService;
import com.ofps.service.TaxRegimeChangeRequestService;
import com.ofps.service.TaxRegimeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Regime switching is year-round and timestamped: the status endpoint carries the history of every switch (newest
 * first) and the undecided request, with no per-financial-year lock or window; HR/Admin's direct override stamps a
 * history row and says when; an employee still cannot change the regime through the declaration save.
 */
class TaxDeclarationControllerRegimeTest {

    private TaxDeclarationController ctrl;
    private EmployeeRepository empRepo;
    private TaxDeclarationRepository taxRepo;
    private TaxRegimeService regimes;
    private TaxRegimeChangeRequestService requests;
    private AuditLogService audit;
    private AuthorizationService authz;
    private final Authentication hr = new UsernamePasswordAuthenticationToken("hr.priya", "pw",
            List.of(new SimpleGrantedAuthority("ROLE_HR")));
    private final Authentication employeeCaller = new UsernamePasswordAuthenticationToken("asha", "pw",
            List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")));

    private static final LocalDateTime SWITCHED = LocalDateTime.of(2026, 10, 8, 12, 14, 9);

    @BeforeEach
    void setUp() {
        empRepo = mock(EmployeeRepository.class);
        taxRepo = mock(TaxDeclarationRepository.class);
        regimes = mock(TaxRegimeService.class);
        requests = mock(TaxRegimeChangeRequestService.class);
        audit = mock(AuditLogService.class);
        authz = mock(AuthorizationService.class);
        when(authz.hasAnyRole(hr, "HR", "ADMIN")).thenReturn(true);
        when(authz.hasAnyRole(employeeCaller, "HR", "ADMIN")).thenReturn(false);

        ctrl = new TaxDeclarationController();
        ReflectionTestUtils.setField(ctrl, "authz", authz);
        ReflectionTestUtils.setField(ctrl, "empRepo", empRepo);
        ReflectionTestUtils.setField(ctrl, "taxRepo", taxRepo);
        ReflectionTestUtils.setField(ctrl, "taxRegimeService", regimes);
        ReflectionTestUtils.setField(ctrl, "regimeRequests", requests);
        ReflectionTestUtils.setField(ctrl, "auditLogService", audit);
        ReflectionTestUtils.setField(ctrl, "taxService", new com.ofps.service.TaxCalculationService());
        ReflectionTestUtils.setField(ctrl, "payrollService", mock(com.ofps.service.PayrollService.class));

        Employee e = new Employee();
        e.setEmployeeId("EMP-1");
        e.setTaxRegime("OLD_REGIME");
        when(empRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(e));
        when(requests.pendingFor(anyString())).thenReturn(Optional.empty());
    }

    private TaxRegimeHistory entry(long id, String from, String to, LocalDateTime at, String by, String source) {
        TaxRegimeHistory h = new TaxRegimeHistory();
        h.setId(id);
        h.setEmployeeId("EMP-1");
        h.setFromRegime(from);
        h.setToRegime(to);
        h.setChangedAt(at);
        h.setChangedBy(by);
        h.setSource(source);
        h.setReason("because");
        return h;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> body(ResponseEntity<?> resp) {
        return (Map<String, Object>) resp.getBody();
    }

    // ── regime-status ────────────────────────────────────────────────────────

    @Test
    @DisplayName("regime-status: current regime, the timestamped history newest first, the pending request - no FY lock or window")
    @SuppressWarnings("unchecked")
    void regimeStatus_carriesHistoryAndPending_andNoFinancialYearGates() {
        when(regimes.history("EMP-1")).thenReturn(List.of(
                entry(2, "NEW_REGIME", "OLD_REGIME", SWITCHED, "hr.priya", TaxRegimeHistory.SOURCE_REQUEST_APPROVED),
                entry(1, "OLD_REGIME", "NEW_REGIME", SWITCHED.minusMonths(5), "admin", TaxRegimeHistory.SOURCE_HR_OVERRIDE)));
        TaxRegimeChangeRequest pending = new TaxRegimeChangeRequest();
        pending.setId(9L);
        pending.setRequestedRegime("NEW_REGIME");
        pending.setCreatedAt(SWITCHED.plusDays(1));
        when(requests.pendingFor("EMP-1")).thenReturn(Optional.of(pending));

        Map<String, Object> status = body(ctrl.regimeStatus("EMP-1", hr));

        assertThat(status.get("regime")).isEqualTo("OLD_REGIME");
        List<Map<String, Object>> history = (List<Map<String, Object>>) status.get("history");
        assertThat(history).hasSize(2);
        assertThat(history.get(0).get("changedAt")).isEqualTo(SWITCHED);                // newest first = "since when"
        assertThat(history.get(0).get("toRegime")).isEqualTo("OLD_REGIME");
        assertThat(history.get(0).get("changedBy")).isEqualTo("hr.priya");
        assertThat(history.get(1).get("source")).isEqualTo("HR_OVERRIDE");
        Map<String, Object> p = (Map<String, Object>) status.get("pendingRequest");
        assertThat(p.get("id")).isEqualTo(9L);
        assertThat(p.get("requestedRegime")).isEqualTo("NEW_REGIME");
        assertThat(p.get("createdAt")).isEqualTo(SWITCHED.plusDays(1));

        assertThat(status).doesNotContainKeys("locked", "lockReason", "windowState", "windowStart", "windowEnd", "financialYear");
        assertThat((String) status.get("message")).doesNotContainIgnoringCase("financial year").doesNotContain("FY");
    }

    @Test
    @DisplayName("regime-status: the employee does not see HR's internal reason for a direct switch; HR does")
    @SuppressWarnings("unchecked")
    void regimeStatus_hidesHrsInternalReasonFromTheEmployee() {
        TaxRegimeHistory override = entry(3, "OLD_REGIME", "NEW_REGIME", SWITCHED, "admin", TaxRegimeHistory.SOURCE_HR_OVERRIDE);
        override.setReason("Confidential: payroll correction after audit");
        TaxRegimeHistory approved = entry(2, "NEW_REGIME", "OLD_REGIME", SWITCHED.minusDays(30), "hr.priya", TaxRegimeHistory.SOURCE_REQUEST_APPROVED);
        approved.setReason("My own reason");
        approved.setNote("Proofs seen");
        when(regimes.history("EMP-1")).thenReturn(List.of(override, approved));

        List<Map<String, Object>> asEmployee = (List<Map<String, Object>>) body(ctrl.regimeStatus("EMP-1", employeeCaller)).get("history");
        assertThat(asEmployee.get(0).get("reason")).isNull();
        assertThat(asEmployee.get(0).get("changedBy")).isEqualTo("admin");                // who and when stay visible
        assertThat(asEmployee.get(0).get("changedAt")).isEqualTo(SWITCHED);
        assertThat(asEmployee.get(1).get("reason")).isEqualTo("My own reason");           // their own request's reason and the note stay
        assertThat(asEmployee.get(1).get("note")).isEqualTo("Proofs seen");

        List<Map<String, Object>> asHr = (List<Map<String, Object>>) body(ctrl.regimeStatus("EMP-1", hr)).get("history");
        assertThat(asHr.get(0).get("reason")).isEqualTo("Confidential: payroll correction after audit");
    }

    @Test
    void regimeStatus_withNoHistoryAndNoPending_isEmptyNotNull() {
        when(regimes.history("EMP-1")).thenReturn(List.of());

        Map<String, Object> status = body(ctrl.regimeStatus("EMP-1", hr));

        assertThat((List<?>) status.get("history")).isEmpty();
        assertThat(status).containsEntry("pendingRequest", null);
    }

    // ── direct override by HR/Admin ──────────────────────────────────────────

    @Test
    @DisplayName("override: switches through the service, returns when it took effect, and logs it - no FY in the message")
    void override_switchesStampsAndLogs() {
        when(regimes.switchRegime(eq("EMP-1"), eq("NEW_REGIME"), eq("hr.priya"),
                eq(TaxRegimeHistory.SOURCE_HR_OVERRIDE), eq("Declared no investments"), isNull(), isNull(), any(LocalDateTime.class)))
                .thenReturn(entry(5, "OLD_REGIME", "NEW_REGIME", SWITCHED, "hr.priya", TaxRegimeHistory.SOURCE_HR_OVERRIDE));

        ResponseEntity<?> resp = ctrl.overrideRegime("EMP-1",
                Map.of("regime", "new_regime", "reason", "Declared no investments"), hr);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        Map<String, Object> out = body(resp);
        assertThat(out.get("regime")).isEqualTo("NEW_REGIME");
        assertThat(out.get("changedAt")).isEqualTo(SWITCHED);
        assertThat((String) out.get("message")).contains("New Regime").doesNotContain("FY");
        verify(audit).log(eq("hr.priya"), eq("TAX_REGIME_OVERRIDDEN"), eq("EMPLOYEE"),
                org.mockito.ArgumentMatchers.contains("OLD_REGIME → NEW_REGIME"));
    }

    @Test
    void override_toTheRegimeTheyAreAlreadyOn_isRejectedAndNothingIsLogged() {
        when(regimes.switchRegime(anyString(), anyString(), anyString(), anyString(), anyString(), any(), any(), any(LocalDateTime.class)))
                .thenReturn(null);

        ResponseEntity<?> resp = ctrl.overrideRegime("EMP-1", Map.of("regime", "OLD_REGIME", "reason", "x"), hr);

        assertThat(resp.getStatusCode().value()).isEqualTo(400);
        assertThat((String) body(resp).get("message")).contains("already on the Old Regime");
        org.mockito.Mockito.verifyNoInteractions(audit);
    }

    @Test
    void override_needsAReasonAndAValidRegimeAndAKnownEmployee() {
        assertThat(ctrl.overrideRegime("EMP-1", Map.of("regime", "OLD_REGIME", "reason", " "), hr)
                .getStatusCode().value()).isEqualTo(400);
        assertThat(ctrl.overrideRegime("EMP-1", Map.of("regime", "MIDDLE", "reason", "x"), hr)
                .getStatusCode().value()).isEqualTo(400);
        when(empRepo.findByEmployeeId("EMP-NOPE")).thenReturn(Optional.empty());
        assertThat(ctrl.overrideRegime("EMP-NOPE", Map.of("regime", "OLD_REGIME", "reason", "x"), hr)
                .getStatusCode().value()).isEqualTo(404);
    }

    // ── employee save path ───────────────────────────────────────────────────

    private static String openYear() {
        return TaxRegimeService.financialYearOf(LocalDate.now());
    }

    private Employee employeeStoredAs(String stored) {
        Employee e = new Employee();
        e.setEmployeeId("EMP-1");
        e.setTaxRegime(stored);
        when(empRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(e));
        return e;
    }

    private TaxDeclaration declaration(String fy, String regime) {
        TaxDeclaration d = new TaxDeclaration();
        d.setEmployeeId("EMP-1");
        d.setFinancialYear(fy);
        d.setRegime(regime);
        d.setSection80c(java.math.BigDecimal.valueOf(150000));
        return d;
    }

    @Test
    @DisplayName("an employee saving a declaration with a different regime is told which regime they are on and which one the save used, and pointed to the request flow")
    void saveDeclaration_withADifferentRegime_pointsToTheRequestFlow() {
        TaxDeclaration incoming = new TaxDeclaration();
        incoming.setFinancialYear("2026-27");
        incoming.setRegime("NEW_REGIME");   // the employee is on OLD_REGIME

        ResponseEntity<?> resp = ctrl.saveDeclaration("EMP-1", incoming);

        assertThat(resp.getStatusCode().value()).isEqualTo(409);
        String message = (String) body(resp).get("message");
        assertThat(message).contains("currently the Old Regime").contains("This save used the New Regime")
                .contains("Request a regime change").contains("next payroll run").contains("Refresh this page");
        assertThat(message).doesNotContainIgnoringCase("this financial year");
        verify(taxRepo, never()).save(any());
    }

    // ── the regime shown and saved is the one payroll applies today ──────────

    @Test
    @DisplayName("the open year's declaration is shown under the regime the employee is on today, even when it was saved under the other one - and nothing is written")
    void getDeclaration_showsTheRegimeTheEmployeeIsOnToday() {
        employeeStoredAs("NEW_REGIME");
        TaxDeclaration stored = declaration(openYear(), "OLD_REGIME");     // filed when they were on Old; HR switched them since
        when(taxRepo.findByEmployeeIdAndFinancialYear("EMP-1", openYear())).thenReturn(Optional.of(stored));

        TaxDeclaration shown = (TaxDeclaration) ctrl.getDeclaration("EMP-1", null).getBody();

        assertThat(shown.getRegime()).isEqualTo("NEW_REGIME");
        assertThat(shown.getSection80c()).isEqualByComparingTo("150000");     // the figures are the employee's own, untouched
        assertThat(stored.getRegime()).isEqualTo("OLD_REGIME");               // a copy was shown: the stored row is as it was
        verify(taxRepo, never()).save(any());
    }

    @Test
    @DisplayName("an earlier year's declaration keeps the regime it was filed under")
    void getDeclaration_leavesAnEarlierYearAsFiled() {
        employeeStoredAs("NEW_REGIME");
        when(taxRepo.findByEmployeeIdAndFinancialYear("EMP-1", "2024-25")).thenReturn(Optional.of(declaration("2024-25", "OLD_REGIME")));

        TaxDeclaration shown = (TaxDeclaration) ctrl.getDeclaration("EMP-1", "2024-25").getBody();

        assertThat(shown.getRegime()).isEqualTo("OLD_REGIME");
    }

    @Test
    @DisplayName("an employee record holding the legacy text 'Old' is shown as the New Regime - what payroll taxes them under")
    void getDeclaration_forALegacyValue_showsWhatPayrollApplies() {
        employeeStoredAs("Old");
        when(taxRepo.findByEmployeeIdAndFinancialYear("EMP-1", openYear())).thenReturn(Optional.of(declaration(openYear(), "OLD_REGIME")));

        assertThat(((TaxDeclaration) ctrl.getDeclaration("EMP-1", null).getBody()).getRegime()).isEqualTo("NEW_REGIME");
        assertThat(body(ctrl.regimeStatus("EMP-1", hr)).get("regime")).isEqualTo("NEW_REGIME");
        assertThat((String) body(ctrl.regimeStatus("EMP-1", hr)).get("message")).contains("the New Regime");
    }

    @Test
    @DisplayName("with no declaration yet, the blank one starts on the regime the employee is on")
    void getDeclaration_blankStartsOnTheCurrentRegime() {
        employeeStoredAs("OLD_REGIME");
        when(taxRepo.findByEmployeeIdAndFinancialYear("EMP-1", openYear())).thenReturn(Optional.empty());

        assertThat(((TaxDeclaration) ctrl.getDeclaration("EMP-1", null).getBody()).getRegime()).isEqualTo("OLD_REGIME");
    }

    @Test
    @DisplayName("an employee whose record holds the legacy text 'New' can save a declaration (it used to be refused as a regime change)")
    void saveDeclaration_forALegacyStoredValue_isNotMistakenForARegimeChange() {
        employeeStoredAs("New");
        when(taxRepo.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        when(taxRepo.save(any(TaxDeclaration.class))).thenAnswer(i -> i.getArgument(0));
        TaxDeclaration incoming = new TaxDeclaration();
        incoming.setRegime("NEW_REGIME");
        incoming.setSection80c(java.math.BigDecimal.valueOf(1000));

        ResponseEntity<?> resp = ctrl.saveDeclaration("EMP-1", incoming);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(((TaxDeclaration) resp.getBody()).getRegime()).isEqualTo("NEW_REGIME");
    }

    @Test
    @DisplayName("saving a declaration never rewrites the employee record, so a legacy 'Old' is not turned into NEW_REGIME behind HR's back")
    void saveDeclaration_doesNotTouchTheEmployeeRecord() {
        Employee legacy = employeeStoredAs("Old");
        when(taxRepo.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        when(taxRepo.save(any(TaxDeclaration.class))).thenAnswer(i -> i.getArgument(0));
        TaxDeclaration incoming = new TaxDeclaration();
        incoming.setRegime("NEW_REGIME");                  // what payroll applies to "Old"

        assertThat(ctrl.saveDeclaration("EMP-1", incoming).getStatusCode().value()).isEqualTo(200);

        verify(empRepo, never()).save(any());
        assertThat(legacy.getTaxRegime()).isEqualTo("Old");
    }

    @Test
    @DisplayName("a save with no regime at all is stored under the regime the employee is on")
    void saveDeclaration_withoutARegime_usesTheCurrentOne() {
        employeeStoredAs("OLD_REGIME");
        when(taxRepo.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        when(taxRepo.save(any(TaxDeclaration.class))).thenAnswer(i -> i.getArgument(0));
        TaxDeclaration incoming = new TaxDeclaration();
        incoming.setRegime(null);

        ResponseEntity<?> resp = ctrl.saveDeclaration("EMP-1", incoming);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(((TaxDeclaration) resp.getBody()).getRegime()).isEqualTo("OLD_REGIME");
    }

    @Test
    @DisplayName("a save may spell the regime 'Old' / 'old regime' style as long as it is the one the employee is on; an unknown value is a 400")
    void saveDeclaration_regimeSpelling() {
        employeeStoredAs("OLD_REGIME");
        when(taxRepo.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        when(taxRepo.save(any(TaxDeclaration.class))).thenAnswer(i -> i.getArgument(0));

        TaxDeclaration spelled = new TaxDeclaration();
        spelled.setRegime("Old");
        assertThat(ctrl.saveDeclaration("EMP-1", spelled).getStatusCode().value()).isEqualTo(200);

        TaxDeclaration garbage = new TaxDeclaration();
        garbage.setRegime("whatever");
        assertThat(ctrl.saveDeclaration("EMP-1", garbage).getStatusCode().value()).isEqualTo(400);
    }
}
