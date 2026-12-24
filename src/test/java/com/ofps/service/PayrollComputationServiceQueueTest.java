package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.dto.TaxCalculationResult;
import com.ofps.dto.payroll.MathVerificationResultDTO;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.Employee;
import com.ofps.model.PayrollAdjustment;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAdjustmentRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.service.calc.LopCalculator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The compensation queue meeting the payroll run: an APPROVED bonus / performance allowance / arrears entry becomes a line of the
 * run for ITS cycle, once, and the one existing fold carries it into the record.
 *
 * <p>The repositories are small in-memory fakes (a request table, a line table, a record table) behind the real
 * {@link CompensationQueue}, so what is checked is the behaviour across the hand-over - who is picked up, in which run, how many
 * times - and not the order of calls on mocks. The engine itself is a stand-in: every employee's base record is Rs 60,000 gross,
 * Rs 1,000 TDS, Rs 5,000 deductions, and tax is 20% of annual income above Rs 7,00,000, so a Rs 5,000 bonus adds Rs 1,000 of TDS.
 *
 * <p>Cycle: the run is OCTOBER pay, 21-Sep to 20-Oct 2026.
 */
class PayrollComputationServiceQueueTest {

    private static final UUID RUN_ID = UUID.randomUUID();
    private static final LocalDate THIS_CYCLE = LocalDate.of(2026, 9, 21);
    private static final LocalDate NEXT_CYCLE = LocalDate.of(2026, 10, 21);

    private PayrollComputationService svc;
    private PayrollApprovalService approvalService;
    private PayrollRunRepository runRepo;
    private EmployeeRepository employees;
    private PayrollAttendanceRecordRepository attendanceRepo;
    private PayrollRun run;

    /** compensation_requests */
    private final List<CompensationRequest> requestTable = new ArrayList<>();
    /** payroll_adjustments */
    private final List<PayrollAdjustment> lineTable = new ArrayList<>();
    /** payroll_records of the run, by employee */
    private final Map<String, PayrollRecord> recordTable = new HashMap<>();
    private long nextLineId = 100;
    private long nextRequestId = 1;

    @BeforeEach
    void setUp() {
        PayrollRunService runService = mock(PayrollRunService.class);
        PayrollRecordRepository recordRepository = mock(PayrollRecordRepository.class);
        attendanceRepo = mock(PayrollAttendanceRecordRepository.class);
        PayrollAdjustmentRepository adjustmentRepository = mock(PayrollAdjustmentRepository.class);
        CompensationRequestRepository requests = mock(CompensationRequestRepository.class);
        EmployeeRepository employeeRepo = mock(EmployeeRepository.class);
        employees = employeeRepo;
        LopCalculator lop = mock(LopCalculator.class);
        when(lop.configuredFormula()).thenReturn("CALENDAR_DAYS");
        PayrollService payrollService = mock(PayrollService.class);
        when(payrollService.calculateNetSalary(any(), any())).thenAnswer(i -> Money.sub(i.getArgument(0), i.getArgument(1)));
        TaxCalculationService taxService = mock(TaxCalculationService.class);
        when(taxService.calculate(anyDouble(), anyString(), any(), anyDouble(), anyDouble())).thenAnswer(i -> {
            double annual = i.getArgument(0);
            TaxCalculationResult r = new TaxCalculationResult();
            r.setAnnualTax(BigDecimal.valueOf(Math.max(0, (annual - 700000) * 0.2)));
            return r;
        });
        TaxDeclarationRepository declarations = mock(TaxDeclarationRepository.class);
        when(declarations.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        approvalService = mock(PayrollApprovalService.class);

        // ── the fake tables ──
        when(requests.lockWaiting(any(), any(), any())).thenAnswer(i -> requestTable.stream()
                .filter(r -> r.getStatus() == i.getArgument(0))
                .filter(r -> ((java.util.Collection<?>) i.getArgument(1)).contains(r.getKind()))
                .filter(r -> r.getEffectiveFrom().equals(i.getArgument(2))).toList());
        when(requests.lockWaitingFor(anyString(), any(), any(), any())).thenAnswer(i -> requestTable.stream()
                .filter(r -> r.getEmployeeId().equals(i.getArgument(0)))
                .filter(r -> r.getStatus() == i.getArgument(1))
                .filter(r -> ((java.util.Collection<?>) i.getArgument(2)).contains(r.getKind()))
                .filter(r -> r.getEffectiveFrom().equals(i.getArgument(3))).toList());
        when(requests.findFirstByAppliedAdjustmentIdAndStatusAndDeletedAtIsNull(any(), any())).thenAnswer(i -> requestTable.stream()
                .filter(r -> i.getArgument(0).equals(r.getAppliedAdjustmentId()) && r.getStatus() == i.getArgument(1)).findFirst());
        when(requests.save(any(CompensationRequest.class))).thenAnswer(i -> i.getArgument(0));

        when(adjustmentRepository.save(any(PayrollAdjustment.class))).thenAnswer(i -> {
            PayrollAdjustment a = i.getArgument(0);
            if (a.getId() == null) {
                a.setId(nextLineId++);
                lineTable.add(a);
            }
            return a;
        });
        when(adjustmentRepository.findByRunId(any())).thenAnswer(i -> lineTable.stream()
                .filter(a -> a.getRunId().equals(i.getArgument(0))).toList());
        when(adjustmentRepository.findByRunIdAndEmployeeId(any(), anyString())).thenAnswer(i -> lineTable.stream()
                .filter(a -> a.getRunId().equals(i.getArgument(0)) && a.getEmployeeId().equals(i.getArgument(1))).toList());
        when(adjustmentRepository.findById(any())).thenAnswer(i -> lineTable.stream().filter(a -> a.getId().equals(i.getArgument(0))).findFirst());
        doAnswer(i -> lineTable.remove(i.<PayrollAdjustment>getArgument(0))).when(adjustmentRepository).delete(any(PayrollAdjustment.class));

        when(recordRepository.save(any(PayrollRecord.class))).thenAnswer(i -> {
            PayrollRecord r = i.getArgument(0);
            recordTable.put(r.getEmployeeId(), r);
            return r;
        });
        when(recordRepository.findByRunIdAndEmployeeId(any(), anyString()))
                .thenAnswer(i -> Optional.ofNullable(recordTable.get(i.<String>getArgument(1))));
        doAnswer(i -> recordTable.remove(i.<PayrollRecord>getArgument(0).getEmployeeId()))
                .when(recordRepository).delete(any(PayrollRecord.class));

        CompensationQueue queue = new CompensationQueue();
        ReflectionTestUtils.setField(queue, "requests", requests);
        ReflectionTestUtils.setField(queue, "adjustments", adjustmentRepository);

        svc = spy(new PayrollComputationService());
        ReflectionTestUtils.setField(svc, "runService", runService);
        ReflectionTestUtils.setField(svc, "recordRepository", recordRepository);
        ReflectionTestUtils.setField(svc, "attendanceRepo", attendanceRepo);
        ReflectionTestUtils.setField(svc, "adjustmentRepository", adjustmentRepository);
        runRepo = mock(PayrollRunRepository.class);
        ReflectionTestUtils.setField(svc, "runRepository", runRepo);
        ReflectionTestUtils.setField(svc, "employeeRepo", employeeRepo);
        ReflectionTestUtils.setField(svc, "lopCalculator", lop);
        ReflectionTestUtils.setField(svc, "payrollService", payrollService);
        ReflectionTestUtils.setField(svc, "taxCalculationService", taxService);
        ReflectionTestUtils.setField(svc, "taxDeclarationRepository", declarations);
        ReflectionTestUtils.setField(svc, "auditLogService", mock(AuditLogService.class));
        ReflectionTestUtils.setField(svc, "approvalService", approvalService);
        ReflectionTestUtils.setField(svc, "compensationQueue", queue);

        run = new PayrollRun();
        run.setId(RUN_ID);
        run.setStatus(PayrollRunStatus.ATTENDANCE_LOCKED);
        run.setMonth("October");
        run.setYear(2026);
        run.setPeriodLabel("OCT 2026");
        run.setCycleStart(THIS_CYCLE);
        run.setCycleEnd(LocalDate.of(2026, 10, 20));
        when(runService.getActiveRun(RUN_ID)).thenReturn(run);

        for (String id : List.of("EMP-1", "EMP-2")) {
            Employee e = new Employee();
            e.setEmployeeId(id);
            e.setName(id.equals("EMP-1") ? "Priya" : "Arun");
            e.setDepartment(id.equals("EMP-1") ? "Engineering" : " Finance ");
            e.setTaxRegime("NEW_REGIME");
            when(employeeRepo.findByEmployeeId(id)).thenReturn(Optional.of(e));
            when(attendanceRepo.findByRunIdAndEmployeeId(RUN_ID, id)).thenReturn(Optional.of(attendance(id)));
        }
        when(attendanceRepo.findByRunIdAndDeletedFalse(RUN_ID)).thenReturn(List.of(attendance("EMP-1"), attendance("EMP-2")));
        doAnswer(i -> baseRecord(((PayrollAttendanceRecord) i.getArgument(1)).getEmployeeId()))
                .when(svc).computeRecord(any(PayrollRun.class), any(PayrollAttendanceRecord.class), anyString(), anyInt());
    }

    // ── fixtures ──────────────────────────────────────────────────────────────

    private static PayrollAttendanceRecord attendance(String employeeId) {
        PayrollAttendanceRecord a = new PayrollAttendanceRecord();
        a.setEmployeeId(employeeId);
        return a;
    }

    private static PayrollRecord baseRecord(String employeeId) {
        PayrollRecord r = new PayrollRecord();
        r.setEmployeeId(employeeId);
        r.setBasic(Money.of("24000"));
        r.setHra(Money.of("12000"));
        r.setGrossEarnings(Money.of("60000"));
        r.setBonus(Money.zero());
        r.setPerformanceAllowance(Money.zero());
        r.setArrears(Money.zero());
        r.setTds(Money.of("1000"));
        r.setTotalDeductions(Money.of("5000"));
        r.setNetPay(Money.of("55000"));
        r.setStatus("Calculated");
        r.setComputationStatus("COMPUTED");
        return r;
    }

    private CompensationRequest approved(String employeeId, Kind kind, String amount, LocalDate cycle) {
        CompensationRequest r = new CompensationRequest();
        r.setId(nextRequestId++);
        r.setKind(kind);
        r.setEmployeeId(employeeId);
        r.setAmount(Money.of(amount));
        r.setEffectiveFrom(cycle);
        r.setReason("Q2 target met");
        r.setStatus(Status.APPROVED);
        r.setCreatedBy("manager");
        requestTable.add(r);
        return r;
    }

    private void computeTheRun() {
        svc.computeAll(RUN_ID, "admin", "ADMIN");
    }

    private void runIs(PayrollRunStatus status) {
        run.setStatus(status);
    }

    /** What computeAll leaves behind: the register of an already-computed run. */
    private void alreadyComputed() {
        computeTheRun();
        runIs(PayrollRunStatus.COMPUTED);
    }

    // ── computing ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("computing the run takes the approved bonus for its cycle: a line in the run, the request APPLIED, the amount in the record")
    void computeTakesTheApprovedBonus() {
        CompensationRequest bonus = approved("EMP-1", Kind.BONUS, "5000", THIS_CYCLE);

        computeTheRun();

        assertThat(lineTable).hasSize(1);
        PayrollAdjustment line = lineTable.get(0);
        assertThat(line.getRunId()).isEqualTo(RUN_ID);
        assertThat(line.getEmployeeId()).isEqualTo("EMP-1");
        assertThat(line.getType()).isEqualTo(PayrollAdjustment.AdjustmentType.BONUS);
        assertThat(line.getAmount()).isEqualByComparingTo("5000");
        assertThat(line.getCreatedBy()).as("the line is the proposer's, who is accountable for it").isEqualTo("manager");
        assertThat(line.getReason()).contains("Q2 target met").contains("request #" + bonus.getId());

        assertThat(bonus.getStatus()).isEqualTo(Status.APPLIED);
        assertThat(bonus.getAppliedRunId()).isEqualTo(RUN_ID);
        assertThat(bonus.getAppliedAdjustmentId()).isEqualTo(line.getId());
        assertThat(bonus.getAppliedAt()).isNotNull();

        PayrollRecord emp1 = recordTable.get("EMP-1");
        assertThat(emp1.getBonus()).isEqualByComparingTo("5000");
        assertThat(emp1.getGrossEarnings()).as("60,000 + 5,000").isEqualByComparingTo("65000");
        assertThat(emp1.getTds()).as("1,000 + (tax on 7,25,000 - tax on 7,20,000 = 1,000)").isEqualByComparingTo("2000");
        assertThat(emp1.getNetPay()).isEqualByComparingTo("59000");
        assertThat(recordTable.get("EMP-2").getGrossEarnings()).as("nobody else is touched").isEqualByComparingTo("60000");
    }

    @Test
    @DisplayName("a performance allowance goes into the performance_allowance column (it is the INCENTIVE line), arrears into arrears")
    void kindsLandInTheirOwnColumns() {
        approved("EMP-1", Kind.PERFORMANCE_ALLOWANCE, "2000", THIS_CYCLE);
        approved("EMP-2", Kind.ARREARS, "3000", THIS_CYCLE);

        computeTheRun();

        assertThat(lineTable).extracting(PayrollAdjustment::getType)
                .containsExactlyInAnyOrder(PayrollAdjustment.AdjustmentType.INCENTIVE, PayrollAdjustment.AdjustmentType.ARREARS);
        assertThat(recordTable.get("EMP-1").getPerformanceAllowance()).isEqualByComparingTo("2000");
        assertThat(recordTable.get("EMP-1").getBonus()).isEqualByComparingTo("0");
        assertThat(recordTable.get("EMP-2").getArrears()).isEqualByComparingTo("3000");
    }

    @Test
    @DisplayName("an entry for another pay month is not paid in this run")
    void otherMonthsWait() {
        CompensationRequest later = approved("EMP-1", Kind.BONUS, "5000", NEXT_CYCLE);

        computeTheRun();

        assertThat(lineTable).isEmpty();
        assertThat(later.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(recordTable.get("EMP-1").getBonus()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("an entry that is still PENDING (HR has not approved it) is not paid")
    void pendingIsNotPaid() {
        CompensationRequest pending = approved("EMP-1", Kind.BONUS, "40000", THIS_CYCLE);
        pending.setStatus(Status.PENDING);

        computeTheRun();

        assertThat(lineTable).isEmpty();
        assertThat(recordTable.get("EMP-1").getBonus()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("an entry for someone the run does not cover stays queued, untouched")
    void someoneNotInTheRunStaysQueued() {
        CompensationRequest outsider = approved("EMP-9", Kind.BONUS, "5000", THIS_CYCLE);

        computeTheRun();

        assertThat(lineTable).isEmpty();
        assertThat(outsider.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(outsider.getAppliedRunId()).isNull();
    }

    @Test
    @DisplayName("computing again does not pay it twice: the request is APPLIED and its line is simply folded back in")
    void recomputeDoesNotDoubleCount() {
        approved("EMP-1", Kind.BONUS, "5000", THIS_CYCLE);

        computeTheRun();
        runIs(PayrollRunStatus.COMPUTED);
        computeTheRun();

        assertThat(lineTable).hasSize(1);
        assertThat(recordTable.get("EMP-1").getBonus()).isEqualByComparingTo("5000");
        assertThat(recordTable.get("EMP-1").getGrossEarnings()).isEqualByComparingTo("65000");
    }

    @Test
    @DisplayName("two approved entries for one person in one month are both paid, each as its own line")
    void twoEntriesAreTwoLines() {
        approved("EMP-1", Kind.BONUS, "5000", THIS_CYCLE);
        approved("EMP-1", Kind.BONUS, "1500", THIS_CYCLE);

        computeTheRun();

        assertThat(lineTable).hasSize(2);
        assertThat(recordTable.get("EMP-1").getBonus()).isEqualByComparingTo("6500");
    }

    // ── an open run catching up ───────────────────────────────────────────────

    @Test
    @DisplayName("approved after the run was computed: applyQueuedAdjustments adds it and rebuilds exactly that employee's record")
    void applyQueuedToAComputedRun() {
        alreadyComputed();
        approved("EMP-1", Kind.BONUS, "5000", THIS_CYCLE);

        int rebuilt = svc.applyQueuedAdjustments(RUN_ID, "hr.priya");

        assertThat(rebuilt).isEqualTo(1);
        assertThat(recordTable.get("EMP-1").getBonus()).isEqualByComparingTo("5000");
        assertThat(recordTable.get("EMP-1").getGrossEarnings()).isEqualByComparingTo("65000");
        // computeAll built both records once; only EMP-1 was built again
        verify(svc, times(2)).computeRecord(any(), argThat(a -> "EMP-1".equals(a.getEmployeeId())), anyString(), anyInt());
        verify(svc, times(1)).computeRecord(any(), argThat(a -> "EMP-2".equals(a.getEmployeeId())), anyString(), anyInt());
    }

    @Test
    @DisplayName("it works while the managers are reviewing too")
    void applyQueuedInManagerReview() {
        alreadyComputed();
        runIs(PayrollRunStatus.MANAGER_REVIEW);
        approved("EMP-2", Kind.ARREARS, "3000", THIS_CYCLE);

        assertThat(svc.applyQueuedAdjustments(RUN_ID, "hr.priya")).isEqualTo(1);
        assertThat(recordTable.get("EMP-2").getArrears()).isEqualByComparingTo("3000");
    }

    @Test
    @DisplayName("a run that is not open (nothing computed yet, or signed off) is not touched: the queue is not even read")
    void applyQueuedLeavesOtherRunsAlone() {
        CompensationRequest bonus = approved("EMP-1", Kind.BONUS, "5000", THIS_CYCLE);

        for (PayrollRunStatus status : List.of(PayrollRunStatus.ATTENDANCE_LOCKED, PayrollRunStatus.APPROVED,
                PayrollRunStatus.PAYMENT_INITIATED, PayrollRunStatus.PAID)) {
            runIs(status);
            assertThat(svc.applyQueuedAdjustments(RUN_ID, "hr.priya")).as(status.name()).isZero();
        }

        assertThat(bonus.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(lineTable).isEmpty();
    }

    @Test
    @DisplayName("someone whose computation failed has no record to fold into: the line is made and waits for their next recompute")
    void noRecordYet() {
        runIs(PayrollRunStatus.COMPUTED);          // no record for anyone: nothing was computed
        approved("EMP-1", Kind.BONUS, "5000", THIS_CYCLE);

        assertThat(svc.applyQueuedAdjustments(RUN_ID, "hr.priya")).isZero();

        assertThat(lineTable).hasSize(1);
        assertThat(recordTable).isEmpty();
        // and the next full compute folds it in
        runIs(PayrollRunStatus.COMPUTED);
        computeTheRun();
        assertThat(recordTable.get("EMP-1").getBonus()).isEqualByComparingTo("5000");
        assertThat(lineTable).hasSize(1);
    }

    @Test
    @DisplayName("recomputing one open record takes that employee's queued entries and nobody else's")
    void recomputeOpenRecordTakesTheEmployeesEntries() {
        alreadyComputed();
        approved("EMP-1", Kind.BONUS, "5000", THIS_CYCLE);
        CompensationRequest other = approved("EMP-2", Kind.BONUS, "9000", THIS_CYCLE);

        assertThat(svc.recomputeOpenRecord(RUN_ID, "EMP-1", "system")).isTrue();

        assertThat(recordTable.get("EMP-1").getBonus()).isEqualByComparingTo("5000");
        assertThat(recordTable.get("EMP-2").getBonus()).isEqualByComparingTo("0");
        assertThat(other.getStatus()).isEqualTo(Status.APPROVED);
    }

    @Test
    @DisplayName("confirming the register sweeps up anything approved since the compute, before managers see it")
    void confirmSweepsUpStragglers() {
        alreadyComputed();
        approved("EMP-1", Kind.BONUS, "5000", THIS_CYCLE);
        MathVerificationResultDTO passed = new MathVerificationResultDTO();
        passed.setAllPassed(true);
        doReturn(passed).when(svc).getMathVerification(RUN_ID);

        svc.confirmCalculations(RUN_ID, "hr.priya", "HR");

        assertThat(recordTable.get("EMP-1").getBonus()).isEqualByComparingTo("5000");
        verify(approvalService).submitForApproval(RUN_ID, "hr.priya", "HR");
    }

    // ── undo ──────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("removing a line that came from a request withdraws the request, so the next recompute does not pay it again")
    void removingTheLineWithdrawsTheRequest() {
        CompensationRequest bonus = approved("EMP-1", Kind.BONUS, "5000", THIS_CYCLE);
        alreadyComputed();
        runIs(PayrollRunStatus.MANAGER_REVIEW);
        Long lineId = lineTable.get(0).getId();

        svc.removeAdjustment(RUN_ID, lineId, "manager");

        assertThat(lineTable).isEmpty();
        assertThat(bonus.getStatus()).isEqualTo(Status.CANCELLED);
        assertThat(bonus.getAppliedAdjustmentId()).isNull();
        assertThat(recordTable.get("EMP-1").getBonus()).isEqualByComparingTo("0");

        runIs(PayrollRunStatus.COMPUTED);
        computeTheRun();
        assertThat(lineTable).as("not re-added by a later compute").isEmpty();
        assertThat(recordTable.get("EMP-1").getBonus()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("removing a line a manager typed into the run touches no request")
    void removingAHandEnteredLineTouchesNoRequest() {
        CompensationRequest bonus = approved("EMP-2", Kind.BONUS, "5000", THIS_CYCLE);
        alreadyComputed();
        runIs(PayrollRunStatus.MANAGER_REVIEW);
        svc.applyAdjustments(RUN_ID, "EMP-1", PayrollAdjustment.AdjustmentType.BONUS, new BigDecimal("700"), "spot award", "manager");
        Long handEntered = lineTable.stream().filter(a -> a.getEmployeeId().equals("EMP-1")).findFirst().orElseThrow().getId();

        svc.removeAdjustment(RUN_ID, handEntered, "manager");

        assertThat(bonus.getStatus()).as("EMP-2's request is unaffected").isEqualTo(Status.APPLIED);
        assertThat(lineTable).hasSize(1);
    }

    // ── a department that was signed off, and then a figure in it moved ──────
    // Found 2026-10-23 on a real stack: a back-dated raise took one person's net from ₹75,333 to ₹1,04,355 under a department
    // approval that stayed green. Every path that rebuilds a record in a run in review asks the approval service to withdraw
    // the sign-off if the figures moved.

    /** The approval service was asked to reopen the approval {@code employeeId}'s pay waits on: their Reporting Manager's. */
    private PayrollApprovalService.FigureChange reopenedFor(String employeeId, String actor) {
        org.mockito.ArgumentCaptor<PayrollApprovalService.FigureChange> change =
                org.mockito.ArgumentCaptor.forClass(PayrollApprovalService.FigureChange.class);
        verify(approvalService).reopenIfSignedOff(eq(RUN_ID), eq(employeeId), change.capture(), eq(actor));
        return change.getValue();
    }

    private void inReview() {
        alreadyComputed();
        runIs(PayrollRunStatus.MANAGER_REVIEW);
    }

    @Test
    @DisplayName("a payment added to a run in review asks for the approval of the person's pay to be reopened, saying what moved")
    void anAddedPaymentReopensTheDepartment() {
        inReview();

        svc.applyAdjustments(RUN_ID, "EMP-1", PayrollAdjustment.AdjustmentType.INCENTIVE, new BigDecimal("2000"), "Q3", "hr.priya");

        PayrollApprovalService.FigureChange c = reopenedFor("EMP-1", "hr.priya");
        assertThat(c.employeeId()).isEqualTo("EMP-1");
        assertThat(c.employeeName()).isEqualTo("Priya");
        assertThat(c.oldNet()).as("what the manager signed off").isEqualByComparingTo("55000");
        assertThat(c.newNet()).isEqualByComparingTo(recordTable.get("EMP-1").getNetPay());
        assertThat(c.newNet()).isNotEqualByComparingTo(c.oldNet());
        assertThat(c.cause()).isEqualTo("a performance allowance of ₹2,000 was added");
    }

    @Test
    @DisplayName("it is the person whose pay moved that is named, so it is their own Reporting Manager's approval that reopens")
    void thePersonIsNamed() {
        inReview();

        svc.applyAdjustments(RUN_ID, "EMP-2", PayrollAdjustment.AdjustmentType.BONUS, new BigDecimal("500"), "Spot", "hr.priya");

        assertThat(reopenedFor("EMP-2", "hr.priya").cause()).isEqualTo("a bonus of ₹500 was added");
    }

    @Test
    @DisplayName("someone with no department still reopens their Reporting Manager's approval: the department decides nothing")
    void noDepartmentStillReopens() {
        Employee nobody = new Employee();
        nobody.setEmployeeId("EMP-1");
        nobody.setName("Priya");
        nobody.setTaxRegime("NEW_REGIME");
        when(employees.findByEmployeeId("EMP-1")).thenReturn(Optional.of(nobody));
        inReview();

        svc.applyAdjustments(RUN_ID, "EMP-1", PayrollAdjustment.AdjustmentType.BONUS, new BigDecimal("500"), "Spot", "hr.priya");

        reopenedFor("EMP-1", "hr.priya");
    }

    @Test
    @DisplayName("arrears read as plural: 'arrears of ₹3,000 were added'")
    void arrearsArePlural() {
        inReview();

        svc.applyAdjustments(RUN_ID, "EMP-1", PayrollAdjustment.AdjustmentType.ARREARS, new BigDecimal("3000"), "Late", "hr.priya");

        assertThat(reopenedFor("EMP-1", "hr.priya").cause()).isEqualTo("arrears of ₹3,000 were added");
    }

    @Test
    @DisplayName("removing a payment reopens it as well, whoever removes it: the numbers the manager saw are gone either way")
    void aRemovedPaymentReopensTheDepartment() {
        inReview();
        svc.applyAdjustments(RUN_ID, "EMP-1", PayrollAdjustment.AdjustmentType.BONUS, new BigDecimal("700"), "Spot", "hr.priya");
        org.mockito.Mockito.clearInvocations(approvalService);
        Long line = lineTable.get(0).getId();

        svc.removeAdjustment(RUN_ID, line, "manager");

        PayrollApprovalService.FigureChange c = reopenedFor("EMP-1", "manager");
        assertThat(c.cause()).isEqualTo("a bonus of ₹700 was removed");
        assertThat(c.newNet()).isEqualByComparingTo("55000");
    }

    @Test
    @DisplayName("a payment approved in Compensation that joins the run asks for the same, whichever way it joins")
    void aQueuedPaymentJoiningReopensTheDepartment() {
        inReview();
        approved("EMP-1", Kind.BONUS, "5000", THIS_CYCLE);

        assertThat(svc.recomputeOpenRecord(RUN_ID, "EMP-1", "hr.priya")).isTrue();

        PayrollApprovalService.FigureChange c = reopenedFor("EMP-1", "hr.priya");
        assertThat(c.cause()).isEqualTo("a payment approved in Compensation joined the run");
        assertThat(c.oldNet()).isEqualByComparingTo("55000");
        assertThat(c.newNet()).isEqualByComparingTo("59000");
    }

    @Test
    @DisplayName("the sweep that adds everything approved since the compute reopens only the people it changed")
    void theSweepReopensOnlyWhoChanged() {
        inReview();
        approved("EMP-2", Kind.BONUS, "5000", THIS_CYCLE);

        assertThat(svc.applyQueuedAdjustments(RUN_ID, "hr.priya")).isEqualTo(1);

        assertThat(reopenedFor("EMP-2", "hr.priya").cause()).isEqualTo("a payment approved in Compensation joined the run");
        verify(approvalService, never()).reopenIfSignedOff(eq(RUN_ID), eq("EMP-1"), any(), anyString());
    }

    @Test
    @DisplayName("a recalculation that lands on the same figures (a raise for a later month) leaves the sign-off alone")
    void nothingMovedNothingReopened() {
        inReview();

        assertThat(svc.recomputeOpenRecord(RUN_ID, "EMP-1", "system")).isTrue();

        verify(approvalService, never()).reopenIfSignedOff(any(), anyString(), any(), anyString());
    }

    @Test
    @DisplayName("a recalculation that moves the figures (a raise that takes effect) reopens it, and says it was the pay that was recalculated")
    void aRaiseMovingTheFiguresReopensTheDepartment() {
        inReview();
        doAnswer(i -> {
            PayrollRecord r = baseRecord(((PayrollAttendanceRecord) i.getArgument(1)).getEmployeeId());
            r.setGrossEarnings(Money.of("80000"));
            r.setNetPay(Money.of("75000"));
            return r;
        }).when(svc).computeRecord(any(PayrollRun.class), any(PayrollAttendanceRecord.class), anyString(), anyInt());

        svc.recomputeOpenRecord(RUN_ID, "EMP-1", "hr.priya");

        PayrollApprovalService.FigureChange c = reopenedFor("EMP-1", "hr.priya");
        assertThat(c.cause()).startsWith("their pay was recalculated after a change that applies from this month");
        assertThat(c.oldNet()).isEqualByComparingTo("55000");
        assertThat(c.newNet()).isEqualByComparingTo("75000");
    }

    @Test
    @DisplayName("each of the three figures counts on its own: gross only, deductions only, net only")
    void anyOneOfTheThreeFiguresCounts() {
        inReview();
        List<java.util.function.Consumer<PayrollRecord>> oneMoves = List.of(
                r -> r.setGrossEarnings(Money.of("61000")),
                r -> r.setTotalDeductions(Money.of("6000")),
                r -> r.setNetPay(Money.of("54000")));

        for (java.util.function.Consumer<PayrollRecord> move : oneMoves) {
            org.mockito.Mockito.clearInvocations(approvalService);
            doAnswer(i -> {
                PayrollRecord r = baseRecord(((PayrollAttendanceRecord) i.getArgument(1)).getEmployeeId());
                move.accept(r);
                return r;
            }).when(svc).computeRecord(any(PayrollRun.class), any(PayrollAttendanceRecord.class), anyString(), anyInt());
            recordTable.put("EMP-1", baseRecord("EMP-1"));

            svc.recomputeOpenRecord(RUN_ID, "EMP-1", "system");

            verify(approvalService).reopenIfSignedOff(eq(RUN_ID), eq("EMP-1"), any(), eq("system"));
        }
    }

    @Test
    @DisplayName("someone who had no record when the department was signed off (their computation had failed) has no old figure to quote")
    void noRecordBefore() {
        inReview();
        recordTable.remove("EMP-1");

        svc.applyAdjustments(RUN_ID, "EMP-1", PayrollAdjustment.AdjustmentType.BONUS, new BigDecimal("500"), "Spot", "hr.priya");

        assertThat(reopenedFor("EMP-1", "hr.priya").oldNet()).isNull();
    }

    @Test
    @DisplayName("the department's approval row is taken before the run's totals are touched, in a payment added to the run")
    void theApprovalRowComesBeforeTheRunRowWhenAPaymentIsAdded() {
        // A manager signing off takes the approval row and then the run row; taking them the other way round can deadlock.
        inReview();
        org.mockito.Mockito.clearInvocations(approvalService, runRepo);

        svc.applyAdjustments(RUN_ID, "EMP-1", PayrollAdjustment.AdjustmentType.BONUS, new BigDecimal("500"), "Spot", "hr.priya");

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(approvalService, runRepo);
        order.verify(approvalService).reopenIfSignedOff(eq(RUN_ID), eq("EMP-1"), any(), eq("hr.priya"));
        order.verify(runRepo).save(run);
    }

    @Test
    @DisplayName("and the same in a plain rebuild of one record")
    void theApprovalRowComesBeforeTheRunRowInAPlainRebuild() {
        inReview();
        doAnswer(i -> {
            PayrollRecord r = baseRecord(((PayrollAttendanceRecord) i.getArgument(1)).getEmployeeId());
            r.setGrossEarnings(Money.of("80000"));
            r.setNetPay(Money.of("75000"));
            return r;
        }).when(svc).computeRecord(any(PayrollRun.class), any(PayrollAttendanceRecord.class), anyString(), anyInt());
        org.mockito.Mockito.clearInvocations(approvalService, runRepo);

        svc.recomputeOpenRecord(RUN_ID, "EMP-1", "hr.priya");

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(approvalService, runRepo);
        order.verify(approvalService).reopenIfSignedOff(eq(RUN_ID), eq("EMP-1"), any(), eq("hr.priya"));
        order.verify(runRepo).save(run);
    }

    @Test
    @DisplayName("a payment still never lowers the tax")
    void aPaymentNeverLowersTheTax() {
        inReview();

        svc.applyAdjustments(RUN_ID, "EMP-1", PayrollAdjustment.AdjustmentType.ARREARS, new BigDecimal("3000"), "Late", "hr.priya");

        assertThat(recordTable.get("EMP-1").getTds()).isEqualByComparingTo("1600");   // 1,000 + 20% of 3,000
    }
}
