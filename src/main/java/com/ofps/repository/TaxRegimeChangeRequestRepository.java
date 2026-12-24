package com.ofps.repository;

import com.ofps.model.TaxRegimeChangeRequest;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface TaxRegimeChangeRequestRepository extends JpaRepository<TaxRegimeChangeRequest, Long> {

    List<TaxRegimeChangeRequest> findByEmployeeIdAndDeletedAtIsNullOrderByCreatedAtDesc(String employeeId);

    /** The employee's newest request in the given status, in any financial year. */
    Optional<TaxRegimeChangeRequest> findFirstByEmployeeIdAndStatusAndDeletedAtIsNullOrderByCreatedAtDesc(
            String employeeId, String status);

    Optional<TaxRegimeChangeRequest> findByIdAndDeletedAtIsNull(Long id);

    /**
     * The same row, locked until the transaction ends. Every decision (approve, reject, cancel) reads it this way, so two of them
     * on one request take turns and the second finds the first's result instead of deciding it again.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from TaxRegimeChangeRequest r where r.id = :id and r.deletedAt is null")
    Optional<TaxRegimeChangeRequest> lockById(@Param("id") Long id);

    Optional<TaxRegimeChangeRequest> findByIdAndEmployeeIdAndDeletedAtIsNull(Long id, String employeeId);

    List<TaxRegimeChangeRequest> findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(String status);

    List<TaxRegimeChangeRequest> findByDeletedAtIsNullOrderByCreatedAtDesc();
}
