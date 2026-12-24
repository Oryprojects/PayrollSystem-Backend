package com.ofps.repository;

import com.ofps.model.AttendancePeriod;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface AttendancePeriodRepository extends JpaRepository<AttendancePeriod, Long> {

    Optional<AttendancePeriod> findByPayMonthAndPayYear(String payMonth, Integer payYear);

    List<AttendancePeriod> findByPayMonthInAndPayYear(Collection<String> payMonths, Integer payYear);

    List<AttendancePeriod> findAllByOrderByPayYearDescPayMonthDesc();

    List<AttendancePeriod> findByStatus(String status);
}
