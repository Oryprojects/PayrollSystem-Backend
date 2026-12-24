package com.ofps.repository;

import com.ofps.model.PayrollApproval;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PayrollApprovalRepository extends JpaRepository<PayrollApproval, UUID> {
    List<PayrollApproval> findByRunId(UUID runId);
    Optional<PayrollApproval> findByRunIdAndDepartmentName(UUID runId, String departmentName);
    long countByRunIdAndStatus(UUID runId, PayrollApproval.ApprovalStatus status);
    boolean existsByRunIdAndStatus(UUID runId, PayrollApproval.ApprovalStatus status);

    // Row-level lock for the approve/reject mutation path only (read-only callers like
    // buildStatusDTO must keep using the plain finder above — locking there would just
    // serialize unrelated status reads for no benefit). Without this, two concurrent
    // approve/reject calls on the same department could both pass the PENDING check
    // before either commits (READ COMMITTED doesn't block a plain SELECT), letting a
    // manager silently un-reject an already-flagged department via a race instead of
    // the intended resetDepartmentToPending path (found 2026-09-08).
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from PayrollApproval a where a.runId = :runId and a.departmentName = :departmentName")
    Optional<PayrollApproval> findByRunIdAndDepartmentNameForUpdate(UUID runId, String departmentName);
}
