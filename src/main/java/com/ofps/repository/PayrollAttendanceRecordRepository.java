package com.ofps.repository;

import com.ofps.model.PayrollAttendanceRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PayrollAttendanceRecordRepository extends JpaRepository<PayrollAttendanceRecord, Long> {
    List<PayrollAttendanceRecord> findByRunId(UUID runId);
    List<PayrollAttendanceRecord> findByRunIdAndDeletedFalse(UUID runId);
    List<PayrollAttendanceRecord> findByEmployeeIdAndDeletedFalse(String employeeId);
    Optional<PayrollAttendanceRecord> findByRunIdAndEmployeeId(UUID runId, String employeeId);
    int countByRunId(UUID runId);

    @Modifying
    @Query("DELETE FROM PayrollAttendanceRecord p WHERE p.runId = :runId")
    void deleteByRunId(UUID runId);

    /** Used when an employee is permanently deleted — these rows are keyed by a plain
     *  employee_id string with no FK, so nothing removes them automatically. */
    @Modifying
    @Query("DELETE FROM PayrollAttendanceRecord p WHERE p.employeeId = :employeeId")
    void deleteByEmployeeId(String employeeId);
}
