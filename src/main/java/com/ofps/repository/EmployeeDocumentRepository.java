package com.ofps.repository;

import com.ofps.model.EmployeeDocument;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface EmployeeDocumentRepository extends JpaRepository<EmployeeDocument, Long> {

    List<EmployeeDocument> findByEmployeeIdAndDeletedAtIsNullOrderByCreatedAtDesc(String employeeId);

    Optional<EmployeeDocument> findByIdAndEmployeeIdAndDeletedAtIsNull(Long id, String employeeId);

    Optional<EmployeeDocument> findByIdAndDeletedAtIsNull(Long id);

    /**
     * The same row, locked until the transaction ends. Every decision (approve, reject, cancel) reads it this way, so two of them
     * on one request take turns and the second finds the first's result instead of deciding it again.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from EmployeeDocument r where r.id = :id and r.deletedAt is null")
    Optional<EmployeeDocument> lockById(@Param("id") Long id);

    List<EmployeeDocument> findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(String status);

    List<EmployeeDocument> findByDeletedAtIsNullOrderByCreatedAtDesc();
}
