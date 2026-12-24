package com.ofps.repository;

import com.ofps.model.Payslip;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface PayslipRepository extends JpaRepository<Payslip, Long> {
    List<Payslip> findByEmployeeId(String employeeId);
    Optional<Payslip> findByEmployeeIdAndMonthAndYear(String employeeId, String month, Integer year);
    List<Payslip> findByMonthAndYear(String month, Integer year);
    List<Payslip> findByMonthInAndYear(Collection<String> months, Integer year);

    @Query("SELECT p FROM Payslip p WHERE LOWER(p.month) = LOWER(:month) AND p.year = :year")
    List<Payslip> findByMonthIgnoreCaseAndYear(@Param("month") String month, @Param("year") Integer year);

    @Query("SELECT p FROM Payslip p WHERE p.employeeId = :employeeId AND LOWER(p.month) = LOWER(:month) AND p.year = :year")
    Optional<Payslip> findByEmployeeIdAndMonthIgnoreCaseAndYear(
            @Param("employeeId") String employeeId,
            @Param("month") String month,
            @Param("year") Integer year);

    List<Payslip> findByEmployeeIdAndStatus(String employeeId, String status);
    List<Payslip> findByEmployeeIdAndStatusIn(String employeeId, Collection<String> statuses);
    List<Payslip> findByStatus(String status);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.transaction.annotation.Transactional
    @Query("UPDATE Payslip p SET p.status = 'Locked' WHERE LOWER(p.month) = LOWER(:month) AND p.year = :year")
    int lockAllForMonthAndYear(@Param("month") String month, @Param("year") Integer year);
}
