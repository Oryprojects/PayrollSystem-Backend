package com.ofps.repository;

import com.ofps.model.PtSlab;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@Repository
public interface PtSlabRepository extends JpaRepository<PtSlab, Long> {

    List<PtSlab> findByStateCodeAndFinancialYearAndActiveOrderByMinSalaryAsc(
        String stateCode, String financialYear, boolean active
    );

    /** Every year that has a ladder configured for a state, newest first. */
    @Query("""
        SELECT DISTINCT p.financialYear FROM PtSlab p
        WHERE p.stateCode = :stateCode AND p.active = true
        ORDER BY p.financialYear DESC
    """)
    List<String> findDistinctFinancialYears(@Param("stateCode") String stateCode);

    @Query("""
        SELECT p FROM PtSlab p
        WHERE p.stateCode = :stateCode
          AND p.financialYear = :financialYear
          AND p.active = true
          AND p.minSalary <= :salary
          AND (p.maxSalary IS NULL OR p.maxSalary >= :salary)
        ORDER BY p.minSalary DESC
    """)
    Optional<PtSlab> findMatchingSlab(
        @Param("stateCode") String stateCode,
        @Param("financialYear") String financialYear,
        @Param("salary") BigDecimal salary
    );
}
