package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.PayrollAdjustment;
import com.ofps.model.PayrollRun;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.PayrollAdjustmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The queue's own rules. How it behaves inside a payroll run is in {@link PayrollComputationServiceQueueTest}; this is the part
 * that has no run around it: which rows it asks for (and that it asks with a lock), what it does when a run goes away, and what it
 * does when a line is removed.
 */
class CompensationQueueTest {

    private static final LocalDate CYCLE = LocalDate.of(2026, 9, 21);

    private CompensationQueue queue;
    private CompensationRequestRepository requests;
    private PayrollAdjustmentRepository adjustments;
    private PayrollRun run;

    @BeforeEach
    void setUp() {
        requests = mock(CompensationRequestRepository.class);
        adjustments = mock(PayrollAdjustmentRepository.class);
        queue = new CompensationQueue();
        ReflectionTestUtils.setField(queue, "requests", requests);
        ReflectionTestUtils.setField(queue, "adjustments", adjustments);
        when(adjustments.save(any(PayrollAdjustment.class))).thenAnswer(i -> {
            PayrollAdjustment a = i.getArgument(0);
            a.setId(900L);
            return a;
        });
        when(requests.save(any(CompensationRequest.class))).thenAnswer(i -> i.getArgument(0));

        run = new PayrollRun();
        run.setId(UUID.randomUUID());
        run.setCycleStart(CYCLE);
    }

    private CompensationRequest request(long id, String employeeId, Kind kind, Status status) {
        CompensationRequest r = new CompensationRequest();
        r.setId(id);
        r.setKind(kind);
        r.setEmployeeId(employeeId);
        r.setAmount(new BigDecimal("5000"));
        r.setEffectiveFrom(CYCLE);
        r.setReason("Q2 target met");
        r.setStatus(status);
        r.setCreatedBy("manager");
        return r;
    }

    // ── taking entries into a run ─────────────────────────────────────────────

    @Test
    @DisplayName("it asks for APPROVED payments of the run's own cycle, and only the three payment kinds")
    void asksForApprovedPaymentsOfTheCycle() {
        when(requests.lockWaiting(any(), any(), any())).thenReturn(List.of());

        queue.materialize(run, Set.of("EMP-1"), "system");

        verify(requests).lockWaiting(Status.APPROVED, List.of(Kind.BONUS, Kind.PERFORMANCE_ALLOWANCE, Kind.ARREARS), CYCLE);
    }

    @Test
    @DisplayName("an increment is not a payment: INCREMENT is not among the kinds it asks for")
    void incrementsAreNotQueued() {
        assertThat(CompensationRequestRepository.ADJUSTMENT_KINDS).doesNotContain(Kind.INCREMENT);
    }

    @Test
    @DisplayName("for one employee it asks for theirs only")
    void asksForOneEmployee() {
        when(requests.lockWaitingFor(any(), any(), any(), any())).thenReturn(List.of());

        queue.materializeFor(run, "EMP-1", "system");

        verify(requests).lockWaitingFor("EMP-1", Status.APPROVED, CompensationRequestRepository.ADJUSTMENT_KINDS, CYCLE);
        verify(requests, never()).lockWaiting(any(), any(), any());
    }

    @Test
    @DisplayName("each payment becomes one line, and the request records the run and the line it became")
    void oneLinePerRequest() {
        CompensationRequest bonus = request(7, "EMP-1", Kind.BONUS, Status.APPROVED);
        when(requests.lockWaiting(any(), any(), any())).thenReturn(List.of(bonus));

        Set<String> affected = queue.materialize(run, Set.of("EMP-1", "EMP-2"), "system");

        assertThat(affected).containsExactly("EMP-1");
        ArgumentCaptor<PayrollAdjustment> line = ArgumentCaptor.forClass(PayrollAdjustment.class);
        verify(adjustments).save(line.capture());
        assertThat(line.getValue().getRunId()).isEqualTo(run.getId());
        assertThat(line.getValue().getType()).isEqualTo(PayrollAdjustment.AdjustmentType.BONUS);
        assertThat(line.getValue().getAmount()).isEqualByComparingTo("5000");
        assertThat(bonus.getStatus()).isEqualTo(Status.APPLIED);
        assertThat(bonus.getAppliedRunId()).isEqualTo(run.getId());
        assertThat(bonus.getAppliedAdjustmentId()).isEqualTo(900L);
    }

    @Test
    @DisplayName("the line's reason carries the request number, so anyone reading the run can find the request")
    void lineReasonNamesTheRequest() {
        assertThat(CompensationQueue.lineReason(request(7, "EMP-1", Kind.BONUS, Status.APPROVED)))
                .isEqualTo("Q2 target met (request #7)");
    }

    // ── a run goes away ───────────────────────────────────────────────────────

    @Test
    @DisplayName("deleting a run puts what was in it back in the queue, with no trace of the deleted run left on the request")
    void releaseRun() {
        CompensationRequest inRun = request(7, "EMP-1", Kind.BONUS, Status.APPLIED);
        inRun.setAppliedRunId(run.getId());
        inRun.setAppliedAdjustmentId(900L);
        inRun.setAppliedAt(java.time.LocalDateTime.now());
        when(requests.findByAppliedRunIdAndStatusAndDeletedAtIsNull(run.getId(), Status.APPLIED)).thenReturn(List.of(inRun));

        assertThat(queue.releaseRun(run.getId())).isEqualTo(1);

        assertThat(inRun.getStatus()).isEqualTo(Status.APPROVED);
        assertThat(inRun.getAppliedRunId()).isNull();
        assertThat(inRun.getAppliedAdjustmentId()).isNull();
        assertThat(inRun.getAppliedAt()).isNull();
        verify(requests).save(inRun);
    }

    @Test
    @DisplayName("deleting a run deletes its lines too, after the requests stop pointing at them (found on a real stack: they were left behind)")
    void releaseRunDeletesTheLines() {
        CompensationRequest inRun = request(7, "EMP-1", Kind.BONUS, Status.APPLIED);
        inRun.setAppliedRunId(run.getId());
        inRun.setAppliedAdjustmentId(900L);
        when(requests.findByAppliedRunIdAndStatusAndDeletedAtIsNull(run.getId(), Status.APPLIED)).thenReturn(List.of(inRun));

        queue.releaseRun(run.getId());

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(requests, adjustments);
        order.verify(requests).save(inRun);
        order.verify(adjustments).deleteByRunId(run.getId());
    }

    @Test
    @DisplayName("a run that held nothing from the queue puts no request back, but the lines typed into it by hand still go")
    void releaseNothing() {
        when(requests.findByAppliedRunIdAndStatusAndDeletedAtIsNull(run.getId(), Status.APPLIED)).thenReturn(List.of());

        assertThat(queue.releaseRun(run.getId())).isZero();

        verify(requests, never()).save(any());
        verify(adjustments).deleteByRunId(run.getId());
    }

    // ── a line is removed ─────────────────────────────────────────────────────

    @Test
    @DisplayName("removing a line withdraws the request it came from")
    void removedLineWithdrawsItsRequest() {
        CompensationRequest bonus = request(7, "EMP-1", Kind.BONUS, Status.APPLIED);
        bonus.setAppliedAdjustmentId(900L);
        when(requests.findFirstByAppliedAdjustmentIdAndStatusAndDeletedAtIsNull(900L, Status.APPLIED)).thenReturn(Optional.of(bonus));
        PayrollAdjustment line = new PayrollAdjustment();
        line.setId(900L);

        Optional<CompensationRequest> closed = queue.onLineRemoved(line, "manager");

        assertThat(closed).containsSame(bonus);
        assertThat(bonus.getStatus()).isEqualTo(Status.CANCELLED);
        assertThat(bonus.getAppliedAdjustmentId()).isNull();
        assertThat(bonus.getUpdatedBy()).isEqualTo("manager");
    }

    @Test
    @DisplayName("a line nobody queued (typed straight into the run) has no request to withdraw")
    void handEnteredLine() {
        when(requests.findFirstByAppliedAdjustmentIdAndStatusAndDeletedAtIsNull(any(), any())).thenReturn(Optional.empty());
        PayrollAdjustment line = new PayrollAdjustment();
        line.setId(901L);

        assertThat(queue.onLineRemoved(line, "manager")).isEmpty();

        verify(requests, never()).save(any());
    }

    @Test
    @DisplayName("looking up the request behind a line with no id asks nothing")
    void noIdNoQuery() {
        assertThat(queue.requestForLine(null)).isEmpty();
        verify(requests, never()).findFirstByAppliedAdjustmentIdAndStatusAndDeletedAtIsNull(any(), any());
    }
}
