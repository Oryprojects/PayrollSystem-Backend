package com.ofps.repository;

import com.ofps.model.CompanySettings;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Repository
public interface CompanySettingsRepository extends JpaRepository<CompanySettings, Long> {
    // Get the latest (most recent) settings record
    Optional<CompanySettings> findFirstByOrderByIdDesc();

    /** Backfill NULL or stale lop_calculation_method to 'CALENDAR_DAYS' for all existing rows */
    @Modifying
    @Transactional
    @Query("UPDATE CompanySettings c SET c.lopCalculationMethod = 'CALENDAR_DAYS' WHERE c.lopCalculationMethod IS NULL OR c.lopCalculationMethod = 'WORKING_DAYS'")
    int backfillLopMethod();
}
