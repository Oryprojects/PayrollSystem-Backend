package com.ofps.repository;

import com.ofps.model.IncomeTaxConfig;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface IncomeTaxConfigRepository extends JpaRepository<IncomeTaxConfig, Long> {

    Optional<IncomeTaxConfig> findByRegimeAndFinancialYear(String regime, String financialYear);

    List<IncomeTaxConfig> findByFinancialYear(String financialYear);
}
