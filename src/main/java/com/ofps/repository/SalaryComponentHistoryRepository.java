package com.ofps.repository;

import com.ofps.model.SalaryComponentHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import java.util.List;

@Repository
public interface SalaryComponentHistoryRepository extends JpaRepository<SalaryComponentHistory, Long> {

    List<SalaryComponentHistory> findByComponentIdOrderByChangedAtDesc(Long componentId);

    List<SalaryComponentHistory> findTop10ByOrderByChangedAtDesc();
}
