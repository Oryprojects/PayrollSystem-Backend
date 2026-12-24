package com.ofps.repository;

import com.ofps.model.TaxRegimeHistory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TaxRegimeHistoryRepository extends JpaRepository<TaxRegimeHistory, Long> {

    /** Every switch for the employee, newest first (id breaks ties between two switches in the same instant). */
    List<TaxRegimeHistory> findByEmployeeIdOrderByChangedAtDescIdDesc(String employeeId);
}
