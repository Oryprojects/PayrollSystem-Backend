package com.ofps.repository;

import com.ofps.model.InvestmentProofDocument;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface InvestmentProofDocumentRepository extends JpaRepository<InvestmentProofDocument, Long> {

    List<InvestmentProofDocument> findByEmployeeIdAndFinancialYearAndDeletedAtIsNullOrderByCreatedAtDesc(
            String employeeId, String financialYear);

    Optional<InvestmentProofDocument> findByIdAndEmployeeIdAndDeletedAtIsNull(Long id, String employeeId);

    Optional<InvestmentProofDocument> findByIdAndDeletedAtIsNull(Long id);

    /**
     * The same row, locked until the transaction ends. Every decision (approve, reject, cancel) reads it this way, so two of them
     * on one request take turns and the second finds the first's result instead of deciding it again.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from InvestmentProofDocument r where r.id = :id and r.deletedAt is null")
    Optional<InvestmentProofDocument> lockById(@Param("id") Long id);

    List<InvestmentProofDocument> findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(String status);

    List<InvestmentProofDocument> findByDeletedAtIsNullOrderByCreatedAtDesc();
}
