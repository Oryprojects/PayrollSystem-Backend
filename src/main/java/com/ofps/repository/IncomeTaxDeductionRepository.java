package com.ofps.repository;

import com.ofps.model.IncomeTaxDeduction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface IncomeTaxDeductionRepository extends JpaRepository<IncomeTaxDeduction, Long> {

    List<IncomeTaxDeduction> findByFinancialYearAndActiveOrderByDisplayOrderAsc(
            String financialYear, Boolean active);

    /** Every year that has deduction limits configured, newest first. */
    @Query("SELECT DISTINCT d.financialYear FROM IncomeTaxDeduction d "
         + "WHERE d.active = true ORDER BY d.financialYear DESC")
    List<String> findDistinctFinancialYears();
}
