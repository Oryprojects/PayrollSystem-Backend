package com.ofps.repository;

import com.ofps.model.ProbationReview;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ProbationReviewRepository extends JpaRepository<ProbationReview, Long> {

    List<ProbationReview> findByEmployeeRef(Long employeeRef);

    List<ProbationReview> findAllByOrderByProbationEndAsc();

    /** Two decisions on the same review take turns. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ProbationReview r where r.id = :id")
    Optional<ProbationReview> lockById(@Param("id") Long id);

    void deleteByEmployeeRef(Long employeeRef);
}
