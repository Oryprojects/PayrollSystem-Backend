package com.ofps.repository;

import com.ofps.model.SalaryComponent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface SalaryComponentRepository extends JpaRepository<SalaryComponent, Long> {

    List<SalaryComponent> findAllByOrderByDisplayOrderAsc();

    List<SalaryComponent> findByActiveOrderByDisplayOrderAsc(boolean active);

    Optional<SalaryComponent> findByCode(String code);

    boolean existsByCode(String code);
}
