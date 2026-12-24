package com.ofps.repository;

import com.ofps.model.PayslipDispatchLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.LocalDateTime;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PayslipDispatchLogRepository extends JpaRepository<PayslipDispatchLog, Long> {

    List<PayslipDispatchLog> findByRunId(UUID runId);

    Optional<PayslipDispatchLog> findByRunIdAndEmployeeId(UUID runId, String employeeId);

    long countByRunIdAndStatus(UUID runId, String status);

    /**
     * Atomically claim an existing row for a send: PENDING + queued_at = now, but only if nobody else holds it (it is not
     * PENDING, or its PENDING is older than {@code staleBefore}, e.g. left by a crash). Returns 1 if claimed, 0 if another
     * send holds it. One UPDATE, so it is safe across threads and across nodes.
     */
    @org.springframework.transaction.annotation.Transactional   // standalone-safe; joins queue()'s transaction when called from it
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE PayslipDispatchLog l SET l.status = 'PENDING', l.queuedAt = :now "
         + "WHERE l.runId = :runId AND l.employeeId = :employeeId "
         + "AND (l.status <> 'PENDING' OR l.queuedAt IS NULL OR l.queuedAt < :staleBefore)")
    int claim(@Param("runId") UUID runId, @Param("employeeId") String employeeId,
              @Param("now") LocalDateTime now, @Param("staleBefore") LocalDateTime staleBefore);
}
