package com.ofps.repository;

import com.ofps.model.HrmsConfig;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface HrmsConfigRepository extends JpaRepository<HrmsConfig, Long> {
    // Singleton config accessed via findById(1L)
}
