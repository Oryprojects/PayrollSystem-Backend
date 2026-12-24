package com.ofps.repository;

import com.ofps.model.PayrollRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PayrollRecordRepository extends JpaRepository<PayrollRecord, Long> {
    List<PayrollRecord> findByRunId(UUID runId);
    Optional<PayrollRecord> findByRunIdAndEmployeeId(UUID runId, String employeeId);
    List<PayrollRecord> findByEmployeeId(String employeeId);
    long countByRunId(UUID runId);

    @Modifying
    @Query("DELETE FROM PayrollRecord r WHERE r.runId = :runId")
    void deleteByRunId(UUID runId);

    @Query("SELECT COALESCE(SUM(r.grossEarnings), 0) FROM PayrollRecord r WHERE r.runId = :runId")
    BigDecimal sumGrossEarningsByRunId(UUID runId);

    @Query("SELECT COALESCE(SUM(r.totalDeductions), 0) FROM PayrollRecord r WHERE r.runId = :runId")
    BigDecimal sumTotalDeductionsByRunId(UUID runId);

    @Query("SELECT COALESCE(SUM(r.netPay), 0) FROM PayrollRecord r WHERE r.runId = :runId")
    BigDecimal sumNetPayByRunId(UUID runId);
}
