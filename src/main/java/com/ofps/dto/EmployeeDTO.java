package com.ofps.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Pattern;
import lombok.Data;
import java.time.LocalDate;

@Data
public class EmployeeDTO {
    private Long id;
    private String employeeId;
    private String name;
    private String firstName;
    private String lastName;
    private String email;

    // ── Provisioning info (RESPONSE-ONLY, set on create — never persisted) ──
    /** Login username auto-created for the new employee. */
    private String provisionedUsername;
    /** Whether the welcome-credentials email was delivered. */
    private Boolean credentialsEmailSent;
    /** The temporary password — populated ONLY when the email failed, so the
     *  admin can hand it over manually. First login forces a change anyway. */
    private String tempPassword;
    /** CREATED | LINKED_EXISTING | NO_EMAIL | FAILED — what actually happened when
     *  we tried to give this employee a login. Never null on a create response.
     *  Previously all four outcomes were indistinguishable (a bare null), so the
     *  wizard reported "added successfully" even when no account was made. */
    private String provisionStatus;
    /** Human-readable explanation for the admin when the status is not a clean
     *  CREATED-and-emailed. Surfaced directly in the wizard's toast. */
    private String provisionMessage;
    private String role;
    private String department;
    private LocalDate joinDate;
    private String status;
    @DecimalMin(value = "0.01", message = "Monthly gross must be greater than 0")
    @DecimalMax(value = "100000000", message = "Monthly gross is unrealistically large")
    private Double salary;
    private String phone;
    private String gender;
    private LocalDate dateOfBirth;
    private String aadhaarNumber;
    @Pattern(regexp = "^$|^[A-Z]{5}[0-9]{4}[A-Z]$", message = "Enter a valid 10-character PAN in the format ABCDE1234F.")
    private String panNumber;
    private String emergencyContact;

    // Payroll compliance fields (V10)
    private String maritalStatus;
    private String nationality;
    private LocalDate probationEndDate;
    // Internship and probation lengths in months (EmploymentPeriods): shown for an intern, and for probation
    private Integer internshipMonths;
    private LocalDate internshipEndDate;
    private Integer probationMonths;

    // For an intern: the role and Monthly Gross they move to by themselves when the internship ends
    private String fullTimeDesignation;
    private Double fullTimeMonthlyGross;
    private String workState;
    @DecimalMin(value = "0.01", message = "Annual CTC must be greater than 0")
    @DecimalMax(value = "100000000", message = "Annual CTC is unrealistically large")
    private Double annualCtc;
    private String taxRegime;
    @DecimalMin(value = "0", message = "Variable Pay % must be between 0 and 100")
    @DecimalMax(value = "100", message = "Variable Pay % must be between 0 and 100")
    private Double variablePayPct;
    private String uan;
    private String esiNumber;
    private String accountType;
    private String emergencyContactName;
    private String emergencyContactPhone;
    private String relationship;
    @Pattern(regexp = "^$|^[0-9]{9,18}$", message = "Bank account number must contain 9 to 18 digits (no spaces).")
    private String bankAccountNumber;
    private String ifscCode;
    private String bankName;
    private String reportingManager;
    private String workLocation;
    private String pfNumber;

    private String bloodGroup;
    private String designation;
    private String employmentType;
    private String address;

    private Boolean isDeleted;
    private java.time.LocalDateTime deletedAt;
    private String deletedBy;

    /** Optional free-text reason for a salary/CTC change (salary_revisions.reason).
     *  Not persisted onto Employee — read only by EmployeeController and passed
     *  through to SalaryRevisionService. */
    private String salaryChangeReason;

    /** Their own address, for the time after they leave. Blank clears it; null leaves it as it is. */
    private String personalEmail;

    /** Set with a change to Terminated. */
    private java.time.LocalDate lastWorkingDay;

    /** The two editable lines of the termination e-mail, as shown on the preview. Not stored. */
    private String terminationAssetHandover;
    private String terminationFnfTimeline;
}
