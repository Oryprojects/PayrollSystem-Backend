package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** One probation review, filled in and decided by HR (V119). */
@Entity
@Table(name = "probation_reviews", uniqueConstraints = @UniqueConstraint(columnNames = {"employee_ref", "probation_end"}))
@Data
public class ProbationReview {

    public enum Status { WITH_MANAGER, WITH_HR, CONFIRMED, EXTENDED, TERMINATED }

    public enum Recommendation { CONFIRM, EXTEND, TERMINATE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** {@code employees.id}: it never changes, unlike the employee code. */
    @Column(name = "employee_ref", nullable = false)
    private Long employeeRef;

    /** The end date this review is about; an extension opens a new one. */
    @Column(name = "probation_end", nullable = false)
    private LocalDate probationEnd;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status = Status.WITH_HR;

    @Column(name = "rating_quality")
    private Integer ratingQuality;
    @Column(name = "rating_punctuality")
    private Integer ratingPunctuality;
    @Column(name = "rating_teamwork")
    private Integer ratingTeamwork;

    @Column(length = 2000)
    private String comments;

    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private Recommendation recommendation;

    @Column(name = "extend_months")
    private Integer extendMonths;

    @Column(name = "submitted_by")
    private String submittedBy;
    @Column(name = "submitted_at")
    private LocalDateTime submittedAt;

    @Column(name = "decided_by")
    private String decidedBy;
    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    @Column(name = "hr_note", length = 1000)
    private String hrNote;

    @Column(name = "last_working_day")
    private LocalDate lastWorkingDay;

    @Column(name = "opened_at", nullable = false)
    private LocalDateTime openedAt;

    public boolean isOpen() {
        return status == Status.WITH_MANAGER || status == Status.WITH_HR;
    }
}
