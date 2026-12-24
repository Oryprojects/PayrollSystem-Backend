package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Entity
@Table(name = "employees")
@Data
public class Employee {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true)
    private String employeeId;

    @Column(length = 255)
    private String name;

    @Column(name = "first_name")
    private String firstName;

    /** Surname. With the first name it makes the full name. */
    @Column(name = "last_name")
    private String lastName;

    /** Some paths change only the full name (an approved profile request, the seeder): the two parts follow it. */
    void keepNamePartsInStep() {
        if (name == null) return;
        if (com.ofps.common.PersonName.full(firstName, lastName).equals(com.ofps.common.PersonName.clean(name))) return;
        var parts = com.ofps.common.PersonName.follow(name, lastName);
        firstName = parts.first();
        lastName = parts.last().isEmpty() ? null : parts.last();
    }

    @Column(unique = true)
    private String email;

    /** Their own address: where the reset code and a copy of the termination e-mail go once they have left. */
    @Column(name = "personal_email")
    private String personalEmail;

    private String role;
    private String department;
    private LocalDate joinDate;

    // Last day physically worked — set on resignation/termination for mid-cycle pro-rata
    @Column(name = "last_working_day")
    private LocalDate lastWorkingDay;

    /**
     * True from the day someone is put on Probation until HR decides their probation review (V119). While it is true no edit
     * or upload can make them Active: a date passing, or a status typed on the profile, is not a confirmation.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "probation_pending", nullable = false, columnDefinition = "boolean default false")
    private boolean probationPending = false;

    @PrePersist
    @PreUpdate
    void markUnconfirmed() {
        keepNamePartsInStep();
        if (status != null && "Probation".equalsIgnoreCase(status.trim())) probationPending = true;
    }

    private String status;
    private BigDecimal salary;
    private String reportingManager;
    private String workLocation;

    // Personal Details
    private String phone;
    private String gender;

    @Column(name = "date_of_birth")
    private LocalDate dateOfBirth;

    @Column(name = "marital_status")
    private String maritalStatus;

    private String nationality;

    private String address;

    // Identifiers
    @Column(name = "aadhaar_number")
    private String aadhaarNumber;

    @Column(name = "pan_number")
    private String panNumber;

    private String emergencyContact;
    private String pfNumber;
    private String bloodGroup;
    private String designation;

    @Column(name = "probation_end_date")
    private LocalDate probationEndDate;

    /** HR's exception letting one person on probation be given a raise (V118); cleared when that raise is approved. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String raiseExceptionReason;
    @com.fasterxml.jackson.annotation.JsonIgnore
    private String raiseExceptionBy;
    @com.fasterxml.jackson.annotation.JsonIgnore
    private java.time.LocalDateTime raiseExceptionAt;

    /** For an intern: how many months the internship runs (V112) and the day it ends. Kept after a move to Full-Time, as history. */
    @Column(name = "internship_months")
    private Integer internshipMonths;

    @Column(name = "internship_end_date")
    private LocalDate internshipEndDate;

    /** How long the probation runs, counted from the date of joining (an intern's runs alongside the internship); 0 = not applicable. */
    @Column(name = "probation_months")
    private Integer probationMonths;

    /** For an intern: the role and Monthly Gross they move to by themselves when the internship ends (V124). */
    @Column(name = "full_time_designation", length = 150)
    private String fullTimeDesignation;

    @Column(name = "full_time_monthly_gross")
    private BigDecimal fullTimeMonthlyGross;

    @Column(name = "work_state")
    private String workState;

    @Column(name = "annual_ctc")
    private BigDecimal annualCtc;

    @Column(name = "tax_regime")
    private String taxRegime;

    @Column(name = "variable_pay_pct")
    private Double variablePayPct;

    private String uan;

    @Column(name = "esi_number")
    private String esiNumber;

    @Column(name = "emergency_contact_name")
    private String emergencyContactName;

    @Column(name = "emergency_contact_phone")
    private String emergencyContactPhone;

    private String relationship;

    // Bank Details
    @Column(name = "bank_account_number")
    private String bankAccountNumber;

    @Column(name = "ifsc_code")
    private String ifscCode;

    private String bankName;

    @Column(name = "account_type")
    private String accountType;

    // Employment
    @Column(name = "employment_type")
    private String employmentType;

    // Profile Picture
    @Column(columnDefinition = "TEXT")
    private String profilePicture;

    // Soft Delete
    @Column(nullable = false, columnDefinition = "boolean default false")
    private Boolean isDeleted = false;

    private LocalDateTime deletedAt;
    private String deletedBy;
}
