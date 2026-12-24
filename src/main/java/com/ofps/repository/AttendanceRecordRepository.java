package com.ofps.repository;

import com.ofps.model.AttendanceRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public interface AttendanceRecordRepository extends JpaRepository<AttendanceRecord, Long> {

    // ── Cycle-aggregate queries ───────────────────────────────────────────────
    List<AttendanceRecord> findByEmployeeId(String employeeId);

    List<AttendanceRecord> findByCycleId(Long cycleId);

    Optional<AttendanceRecord> findByCycleIdAndEmployeeId(Long cycleId, String employeeId);

    List<AttendanceRecord> findByStatus(String status);

    // ── Legacy daily-record queries (used by AttendanceSyncService, AIChatService, HRController)
    Optional<AttendanceRecord> findByEmployeeIdAndAttendanceDate(String employeeId, LocalDate attendanceDate);

    List<AttendanceRecord> findByAttendanceDateOrderByEmployeeId(LocalDate attendanceDate);

    List<AttendanceRecord> findByEmployeeIdAndAttendanceDateBetween(
            String employeeId, LocalDate from, LocalDate to);

    @Query("SELECT r FROM AttendanceRecord r WHERE r.attendanceDate BETWEEN :from AND :to")
    List<AttendanceRecord> findByDateRange(
            @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    void deleteByEmployeeIdAndAttendanceDateBetween(String employeeId, LocalDate from, LocalDate to);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("DELETE FROM AttendanceRecord r WHERE r.attendanceDate BETWEEN :from AND :to")
    void deleteByAttendanceDateBetween(@Param("from") LocalDate from, @Param("to") LocalDate to);
}
