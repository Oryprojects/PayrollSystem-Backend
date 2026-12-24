package com.ofps.repository;

import com.ofps.model.AttendanceFlag;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AttendanceFlagRepository extends JpaRepository<AttendanceFlag, Long> {
    List<AttendanceFlag> findByDeletedAtIsNullOrderByCreatedAtDesc();
    List<AttendanceFlag> findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(String status);
}
