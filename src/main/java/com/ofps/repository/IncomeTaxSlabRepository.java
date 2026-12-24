package com.ofps.repository;

import com.ofps.model.IncomeTaxSlab;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface IncomeTaxSlabRepository extends JpaRepository<IncomeTaxSlab, Long> {

    /** The ladder for one regime/year, lowest band first — the order the engine walks it in. */
    List<IncomeTaxSlab> findByRegimeAndFinancialYearAndActiveOrderByMinIncomeAsc(
            String regime, String financialYear, Boolean active);

    /** Every year that has a ladder configured, for the year selector. */
    @org.springframework.data.jpa.repository.Query(
            "SELECT DISTINCT s.financialYear FROM IncomeTaxSlab s ORDER BY s.financialYear DESC")
    List<String> findDistinctFinancialYears();
}
