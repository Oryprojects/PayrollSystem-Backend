package com.ofps.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import com.ofps.model.WorkLocation;

@Repository
public interface WorkLocationRepository extends JpaRepository<WorkLocation, Long> {
}
