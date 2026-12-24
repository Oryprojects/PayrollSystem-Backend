package com.ofps.repository;

import com.ofps.model.PayslipDownloadLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface PayslipDownloadLogRepository extends JpaRepository<PayslipDownloadLog, Long> {
    List<PayslipDownloadLog> findByEmployeeIdOrderByDownloadedAtDesc(String employeeId);
}
