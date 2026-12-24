package com.ofps.repository;

import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface CompensationRequestRepository extends JpaRepository<CompensationRequest, Long> {

    /** The kinds that are one-off payments rather than a change of CTC. */
    List<Kind> ADJUSTMENT_KINDS = List.of(Kind.BONUS, Kind.PERFORMANCE_ALLOWANCE, Kind.ARREARS);

    Optional<CompensationRequest> findByIdAndDeletedAtIsNull(Long id);

    /**
     * The same row, locked until the transaction ends. Deciding, cancelling and putting a request into a run all start here, so two
     * of them at once (HR approves while the manager cancels; a run is computed while a request is withdrawn) take turns and the
     * second sees what the first did instead of overwriting it.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from CompensationRequest r where r.id = :id and r.deletedAt is null")
    Optional<CompensationRequest> lockById(@Param("id") Long id);

    /** Every APPROVED adjustment waiting for the run of the cycle opening on {@code cycleStart}, locked, oldest first. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from CompensationRequest r where r.status = :status and r.kind in :kinds and r.effectiveFrom = :cycleStart "
            + "and r.deletedAt is null order by r.id")
    List<CompensationRequest> lockWaiting(@Param("status") Status status, @Param("kinds") Collection<Kind> kinds,
                                          @Param("cycleStart") LocalDate cycleStart);

    /** {@link #lockWaiting} for one employee. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from CompensationRequest r where r.employeeId = :employeeId and r.status = :status and r.kind in :kinds "
            + "and r.effectiveFrom = :cycleStart and r.deletedAt is null order by r.id")
    List<CompensationRequest> lockWaitingFor(@Param("employeeId") String employeeId, @Param("status") Status status,
                                             @Param("kinds") Collection<Kind> kinds, @Param("cycleStart") LocalDate cycleStart);

    /** Everything that became a line in the given run (to put back in the queue when the run is deleted). */
    List<CompensationRequest> findByAppliedRunIdAndStatusAndDeletedAtIsNull(UUID appliedRunId, Status status);

    /**
     * What HR approved for one pay month, whatever became of it: payments for the month (waiting in the queue or already in a run) and
     * raises that start in it. The manager's check of a run reads this against what the run holds.
     */
    List<CompensationRequest> findByEmployeeIdInAndEffectiveFromAndStatusInAndDeletedAtIsNull(
            Collection<String> employeeIds, LocalDate effectiveFrom, Collection<Status> statuses);

    /** The request a run line came from, if it came from one. */
    Optional<CompensationRequest> findFirstByAppliedAdjustmentIdAndStatusAndDeletedAtIsNull(Long appliedAdjustmentId, Status status);

    /**
     * What a person already has coming for one pay month, by one manager's hand: pending, approved or already in the run. Rejected
     * and cancelled requests are not owed, and arrears made by an increment are not counted (HR decided those with the raise).
     */
    List<CompensationRequest> findByEmployeeIdAndEffectiveFromAndKindInAndSourceAndStatusInAndDeletedAtIsNull(
            String employeeId, LocalDate effectiveFrom, Collection<Kind> kinds, String source, Collection<Status> statuses);

    Optional<CompensationRequest> findFirstByEmployeeIdAndKindAndStatusAndDeletedAtIsNullAndEffectiveFromAfterOrderByEffectiveFromAsc(
            String employeeId, Kind kind, Status status, LocalDate effectiveFrom);

    Optional<CompensationRequest> findFirstByEmployeeIdAndKindAndStatusAndDeletedAtIsNull(
            String employeeId, Kind kind, Status status);

    Optional<CompensationRequest> findFirstByEmployeeIdAndKindAndStatusAndDeletedAtIsNullOrderByEffectiveFromDesc(
            String employeeId, Kind kind, Status status);

    /**
     * What one person already has of one pay type whose pay month falls in a window of cycles ({@code from} inclusive, {@code to}
     * exclusive: a financial year's first cycle and the next year's), in the given statuses, oldest first. The yearly limit of each pay
     * type in the pay structure counts these.
     */
    @Query("select r from CompensationRequest r where r.employeeId = :employeeId and r.payType = :payType and r.status in :statuses "
            + "and r.effectiveFrom >= :from and r.effectiveFrom < :to and r.deletedAt is null order by r.effectiveFrom, r.id")
    List<CompensationRequest> findInWindowByPayType(@Param("employeeId") String employeeId, @Param("payType") String payType,
                                                    @Param("statuses") Collection<Status> statuses, @Param("from") LocalDate from,
                                                    @Param("to") LocalDate to);

    List<CompensationRequest> findByEmployeeIdInAndDeletedAtIsNullOrderByCreatedAtDesc(Collection<String> employeeIds);

    List<CompensationRequest> findByCreatedByAndDeletedAtIsNullOrderByCreatedAtDesc(String createdBy);

    List<CompensationRequest> findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(Status status);

    long countByStatusAndDeletedAtIsNull(Status status);

    List<CompensationRequest> findByDeletedAtIsNullOrderByCreatedAtDesc();

    /** One employee's one-off payments in the given states, for their own Pay Updates page. */
    List<CompensationRequest> findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(
            String employeeId, Collection<Kind> kinds, Collection<Status> statuses);

    /** The arrears entries generated by the given increments (source_request_id). */
    List<CompensationRequest> findBySourceRequestIdInAndDeletedAtIsNull(Collection<Long> sourceRequestIds);

    /**
     * The employee's earliest APPROVED increment that takes effect AFTER the pay cycle opening on {@code cycleStart}, i.e. the next
     * raise that cycle does not yet carry. Its old CTC is what applied to that cycle.
     */
    default Optional<CompensationRequest> firstApprovedIncrementAfter(String employeeId, LocalDate cycleStart) {
        return findFirstByEmployeeIdAndKindAndStatusAndDeletedAtIsNullAndEffectiveFromAfterOrderByEffectiveFromAsc(
                employeeId, Kind.INCREMENT, Status.APPROVED, cycleStart);
    }

    Optional<CompensationRequest> findFirstByEmployeeIdAndPayTypeAndStatusAndDeletedAtIsNullAndEffectiveFromAfterOrderByEffectiveFromAsc(
            String employeeId, String payType, Status status, LocalDate effectiveFrom);

    /** The approved move to Full-Time that starts after the cycle opening on {@code cycleStart}: that cycle was still an intern's. */
    default Optional<CompensationRequest> approvedConversionAfter(String employeeId, LocalDate cycleStart) {
        return findFirstByEmployeeIdAndPayTypeAndStatusAndDeletedAtIsNullAndEffectiveFromAfterOrderByEffectiveFromAsc(
                employeeId, com.ofps.service.CompensationStructure.INTERN_CONVERSION, Status.APPROVED, cycleStart);
    }

    /** What the employee already has coming for the pay month starting {@code cycleStart} from managers' requests. */
    default List<CompensationRequest> committedAdjustmentsFor(String employeeId, LocalDate cycleStart) {
        return findByEmployeeIdAndEffectiveFromAndKindInAndSourceAndStatusInAndDeletedAtIsNull(
                employeeId, cycleStart, ADJUSTMENT_KINDS, CompensationRequest.SOURCE_MANAGER,
                List.of(Status.PENDING, Status.APPROVED, Status.APPLIED));
    }

    /** The employee's open (PENDING) increment proposal, if any. At most one exists (partial unique index). */
    default Optional<CompensationRequest> pendingIncrementFor(String employeeId) {
        return findFirstByEmployeeIdAndKindAndStatusAndDeletedAtIsNull(employeeId, Kind.INCREMENT, Status.PENDING);
    }

    /** The employee's most recent APPROVED increment by effective date, if any. */
    default Optional<CompensationRequest> latestApprovedIncrementFor(String employeeId) {
        return findFirstByEmployeeIdAndKindAndStatusAndDeletedAtIsNullOrderByEffectiveFromDesc(
                employeeId, Kind.INCREMENT, Status.APPROVED);
    }
}
