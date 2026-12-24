package com.ofps.repository;

import com.ofps.model.TaxDeclaration;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface TaxDeclarationRepository extends JpaRepository<TaxDeclaration, Long> {

    Optional<TaxDeclaration> findByEmployeeIdAndFinancialYear(
            String employeeId, String financialYear);

    /** A whole batch of employees' declarations for one year in a single query (payroll run, forecast). */
    List<TaxDeclaration> findByFinancialYearAndEmployeeIdIn(String financialYear, Collection<String> employeeIds);

    /** Used when an employee is permanently deleted — these rows are keyed by a plain
     *  employee_id string with no FK, so nothing removes them automatically. */
    @Modifying
    @Query("DELETE FROM TaxDeclaration t WHERE t.employeeId = :employeeId")
    void deleteByEmployeeId(String employeeId);
}
