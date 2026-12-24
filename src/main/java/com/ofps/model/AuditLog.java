package com.ofps.model;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Column;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.time.LocalDateTime;

@Entity
@Table(name = "audit_log")
@Data
@NoArgsConstructor
public class AuditLog {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private LocalDateTime timestamp = LocalDateTime.now();

    @Column(nullable = false)
    private String username;

    private String userRole;

    @Column(nullable = false)
    private String action;

    @Column(nullable = false)
    private String category; // SETTINGS / PAYROLL / ATTENDANCE / EMPLOYEE / SECURITY

    @Column(columnDefinition = "TEXT")
    private String details;

    private String ipAddress;
}
