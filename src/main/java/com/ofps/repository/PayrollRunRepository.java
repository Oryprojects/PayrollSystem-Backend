package com.ofps.repository;

import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PayrollRunRepository extends JpaRepository<PayrollRun, UUID> {

    // Legacy lookup used by existing controllers (kept for compatibility)
    Optional<PayrollRun> findByMonthAndYear(String month, Integer year);

    // Legacy lookup safety: return the latest matching run when duplicates exist.
    Optional<PayrollRun> findFirstByMonthAndYearOrderByCreatedAtDesc(String month, Integer year);

    // Every run for a month/year, newest first — used where the caller needs to find the
    // first one that actually has data (QA bug RPT-001 residual: a record-less run can be
    // newer than the real computed one for the same period).
    List<PayrollRun> findByMonthAndYearOrderByCreatedAtDesc(String month, Integer year);

    // Wizard: exact period match (idempotency guard in createRun)
    boolean existsByCycleStartAndCycleEnd(LocalDate cycleStart, LocalDate cycleEnd);

    // Wizard: find run by exact period
    Optional<PayrollRun> findByCycleStartAndCycleEnd(LocalDate cycleStart, LocalDate cycleEnd);

    // Wizard: all runs for a given status
    List<PayrollRun> findByStatus(PayrollRunStatus status);

    // Row-locks the run for the rest of the transaction (SELECT ... FOR UPDATE). Attendance
    // imports use it so a concurrent delete/re-run of the same run waits instead of removing
    // the row between the status check and the bulk insert (FK violation on payroll_attendance_days).
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PayrollRun p WHERE p.id = :id")
    Optional<PayrollRun> findByIdForUpdate(@org.springframework.data.repository.query.Param("id") UUID id);

    @Query("SELECT p FROM PayrollRun p ORDER BY p.cycleStart DESC, p.createdAt DESC")
    List<PayrollRun> findAllOrderByYearDesc();
}