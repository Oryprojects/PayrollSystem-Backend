package com.ofps.model;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.math.BigDecimal;
import java.time.LocalDateTime;

@Entity
@Table(name = "pt_slabs")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PtSlab {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "min_salary", nullable = false, precision = 10, scale = 2)
    private BigDecimal minSalary;

    @Column(name = "max_salary", precision = 10, scale = 2)
    private BigDecimal maxSalary; // null means no upper limit

    @Column(name = "monthly_pt", nullable = false, precision = 8, scale = 2)
    private BigDecimal monthlyPt;

    @Column(name = "state_code", nullable = false, length = 5)
    private String stateCode;

    @Column(name = "financial_year", nullable = false, length = 10)
    private String financialYear;

    @Column(name = "is_active", nullable = false)
    private boolean active;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }
}
