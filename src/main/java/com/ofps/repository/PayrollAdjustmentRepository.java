package com.ofps.repository;

import com.ofps.model.PayrollAdjustment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface PayrollAdjustmentRepository extends JpaRepository<PayrollAdjustment, Long> {

    List<PayrollAdjustment> findByRunIdAndEmployeeId(UUID runId, String employeeId);

    List<PayrollAdjustment> findByRunId(UUID runId);

    void deleteByRunIdAndEmployeeId(UUID runId, String employeeId);

    /** All of a run's lines, for when the run itself is deleted. */
    void deleteByRunId(UUID runId);
}
