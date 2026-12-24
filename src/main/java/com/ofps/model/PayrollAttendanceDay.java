package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.UUID;

/**
 * What one employee's attendance was on one day of a pay cycle, exactly as the day-wise sheet or the HRMS reported it
 * (V89). The monthly totals in {@link PayrollAttendanceRecord} are worked out from these; the rows are what lets the
 * employee see WHICH days were LOP.
 *
 * <p>Codes are the sheet's: P present, A paid leave, HL half-day (other half LOP), HP half-day (other half paid),
 * LOP, WO weekly off, PH public holiday.
 */
@Entity
@Table(name = "payroll_attendance_days",
       uniqueConstraints = @UniqueConstraint(columnNames = {"run_id", "employee_id", "day"}))
@Data
@NoArgsConstructor
public class PayrollAttendanceDay {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "employee_id", nullable = false, length = 50)
    private String employeeId;

    @Column(name = "day", nullable = false)
    private LocalDate day;

    @Column(name = "code", nullable = false, length = 3)
    private String code;

    public PayrollAttendanceDay(UUID runId, String employeeId, LocalDate day, String code) {
        this.runId = runId;
        this.employeeId = employeeId;
        this.day = day;
        this.code = code;
    }
}
