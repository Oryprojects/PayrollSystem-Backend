package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** One change of the pay cycle: from this pay month (held as its first day) the rule applies, until the next change. */
@Entity
@Table(name = "pay_cycle_changes")
@Data
public class PayCycleChange {
    @Id
    @Column(name = "from_month")
    private LocalDate fromMonth;

    @Column(name = "rule", nullable = false, length = 30)
    private String rule;

    @Column(name = "changed_by")
    private String changedBy;

    @Column(name = "changed_at")
    private LocalDateTime changedAt;
}
