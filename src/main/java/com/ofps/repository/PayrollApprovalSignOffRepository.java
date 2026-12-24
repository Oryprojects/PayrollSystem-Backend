package com.ofps.repository;

import com.ofps.model.PayrollApprovalSignOff;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface PayrollApprovalSignOffRepository extends JpaRepository<PayrollApprovalSignOff, UUID> {

    List<PayrollApprovalSignOff> findByApprovalId(UUID approvalId);
}
