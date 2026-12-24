package com.ofps.repository;

import com.ofps.model.AttendanceAuditLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface AttendanceAuditLogRepository extends JpaRepository<AttendanceAuditLog, Long> {
    List<AttendanceAuditLog> findByRecordId(Long recordId);
    List<AttendanceAuditLog> findByRunId(UUID runId);
    List<AttendanceAuditLog> findByRunIdAndRecordId(UUID runId, Long recordId);
}
