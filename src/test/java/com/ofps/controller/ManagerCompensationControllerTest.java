package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.CompensationRequestService;
import com.ofps.service.CompensationRunCheck;
import com.ofps.service.CompensationStructure;
import com.ofps.service.PayPeriodCalculator;
import com.ofps.service.PayStructureFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The manager's side of Compensation. What the controller owns is WHO may propose a raise for WHOM (the service owns what makes a
 * raise valid): direct reports only, and never yourself, whatever the role.
 */
class ManagerCompensationControllerTest {

    private ManagerCompensationController ctrl;
    private AuthorizationService authz;
    private EmployeeRepository employeeRepository;
    private CompensationRequestService service;
    private CompensationRequestRepository requests;
    private PayrollRunRepository runs;
    private com.ofps.service.PayableCycles payable;
    private List<com.ofps.model.CompensationPayType> payTypeRows;
    private CompensationRunCheck runCheck;
    private com.ofps.repository.PayrollRunRepository payrollRuns;

    private final Authentication auth = new UsernamePasswordAuthenticationToken("manager", "pw", List.of());

    @BeforeEach
    void setUp() {
        authz = mock(AuthorizationService.class);
        employeeRepository = mock(EmployeeRepository.class);
        service = mock(CompensationRequestService.class);
        requests = mock(CompensationRequestRepository.class);
        runs = mock(PayrollRunRepository.class);

        ctrl = new ManagerCompensationController();
        ReflectionTestUtils.setField(ctrl, "authz", authz);
        ReflectionTestUtils.setField(ctrl, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(ctrl, "service", service);
        ReflectionTestUtils.setField(ctrl, "requests", requests);
        ReflectionTestUtils.setField(ctrl, "payPeriodCalculator", new PayPeriodCalculator());
        payable = new com.ofps.service.PayableCycles();
        ReflectionTestUtils.setField(payable, "runRepository", runs);
        ReflectionTestUtils.setField(payable, "payPeriodCalculator", new PayPeriodCalculator());
        ReflectionTestUtils.setField(ctrl, "payableCycles", payable);
        payTypeRows = PayStructureFixture.seed();
        ReflectionTestUtils.setField(ctrl, "structure", PayStructureFixture.structure(PayStructureFixture.repository(payTypeRows),
                mock(com.ofps.repository.CompanySettingsRepository.class), mock(com.ofps.service.AuditLogService.class), null));
        runCheck = mock(CompensationRunCheck.class);
        payrollRuns = mock(com.ofps.repository.PayrollRunRepository.class);
        ReflectionTestUtils.setField(ctrl, "runCheck", runCheck);
        ReflectionTestUtils.setField(ctrl, "payrollRuns", payrollRuns);
        when(authz.resolvePrincipalEmail(auth)).thenReturn("manager@oryfolks.com");
        // who the caller may propose for is AuthorizationService's rule (AuthorizationServiceProposePayTest); here: everyone offered
        when(authz.proposablePeople(any())).thenReturn(e -> true);
    }

    private Employee employee(long id, String employeeId, String name, String ctc) {
        Employee e = new Employee();
        e.setId(id);
        e.setEmployeeId(employeeId);
        e.setName(name);
        e.setDepartment("Engineering");
        e.setStatus("Active");
        e.setAnnualCtc(new BigDecimal(ctc));
        e.setIsDeleted(false);
        return e;
    }

    private Map<String, Object> body(String employeeId) {
        return Map.of("employeeId", employeeId, "newAnnualCtc", 900000, "payMonth", 11, "payYear", 2026, "reason", "Annual review");
    }

    private CompensationRequest increment(long id, String employeeId, Status status, LocalDate effective) {
        CompensationRequest r = new CompensationRequest();
        r.setId(id);
        r.setKind(Kind.INCREMENT);
        r.setEmployeeId(employeeId);
        r.setEmployeeName(employeeId);
        r.setOldAnnualCtc(new BigDecimal("720000"));
        r.setNewAnnualCtc(new BigDecimal("900000"));
        r.setEffectiveFrom(effective);
        r.setStatus(status);
        r.setReason("Annual review");
        r.setCreatedBy("manager");
        return r;
    }

    // ── proposing ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("a manager can propose a raise for a direct report; the request is made in their name")
    void proposeForAReport() {
        when(authz.canProposePayFor(auth, "EMP-1")).thenReturn(true);
        CompensationRequest saved = increment(41, "EMP-1", Status.PENDING, LocalDate.of(2026, 10, 21));
        saved.setEmployeeName("Priya");
        saved.setPayType("PROMOTION_INCREMENT");
        when(service.proposeIncrement(eq("manager"), eq("EMP-1"), isNull(), eq(11), eq(2026), eq(new BigDecimal("900000")), eq("Annual review"),
                any(LocalDate.class))).thenReturn(saved);

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.propose(body("EMP-1"), auth);

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(resp.getBody().getMessage()).contains("Priya");
        assertThat(resp.getBody().getData()).containsEntry("id", 41L).containsEntry("payMonth", "NOV 2026")
                .containsEntry("status", Status.PENDING).containsEntry("incrementPct", "25.00")
                .containsEntry("payType", "PROMOTION_INCREMENT").containsEntry("payTypeLabel", "Promotion or role-change increment");
    }

    @Test
    @DisplayName("the pay type a manager picks is passed to the service; none picked means the service's default")
    void proposeNamesThePayType() {
        when(authz.canProposePayFor(auth, "EMP-1")).thenReturn(true);
        CompensationRequest saved = increment(41, "EMP-1", Status.PENDING, LocalDate.of(2026, 10, 21));
        when(service.proposeIncrement(eq("manager"), eq("EMP-1"), eq("PROMOTION_INCREMENT"), eq(11), eq(2026), any(), any(), any(LocalDate.class)))
                .thenReturn(saved);

        ctrl.propose(Map.of("employeeId", "EMP-1", "payType", "PROMOTION_INCREMENT", "newAnnualCtc", 900000, "payMonth", 11, "payYear", 2026,
                "reason", "Moved to team lead"), auth);

        verify(service).proposeIncrement(eq("manager"), eq("EMP-1"), eq("PROMOTION_INCREMENT"), eq(11), eq(2026), eq(new BigDecimal("900000")),
                eq("Moved to team lead"), any(LocalDate.class));
    }

    @Test
    @DisplayName("nobody can propose a raise for themselves, and the refusal says why")
    void cannotProposeForYourself() {
        when(authz.canProposePayFor(auth, "EMP-DEMO-MGR")).thenReturn(false);
        when(authz.isSelf(auth, "EMP-DEMO-MGR")).thenReturn(true);

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.propose(body("EMP-DEMO-MGR"), auth);

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        assertThat(resp.getBody().getMessage()).contains("for yourself");
        verify(service, never()).proposeIncrement(any(), any(), any(), anyInt(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("nor for someone who does not report to you")
    void cannotProposeForSomeoneElsesReport() {
        when(authz.canProposePayFor(auth, "EMP-OTHER")).thenReturn(false);

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.propose(body("EMP-OTHER"), auth);

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        assertThat(resp.getBody().getMessage()).contains("people who report to you");
        verify(service, never()).proposeIncrement(any(), any(), any(), anyInt(), anyInt(), any(), any(), any());
    }

    @Test
    @DisplayName("a missing employee or an unreadable number is a 400 before anything is asked of the service")
    void badInput() {
        assertThat(ctrl.propose(Map.of("newAnnualCtc", 1), auth).getStatusCode().value()).isEqualTo(400);

        when(authz.canProposePayFor(auth, "EMP-1")).thenReturn(true);
        assertThat(ctrl.propose(Map.of("employeeId", "EMP-1", "newAnnualCtc", "lots", "payMonth", 11, "payYear", 2026), auth)
                .getStatusCode().value()).isEqualTo(400);
        assertThat(ctrl.propose(Map.of("employeeId", "EMP-1", "newAnnualCtc", 900000, "payYear", 2026), auth)
                .getStatusCode().value()).isEqualTo(400);
        verify(service, never()).proposeIncrement(any(), any(), any(), anyInt(), anyInt(), any(), any(), any());
    }

    // ── the team table ────────────────────────────────────────────────────────

    @Test
    @DisplayName("the team lists direct reports who are employed, never the manager themselves, with their CTC and any raise in flight")
    void team() {
        Employee self = employee(1, "EMP-DEMO-MGR", "Manager", "1440000");
        Employee priya = employee(2, "EMP-P", "Priya", "720000.00");
        Employee gone = employee(3, "EMP-G", "Gone", "600000");
        gone.setStatus("Terminated");
        Employee deleted = employee(4, "EMP-D", "Deleted", "600000");
        deleted.setIsDeleted(true);
        when(employeeRepository.findByEmail("manager@oryfolks.com")).thenReturn(Optional.of(self));
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com"))
                .thenReturn(List.of(self, priya, gone, deleted));
        when(requests.findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(List.of("EMP-P"))).thenReturn(List.of(
                increment(10, "EMP-P", Status.PENDING, LocalDate.of(2026, 11, 21)),
                increment(9, "EMP-P", Status.APPROVED, LocalDate.of(2025, 4, 21)),
                increment(8, "EMP-P", Status.APPROVED, LocalDate.of(2024, 4, 21)),
                increment(7, "EMP-P", Status.REJECTED, LocalDate.of(2026, 1, 21))));

        List<Map<String, Object>> rows = ctrl.team(auth).getBody().getData();

        assertThat(rows).hasSize(1);
        Map<String, Object> row = rows.get(0);
        assertThat(row).containsEntry("employeeId", "EMP-P").containsEntry("name", "Priya");
        assertThat((BigDecimal) row.get("annualCtc")).isEqualByComparingTo("720000");
        assertThat((BigDecimal) row.get("monthlyGross")).isEqualByComparingTo("60000");
        assertThat(((Map<?, ?>) row.get("pendingIncrement")).get("id")).isEqualTo(10L);
        assertThat(((Map<?, ?>) row.get("lastIncrement")).get("id")).as("the newest APPROVED one by effective date").isEqualTo(9L);
    }

    @Test
    @DisplayName("Bug-01: a newly added employee whose Monthly Gross is not a twelfth of the CTC (15,000 on 2,00,000) shows 15,000 in the team table, as the Admin profile does")
    void teamShowsTheMonthlyGrossNotACtcTwelfth() {
        Employee self = employee(1, "EMP-DEMO-MGR", "Manager", "1440000");
        Employee lokesh = employee(2, "EMP-L", "Lokesh", "200000");
        lokesh.setSalary(new BigDecimal("15000"));
        when(employeeRepository.findByEmail("manager@oryfolks.com")).thenReturn(Optional.of(self));
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(self, lokesh));

        Map<String, Object> row = ctrl.team(auth).getBody().getData().get(0);

        assertThat(row).containsEntry("employeeId", "EMP-L");
        assertThat((BigDecimal) row.get("monthlyGross")).as("not 16,667, which is the CTC / 12").isEqualByComparingTo("15000");
        assertThat((BigDecimal) row.get("annualCtc")).isEqualByComparingTo("200000");
    }

    @Test
    @DisplayName("an Admin's list is the current people the rule lets the Admin propose for, looked for among everyone, never the Admin")
    void adminSeesWhomTheRuleAllows() {
        Employee self = employee(1, "EMP-DEMO-ADMIN", "Admin", "1800000");
        Employee priya = employee(2, "EMP-P", "Priya", "720000.00");
        Employee ravi = employee(3, "EMP-R", "Ravi", "960000");
        Employee gone = employee(4, "EMP-G", "Gone", "600000");
        gone.setStatus("Terminated");
        Employee deleted = employee(5, "EMP-D", "Deleted", "600000");
        deleted.setIsDeleted(true);
        when(authz.hasAnyRole(auth, "ADMIN")).thenReturn(true);
        when(authz.resolvePrincipalEmail(auth)).thenReturn("admin@oryfolks.com");
        when(employeeRepository.findByEmail("admin@oryfolks.com")).thenReturn(Optional.of(self));
        // Nobody reports to this Admin: a manager's list would be empty.
        when(employeeRepository.findByReportingManagerIgnoreCase("admin@oryfolks.com")).thenReturn(List.of());
        when(employeeRepository.findAll()).thenReturn(List.of(self, priya, ravi, gone, deleted));
        // say Priya is HR (the Admin's) and Ravi is a manager's employee (not the Admin's)
        when(authz.proposablePeople(auth)).thenReturn(e -> !"EMP-R".equals(e.getEmployeeId()));
        when(authz.loginRoleOf(priya)).thenReturn("HR");

        List<Map<String, Object>> rows = ctrl.team(auth).getBody().getData();

        assertThat(rows).extracting(r -> r.get("employeeId")).containsExactly("EMP-P");
        assertThat(rows.get(0).get("role")).as("the row says which kind of person it is").isEqualTo("HR");
    }

    @Test
    @DisplayName("an Admin is told whom the Admin proposes for when trying someone else's report")
    void adminRefusalNamesTheRule() {
        when(authz.hasAnyRole(auth, "ADMIN")).thenReturn(true);
        when(authz.canProposePayFor(auth, "EMP-OTHER")).thenReturn(false);

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.propose(body("EMP-OTHER"), auth);

        assertThat(resp.getStatusCode().value()).isEqualTo(403);
        assertThat(resp.getBody().getMessage()).contains("HR staff, managers").contains("reporting manager");
    }

    @Test
    @DisplayName("a manager's list is still only their own direct reports, even if the whole company is in the table")
    void managerStillSeesOnlyTheirReports() {
        Employee self = employee(1, "EMP-DEMO-MGR", "Manager", "1440000");
        Employee priya = employee(2, "EMP-P", "Priya", "720000.00");
        Employee stranger = employee(3, "EMP-S", "Stranger", "960000");
        when(employeeRepository.findByEmail("manager@oryfolks.com")).thenReturn(Optional.of(self));
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(priya));
        when(employeeRepository.findAll()).thenReturn(List.of(self, priya, stranger));

        List<Map<String, Object>> rows = ctrl.team(auth).getBody().getData();

        assertThat(rows).extracting(r -> r.get("employeeId")).containsExactly("EMP-P");
    }

    @Test
    @DisplayName("a manager's list leaves out the reports whose pay the Admin proposes (HR staff and managers)")
    void managerListLeavesOutHrAndManagers() {
        Employee self = employee(1, "EMP-DEMO-MGR", "Manager", "1440000");
        Employee priya = employee(2, "EMP-P", "Priya", "720000.00");
        Employee hrPerson = employee(3, "EMP-HR", "Demo HR", "900000");
        when(employeeRepository.findByEmail("manager@oryfolks.com")).thenReturn(Optional.of(self));
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(priya, hrPerson));
        when(authz.proposablePeople(auth)).thenReturn(e -> !"EMP-HR".equals(e.getEmployeeId()));

        List<Map<String, Object>> rows = ctrl.team(auth).getBody().getData();

        assertThat(rows).extracting(r -> r.get("employeeId")).containsExactly("EMP-P");
    }

    private CompensationRequest bonus(long id, String employeeId, Status status, LocalDate effective) {
        CompensationRequest r = new CompensationRequest();
        r.setId(id);
        r.setKind(Kind.BONUS);
        r.setEmployeeId(employeeId);
        r.setAmount(new BigDecimal("10000"));
        r.setEffectiveFrom(effective);
        r.setStatus(status);
        r.setReason("Festival");
        return r;
    }

    private CompensationRequest typed(CompensationRequest r, String payType) {
        r.setPayType(payType);
        return r;
    }

    @Test
    @DisplayName("each person's row says how many of each pay type count towards its yearly limit, by financial year")
    void teamShowsWhatCountsTowardsTheYearlyLimits() {
        Employee priya = employee(2, "EMP-P", "Priya", "720000.00");
        when(employeeRepository.findByEmail("manager@oryfolks.com")).thenReturn(Optional.empty());
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(priya));
        when(requests.findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(List.of("EMP-P"))).thenReturn(List.of(
                increment(10, "EMP-P", Status.PENDING, LocalDate.of(2026, 11, 21)),          // DEC 2026 pay: 2026-27
                increment(9, "EMP-P", Status.APPROVED, LocalDate.of(2026, 5, 21)),           // JUN 2026 pay: 2026-27
                increment(8, "EMP-P", Status.APPROVED, LocalDate.of(2025, 11, 21)),          // DEC 2025 pay: 2025-26
                increment(7, "EMP-P", Status.REJECTED, LocalDate.of(2026, 7, 21)),           // not counted
                increment(6, "EMP-P", Status.CANCELLED, LocalDate.of(2026, 7, 21)),         // not counted
                typed(bonus(20, "EMP-P", Status.APPLIED, LocalDate.of(2026, 9, 21)), "SPOT_AWARD"),     // OCT 2026 pay: 2026-27
                typed(bonus(21, "EMP-P", Status.PENDING, LocalDate.of(2027, 3, 21)), "SPOT_AWARD"),     // APR 2027 pay: 2027-28
                typed(bonus(24, "EMP-P", Status.APPROVED, LocalDate.of(2026, 10, 21)), "SPOT_AWARD"),   // NOV 2026 pay: 2026-27
                bonus(25, "EMP-P", Status.APPLIED, LocalDate.of(2026, 9, 21)),                // from before pay types: the performance bonus
                typed(bonus(22, "EMP-P", Status.REJECTED, LocalDate.of(2026, 9, 21)), "SPOT_AWARD"),    // not counted
                typed(bonus(23, "EMP-P", Status.CANCELLED, LocalDate.of(2026, 9, 21)), "SPOT_AWARD"))); // not counted

        Map<String, Object> row = ctrl.team(auth).getBody().getData().get(0);

        assertThat(row.get("usageByYear")).isEqualTo(Map.of(
                "ANNUAL_INCREMENT", Map.of("2025-26", 1, "2026-27", 2),
                "SPOT_AWARD", Map.of("2026-27", 2, "2027-28", 1),
                "PERFORMANCE_BONUS", Map.of("2026-27", 1)));
        assertThat(row).doesNotContainKeys("raisesByYear", "bonusesByYear");
    }

    @Test
    @DisplayName("a raise HR took back is neither the person's last raise nor a place used in the year's limit")
    void teamIgnoresAReversedRaise() {
        Employee priya = employee(2, "EMP-P", "Priya", "720000.00");
        when(employeeRepository.findByEmail("manager@oryfolks.com")).thenReturn(Optional.empty());
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(priya));
        when(requests.findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(List.of("EMP-P"))).thenReturn(List.of(
                increment(10, "EMP-P", Status.REVOKED, LocalDate.of(2026, 11, 21)),           // DEC 2026 pay, taken back
                increment(9, "EMP-P", Status.APPROVED, LocalDate.of(2026, 5, 21))));          // JUN 2026 pay

        Map<String, Object> row = ctrl.team(auth).getBody().getData().get(0);

        assertThat(((Map<?, ?>) row.get("lastIncrement")).get("id")).isEqualTo(9L);
        assertThat(row.get("usageByYear")).isEqualTo(Map.of("ANNUAL_INCREMENT", Map.of("2026-27", 1)));
        assertThat(row.get("pendingIncrement")).isNull();
    }

    @Test
    @DisplayName("a person with nothing in flight has empty counts, not missing ones")
    void teamCountsAreEmptyNotMissing() {
        Employee priya = employee(2, "EMP-P", "Priya", "720000.00");
        when(employeeRepository.findByEmail("manager@oryfolks.com")).thenReturn(Optional.empty());
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(priya));

        Map<String, Object> row = ctrl.team(auth).getBody().getData().get(0);

        assertThat(row.get("usageByYear")).isEqualTo(Map.of());
    }

    @Test
    @DisplayName("each person's row says what every pay type allows for them in rupees, so the form shows real numbers and never does the sums")
    @SuppressWarnings("unchecked")
    void teamShowsTheRangeEachPayTypeAllows() {
        Employee priya = employee(2, "EMP-P", "Priya", "720000.00");
        when(employeeRepository.findByEmail("manager@oryfolks.com")).thenReturn(Optional.empty());
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(priya));

        Map<String, Map<String, Object>> ranges = (Map<String, Map<String, Object>>) ctrl.team(auth).getBody().getData().get(0).get("ranges");

        // raises are uncapped by default (0 to 0): no newCtcLow/newCtcHigh entries emitted
        assertThat(ranges).doesNotContainKeys("ANNUAL_INCREMENT", "PROMOTION_INCREMENT");
        // payments: rupees, as they are or as a share of the CTC
        assertThat((BigDecimal) ranges.get("SPOT_AWARD").get("low")).isEqualByComparingTo("1000");
        assertThat((BigDecimal) ranges.get("SPOT_AWARD").get("high")).isEqualByComparingTo("10000");
        assertThat((BigDecimal) ranges.get("PERFORMANCE_BONUS").get("low")).isEqualByComparingTo("36000");
        assertThat((BigDecimal) ranges.get("PERFORMANCE_BONUS").get("high")).isEqualByComparingTo("144000");
        // the salary of a skipped month depends on the month (its own picker), and what the system makes is not asked for
        assertThat(ranges).doesNotContainKeys("ARREARS_SKIPPED_SALARY", "ARREARS_INCREMENT");
    }

    @Test
    @DisplayName("when a raise type has bounds configured, its range rounds towards the inside: never below the least percentage nor above the most, in whole rupees")
    @SuppressWarnings("unchecked")
    void raiseRangeRoundsInwards() {
        payTypeRows.stream().filter(t -> t.getCode().equals("ANNUAL_INCREMENT")).findFirst().ifPresent(t -> {
            t.setMinValue(new BigDecimal("3.00"));
            t.setMaxValue(new BigDecimal("20.00"));
        });
        Employee e = employee(2, "EMP-P", "Priya", "700001");
        when(employeeRepository.findByEmail("manager@oryfolks.com")).thenReturn(Optional.empty());
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(e));

        Map<String, Map<String, Object>> ranges = (Map<String, Map<String, Object>>) ctrl.team(auth).getBody().getData().get(0).get("ranges");

        // 3% of 7,00,001 is 7,21,001.03: the lowest whole rupee that is at least 3% is 7,21,002; 20% is 8,40,001.2: the highest at most is 8,40,001
        assertThat((BigDecimal) ranges.get("ANNUAL_INCREMENT").get("newCtcLow")).isEqualByComparingTo("721002");
        assertThat((BigDecimal) ranges.get("ANNUAL_INCREMENT").get("newCtcHigh")).isEqualByComparingTo("840001");
    }

    @Test
    @DisplayName("someone with no CTC on record has no ranges, rather than ranges of zero")
    void noCtcNoRanges() {
        Employee e = employee(2, "EMP-P", "Priya", "720000");
        e.setAnnualCtc(null);
        e.setSalary(null);
        when(employeeRepository.findByEmail("manager@oryfolks.com")).thenReturn(Optional.empty());
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(e));

        assertThat(ctrl.team(auth).getBody().getData().get(0).get("ranges")).isEqualTo(Map.of());
    }

    @Test
    @DisplayName("an account with no email cannot have a team")
    void teamNeedsAnEmail() {
        when(authz.resolvePrincipalEmail(auth)).thenReturn(null);
        assertThat(ctrl.team(auth).getStatusCode().value()).isEqualTo(400);
    }

    // ── pay months ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("pay months run 6 ahead to 12 back of the current cycle, newest first, each with its run's state")
    void payMonths() {
        PayrollRun paid = new PayrollRun();
        paid.setCycleStart(LocalDate.of(2026, 8, 21));              // SEPTEMBER pay
        paid.setStatus(PayrollRunStatus.PAID);
        PayrollRun open = new PayrollRun();
        open.setCycleStart(LocalDate.of(2026, 9, 21));              // OCTOBER pay: the current cycle on 18-Oct
        open.setStatus(PayrollRunStatus.DRAFT);
        when(runs.findAll()).thenReturn(List.of(paid, open));

        List<Map<String, Object>> months = ctrl.incrementPayMonths(LocalDate.of(2026, 10, 18));

        assertThat(months).hasSize(19);
        assertThat(months.get(0)).containsEntry("label", "APR 2027");
        assertThat(months.get(18)).containsEntry("label", "OCT 2025");
        Map<String, Object> current = months.get(6);
        assertThat(current).containsEntry("label", "OCT 2026").containsEntry("current", true)
                .containsEntry("runStatus", "DRAFT").containsEntry("month", 10).containsEntry("year", 2026);
        assertThat(current.get("cycleStart")).isEqualTo(LocalDate.of(2026, 9, 21));
        assertThat(current.get("cycleEnd")).isEqualTo(LocalDate.of(2026, 10, 20));
        assertThat(months.get(7)).containsEntry("label", "SEP 2026").containsEntry("runStatus", "PAID").containsEntry("past", true);
        assertThat(months.get(5)).containsEntry("label", "NOV 2026").containsEntry("runStatus", null).containsEntry("past", false);
    }

    @Test
    @DisplayName("each pay month says whether it can still take a payment: open or not started, yes; signed off or gone by, no")
    void payMonthsSayWhichCanTakeAPayment() {
        PayrollRun paid = new PayrollRun();
        paid.setCycleStart(LocalDate.of(2026, 8, 21));              // SEPTEMBER pay
        paid.setStatus(PayrollRunStatus.PAID);
        PayrollRun open = new PayrollRun();
        open.setCycleStart(LocalDate.of(2026, 9, 21));              // OCTOBER pay: the current cycle on 18-Oct
        open.setStatus(PayrollRunStatus.MANAGER_REVIEW);
        when(runs.findAll()).thenReturn(List.of(paid, open));

        List<Map<String, Object>> months = ctrl.incrementPayMonths(LocalDate.of(2026, 10, 18));

        assertThat(months.get(8)).containsEntry("label", "AUG 2026").containsEntry("payable", false);   // gone by, no run
        assertThat(months.get(7)).containsEntry("label", "SEP 2026").containsEntry("payable", false);   // PAID
        assertThat(months.get(6)).containsEntry("label", "OCT 2026").containsEntry("payable", true);    // still being reviewed
        assertThat(months.get(5)).containsEntry("label", "NOV 2026").containsEntry("payable", true);    // not started
        assertThat(months.get(0)).containsEntry("label", "APR 2027").containsEntry("payable", true);
    }

    @Test
    @DisplayName("each pay month says WHY it is closed: PAID, SIGNED_OFF (approved, payment not confirmed), or NO_RUN (a past month OFPS never ran)")
    void payMonthsSayWhyAMonthIsClosed() {
        PayrollRun paid = new PayrollRun();
        paid.setCycleStart(LocalDate.of(2026, 7, 21));              // AUGUST pay
        paid.setStatus(PayrollRunStatus.PAID);
        PayrollRun signedOff = new PayrollRun();
        signedOff.setCycleStart(LocalDate.of(2026, 8, 21));         // SEPTEMBER pay
        signedOff.setStatus(PayrollRunStatus.PAYMENT_INITIATED);
        PayrollRun open = new PayrollRun();
        open.setCycleStart(LocalDate.of(2026, 9, 21));              // OCTOBER pay: the current cycle on 18-Oct
        open.setStatus(PayrollRunStatus.MANAGER_REVIEW);
        when(runs.findAll()).thenReturn(List.of(paid, signedOff, open));

        List<Map<String, Object>> months = ctrl.incrementPayMonths(LocalDate.of(2026, 10, 18));

        assertThat(months.get(8)).containsEntry("label", "AUG 2026").containsEntry("state", "PAID");
        assertThat(months.get(7)).containsEntry("label", "SEP 2026").containsEntry("state", "SIGNED_OFF");
        assertThat(months.get(6)).containsEntry("label", "OCT 2026").containsEntry("state", "OPEN");
        assertThat(months.get(5)).containsEntry("label", "NOV 2026").containsEntry("state", "OPEN");
        assertThat(months.get(9)).containsEntry("label", "JUL 2026").containsEntry("state", "NO_RUN");
        assertThat(months.get(18)).containsEntry("label", "OCT 2025").containsEntry("state", "NO_RUN");
    }

    @Test
    @DisplayName("each pay month names its financial year, so the screen can look up how many raises or bonuses that year already holds")
    void payMonthsNameTheirFinancialYear() {
        List<Map<String, Object>> months = ctrl.incrementPayMonths(LocalDate.of(2026, 10, 18));

        assertThat(months.get(0)).containsEntry("label", "APR 2027").containsEntry("financialYear", "2027-28");
        assertThat(months.get(1)).containsEntry("label", "MAR 2027").containsEntry("financialYear", "2026-27");
        assertThat(months.get(6)).containsEntry("label", "OCT 2026").containsEntry("financialYear", "2026-27");
        assertThat(months.get(12)).containsEntry("label", "APR 2026").containsEntry("financialYear", "2026-27");
        assertThat(months.get(13)).containsEntry("label", "MAR 2026").containsEntry("financialYear", "2025-26");
    }

    // ── proposing a bonus / performance allowance / arrears payment ───────────

    private Map<String, Object> paymentBody(String employeeId, String kind, Object amount) {
        return Map.of("employeeId", employeeId, "kind", kind, "amount", amount, "payMonth", 10, "payYear", 2026, "reason", "Q2 target met");
    }

    private Map<String, Object> typedBody(String employeeId, String payType, Object amount) {
        return Map.of("employeeId", employeeId, "payType", payType, "amount", amount, "payMonth", 10, "payYear", 2026, "reason", "Q2 target met");
    }

    private CompensationRequest payment(long id, Kind kind, Status status, String amount) {
        CompensationRequest r = new CompensationRequest();
        r.setId(id);
        r.setKind(kind);
        r.setEmployeeId("EMP-1");
        r.setEmployeeName("Priya");
        r.setAmount(new BigDecimal(amount));
        r.setEffectiveFrom(LocalDate.of(2026, 9, 21));
        r.setReason("Q2 target met");
        r.setStatus(status);
        r.setCreatedBy("manager");
        return r;
    }

    @Test
    @DisplayName("a payment always goes to HR, whatever its size: it comes back waiting, and the message says which pay type, for whom and for which month")
    void everyPaymentGoesToHr() {
        when(authz.canProposePayFor(auth, "EMP-1")).thenReturn(true);
        CompensationRequest saved = typed(payment(52, Kind.BONUS, Status.PENDING, "5000"), "SPOT_AWARD");
        when(service.proposeAdjustment(eq("manager"), eq("EMP-1"), eq("SPOT_AWARD"), eq(10), eq(2026), any(), eq("Q2 target met"),
                isNull(), isNull(), any(LocalDate.class))).thenReturn(saved);

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.proposeAdjustment(typedBody("EMP-1", "SPOT_AWARD", 5000), auth);

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(resp.getBody().getMessage()).isEqualTo("Spot award (recognition) of ₹5,000 for Priya is with HR for approval, for OCT 2026 pay.");
        assertThat(resp.getBody().getData()).containsEntry("id", 52L).containsEntry("status", Status.PENDING)
                .containsEntry("kindLabel", "Bonus").containsEntry("payType", "SPOT_AWARD")
                .containsEntry("payTypeLabel", "Spot award (recognition)").doesNotContainKey("autoApproved");
    }

    @Test
    @DisplayName("naming only the kind still works: it means the kind's default pay type")
    void aKindMeansItsDefaultPayType() {
        when(authz.canProposePayFor(auth, "EMP-1")).thenReturn(true);
        when(service.proposeAdjustment(eq("manager"), eq("EMP-1"), eq("PERFORMANCE_BONUS"), eq(10), eq(2026), any(), any(), isNull(), isNull(),
                any(LocalDate.class))).thenReturn(typed(payment(53, Kind.BONUS, Status.PENDING, "40000"), "PERFORMANCE_BONUS"));
        when(service.proposeAdjustment(eq("manager"), eq("EMP-1"), eq("QUARTERLY_PERFORMANCE_ALLOWANCE"), eq(10), eq(2026), any(), any(),
                isNull(), isNull(), any(LocalDate.class)))
                .thenReturn(typed(payment(54, Kind.PERFORMANCE_ALLOWANCE, Status.PENDING, "2000"), "QUARTERLY_PERFORMANCE_ALLOWANCE"));

        assertThat(ctrl.proposeAdjustment(paymentBody("EMP-1", "bonus", "40000"), auth).getBody().getMessage())
                .contains("Annual performance bonus (variable pay) of ₹40,000").contains("with HR for approval");
        assertThat(ctrl.proposeAdjustment(paymentBody("EMP-1", "PERFORMANCE_ALLOWANCE", 2000), auth).getBody().getMessage())
                .contains("Quarterly performance allowance of ₹2,000");
    }

    @Test
    @DisplayName("the salary of a skipped month passes the month it is for to the service")
    void aSkippedMonthIsPassedOn() {
        when(authz.canProposePayFor(auth, "EMP-1")).thenReturn(true);
        CompensationRequest saved = typed(payment(55, Kind.ARREARS, Status.PENDING, "30000"), "ARREARS_SKIPPED_SALARY");
        when(service.proposeAdjustment(eq("manager"), eq("EMP-1"), eq("ARREARS_SKIPPED_SALARY"), eq(10), eq(2026), any(), any(), eq(8), eq(2026),
                any(LocalDate.class))).thenReturn(saved);

        Map<String, Object> body = new java.util.HashMap<>(typedBody("EMP-1", "ARREARS_SKIPPED_SALARY", 30000));
        body.put("relatesMonth", 8);
        body.put("relatesYear", "2026");
        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.proposeAdjustment(body, auth);

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(resp.getBody().getMessage()).contains("Arrears: salary of a skipped month of ₹30,000");
        body.put("relatesMonth", "august");
        assertThat(ctrl.proposeAdjustment(body, auth).getStatusCode().value()).as("an unreadable month is a 400").isEqualTo(400);
    }

    @Test
    @DisplayName("the outcome message: the pay type, the amount, who, that HR decides, and the pay month")
    void outcomeMessages() {
        CompensationRequest r = payment(1, Kind.BONUS, Status.PENDING, "10000");

        assertThat(ManagerCompensationController.adjustmentOutcome(r, structureType("SPOT_AWARD")))
                .isEqualTo("Spot award (recognition) of ₹10,000 for Priya is with HR for approval, for OCT 2026 pay.");
        assertThat(ManagerCompensationController.adjustmentOutcome(r, null))
                .as("a pay type the structure no longer has is named after its kind").startsWith("Bonus of ₹10,000 for Priya is with HR");
    }

    private CompensationStructure.PayType structureType(String code) {
        return ((CompensationStructure) ReflectionTestUtils.getField(ctrl, "structure")).get(code);
    }

    @Test
    @DisplayName("nobody adds a payment to their own pay, and a manager only to their own reports")
    void paymentScoping() {
        when(authz.canProposePayFor(auth, "EMP-DEMO-MGR")).thenReturn(false);
        when(authz.isSelf(auth, "EMP-DEMO-MGR")).thenReturn(true);
        ResponseEntity<ApiResponse<Map<String, Object>>> self = ctrl.proposeAdjustment(paymentBody("EMP-DEMO-MGR", "BONUS", 100), auth);
        assertThat(self.getStatusCode().value()).isEqualTo(403);
        assertThat(self.getBody().getMessage()).contains("your own pay");

        when(authz.canProposePayFor(auth, "EMP-OTHER")).thenReturn(false);
        ResponseEntity<ApiResponse<Map<String, Object>>> other = ctrl.proposeAdjustment(paymentBody("EMP-OTHER", "BONUS", 100), auth);
        assertThat(other.getStatusCode().value()).isEqualTo(403);
        assertThat(other.getBody().getMessage()).contains("people who report to you");

        verify(service, never()).proposeAdjustment(any(), any(), anyString(), anyInt(), anyInt(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("a missing employee, a kind that is not a payment, or an unreadable number is a 400 before the service is asked")
    void paymentBadInput() {
        when(authz.canProposePayFor(auth, "EMP-1")).thenReturn(true);

        assertThat(ctrl.proposeAdjustment(Map.of("kind", "BONUS", "amount", 1), auth).getStatusCode().value()).isEqualTo(400);
        assertThat(ctrl.proposeAdjustment(paymentBody("EMP-1", "INCREMENT", 1), auth).getStatusCode().value())
                .as("a raise is proposed on its own screen").isEqualTo(400);
        assertThat(ctrl.proposeAdjustment(Map.of("employeeId", "EMP-1", "amount", 1, "payMonth", 10, "payYear", 2026), auth)
                .getStatusCode().value()).as("neither a pay type nor a kind").isEqualTo(400);
        assertThat(ctrl.proposeAdjustment(paymentBody("EMP-1", "BONUS", "lots"), auth).getStatusCode().value()).isEqualTo(400);
        assertThat(ctrl.proposeAdjustment(Map.of("employeeId", "EMP-1", "kind", "BONUS", "amount", 1, "payYear", 2026), auth)
                .getStatusCode().value()).as("no month").isEqualTo(400);
        assertThatThrownBy(() -> ctrl.proposeAdjustment(paymentBody("EMP-1", "TIP", 1), auth)).isInstanceOf(ResponseStatusException.class);

        verify(service, never()).proposeAdjustment(any(), any(), anyString(), anyInt(), anyInt(), any(), any(), any(), any(), any());
    }

    // ── the structure the forms offer ─────────────────────────────────────────

    @Test
    @DisplayName("the forms are told the pay types a manager can ask for, each with its range and times a year in words, and how far the pay month can be")
    @SuppressWarnings("unchecked")
    void payStructure() {
        Map<String, Object> data = ctrl.payStructure().getBody().getData();

        List<Map<String, Object>> types = (List<Map<String, Object>>) data.get("types");
        assertThat(types).hasSize(9).extracting(t -> t.get("code")).doesNotContain("ARREARS_INCREMENT");
        Map<String, Object> spot = types.stream().filter(t -> "SPOT_AWARD".equals(t.get("code"))).findFirst().orElseThrow();
        assertThat(spot).containsEntry("rangeText", "₹1,000 to ₹10,000").containsEntry("limitText", "4 a year")
                .containsEntry("kind", Kind.BONUS).containsEntry("basis", CompensationStructure.Basis.RUPEES);
        Map<String, Object> annual = types.stream().filter(t -> "ANNUAL_INCREMENT".equals(t.get("code"))).findFirst().orElseThrow();
        assertThat(annual).containsEntry("rangeText", "any percentage rise").containsEntry("limitText", "once a year");
        assertThat(data).containsEntry("maxMonthsAhead", 6).containsEntry("maxMonthsBack", 12).containsEntry("reviewed", false);
    }

    @Test
    @DisplayName("a manager is not told who last changed the structure or why: only whether it has been reviewed")
    void payStructureHidesTheAuthorFromManagers() {
        var settings = new com.ofps.model.CompanySettings();
        settings.setCompensationPolicyChangedBy("admin");
        settings.setCompensationPolicyChangedAt(java.time.LocalDateTime.of(2026, 11, 3, 10, 0));
        settings.setCompensationPolicyChangeReason("Board decision");
        var repo = mock(com.ofps.repository.CompanySettingsRepository.class);
        when(repo.findFirstByOrderByIdDesc()).thenReturn(Optional.of(settings));
        ReflectionTestUtils.setField(ctrl, "structure", PayStructureFixture.structure(PayStructureFixture.repository(payTypeRows), repo,
                mock(com.ofps.service.AuditLogService.class), null));

        Map<String, Object> data = ctrl.payStructure().getBody().getData();

        assertThat(data).containsEntry("reviewed", true).containsEntry("lastChange", null);
    }

    // ── the skipped months a payment can be asked for ─────────────────────────

    @Test
    @DisplayName("the picker lists the months the service offers, with that month's pay and the least and most allowed for it")
    void skippedMonths() {
        when(authz.canProposePayFor(auth, "EMP-1")).thenReturn(true);
        when(service.skippedMonthOptions(eq("EMP-1"), any(LocalDate.class))).thenReturn(List.of(
                new CompensationRequestService.SkippedMonth(LocalDate.of(2026, 7, 21), "AUG 2026", new BigDecimal("720000.00"),
                        new BigDecimal("60000.00"), new BigDecimal("15000.00"), new BigDecimal("60000.00"), 7L),
                new CompensationRequestService.SkippedMonth(LocalDate.of(2026, 4, 21), "MAY 2026", new BigDecimal("720000.00"),
                        new BigDecimal("60000.00"), new BigDecimal("15000.00"), new BigDecimal("60000.00"), null)));

        List<Map<String, Object>> rows = ctrl.skippedMonths("EMP-1", auth).getBody().getData();

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("label", "AUG 2026").containsEntry("month", 8).containsEntry("year", 2026)
                .containsEntry("financialYear", "2026-27").containsEntry("requestId", 7L).containsEntry("cycleStart", LocalDate.of(2026, 7, 21));
        assertThat((BigDecimal) rows.get(0).get("least")).isEqualByComparingTo("15000");
        assertThat((BigDecimal) rows.get(0).get("most")).isEqualByComparingTo("60000");
        assertThat(rows.get(1)).containsEntry("requestId", null);
    }

    @Test
    @DisplayName("skipped months are only for your own reports, and never your own: 403 before the service is asked")
    void skippedMonthsAreScoped() {
        when(authz.canProposePayFor(auth, "EMP-DEMO-MGR")).thenReturn(false);
        when(authz.isSelf(auth, "EMP-DEMO-MGR")).thenReturn(true);
        assertThat(ctrl.skippedMonths("EMP-DEMO-MGR", auth).getStatusCode().value()).isEqualTo(403);
        assertThat(ctrl.skippedMonths("EMP-DEMO-MGR", auth).getBody().getMessage()).contains("your own pay");

        when(authz.canProposePayFor(auth, "EMP-OTHER")).thenReturn(false);
        assertThat(ctrl.skippedMonths("EMP-OTHER", auth).getBody().getMessage()).contains("people who report to you");
        verify(service, never()).skippedMonthOptions(any(), any());
    }

    @Test
    @DisplayName("an approved payment says what state its run is in, and flags it when its month closed without taking it; a waiting one is flagged when nobody decided it in time")
    void listShowsWhereAnApprovedPaymentStands() {
        Employee priya = employee(2, "EMP-P", "Priya", "720000");
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(priya));

        PayrollRun signedOff = new PayrollRun();
        signedOff.setCycleStart(LocalDate.of(2026, 8, 21));
        signedOff.setStatus(PayrollRunStatus.PAID);
        PayrollRun open = new PayrollRun();
        open.setCycleStart(LocalDate.of(2026, 9, 21));
        open.setStatus(PayrollRunStatus.DRAFT);
        when(runs.findAll()).thenReturn(List.of(signedOff, open));

        CompensationRequest missed = payment(60, Kind.BONUS, Status.APPROVED, "5000");
        missed.setEffectiveFrom(LocalDate.of(2026, 8, 21));
        CompensationRequest waiting = payment(61, Kind.BONUS, Status.APPROVED, "5000");       // OCT, run still a draft
        CompensationRequest pending = payment(62, Kind.BONUS, Status.PENDING, "50000");
        CompensationRequest raise = increment(63, "EMP-P", Status.APPROVED, LocalDate.of(2026, 4, 21));
        CompensationRequest stuck = payment(64, Kind.BONUS, Status.PENDING, "50000");           // waiting for HR, but AUG has closed
        stuck.setEffectiveFrom(LocalDate.of(2026, 8, 21));
        CompensationRequest waitingRaise = increment(65, "EMP-P", Status.PENDING, LocalDate.of(2026, 8, 21));
        when(service.listForManager("manager", List.of("EMP-P"))).thenReturn(List.of(missed, waiting, pending, raise, stuck, waitingRaise));

        Map<Long, Map<String, Object>> byId = new java.util.HashMap<>();
        ctrl.list(null, null, auth).getBody().getData().forEach(m -> byId.put((Long) m.get("id"), m));

        assertThat(byId.get(60L)).containsEntry("missed", true).containsEntry("runStatus", "PAID");
        assertThat(byId.get(61L)).containsEntry("missed", false).containsEntry("runStatus", "DRAFT");
        assertThat(byId.get(62L)).as("not approved yet: no run to speak of, and its month is open").containsEntry("missed", false)
                .doesNotContainKey("runStatus");
        assertThat(byId.get(64L)).as("waiting for HR in a month that closed: HR can no longer approve it").containsEntry("missed", true)
                .doesNotContainKey("runStatus");
        assertThat(byId.get(63L)).as("a raise is not queued for a run").doesNotContainKeys("missed", "runStatus");
        assertThat(byId.get(65L)).as("a waiting raise back-dated into a closed month can still be approved").doesNotContainKeys("missed", "runStatus");
    }

    @Test
    @DisplayName("each request says whether the caller can withdraw it, so the screen never guesses")
    void listSaysWhatCanBeCancelled() {
        Employee priya = employee(2, "EMP-P", "Priya", "720000");
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(priya));
        CompensationRequest mine = payment(70, Kind.BONUS, Status.PENDING, "50000");                 // made by "manager"
        CompensationRequest queued = payment(71, Kind.BONUS, Status.APPROVED, "5000");
        queued.setSource(CompensationRequest.SOURCE_MANAGER);
        CompensationRequest inRun = payment(72, Kind.BONUS, Status.APPLIED, "5000");
        CompensationRequest someoneElses = payment(73, Kind.BONUS, Status.PENDING, "50000");
        someoneElses.setCreatedBy("another.manager");
        when(service.listForManager("manager", List.of("EMP-P"))).thenReturn(List.of(mine, queued, inRun, someoneElses));

        Map<Long, Map<String, Object>> byId = new java.util.HashMap<>();
        ctrl.list(null, null, auth).getBody().getData().forEach(m -> byId.put((Long) m.get("id"), m));

        assertThat(byId.get(70L)).containsEntry("canCancel", true);
        assertThat(byId.get(71L)).containsEntry("canCancel", true);
        assertThat(byId.get(72L)).containsEntry("canCancel", false);
        assertThat(byId.get(73L)).containsEntry("canCancel", false);
    }

    // ── listing and cancelling ────────────────────────────────────────────────

    @Test
    @DisplayName("requests can be filtered by kind and status; an unknown filter is a 400")
    void listFilters() {
        Employee priya = employee(2, "EMP-P", "Priya", "720000");
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(priya));
        when(service.listForManager("manager", List.of("EMP-P"))).thenReturn(List.of(
                increment(3, "EMP-P", Status.PENDING, LocalDate.of(2026, 10, 21)),
                increment(2, "EMP-P", Status.APPROVED, LocalDate.of(2026, 4, 21))));

        assertThat(ctrl.list(null, null, auth).getBody().getData()).hasSize(2);
        assertThat(ctrl.list("increment", "pending", auth).getBody().getData()).extracting(m -> m.get("id")).containsExactly(3L);
        assertThat(ctrl.list("BONUS", null, auth).getBody().getData()).isEmpty();
        assertThatThrownBy(() -> ctrl.list("nonsense", null, auth)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> ctrl.list(null, "nonsense", auth)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    @DisplayName("cancelling is done in the caller's own name")
    void cancel() {
        when(service.cancel(41L, "manager")).thenReturn(increment(41, "EMP-P", Status.CANCELLED, LocalDate.of(2026, 10, 21)));

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.cancel(41L, auth);

        assertThat(resp.getBody().getData()).containsEntry("status", Status.CANCELLED);
        verify(service).cancel(41L, "manager");
    }

    // ── the check of a run: what HR approved against what the run holds ───────

    @Test
    @DisplayName("the run check is for the manager's own team, never themselves or anyone deleted, and says how many match and how many need attention")
    @SuppressWarnings("unchecked")
    void runCheckIsForTheTeam() {
        java.util.UUID runId = java.util.UUID.randomUUID();
        PayrollRun run = new PayrollRun();
        run.setId(runId);
        when(payrollRuns.findById(runId)).thenReturn(Optional.of(run));
        Employee self = employee(1, "EMP-DEMO-MGR", "Manager", "1440000");
        Employee priya = employee(2, "EMP-P", "Priya", "720000");
        Employee deleted = employee(4, "EMP-D", "Deleted", "600000");
        deleted.setIsDeleted(true);
        when(employeeRepository.findByEmail("manager@oryfolks.com")).thenReturn(Optional.of(self));
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of(self, priya, deleted));
        CompensationRunCheck.Item item = new CompensationRunCheck.Item(10L, "EMP-P", "Priya", "BONUS", "Spot award (recognition)",
                new BigDecimal("5000.00"), new BigDecimal("4500.00"), CompensationRunCheck.Result.DIFFERENT, "HR approved ₹5,000 and the run holds ₹4,500.");
        when(runCheck.check(org.mockito.ArgumentMatchers.eq(run), any())).thenReturn(new CompensationRunCheck.Check(
                runId, "OCT 2026", PayrollRunStatus.MANAGER_REVIEW, List.of(item), 3, 1, 1));

        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.runCheck(runId, auth);

        org.mockito.ArgumentCaptor<Map<String, String>> team = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(runCheck).check(org.mockito.ArgumentMatchers.eq(run), team.capture());
        assertThat(team.getValue()).containsOnlyKeys("EMP-P").containsEntry("EMP-P", "Priya");
        Map<String, Object> data = resp.getBody().getData();
        assertThat(data).containsEntry("runId", runId).containsEntry("period", "OCT 2026").containsEntry("runStatus", PayrollRunStatus.MANAGER_REVIEW)
                .containsEntry("matching", 3).containsEntry("notYet", 1).containsEntry("needAttention", 1);
        List<Map<String, Object>> items = (List<Map<String, Object>>) data.get("items");
        assertThat(items).hasSize(1);
        assertThat(items.get(0)).containsEntry("requestId", 10L).containsEntry("employeeName", "Priya").containsEntry("what", "Spot award (recognition)")
                .containsEntry("result", CompensationRunCheck.Result.DIFFERENT).containsEntry("note", "HR approved ₹5,000 and the run holds ₹4,500.");
        assertThat((BigDecimal) items.get(0).get("expected")).isEqualByComparingTo("5000");
        assertThat((BigDecimal) items.get(0).get("applied")).isEqualByComparingTo("4500");
    }

    @Test
    @DisplayName("a run that does not exist is a 404, and an account with no email cannot have a team to check")
    void runCheckNeedsARunAndAnEmail() {
        java.util.UUID runId = java.util.UUID.randomUUID();
        when(payrollRuns.findById(runId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> ctrl.runCheck(runId, auth)).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode().value()).isEqualTo(404));

        when(authz.resolvePrincipalEmail(auth)).thenReturn(null);
        assertThat(ctrl.runCheck(runId, auth).getStatusCode().value()).isEqualTo(400);
        verify(runCheck, never()).check(any(), any());
    }

    @Test
    @DisplayName("a manager with nobody reporting to them gets an empty check, not an error")
    void runCheckForAManagerWithNoTeam() {
        java.util.UUID runId = java.util.UUID.randomUUID();
        PayrollRun run = new PayrollRun();
        run.setId(runId);
        when(payrollRuns.findById(runId)).thenReturn(Optional.of(run));
        when(employeeRepository.findByEmail("manager@oryfolks.com")).thenReturn(Optional.empty());
        when(employeeRepository.findByReportingManagerIgnoreCase("manager@oryfolks.com")).thenReturn(List.of());
        when(runCheck.check(org.mockito.ArgumentMatchers.eq(run), any())).thenReturn(new CompensationRunCheck.Check(
                runId, "OCT 2026", PayrollRunStatus.MANAGER_REVIEW, List.of(), 0, 0, 0));

        Map<String, Object> data = ctrl.runCheck(runId, auth).getBody().getData();

        assertThat(data).containsEntry("needAttention", 0);
        assertThat((List<?>) data.get("items")).isEmpty();
    }
}
