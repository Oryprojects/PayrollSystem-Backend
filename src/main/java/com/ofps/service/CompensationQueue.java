package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.PayrollAdjustment;
import com.ofps.model.PayrollRun;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.PayrollAdjustmentRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Where an APPROVED bonus / performance allowance / arrears entry waits until its pay month's run takes it, and the three moments
 * it changes hands:
 *
 * <ul>
 *   <li>{@link #materialize} - the run takes it: each entry becomes an ordinary {@link PayrollAdjustment} line and the request is
 *       APPLIED. Payroll then folds it exactly like a line a manager typed into the run, so there is one fold, not two.</li>
 *   <li>{@link #releaseRun} - the run is deleted (re-initiated, deleted for correction): its lines are deleted with it and the
 *       requests go back to APPROVED, so the next run for that month takes them.</li>
 *   <li>{@link #onLineRemoved} - someone removes the line from the run: the request is CANCELLED, so it is not quietly paid by the
 *       next recompute.</li>
 * </ul>
 *
 * Every read here locks the rows it is about to change, so a run being computed and a manager withdrawing a request take turns.
 */
@Service
public class CompensationQueue {

    @Autowired private CompensationRequestRepository requests;
    @Autowired private PayrollAdjustmentRepository adjustments;

    /**
     * Puts into {@code run} every APPROVED entry for its cycle whose employee is in the run.
     *
     * @param employeesInRun the employees the run covers; an entry for anyone else stays queued
     * @return the employees who got a new line, so the caller can re-fold exactly those records
     */
    @Transactional
    public Set<String> materialize(PayrollRun run, Collection<String> employeesInRun, String actor) {
        List<CompensationRequest> waiting = requests.lockWaiting(Status.APPROVED, CompensationRequestRepository.ADJUSTMENT_KINDS, run.getCycleStart());
        return putInRun(run, waiting, employeesInRun, actor);
    }

    /** {@link #materialize} for one employee (the caller has already found them in the run). */
    @Transactional
    public Set<String> materializeFor(PayrollRun run, String employeeId, String actor) {
        List<CompensationRequest> waiting = requests.lockWaitingFor(
                employeeId, Status.APPROVED, CompensationRequestRepository.ADJUSTMENT_KINDS, run.getCycleStart());
        return putInRun(run, waiting, List.of(employeeId), actor);
    }

    private Set<String> putInRun(PayrollRun run, List<CompensationRequest> waiting, Collection<String> employeesInRun, String actor) {
        Set<String> affected = new LinkedHashSet<>();
        for (CompensationRequest r : waiting) {
            if (!employeesInRun.contains(r.getEmployeeId())) continue;

            PayrollAdjustment line = new PayrollAdjustment();
            line.setRunId(run.getId());
            line.setEmployeeId(r.getEmployeeId());
            line.setType(r.getKind().adjustmentType());
            line.setAmount(Money.of(r.getAmount()));
            line.setReason(lineReason(r));
            line.setCreatedBy(r.getCreatedBy() != null ? r.getCreatedBy() : actor);
            line = adjustments.save(line);

            r.setStatus(Status.APPLIED);
            r.setAppliedAt(LocalDateTime.now());
            r.setAppliedRunId(run.getId());
            r.setAppliedAdjustmentId(line.getId());
            r.setUpdatedBy(actor);
            requests.save(r);
            affected.add(r.getEmployeeId());
        }
        return affected;
    }

    /** The line says where it came from, so whoever reads the run can find the request. */
    static String lineReason(CompensationRequest r) {
        return r.getReason() + " (request #" + r.getId() + ")";
    }

    /**
     * The run is going away: its lines are deleted with it (every line, the ones typed in by hand too), and what came from an
     * approved request goes back in the queue, so the next run for that month takes it again. Left APPLIED it would point at a
     * run that no longer exists and never be paid.
     *
     * @return how many requests were put back
     */
    @Transactional
    public int releaseRun(UUID runId) {
        List<CompensationRequest> inRun = requests.findByAppliedRunIdAndStatusAndDeletedAtIsNull(runId, Status.APPLIED);
        for (CompensationRequest r : inRun) {
            r.setStatus(Status.APPROVED);
            r.setAppliedAt(null);
            r.setAppliedRunId(null);
            r.setAppliedAdjustmentId(null);
            requests.save(r);
        }
        adjustments.deleteByRunId(runId);
        return inRun.size();
    }

    /** The request this run line came from, if it came from one. */
    public Optional<CompensationRequest> requestForLine(Long adjustmentId) {
        if (adjustmentId == null) return Optional.empty();
        return requests.findFirstByAppliedAdjustmentIdAndStatusAndDeletedAtIsNull(adjustmentId, Status.APPLIED);
    }

    /**
     * A line that came from a request has been removed from its run: the request is withdrawn with it. Left APPLIED it would point
     * at a line that no longer exists; put back to APPROVED the next recompute would pay it again, which is what removing it was
     * meant to prevent.
     *
     * @return the request that was closed, if the line had one
     */
    @Transactional
    public Optional<CompensationRequest> onLineRemoved(PayrollAdjustment line, String actor) {
        Optional<CompensationRequest> origin = requestForLine(line.getId());
        origin.ifPresent(r -> {
            r.setStatus(Status.CANCELLED);
            r.setAppliedAdjustmentId(null);
            r.setUpdatedBy(actor);
            requests.save(r);
        });
        return origin;
    }
}
