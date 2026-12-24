package com.ofps.repository;

import com.ofps.model.Employee;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

import java.util.Optional;

public interface EmployeeRepository extends JpaRepository<Employee, Long> {
    List<Employee> findByStatus(String status);
    List<Employee> findByStatusIn(List<String> statuses);

    List<Employee> findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc();
    List<Employee> findByIsDeletedTrue();

    Optional<Employee> findByEmail(String email);
    Optional<Employee> findByEmailIgnoreCase(String email);

    Optional<Employee> findByEmployeeId(String employeeId);

    /** Every ID of the company's own scheme, moved-to-Draft-Box records included: the serial carries on from the highest. */
    @org.springframework.data.jpa.repository.Query("select e.employeeId from Employee e where e.employeeId like 'OF-IT-%'")
    List<String> findCompanyEmployeeIds();

    List<Employee> findByEmployeeIdIn(java.util.Collection<String> employeeIds);

    List<Employee> findByBankAccountNumberIn(java.util.Collection<String> accountNumbers);

    /** The employee row, held until the transaction ends: a change request and its decision take turns. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select e from Employee e where e.employeeId = :employeeId")
    Optional<Employee> lockByEmployeeId(@org.springframework.data.repository.query.Param("employeeId") String employeeId);

    Optional<Employee> findByName(String name);

    Optional<Employee> findByNameContainingIgnoreCase(String name);

    @org.springframework.data.jpa.repository.Query("SELECT SUM(e.salary) FROM Employee e")
    Double sumSalaries();

    @org.springframework.data.jpa.repository.Query(value = "SELECT COUNT(*) FROM employees WHERE EXTRACT(MONTH FROM join_date) = EXTRACT(MONTH FROM CURRENT_DATE) AND EXTRACT(YEAR FROM join_date) = EXTRACT(YEAR FROM CURRENT_DATE)", nativeQuery = true)
    long countNewJoinersThisMonth();

    @org.springframework.data.jpa.repository.Query("SELECT e.department as name, COUNT(e) as count FROM Employee e GROUP BY e.department")
    List<Object[]> countByDepartment();

    List<Employee> findByReportingManager(String reportingManager);

    List<Employee> findByReportingManagerIgnoreCase(String reportingManager);

    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("UPDATE Employee e SET e.reportingManager = :reportingManager")
    int updateAllReportingManagers(String reportingManager);

    // ── Statutory-ID uniqueness checks (validation audit) ──────────────────────
    Optional<Employee> findByPanNumberIgnoreCase(String panNumber);

    Optional<Employee> findByAadhaarNumber(String aadhaarNumber);

    Optional<Employee> findByUan(String uan);
}
