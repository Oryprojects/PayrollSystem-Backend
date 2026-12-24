package com.ofps.repository;

import com.ofps.model.PayrollAttendanceDay;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface PayrollAttendanceDayRepository extends JpaRepository<PayrollAttendanceDay, Long> {

    List<PayrollAttendanceDay> findByRunIdAndEmployeeIdOrderByDayAsc(UUID runId, String employeeId);

    /** A re-sync replaces everything received earlier for the run (same rule as the monthly records). */
    @Modifying
    @Query("DELETE FROM PayrollAttendanceDay d WHERE d.runId = :runId")
    void deleteByRunId(UUID runId);

    /** When an employee is permanently deleted: these rows are keyed by a plain employee_id string. */
    @Modifying
    @Query("DELETE FROM PayrollAttendanceDay d WHERE d.employeeId = :employeeId")
    void deleteByEmployeeId(String employeeId);
}
