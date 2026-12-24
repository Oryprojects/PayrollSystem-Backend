package com.ofps.repository;

import com.ofps.model.ProfileUpdateRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface ProfileUpdateRequestRepository extends JpaRepository<ProfileUpdateRequest, Long> {

    List<ProfileUpdateRequest> findByEmployeeIdOrderByRequestedAtDesc(String employeeId);

    List<ProfileUpdateRequest> findByStatusOrderByRequestedAtDesc(String status);

    List<ProfileUpdateRequest> findByStatus(String status);

    List<ProfileUpdateRequest> findAllByOrderByRequestedAtDesc();

    long countByStatus(String status);

    /** Whose request this is, without loading it: the caller takes that employee's lock first. */
    @org.springframework.data.jpa.repository.Query("select p.employeeId from ProfileUpdateRequest p where p.id = :id")
    java.util.Optional<String> findEmployeeIdById(@org.springframework.data.repository.query.Param("id") Long id);
}
