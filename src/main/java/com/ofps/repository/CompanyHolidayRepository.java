package com.ofps.repository;

import com.ofps.model.CompanyHoliday;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public interface CompanyHolidayRepository extends JpaRepository<CompanyHoliday, Long> {

    List<CompanyHoliday> findByYearAndDeletedAtIsNullOrderByDateAsc(Integer year);

    Optional<CompanyHoliday> findByDateAndDeletedAtIsNull(LocalDate date);

    boolean existsByDateAndDeletedAtIsNull(LocalDate date);
}
