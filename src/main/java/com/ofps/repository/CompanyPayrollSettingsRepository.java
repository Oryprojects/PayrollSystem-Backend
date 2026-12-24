package com.ofps.repository;

import com.ofps.model.CompanyPayrollSettings;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface CompanyPayrollSettingsRepository extends JpaRepository<CompanyPayrollSettings, Long> {

    /** The single active config row (singleton settings); empty → use defaults. */
    Optional<CompanyPayrollSettings> findFirstByOrderByIdAsc();
}
