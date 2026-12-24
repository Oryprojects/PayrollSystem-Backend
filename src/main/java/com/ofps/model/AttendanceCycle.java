package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "attendance_cycles")
public class AttendanceCycle {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "month_name", nullable = false)
    private String month;

    @Column(name = "year", nullable = false)
    private Integer year;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate; // 26th prev

    @Column(name = "end_date", nullable = false)
    private LocalDate endDate; // 25th curr

    @Column(name = "total_calendar_days")
    private Integer totalCalendarDays;

    @Column(name = "total_working_days")
    private Integer totalWorkingDays;

    @Column(name = "salary_day")
    private LocalDate salaryDay;

    @Column(name = "auto_synced_at")
    private LocalDateTime autoSyncedAt;

    @Column(name = "sync_attempts")
    @Builder.Default
    private Integer syncAttempts = 0;

    @Column(name = "status", nullable = false)
    @Builder.Default
    private String status = "Active"; // Active, Locked
}
