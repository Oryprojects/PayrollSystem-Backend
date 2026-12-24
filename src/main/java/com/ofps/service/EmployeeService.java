package com.ofps.service;

import com.ofps.common.PersonName;
import com.ofps.dto.EmployeeDTO;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class EmployeeService {

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private ReportingManagerDirectory reportingManagers;

    @Autowired
    private com.ofps.repository.AllowedEmailRepository allowedEmailRepository;

    @Autowired
    private com.ofps.repository.UserRepository userRepository;

    @Autowired
    private SystemRoleResolver systemRoleResolver;

    @Autowired
    private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    @Autowired
    private EmailService emailService;

    @Autowired
    private SalaryRevisionService salaryRevisionService;

    @Autowired(required = false)
    private com.ofps.repository.CompanySettingsRepository companySettingsRepository;

    @Autowired
    private TaxRegimeService taxRegimeService;

    /** Ends sign-ins when credentials are reissued. Initialised so a hand-built service (unit tests) works;
     *  Spring replaces it with the shared singleton. */
    @Autowired
    private com.ofps.security.TokenRevocationService tokenRevocationService =
            new com.ofps.security.TokenRevocationService();

    // ── Child data cleared on permanent delete (no FKs exist to cascade for us) ──
    @Autowired
    private com.ofps.repository.AttendanceRecordRepository attendanceRecordRepository;

    @Autowired
    private com.ofps.repository.PayrollAttendanceRecordRepository payrollAttendanceRecordRepository;

    @Autowired
    private com.ofps.repository.PayrollAttendanceDayRepository payrollAttendanceDayRepository;

    @Autowired
    private com.ofps.repository.TaxDeclarationRepository taxDeclarationRepository;

    @Autowired
    private com.ofps.repository.PayslipDownloadLogRepository payslipDownloadLogRepository;

    @Autowired
    private com.ofps.repository.NotificationRepository notificationRepository;

    // ── Read when someone who has left is moved to the Draft Box: has the pay run holding their last day paid them? ──
    @Autowired
    private com.ofps.repository.PayrollRunRepository payrollRunRepository;

    @Autowired
    private com.ofps.repository.PayrollRecordRepository payrollRecordRepository;

    /** EmployeeDTO.salary/annualCtc are still Double (wire format unchanged pending a
     *  dedicated frontend pass — see CLAUDE.md §6.4); the Employee entity fields are
     *  BigDecimal. Bridge at this single boundary rather than scattering
     *  BigDecimal.valueOf(...) calls through every read/write site below. */
    private BigDecimal toEntityMoney(Double d) {
        return d == null ? null : com.ofps.common.Money.of(BigDecimal.valueOf(d));
    }

    private Double toDtoMoney(BigDecimal bd) {
        return bd == null ? null : com.ofps.common.Money.dbl(bd);
    }

    public List<EmployeeDTO> getAllEmployees() {
        return employeeRepository.findByIsDeletedFalseOrIsDeletedIsNullOrderByEmployeeIdAsc().stream()
                .map(this::convertToDTO)
                .collect(Collectors.toList());
    }

    public List<EmployeeDTO> getDeletedEmployees() {
        return employeeRepository.findByIsDeletedTrue().stream()
                .map(this::convertToDTO)
                .collect(Collectors.toList());
    }

    /** Annual CTC must be a whole-rupee figure — the salary engine splits it into
     *  percentage components, and paise in the CTC compound into rounding drift
     *  across Basic/HRA/PF/gratuity. Enforced on create AND update. */
    private void validateWholeRupeeCtc(Double annualCtc) {
        if (annualCtc != null && annualCtc > 0 && annualCtc % 1 != 0) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "Annual CTC must be a whole-rupee amount (no paise). Got: " + annualCtc
                + ". Round it (e.g. " + Math.round(annualCtc) + ") and retry.");
        }
    }

    /** Compensation figures can never be negative — a negative CTC/salary would be
     *  stored and only surface later as a per-employee compute failure mid-run
     *  (same defect class as negative LOP days, CALC-UI-001). */
    private void validateCompensation(Double annualCtc, Double salary) {
        if (annualCtc != null && annualCtc < 0) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "Annual CTC cannot be negative.");
        }
        if (salary != null && salary < 0) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "Salary cannot be negative.");
        }
        validateWholeRupeeCtc(annualCtc);
    }

    /**
     * Owner's rule 2026-12-16: Monthly Gross and Annual CTC go together, CTC = Monthly Gross x 12
     * ({@link com.ofps.common.SalaryStructure}). Checked only when either figure changes. When one of them is all that changed (or
     * all that is given), the other is worked out from it; when both changed, they must agree, or the save is refused naming what
     * each gives, so a typo in one cannot leave someone paid on a gross their CTC does not give.
     */
    void applyCtcRule(Employee e, BigDecimal oldSalary, BigDecimal oldCtc) {
        BigDecimal gross = e.getSalary();
        BigDecimal ctc = e.getAnnualCtc();
        boolean grossChanged = !sameAmount(gross, oldSalary);
        boolean ctcChanged = !sameAmount(ctc, oldCtc);
        if (!grossChanged && !ctcChanged) return;
        boolean hasGross = gross != null && gross.signum() > 0;
        boolean hasCtc = ctc != null && ctc.signum() > 0;
        if (hasGross && (!hasCtc || (grossChanged && !ctcChanged))) {
            e.setAnnualCtc(com.ofps.common.Money.of(com.ofps.common.SalaryStructure.annualCtcFor(e, gross)));
            return;
        }
        if (hasCtc && (!hasGross || (ctcChanged && !grossChanged))) {
            e.setSalary(com.ofps.common.Money.of(com.ofps.common.SalaryStructure.monthlyGrossFor(e, ctc)));
            return;
        }
        if (hasGross && hasCtc && !com.ofps.common.SalaryStructure.agrees(e, gross, ctc)) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    com.ofps.common.SalaryStructure.disagreement(e, gross, ctc));
        }
    }

    public static final String PAY_LOCKED = "Pay cannot be changed on the profile. Propose a raise in Compensation: HR approves it, "
            + "and it keeps the month it starts from.";

    /**
     * Once pay is on record it moves only through an approved raise (owner's rule, 2026-12-13), except that a wrongly typed figure
     * can be corrected while nothing has been paid on it ({@link PayCorrectionService}). A first entry is allowed.
     *
     * @return true when this edit is such a correction
     */
    private boolean requirePayMayChange(Employee stored, EmployeeDTO dto) {
        if (!hasAmount(stored.getSalary()) && !hasAmount(stored.getAnnualCtc())) return false;
        BigDecimal salary = toEntityMoney(dto.getSalary());
        BigDecimal ctc = toEntityMoney(dto.getAnnualCtc());
        if ((salary == null || sameAmount(salary, stored.getSalary())) && (ctc == null || sameAmount(ctc, stored.getAnnualCtc()))) {
            return false;
        }
        String refusal = payCorrections == null ? PAY_LOCKED : payCorrections.refusal(stored);
        if (refusal != null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT, refusal);
        }
        if ((salary != null && salary.signum() <= 0) || (ctc != null && ctc.signum() <= 0)) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "Monthly Gross and Annual CTC must be more than 0.");
        }
        if (dto.getSalaryChangeReason() == null || dto.getSalaryChangeReason().isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "Say why the pay is being corrected.");
        }
        com.ofps.common.NoteText.limit(dto.getSalaryChangeReason(), "The reason");
        return true;
    }

    private static boolean hasAmount(BigDecimal amount) {
        return amount != null && amount.signum() > 0;
    }

    /** Someone on probation is confirmed only through HR's probation review (owner's rule, 2026-12-14). */
    private static void requireConfirmationByReview(Employee stored, EmployeeDTO dto) {
        if (!stored.isProbationPending()) return;
        boolean activated = dto.getStatus() != null && "Active".equalsIgnoreCase(dto.getStatus().trim());
        boolean waived = Integer.valueOf(0).equals(dto.getProbationMonths()) && !Integer.valueOf(0).equals(stored.getProbationMonths());
        if (activated || waived) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    stored.getName() + " is on probation. They are confirmed through HR's review "
                            + "(Probation Reviews).");
        }
    }

    private static boolean sameAmount(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) return a == b;
        return a.compareTo(b) == 0;
    }

    /**
     * QA bug EMP-UI-006: creating/updating an employee with an email already used by
     * another employee used to fall through to the DB's UNIQUE constraint, surfacing a
     * raw "duplicate key value violates unique constraint" error to the client.
     * Checked BEFORE any write. {@code excludeId} lets an update ignore the record's
     * OWN unchanged email — null on create, the record's id on update.
     */
    private void validateEmailNotDuplicate(String email, Long excludeId) {
        if (email == null || email.isBlank()) return;
        java.util.Optional<Employee> carrier = employeeRepository.findByEmail(email);
        carrier.ifPresent(existing -> {
            if (excludeId == null || !existing.getId().equals(excludeId)) {
                throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT,
                    "Email address already exists. Please enter a unique email address.");
            }
        });
    }

    // ── Employee field validation (production-grade audit, 2026-08-13) ─────────
    // Centralized here — the one place both createEmployee (Add wizard) and
    // updateEmployee (Edit modal) route through, per CLAUDE.md §11. Format checks
    // below skip a null/blank value: an omitted or not-yet-set field is not this
    // method's concern, which is what keeps editing a pre-existing, partially
    // filled record safe (see validateInteractiveFieldFormats' call sites — every
    // one of these new checks is either unconditional-but-null-safe, or gated to
    // the interactive create path only). bulkCreateEmployees/saveOrUpdateEmployee
    // deliberately bypass all of this — see create()'s javadoc on why bulk import
    // stays lenient.

    /**
     * The last working day goes with the status. Terminated, Absconded and Deceased need one (their last pay stops there, and
     * with no date they are on no pay run; the termination e-mail also states it); putting someone back to work removes it,
     * so pay does not stop on an old date.
     */
    private static void applyLeaving(Employee employee, String statusBefore, java.time.LocalDate lastWorkingDay) {
        String now = employee.getStatus() == null ? "" : employee.getStatus().trim();
        boolean left = com.ofps.common.EmployeeStatuses.isExited(now);
        if (lastWorkingDay != null && !lastWorkingDay.equals(employee.getLastWorkingDay())
                && (left || "Notice Period".equalsIgnoreCase(now))) {
            if (employee.getJoinDate() != null && lastWorkingDay.isBefore(employee.getJoinDate())) {
                badRequest("The last working day cannot be before the date of joining.");
            }
            employee.setLastWorkingDay(lastWorkingDay);
        }
        if (left && !com.ofps.common.EmployeeStatuses.isExited(statusBefore) && employee.getLastWorkingDay() == null) {
            badRequest("Terminated".equalsIgnoreCase(now)
                    ? "A termination needs a last working day."
                    : "A last working day is needed for " + now + ".");
        }
        boolean wasGoing = com.ofps.common.EmployeeStatuses.isExited(statusBefore) || "Notice Period".equalsIgnoreCase(statusBefore);
        if (wasGoing && !left && !"Notice Period".equalsIgnoreCase(now)) {
            employee.setLastWorkingDay(null);
        }
    }

    private static void badRequest(String message) {
        throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST, message);
    }

    private static final java.util.regex.Pattern NAME_PATTERN =
            java.util.regex.Pattern.compile("^[A-Za-z]+(?:[ '\\-]+[A-Za-z]+)*$");
    private static final int NAME_MAX_LEN = 35;
    private static final String NAME_MESSAGE =
            "Name must contain only letters, spaces, hyphens, or apostrophes and must not exceed 35 characters.";

    /**
     * QA bug EMP-UI-002 originally capped this at 255 (the DB column's real
     * capacity, matching every other person-name-like column in the codebase).
     * Superseded 2026-08-13 by an explicit product decision — see CLAUDE.md §11 —
     * to cap Name at 35 characters, letters/spaces/hyphen/apostrophe only. The DB
     * column stays VARCHAR(255); 35 fits inside it, so no migration is needed.
     */
    private void validateNameFormat(String name) {
        if (name == null || name.isBlank()) return;
        if (name.length() > NAME_MAX_LEN || !NAME_PATTERN.matcher(name).matches()) {
            badRequest(NAME_MESSAGE);
        }
    }

    // Local part must start and end with an alphanumeric, and a separator character
    // (. _ % + -) may only ever appear singly between two alphanumeric runs — this
    // rejects a leading dot, a trailing dot, and runs of consecutive dots/separators
    // (e.g. "..........hd.g@oryfolks.com"), which `[a-z0-9._%+-]+` alone let through.
    // Found via a manual QA sweep of the Add/Edit Employee forms, 2026-08-13.
    private static final java.util.regex.Pattern EMAIL_PATTERN =
            java.util.regex.Pattern.compile("^[a-z0-9]+(?:[._%+-][a-z0-9]+)*@oryfolks\\.com$");

    /** Case-sensitive on purpose, mirroring the frontend wizard: the domain must be
     *  lowercase "@oryfolks.com", not any-case match. Email itself stays optional at
     *  this layer — see createEmployee_noEmail_reportsNoEmail; a genuinely email-less
     *  employee is a supported case, only the format is enforced when one is given. */
    private void validateEmailFormat(String email) {
        if (email == null || email.isBlank()) return;
        if (!isValidEmail(email)) {
            badRequest("Enter a valid lowercase @oryfolks.com email address.");
        }
    }

    private static final java.util.regex.Pattern PHONE_PATTERN = java.util.regex.Pattern.compile("^[6-9][0-9]{9}$");
    private static final String PHONE_MESSAGE =
            "Enter a valid 10-digit Indian mobile number starting with 6, 7, 8, or 9.";

    private void validatePhoneFormat(String phone) {
        if (phone == null || phone.isBlank()) return;
        if (!PHONE_PATTERN.matcher(phone).matches()) badRequest(PHONE_MESSAGE);
    }

    private void validateEmergencyContactPhoneFormat(String phone) {
        if (phone == null || phone.isBlank()) return;
        if (phone.matches(".*[a-zA-Z].*")) {
            badRequest("Emergency contact phone cannot contain letters or alphabets.");
        }
        if (phone.contains(" ")) {
            badRequest("Emergency contact phone cannot contain spaces.");
        }
        if (!PHONE_PATTERN.matcher(phone).matches()) {
            badRequest("Emergency contact phone must be a 10-digit mobile number starting with 6, 7, 8, or 9 (numbers only).");
        }
    }

    private static final java.util.regex.Pattern ADDRESS_PATTERN =
            java.util.regex.Pattern.compile("^[A-Za-z0-9 .,#/\\-]*$");

    /** Address is one free-text column — the Add wizard's separate City/State/Pincode
     *  boxes are UI-only convenience fields it concatenates into this same string
     *  before submit (see AddEmployeeWizard.jsx), so there is nothing further to
     *  validate at the field level here. */
    private void validateAddressFormat(String address) {
        if (address == null || address.isBlank()) return;
        if (address.length() > 250) badRequest("Address must be 250 characters or fewer.");
        if (!ADDRESS_PATTERN.matcher(address).matches())
            badRequest("Address may only contain letters, numbers, spaces and . , - / #.");
    }

    // Fixed allow-list — mirrors the dropdown options in AddEmployeeWizard.jsx /
    // EditEmployeeModal.jsx / ProfilePage.jsx (see employeeValidation.js's BLOOD_GROUPS).
    // Blood Group has no free-text use case, so the backend enforces the same set as
    // the final authority, closing the gap where the self-service form previously
    // accepted an unconstrained string with no validation anywhere.
    private static final java.util.Set<String> BLOOD_GROUPS =
            java.util.Set.copyOf(com.ofps.common.EmployeeChoices.BLOOD_GROUPS);

    private void validateBloodGroupFormat(String bloodGroup) {
        if (bloodGroup == null || bloodGroup.isBlank()) return;
        if (!BLOOD_GROUPS.contains(bloodGroup)) {
            badRequest("Blood Group must be one of: A+, A-, B+, B-, O+, O-, AB+, AB-.");
        }
    }

    private static final java.util.regex.Pattern DESIGNATION_PATTERN =
            java.util.regex.Pattern.compile("^[A-Za-z0-9 .,&()/\\-]*$");

    private void validateDesignationFormat(String designation) {
        if (designation == null || designation.isBlank()) return;
        if (designation.length() > 100) badRequest("Designation must be 100 characters or fewer.");
        if (!DESIGNATION_PATTERN.matcher(designation).matches())
            badRequest("Designation contains characters that are not allowed.");
    }

    /** Mirrors the frontend's INDIAN_STATES master (AddEmployeeWizard.jsx) — PT calc
     *  keys off this being a real state, and "Other" is a deliberate escape hatch, not
     *  a bug. There is no dedicated Department master anywhere in the codebase (it is
     *  a hardcoded option list in each form, and the two forms' lists already differ —
     *  see the validation audit report), so Department is deliberately NOT allow-listed
     *  here; doing so risked rejecting legitimate existing values with no real fix. */
    private static final java.util.Set<String> ALLOWED_WORK_STATES = java.util.Set.copyOf(com.ofps.common.EmployeeChoices.STATES);

    private void validateWorkStateFormat(String workState) {
        if (workState == null || workState.isBlank()) return;
        if (!ALLOWED_WORK_STATES.contains(workState))
            badRequest("Work State must be a valid Indian state.");
    }

    private static final java.util.regex.Pattern PAN_PATTERN = java.util.regex.Pattern.compile("^[A-Z]{5}[0-9]{4}[A-Z]$");

    /** Format only — matching this pattern does not prove the PAN actually exists. */
    private void validatePanFormat(String pan) {
        if (pan == null || pan.isBlank()) return;
        if (!PAN_PATTERN.matcher(pan).matches())
            badRequest("Enter a valid 10-character PAN in the format ABCDE1234F.");
    }

    private static final java.util.regex.Pattern AADHAAR_PATTERN = java.util.regex.Pattern.compile("^[0-9]{12}$");

    // Mirrors employeeValidation.js's isAllSameDigit/isSequentialDigits: these satisfy
    // any digit-count regex but are never a real Aadhaar/UAN/account number — just a
    // placeholder someone typed to get past the format check. Still a format heuristic,
    // not a UIDAI/bank lookup (see the javadoc on validateAadhaarFormat below).
    private static boolean isAllSameDigit(String v) {
        return v.chars().distinct().count() == 1;
    }

    private static boolean isSequentialDigits(String v) {
        boolean asc = true, desc = true;
        for (int i = 1; i < v.length(); i++) {
            int prev = v.charAt(i - 1) - '0';
            int curr = v.charAt(i) - '0';
            if (Math.floorMod(curr - prev, 10) != 1) asc = false;
            if (Math.floorMod(prev - curr, 10) != 1) desc = false;
        }
        return asc || desc;
    }

    private static void badRequestFakeDigitPattern(String label) {
        badRequest(label + " looks like a placeholder (repeated or sequential digits) — enter the real number.");
    }

    /** Format only — matching this pattern does not prove the Aadhaar actually exists;
     *  that lookup is out of scope client- and server-side. The leading-digit and
     *  repeated/sequential checks below are still just format heuristics — they catch
     *  shapes a real Aadhaar can never have (UIDAI never issues one starting 0/1), not
     *  whether this specific Aadhaar is genuine. */
    private void validateAadhaarFormat(String aadhaar) {
        if (aadhaar == null || aadhaar.isBlank()) return;
        if (aadhaar.contains(" "))
            badRequest("Aadhaar number must not contain spaces.");
        if (!AADHAAR_PATTERN.matcher(aadhaar).matches())
            badRequest("Aadhaar number must contain exactly 12 digits (no spaces).");
        if (aadhaar.charAt(0) == '0' || aadhaar.charAt(0) == '1')
            badRequest("Aadhaar numbers never start with 0 or 1 — check the number.");
        if (isAllSameDigit(aadhaar) || isSequentialDigits(aadhaar))
            badRequestFakeDigitPattern("Aadhaar number");
    }

    private static final java.util.regex.Pattern BANK_ACCOUNT_PATTERN = java.util.regex.Pattern.compile("^[0-9]{9,18}$");

    private void validateBankAccountFormat(String accountNumber) {
        if (accountNumber == null || accountNumber.isBlank()) return;
        if (accountNumber.contains(" "))
            badRequest("Bank account number must not contain spaces.");
        if (!BANK_ACCOUNT_PATTERN.matcher(accountNumber).matches())
            badRequest("Bank account number must contain 9 to 18 digits (no spaces).");
        if (isAllSameDigit(accountNumber) || isSequentialDigits(accountNumber))
            badRequestFakeDigitPattern("Account number");
    }

    private static final java.util.regex.Pattern IFSC_PATTERN = java.util.regex.Pattern.compile("^[A-Z]{4}0[A-Z0-9]{6}$");

    private void validateIfscFormat(String ifsc) {
        if (ifsc == null || ifsc.isBlank()) return;
        if (!IFSC_PATTERN.matcher(ifsc).matches())
            badRequest("Enter a valid 11-character IFSC code.");
    }

    private void validateIfscBelongsToBank(String bankName, String ifsc) {
        String problem = com.ofps.common.BankIfsc.problem(bankName, ifsc);
        if (problem != null) badRequest(problem + ".");
    }

    private static final java.util.regex.Pattern UAN_PATTERN = java.util.regex.Pattern.compile("^[0-9]{12}$");

    private void validateUanFormat(String uan) {
        if (uan == null || uan.isBlank()) return;
        if (!UAN_PATTERN.matcher(uan).matches())
            badRequest("UAN must contain exactly 12 digits.");
        if (isAllSameDigit(uan) || isSequentialDigits(uan))
            badRequestFakeDigitPattern("UAN");
    }

    private static final java.util.regex.Pattern ESI_PATTERN = java.util.regex.Pattern.compile("^[0-9]{10}$");

    private void validateEsiFormat(String esi) {
        if (esi == null || esi.isBlank()) return;
        if (!ESI_PATTERN.matcher(esi).matches())
            badRequest("ESI number must contain exactly 10 digits.");
    }

    /** Deliberately lenient — the organization has no single standard PF account-number
     *  format (see the validation audit report), so this only caps length and rejects
     *  characters that could never legitimately appear, rather than imposing one
     *  assumed regex on every PF format in use. */
    private static final java.util.regex.Pattern PF_PATTERN = java.util.regex.Pattern.compile("^[A-Za-z0-9/\\-]*$");

    private void validatePfFormat(String pf) {
        if (pf == null || pf.isBlank()) return;
        if (pf.length() > 30) badRequest("PF Number must be 30 characters or fewer.");
        if (!PF_PATTERN.matcher(pf).matches())
            badRequest("PF Number may only contain letters, numbers, / and -.");
    }

    private void validateEmergencyContactNameFormat(String name) {
        if (name == null || name.isBlank()) return;
        if (name.length() > NAME_MAX_LEN || !NAME_PATTERN.matcher(name).matches()) {
            badRequest("Emergency contact name must contain only letters, spaces, hyphens, or apostrophes and must not exceed 35 characters.");
        }
    }

    /** Real date pickers on both forms already keep this sane client-side, but the API
     *  is the final authority — a scripted request can send any date. */
    /** Native {@code <input type="date">} year segments are not capped at 4 digits in
     *  every browser — a fast/odd keystroke sequence can leave a year like 275760 in
     *  the field (JS's own Date max year, coincidentally), which {@code LocalDate}
     *  parses without complaint since ISO-8601 permits up to 9 digits. A same-or-later
     *  absurd year is already caught by the future-date check below, but an absurdly
     *  EARLY year (a typo, not a future date) was not — this catches both directions
     *  with one bound, independent of whatever the client's date picker allowed
     *  through. Found via a manual QA sweep of the Add/Edit Employee forms.
     */
    private static final int MIN_PLAUSIBLE_BIRTH_YEAR = java.time.LocalDate.now().getYear() - 100;

    private static final int MIN_EMPLOYMENT_AGE = 18;

    private void validateDateOfBirth(java.time.LocalDate dob) {
        if (dob == null) return;
        if (dob.getYear() < MIN_PLAUSIBLE_BIRTH_YEAR) {
            badRequest("Enter a valid date of birth.");
        }
        if (dob.isAfter(java.time.LocalDate.now())) {
            badRequest("Date of birth cannot be a future date.");
        }
        if (java.time.Period.between(dob, java.time.LocalDate.now()).getYears() < MIN_EMPLOYMENT_AGE) {
            badRequest("Employee must be at least " + MIN_EMPLOYMENT_AGE + " years old.");
        }
    }

    private void validateJoinDate(java.time.LocalDate joinDate, java.time.LocalDate dob) {
        if (joinDate == null) return;
        // Same class of defect as validateDateOfBirth — an absurdly early year from a
        // malformed date-picker entry, not a real business date. The FUTURE direction
        // is already bounded (and reported with a more specific message) by the
        // 12-months-ahead check below, so this only needs a floor.
        if (joinDate.getYear() < MIN_PLAUSIBLE_BIRTH_YEAR) {
            badRequest("Enter a valid join date.");
        }
        if (dob != null && !joinDate.isAfter(dob)) {
            badRequest("Join Date must be after Date of Birth.");
        }
        if (joinDate.isAfter(java.time.LocalDate.now().plusMonths(12))) {
            badRequest("Join Date cannot be more than 12 months in the future.");
        }
    }

    /** CTC may legitimately exceed gross×12 — employer PF, gratuity, bonus and
     *  insurance all live in CTC but never in monthly gross — so this only flags
     *  the direction that can never be right: CTC coming in BELOW gross×12. */
    private void validateCtcAgainstGross(Double annualCtc, Double salary) {
        if (annualCtc == null || salary == null || salary <= 0) return;
        if (annualCtc < salary * 12 - 1.0) { // 1-rupee slack for rounding
            badRequest("Annual CTC should normally be greater than or equal to Monthly Gross Salary × 12.");
        }
    }

    /** Reporting Manager and Work Location are free text (see the validation audit
     *  report — there is no employee-picker or location master behind either field
     *  today), so this only catches the one case that is unambiguous regardless of
     *  format: pointing directly at your own email or employee code. A full "must be
     *  an existing, active employee" check needs a real picker, not a text box. */
    private void validateNotOwnReportingManager(String reportingManager, String ownEmail, String ownEmployeeId) {
        if (reportingManager == null || reportingManager.isBlank()) return;
        String rm = reportingManager.trim();
        if ((ownEmail != null && rm.equalsIgnoreCase(ownEmail))
                || (ownEmployeeId != null && rm.equalsIgnoreCase(ownEmployeeId))) {
            badRequest("An employee cannot be their own reporting manager.");
        }
    }

    private void validatePanNotDuplicate(String pan, Long excludeId) {
        if (pan == null || pan.isBlank()) return;
        employeeRepository.findByPanNumberIgnoreCase(pan).ifPresent(existing -> {
            if (excludeId == null || !existing.getId().equals(excludeId)) {
                badRequest("This PAN is already registered to another employee.");
            }
        });
    }

    private void validateAadhaarNotDuplicate(String aadhaar, Long excludeId) {
        if (aadhaar == null || aadhaar.isBlank()) return;
        employeeRepository.findByAadhaarNumber(aadhaar).ifPresent(existing -> {
            if (excludeId == null || !existing.getId().equals(excludeId)) {
                badRequest("This Aadhaar number is already registered to another employee.");
            }
        });
    }

    private void validateUanNotDuplicate(String uan, Long excludeId) {
        if (uan == null || uan.isBlank()) return;
        employeeRepository.findByUan(uan).ifPresent(existing -> {
            if (excludeId == null || !existing.getId().equals(excludeId)) {
                badRequest("This UAN is already registered to another employee.");
            }
        });
    }

    /** All the NEW format/business-rule checks that are not (yet) part of the
     *  smaller, longer-standing set above. Called unconditionally from updateEmployee
     *  (never shared with bulk import) and, from create(), only when
     *  requirePayrollCriticalFields is true — i.e. the interactive Add wizard, never
     *  bulkCreateEmployees, which deliberately stays lenient on partial rows. */
    private void validateInteractiveFieldFormats(EmployeeDTO dto, Long excludeId) {
        validatePhoneFormat(dto.getPhone());
        validateAddressFormat(dto.getAddress());
        validateDesignationFormat(dto.getDesignation());
        validateWorkStateFormat(dto.getWorkState());
        validatePanFormat(dto.getPanNumber());
        validateAadhaarFormat(dto.getAadhaarNumber());
        validateBankAccountFormat(dto.getBankAccountNumber());
        validateIfscFormat(dto.getIfscCode());
        validateUanFormat(dto.getUan());
        validateEsiFormat(dto.getEsiNumber());
        validatePfFormat(dto.getPfNumber());
        validateEmergencyContactNameFormat(dto.getEmergencyContactName());
        validateEmergencyContactPhoneFormat(dto.getEmergencyContactPhone());
        validateBloodGroupFormat(dto.getBloodGroup());
        validateDateOfBirth(dto.getDateOfBirth());
        validateJoinDate(dto.getJoinDate(), dto.getDateOfBirth());
        validateCtcAgainstGross(dto.getAnnualCtc(), dto.getSalary());
        validateNotOwnReportingManager(dto.getReportingManager(), dto.getEmail(), dto.getEmployeeId());
        validatePanNotDuplicate(dto.getPanNumber(), excludeId);
        validateAadhaarNotDuplicate(dto.getAadhaarNumber(), excludeId);
        validateUanNotDuplicate(dto.getUan(), excludeId);
    }

    /**
     * QA bug found 2026-08-21 (Employee Profile sub-area): the self-service profile-
     * update-request approval path ({@code ApprovalsController.applyFieldChange})
     * wrote a single approved field straight to the {@code Employee} entity with
     * {@code employeeRepository.save(emp)} and NO format/duplicate validation at all —
     * an employee could get an invalid phone/PAN/IFSC/bank-account approved and
     * written to a payroll-critical record. Reuses the SAME private validators as the
     * Add/Edit wizard path (single source of truth, not a second copy) rather than
     * duplicating the regexes. Throws {@link org.springframework.web.server.ResponseStatusException}
     * (400) on a failure, same as every other validator here.
     *
     * <p>{@code fieldNameLower} matches the lower-cased switch keys already used by
     * {@code applyFieldChange}. Fields with no established format rule (gender,
     * maritalStatus, relationship, the legacy free-text emergencyContact) are
     * deliberately left unvalidated here — same as everywhere else in this class.
     * bloodGroup now has one (fixed allow-list — see {@link #validateBloodGroupFormat}),
     * closing the gap where the self-service form previously accepted any string.
     */
    public void validateSelfServiceFieldUpdate(String fieldNameLower, String newValue, Long excludeId) {
        switch (fieldNameLower) {
            case "name" -> validateNameFormat(newValue);
            case "firstname", "lastname" -> {
                if (isBlank(newValue)) badRequest(("firstname".equals(fieldNameLower) ? "First" : "Last") + " Name is required.");
                validateNameFormat(newValue);
            }
            case "phone" -> validatePhoneFormat(newValue);
            case "address" -> validateAddressFormat(newValue);
            case "emergencycontactname" -> validateEmergencyContactNameFormat(newValue);
            case "emergencycontactphone" -> validateEmergencyContactPhoneFormat(newValue);
            case "bloodgroup" -> validateBloodGroupFormat(newValue);
            case "pannumber", "pan" -> {
                validatePanFormat(newValue);
                validatePanNotDuplicate(newValue, excludeId);
            }
            case "uan" -> {
                validateUanFormat(newValue);
                validateUanNotDuplicate(newValue, excludeId);
            }
            case "pfnumber" -> validatePfFormat(newValue);
            case "bankaccountnumber" -> validateBankAccountFormat(newValue);
            case "ifsccode" -> validateIfscFormat(newValue);
            case "dateofbirth" -> {
                if (newValue != null && !newValue.isBlank()) {
                    try {
                        validateDateOfBirth(java.time.LocalDate.parse(newValue));
                    } catch (java.time.format.DateTimeParseException e) {
                        badRequest("Enter a valid date of birth.");
                    }
                }
            }
            default -> { /* no established format rule for this field */ }
        }
    }

    /** Trims every free-text field the client submits, so validation and storage never
     *  see accidental leading/trailing whitespace. Internal spacing (e.g. a legacy
     *  "1234 5678 9012"-style Aadhaar) is deliberately left alone — this is trimming,
     *  not reformatting. PAN/IFSC are also upper-cased here: the API is the final
     *  authority, so a scripted lowercase submission is normalized, not merely
     *  rejected — mirroring the live uppercase transform already on both frontend
     *  forms. */
    private void trimStringFields(EmployeeDTO dto) {
        dto.setName(trim(dto.getName()));
        dto.setFirstName(trim(dto.getFirstName()));
        dto.setLastName(trim(dto.getLastName()));
        dto.setEmail(trim(dto.getEmail()));
        dto.setPhone(trim(dto.getPhone()));
        dto.setAddress(trim(dto.getAddress()));
        dto.setDesignation(trim(dto.getDesignation()));
        dto.setWorkLocation(trim(dto.getWorkLocation()));
        dto.setReportingManager(trim(dto.getReportingManager()));
        dto.setBankName(trim(dto.getBankName()));
        dto.setPfNumber(trim(dto.getPfNumber()));
        dto.setEmergencyContactName(trim(dto.getEmergencyContactName()));
        dto.setEmergencyContactPhone(trim(dto.getEmergencyContactPhone()));
        dto.setPanNumber(upperTrim(dto.getPanNumber()));
        dto.setIfscCode(upperTrim(dto.getIfscCode()));
        dto.setAadhaarNumber(trim(dto.getAadhaarNumber()));
        dto.setUan(trim(dto.getUan()));
        dto.setEsiNumber(trim(dto.getEsiNumber()));
        dto.setBankAccountNumber(trim(dto.getBankAccountNumber()));
    }

    private static String trim(String s) { return s == null ? null : s.trim(); }
    private static String upperTrim(String s) { return s == null ? null : s.trim().toUpperCase(); }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * A new employee's ID: {@code OF-IT-<surname initial><first name initial>-<serial>}, so Thanusree Challagundla is
     * OF-IT-CT-016. The serial is one for the whole company and carries on from the highest ever given, records moved to
     * the Draft Box included, so a code is not handed to a second person.
     *
     * <p>Existing codes are never rewritten: attendance, payroll, tax declarations and payslips all key off this string
     * with no foreign key (see {@link #permanentDeleteEmployee}).
     */
    public String nextEmployeeId(String firstName, String lastName) {
        String initials = PersonName.initial(lastName) + PersonName.initial(firstName);
        int serial = 0;
        for (String code : employeeRepository.findCompanyEmployeeIds()) {
            java.util.regex.Matcher m = COMPANY_ID.matcher(code);
            if (m.matches()) serial = Math.max(serial, Integer.parseInt(m.group(1)));
        }
        String candidate;
        do {
            candidate = "OF-IT-" + (initials.isEmpty() ? "X" : initials) + "-" + String.format("%03d", ++serial);
        } while (employeeRepository.findByEmployeeId(candidate).isPresent());
        return candidate;
    }

    private static final java.util.regex.Pattern COMPANY_ID = java.util.regex.Pattern.compile("^OF-IT-[A-Z]+-(\\d{1,6})$");

    /** The parts where the record has them; one that only has a full name gives them from it. */
    private String newEmployeeId(String fullName, String firstName, String lastName) {
        if (isBlank(firstName) && isBlank(lastName)) {
            var parts = PersonName.split(fullName);
            return nextEmployeeId(parts.first(), parts.last());
        }
        return nextEmployeeId(firstName, lastName);
    }

    /**
     * First and last name, when either is sent, make the full name; a part not sent stays as it is on record. Once a last
     * name is on record it cannot be emptied, and nor can the first name.
     */
    private void composeName(EmployeeDTO dto, Employee current) {
        if (dto.getFirstName() == null && dto.getLastName() == null) return;
        String first = dto.getFirstName() != null ? dto.getFirstName() : current == null ? "" : current.getFirstName();
        String last = dto.getLastName() != null ? dto.getLastName() : current == null ? "" : current.getLastName();
        first = PersonName.clean(first);
        last = PersonName.clean(last);
        if (current != null) {
            if (first.isEmpty()) badRequest("First Name is required.");
            if (last.isEmpty() && !PersonName.clean(current.getLastName()).isEmpty()) badRequest("Last Name is required.");
        }
        dto.setFirstName(first);
        dto.setLastName(last);
        dto.setName(PersonName.full(first, last));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    /**
     * Payroll-critical identity and banking data. Enforced server-side because the
     * client is never the authority (CLAUDE.md §5): without a bank account + IFSC the
     * employee gets no NEFT line in the bank file, and without a PAN there is no TDS
     * record or Form 16. The wizard previously checked FORMAT only and skipped the
     * check entirely when a field was blank — which is how EMP012 was created with a
     * completely empty Compliance & Banking tab.
     *
     * Aadhaar, PAN and banking details are payroll-critical and mandatory for
     * statutory identification, TDS and direct salary deposit.
     */
    private void validatePayrollCriticalFields(EmployeeDTO dto) {
        java.util.List<String> missing = new java.util.ArrayList<>();
        if (isBlank(dto.getFirstName()))             missing.add("first name");
        if (isBlank(dto.getLastName()))              missing.add("last name");
        if (isBlank(dto.getAddress()))               missing.add("address");
        if (isBlank(dto.getWorkLocation()))          missing.add("work location");
        if (isBlank(dto.getRelationship()))          missing.add("emergency contact relationship");
        if (isBlank(dto.getPanNumber()))             missing.add("PAN number");
        if (isBlank(dto.getAadhaarNumber()))         missing.add("Aadhaar number");
        if (isBlank(dto.getBankName()))              missing.add("bank name");
        if (isBlank(dto.getBankAccountNumber()))     missing.add("bank account number");
        if (isBlank(dto.getIfscCode()))              missing.add("IFSC code");
        if (isBlank(dto.getEmergencyContactName()))  missing.add("emergency contact name");
        if (isBlank(dto.getEmergencyContactPhone())) missing.add("emergency contact phone");
        if (!missing.isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.BAD_REQUEST,
                "Cannot create employee — missing required detail(s): "
                + String.join(", ", missing) + ".");
        }
    }

    /** Translates a race-condition DB-level duplicate-email failure (the pre-check above
     *  passed, but a concurrent request won the insert first) into the same clean error
     *  as the pre-check — never a raw SQL/constraint message. */
    private Employee saveEmployee(Employee employee) {
        try {
            return employeeRepository.save(employee);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.CONFLICT,
                "Email address already exists. Please enter a unique email address.");
        }
    }

    /**
     * Interactive create (the Add Employee wizard). Rejects a record that could not
     * be paid — see {@link #validatePayrollCriticalFields}.
     */
    /** The regime a new employee starts on: NEW_REGIME when none is given, else the one chosen, canonicalised. */
    private String regimeForNewEmployee(String requested) {
        if (requested == null || requested.isBlank()) return TaxRegimeService.NEW_REGIME;
        try {
            return TaxRegimeService.normalize(requested);
        } catch (IllegalArgumentException e) {
            badRequest("Tax Regime must be New or Old.");
            return TaxRegimeService.NEW_REGIME;   // unreachable: badRequest throws
        }
    }

    public EmployeeDTO createEmployee(EmployeeDTO dto) {
        return create(dto, true);
    }

    /**
     * Shared create path. {@code requirePayrollCriticalFields} is false for bulk
     * import, which accepts partial records on purpose: {@link #bulkCreateEmployees}
     * swallows per-row exceptions into nulls, so gating there would drop rows
     * silently rather than report them. Incomplete imports surface as the
     * "Not ready for payroll" banner on the employee profile instead.
     *
     * <p>The completeness gate runs LAST, after the field-validity and uniqueness
     * checks, so every input that was already rejected keeps its original error and
     * status. It only adds a new rejection for input that previously slipped through.
     */
    /**
     * Status is a manual field with no dedicated UI on the Add wizard, so a caller
     * that doesn't pass one explicitly gets a status matching what's actually true
     * on day one: still on probation if the probation end date (given, or the join date
     * plus the company probation months) is today or later, Active otherwise. {@link EmployeeStatusScheduler} flips Probation → Active
     * once that date passes; every other transition (Terminated, On Leave, ...)
     * stays a manual Edit-modal decision.
     */
    private String defaultStatusOnCreate(LocalDate probationEndDate, LocalDate joinDate) {
        LocalDate end = probationEndDate != null ? probationEndDate
                : (joinDate != null ? joinDate.plusMonths(probationMonths()) : null);
        return (end != null && !end.isBefore(LocalDate.now())) ? "Probation" : "Active";
    }

    /** Company probation length in months (Settings), 6 when not configured. */
    private int probationMonths() {
        try {
            if (companySettingsRepository == null) return 6;
            return companySettingsRepository.findAll().stream().findFirst()
                    .map(c -> c.getProbationMonths()).filter(m -> m != null && m > 0).orElse(6);
        } catch (RuntimeException e) {
            return 6;
        }
    }

    /**
     * A probation length chosen in Edit Employee (months; 0 = not applicable): the end becomes that long after the join date, or none.
     * It is acted on only when it differs from the length on record, because the form sends the whole record back and an end day agreed
     * with HR must not be recomputed by an unrelated edit. Nobody with no probation stays on Probation.
     */
    private void applyProbationLength(Employee employee, Integer requested) {
        Integer months = com.ofps.common.EmploymentPeriods.checkProbation(requested);
        if (months == null || months.equals(employee.getProbationMonths())) return;
        // an intern, or one who was: the length is kept, for the move to Full-Time and the screens
        if (employee.getInternshipEndDate() != null) employee.setProbationMonths(months);
        if (months == 0) {
            employee.setProbationEndDate(null);
            if ("Probation".equals(employee.getStatus())) employee.setStatus("Active");
        } else if (employee.getJoinDate() != null) {
            employee.setProbationEndDate(com.ofps.common.EmploymentPeriods.endOf(employee.getJoinDate(), months));
        }
    }

    private EmployeeDTO create(EmployeeDTO dto, boolean requirePayrollCriticalFields) {
        trimStringFields(dto);
        composeName(dto, null);
        // a caller that sends only the full name (the older import) still gets the two parts
        if (dto.getFirstName() == null && dto.getLastName() == null && dto.getName() != null) {
            var parts = PersonName.split(dto.getName());
            dto.setFirstName(parts.first());
            dto.setLastName(parts.last());
        }
        validateCompensation(dto.getAnnualCtc(), dto.getSalary());
        validateEmailNotDuplicate(dto.getEmail(), null);
        validateNameFormat(dto.getName());
        validateEmailFormat(dto.getEmail());
        if (requirePayrollCriticalFields) {
            validatePayrollCriticalFields(dto);
            validateInteractiveFieldFormats(dto, null);
            validateIfscBelongsToBank(dto.getBankName(), dto.getIfscCode());
        } else {
            if (dto.getPanNumber() != null && !dto.getPanNumber().isBlank()) {
                validatePanFormat(dto.getPanNumber());
                validatePanNotDuplicate(dto.getPanNumber(), null);
            }
            if (dto.getBankAccountNumber() != null && !dto.getBankAccountNumber().isBlank()) {
                validateBankAccountFormat(dto.getBankAccountNumber());
            }
        }
        // The Add Employee wizard must name a Reporting Manager: that person alone does the manager work for this
        // employee. A partial record from bulk creation keeps the default.
        if (requirePayrollCriticalFields) {
            dto.setReportingManager(reportingManagers.require(dto.getReportingManager(), dto.getEmail(), dto.getEmployeeId()));
        } else if (isBlank(dto.getReportingManager())) {
            dto.setReportingManager(com.ofps.config.DataSeeder.DEFAULT_REPORTING_MANAGER);
        }
        Employee employee = new Employee();

        employee.setName(dto.getName());
        employee.setFirstName(dto.getFirstName());
        employee.setLastName(blankToNull(dto.getLastName()));
        employee.setEmail(dto.getEmail());
        // The Add wizard no longer collects a separate "role" — it duplicated
        // designation and silently fed the RBAC heuristic. Mirror designation so the
        // legacy readers (reports, AI chat, employee panel) keep working unchanged.
        employee.setRole(isBlank(dto.getRole()) ? dto.getDesignation() : dto.getRole());
        employee.setDepartment(dto.getDepartment());
        employee.setJoinDate(dto.getJoinDate());
        boolean intern = com.ofps.common.EmployeeStatuses.isIntern(dto.getEmploymentType(),
                !isBlank(dto.getDesignation()) ? dto.getDesignation() : dto.getRole());
        // The probation of a new hire is a length chosen from a list (0 = not applicable, then Active from day one); the day it ends
        // follows from the join date. A caller that sends only a date, or nothing (bulk creation), keeps the date or the company default.
        // An intern's probation is no different: it runs alongside the internship, from the date of joining.
        Integer chosenProbation = com.ofps.common.EmploymentPeriods.checkProbation(dto.getProbationMonths());
        boolean noProbation = Integer.valueOf(0).equals(chosenProbation);
        LocalDate probationEnd = noProbation ? null
                : (chosenProbation != null && dto.getJoinDate() != null
                        ? com.ofps.common.EmploymentPeriods.endOf(dto.getJoinDate(), chosenProbation)
                        : dto.getProbationEndDate());
        employee.setStatus(dto.getStatus() != null ? dto.getStatus()
                : (noProbation ? "Active" : defaultStatusOnCreate(probationEnd, dto.getJoinDate())));
        employee.setSalary(toEntityMoney(dto.getSalary()));
        employee.setPhone(dto.getPhone());
        employee.setGender(dto.getGender());
        employee.setDateOfBirth(dto.getDateOfBirth());
        employee.setAadhaarNumber(dto.getAadhaarNumber());
        employee.setPanNumber(dto.getPanNumber());
        employee.setEmergencyContact(resolveEmergencyContact(dto.getEmergencyContact(), dto.getEmergencyContactPhone(), dto.getIfscCode()));
        employee.setPfNumber(dto.getPfNumber());
        employee.setUan(dto.getUan());
        employee.setBloodGroup(dto.getBloodGroup());
        employee.setDesignation(dto.getDesignation());
        employee.setAddress(dto.getAddress());
        employee.setBankAccountNumber(dto.getBankAccountNumber());
        employee.setIfscCode(dto.getIfscCode());
        employee.setBankName(dto.getBankName());
        employee.setReportingManager(dto.getReportingManager());
        employee.setWorkLocation(dto.getWorkLocation());
        employee.setEmploymentType(dto.getEmploymentType());

        // Payroll compliance fields (V10)
        employee.setMaritalStatus(dto.getMaritalStatus());
        employee.setNationality(dto.getNationality() != null ? dto.getNationality() : "Indian");
        employee.setProbationEndDate(noProbation ? null : (probationEnd != null ? probationEnd
                : ("Probation".equals(employee.getStatus()) && dto.getJoinDate() != null ? dto.getJoinDate().plusMonths(probationMonths()) : null)));
        applyInternship(employee, dto.getInternshipMonths(), true);
        if (intern) employee.setProbationMonths(chosenProbation != null ? chosenProbation : probationMonths());
        applyFullTimeTerms(employee, dto.getFullTimeDesignation(), toEntityMoney(dto.getFullTimeMonthlyGross()));
        employee.setWorkState(dto.getWorkState());
        employee.setAnnualCtc(toEntityMoney(dto.getAnnualCtc()));
        // Income-tax rules: the NEW regime is the statutory DEFAULT — an employee
        // opts out to the Old Regime only via an explicit declaration. A regime picked on the form ("New" / "Old") is
        // stored in the canonical form payroll reads (NEW_REGIME / OLD_REGIME): stored as typed, an "Old" was
        // silently taxed as the New Regime.
        employee.setTaxRegime(regimeForNewEmployee(dto.getTaxRegime()));
        employee.setVariablePayPct(dto.getVariablePayPct());
        employee.setEsiNumber(dto.getEsiNumber());
        employee.setAccountType(dto.getAccountType() != null ? dto.getAccountType() : "Savings");
        employee.setEmergencyContactName(dto.getEmergencyContactName());
        employee.setEmergencyContactPhone(dto.getEmergencyContactPhone());
        employee.setRelationship(dto.getRelationship());

        if (dto.getEmployeeId() != null && !dto.getEmployeeId().isEmpty()) {
            employee.setEmployeeId(dto.getEmployeeId());
        } else {
            employee.setEmployeeId(newEmployeeId(dto.getName(), dto.getFirstName(), dto.getLastName()));
        }

        applyCtcRule(employee, null, null);
        Employee saved = saveEmployee(employee);

        allowEmail(saved);

        // Fresher onboarding: provision a login account with a TEMPORARY password
        // and mail the credentials. must_change_password forces a strong-password
        // change on first login. Non-blocking — profile creation never fails on
        // account/mail problems (admin can re-trigger by editing the employee).
        ProvisionResult prov = provisionUserAccount(saved);

        EmployeeDTO out = convertToDTO(saved);
        out.setProvisionStatus(prov.status().name());
        out.setProvisionMessage(prov.message());
        out.setProvisionedUsername(prov.username());
        out.setCredentialsEmailSent(prov.mailSent());
        // Temp password surfaced to the ADMIN only when the mail failed —
        // otherwise it lives solely in the employee's inbox.
        out.setTempPassword(prov.mailSent() ? null : prov.tempPassword());
        return out;
    }

    /** Auto-whitelist the employee's email so they can self-register. Non-blocking: the employee is kept even if this fails. */
    private void allowEmail(Employee saved) {
        try {
            if (saved.getEmail() != null &&
                allowedEmailRepository.findByEmailIgnoreCase(saved.getEmail()).isEmpty()) {
                allowedEmailRepository.save(new com.ofps.model.AllowedEmail(saved.getEmail(), "ADMIN"));
            }
        } catch (Exception e) {
            // Non-blocking — employee is still created even if whitelist fails
        }
    }

    /** What the bulk upload reports about the login of an employee it created. Unlike Add Employee's answer it never carries
     *  the temporary password: a list of them on a results screen is too easy to pass around, so when the welcome email
     *  fails the Admin issues a new one with Resend Credentials on the employee's profile. */
    public record ImportedLogin(ProvisionStatus status, String username, boolean mailSent, String message) {}

    /**
     * The bulk upload's half of Add Employee's onboarding, for a row that created a new employee: the email is whitelisted,
     * a login is made with a temporary password that must be changed at first sign-in, and the welcome email carries it
     * (or an existing login with that email is linked, and no password is sent). Never throws.
     */
    public ImportedLogin createLoginForImported(Employee saved) {
        allowEmail(saved);
        ProvisionResult p = provisionUserAccount(saved);
        return new ImportedLogin(p.status(), p.username(), p.mailSent(), p.message());
    }

    /** True when someone already signs in with this email. */
    public boolean hasLogin(String email) {
        return !isBlank(email) && userRepository.findByEmailIgnoreCase(email).isPresent();
    }

    /** The Add Employee form's email rule: a lowercase @oryfolks.com address. */
    public static boolean isValidEmail(String email) {
        return email != null && email.length() <= 100 && EMAIL_PATTERN.matcher(email).matches();
    }

    /** What happened when we tried to give a new employee a login. */
    public enum ProvisionStatus { CREATED, LINKED_EXISTING, NO_EMAIL, FAILED }

    /** Outcome of {@link #provisionUserAccount(Employee)} — replaces a {@code String[]}
     *  that could also just be null, which is what made three different failures
     *  indistinguishable from success. */
    private record ProvisionResult(ProvisionStatus status, String username,
                                   boolean mailSent, String tempPassword, String message) {
        static ProvisionResult linked(String username, String message) {
            return new ProvisionResult(ProvisionStatus.LINKED_EXISTING, username, false, null, message);
        }
        static ProvisionResult failed(String message) {
            return new ProvisionResult(ProvisionStatus.FAILED, null, false, null, message);
        }
        static ProvisionResult noEmail() {
            return new ProvisionResult(ProvisionStatus.NO_EMAIL, null, false, null,
                    "This employee has no email address, so no login could be created.");
        }
    }

    /**
     * Create the login account and email temporary credentials for a new employee.
     *
     * <p>This used to return a bare {@code null} for three unrelated situations — no
     * email address, an account that already existed, and an outright exception — so
     * the wizard reported all of them as a plain "Employee added successfully!". An
     * employee whose credentials were never issued was indistinguishable from one
     * whose were, which is exactly why the failure went unnoticed.
     *
     * <p>The "already existed" branch is neither an error nor rare. The employee's
     * email is auto-whitelisted a few lines above, and {@code AuthService.registerUser}
     * lets them self-register BEFORE HR adds them — creating a {@code users} row with
     * no {@code employees} row. {@code validateEmailNotDuplicate} cannot catch that
     * because it only looks at the employees table. We therefore link that account and
     * re-sync its role, but never silently reset a password the person may already be
     * signing in with; the admin is told instead.
     */
    private ProvisionResult provisionUserAccount(Employee saved) {
        if (isBlank(saved.getEmail())) return ProvisionResult.noEmail();
        try {
            java.util.Optional<com.ofps.model.User> existing =
                    userRepository.findByEmailIgnoreCase(saved.getEmail());
            if (existing.isPresent()) {
                com.ofps.model.User account = existing.get();
                com.ofps.model.Role role = com.ofps.model.Role.valueOf(systemRoleResolver.resolve(saved));
                // Re-sync access to the profile we just created, but never demote an
                // ADMIN on the strength of a job title someone typed into a form.
                if (account.getRole() != com.ofps.model.Role.ADMIN && account.getRole() != role) {
                    account.setRole(role);
                    userRepository.save(account);
                }
                return ProvisionResult.linked(account.getUsername(),
                        "This email already had a login (username: " + account.getUsername()
                        + "), so no temporary password was issued — they sign in with the password"
                        + " they already set. If they have forgotten it, they can use"
                        + " \"Forgot Password\" on the login page.");
            }

            // Unique username from the email prefix (suffix a number on collision)
            String base = saved.getEmail().split("@")[0].replaceAll("[^a-zA-Z0-9._-]", "").toLowerCase();
            if (base.isBlank()) base = "user";
            String username = base;
            int n = 1;
            while (userRepository.findByUsernameIgnoreCase(username).isPresent()) {
                username = base + (++n);
            }

            // Temporary password: 12 chars with guaranteed upper/lower/digit/special
            String tempPassword = generateTempPassword();

            // Same resolver the login self-repair uses. This was a second copy of the
            // heuristic that had already drifted from AuthService's — it granted
            // MANAGER on job title alone even with a null department, which login
            // then silently reverted to EMPLOYEE.
            com.ofps.model.Role role = com.ofps.model.Role.valueOf(systemRoleResolver.resolve(saved));

            com.ofps.model.User account = new com.ofps.model.User();
            account.setUsername(username);
            account.setEmail(saved.getEmail());
            account.setPassword(passwordEncoder.encode(tempPassword));
            account.setRole(role);
            account.setVerified(true);
            account.setMustChangePassword(true);
            userRepository.save(account);

            boolean mailSent = false;
            String message = null;
            try {
                emailService.sendWelcomeCredentials(saved.getEmail(), saved.getName(), username, tempPassword);
                mailSent = true;
                System.out.println("[EmployeeService] Welcome credentials mailed to " + saved.getEmail());
            } catch (Exception mailEx) {
                message = "The credentials email could not be delivered: " + mailEx.getMessage();
                System.err.println("[EmployeeService] Credentials mail failed for "
                        + saved.getEmail() + ": " + mailEx.getMessage());
            }
            return new ProvisionResult(ProvisionStatus.CREATED, username, mailSent, tempPassword, message);
        } catch (Exception e) {
            System.err.println("[EmployeeService] Account provisioning failed for "
                    + saved.getEmail() + ": " + e);
            return ProvisionResult.failed("The login account could not be created: " + e.getMessage());
        }
    }

    /**
     * Admin/HR re-issue of login credentials — the recovery path when the welcome
     * mail failed, went missing, or the person is locked out before first login.
     *
     * <p>Deliberately a RESET, not a literal re-send: the previous temporary password
     * exists only as a hash, and the welcome mail is never persisted (it carries the
     * secret — see EmailService.BODY_WITHHELD). So a fresh temp password is issued,
     * {@code must_change_password} is re-armed, and the credentials are mailed again.
     * If the person was already signing in, the mail doubles as the "someone reset
     * your password" signal.
     *
     * <p>Same disclosure policy as {@link #create}: the temp password appears in the
     * response ONLY when the mail could not be delivered, so the admin can hand it
     * over manually — otherwise it lives solely in the employee's inbox.
     */
    public java.util.Map<String, Object> resetAndResendCredentials(Long id) {
        Employee emp = employeeRepository.findById(id)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND, "Employee not found"));
        if (isBlank(emp.getEmail())) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST,
                    "This employee has no email address on file — add one first.");
        }

        java.util.Optional<com.ofps.model.User> existing =
                userRepository.findByEmailIgnoreCase(emp.getEmail());
        java.util.Map<String, Object> out = new java.util.HashMap<>();

        if (existing.isEmpty()) {
            // Never provisioned (or the account was removed) — same path as create.
            ProvisionResult prov = provisionUserAccount(emp);
            out.put("username", prov.username());
            out.put("mailSent", prov.mailSent());
            out.put("message", prov.message() != null ? prov.message()
                    : "Login account created and credentials emailed to " + emp.getEmail() + ".");
            if (!prov.mailSent() && prov.tempPassword() != null) {
                out.put("tempPassword", prov.tempPassword());
            }
            return out;
        }

        com.ofps.model.User account = existing.get();
        String tempPassword = generateTempPassword();
        account.setPassword(passwordEncoder.encode(tempPassword));
        account.setMustChangePassword(true);
        userRepository.save(account);
        // The old password is gone, so whoever is still signed in with it is signed out (as after a forgot-password reset).
        tokenRevocationService.revokeAllForUser(account.getUsername());

        boolean mailSent = false;
        String message = "New temporary credentials emailed to " + emp.getEmail() + ".";
        try {
            emailService.sendWelcomeCredentials(emp.getEmail(), emp.getName(),
                    account.getUsername(), tempPassword);
            mailSent = true;
        } catch (Exception mailEx) {
            message = "Credentials were reset, but the email could not be delivered: "
                    + mailEx.getMessage() + " — share the temporary password with the employee directly.";
        }

        out.put("username", account.getUsername());
        out.put("mailSent", mailSent);
        out.put("message", message);
        if (!mailSent) out.put("tempPassword", tempPassword);
        return out;
    }

    /** 12-char temporary password with at least one of each character class. */
    static String generateTempPassword() {
        java.security.SecureRandom r = new java.security.SecureRandom();
        String upper = "ABCDEFGHJKLMNPQRSTUVWXYZ", lower = "abcdefghjkmnpqrstuvwxyz",
               digits = "23456789", special = "@#$%&*!";
        StringBuilder sb = new StringBuilder();
        sb.append(upper.charAt(r.nextInt(upper.length())));
        sb.append(lower.charAt(r.nextInt(lower.length())));
        sb.append(digits.charAt(r.nextInt(digits.length())));
        sb.append(special.charAt(r.nextInt(special.length())));
        String all = upper + lower + digits + special;
        for (int i = 0; i < 8; i++) sb.append(all.charAt(r.nextInt(all.length())));
        // Shuffle so the guaranteed classes aren't always in the same positions
        char[] chars = sb.toString().toCharArray();
        for (int i = chars.length - 1; i > 0; i--) {
            int j = r.nextInt(i + 1);
            char t = chars[i]; chars[i] = chars[j]; chars[j] = t;
        }
        return new String(chars);
    }

    public List<EmployeeDTO> bulkCreateEmployees(List<EmployeeDTO> dtos) {
        return dtos.stream().map(dto -> {
            try {
                if (dto.getEmail() != null && employeeRepository.findByEmail(dto.getEmail()).isPresent()) {
                    return null;
                }
                return create(dto, false);
            } catch (Exception e) {
                return null;
            }
        }).filter(e -> e != null).collect(Collectors.toList());
    }

    public EmployeeDTO saveOrUpdateEmployee(EmployeeDTO dto) {
        trimStringFields(dto);
        if (dto.getPanNumber() != null && !dto.getPanNumber().isBlank()) {
            validatePanFormat(dto.getPanNumber());
        }
        if (dto.getBankAccountNumber() != null && !dto.getBankAccountNumber().isBlank()) {
            validateBankAccountFormat(dto.getBankAccountNumber());
        }
        validateCompensation(dto.getAnnualCtc(), dto.getSalary());
        Employee employee = employeeRepository.findByEmail(dto.getEmail())
                .orElse(new Employee());

        if (dto.getEmployeeId() != null)
            employee.setEmployeeId(dto.getEmployeeId());

        composeName(dto, employee);
        employee.setName(dto.getName());
        if (dto.getFirstName() != null) employee.setFirstName(dto.getFirstName());
        if (dto.getLastName() != null) employee.setLastName(blankToNull(dto.getLastName()));
        employee.setEmail(dto.getEmail());
        employee.setRole(dto.getRole());
        employee.setDepartment(dto.getDepartment());
        employee.setJoinDate(dto.getJoinDate());
        employee.setStatus(dto.getStatus());
        employee.setSalary(toEntityMoney(dto.getSalary()));
        employee.setPhone(dto.getPhone());
        employee.setGender(dto.getGender());
        employee.setDateOfBirth(dto.getDateOfBirth());
        employee.setAadhaarNumber(dto.getAadhaarNumber());
        employee.setPanNumber(dto.getPanNumber());
        employee.setEmergencyContact(resolveEmergencyContact(dto.getEmergencyContact(), dto.getEmergencyContactPhone(), dto.getIfscCode()));
        employee.setBankAccountNumber(dto.getBankAccountNumber());
        employee.setIfscCode(dto.getIfscCode());
        employee.setBankName(dto.getBankName());
        if (isBlank(dto.getReportingManager())) {
            dto.setReportingManager(com.ofps.config.DataSeeder.DEFAULT_REPORTING_MANAGER);
        }
        employee.setReportingManager(dto.getReportingManager());
        employee.setWorkLocation(dto.getWorkLocation());
        employee.setEmploymentType(dto.getEmploymentType());

        employee.setMaritalStatus(dto.getMaritalStatus());
        employee.setNationality(dto.getNationality());
        employee.setProbationEndDate(dto.getProbationEndDate());
        employee.setWorkState(dto.getWorkState());
        employee.setAnnualCtc(toEntityMoney(dto.getAnnualCtc()));
        employee.setTaxRegime(dto.getTaxRegime());
        employee.setVariablePayPct(dto.getVariablePayPct());
        employee.setUan(dto.getUan());
        employee.setEsiNumber(dto.getEsiNumber());
        employee.setAccountType(dto.getAccountType());
        employee.setEmergencyContactName(dto.getEmergencyContactName());
        employee.setEmergencyContactPhone(dto.getEmergencyContactPhone());
        employee.setRelationship(dto.getRelationship());

        Employee saved = employeeRepository.save(employee);

        if (saved.getEmployeeId() == null || saved.getEmployeeId().isEmpty()) {
            saved.setEmployeeId(newEmployeeId(saved.getName(), saved.getFirstName(), saved.getLastName()));
            saved = employeeRepository.save(saved);
        }

        return convertToDTO(saved);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private BankDetailsNotice bankDetailsNotice;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private PayCorrectionService payCorrections;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.ApplicationEventPublisher events;

    public EmployeeDTO updateEmployee(Long id, EmployeeDTO dto) {
        return updateEmployee(id, dto, "system", null);
    }

    /** @param actor the person making the change (for salary_revisions.changed_by)
     *  @param reason optional free-text reason, only meaningful when salary/CTC changes */
    public EmployeeDTO updateEmployee(Long id, EmployeeDTO dto, String actor, String reason) {
        trimStringFields(dto);
        validateCompensation(dto.getAnnualCtc(), dto.getSalary());

        // A regime sent with the edit ("New"/"Old" from the form, or NEW_REGIME/OLD_REGIME) is a regime SWITCH: checked
        // here, before anything is saved, and applied below through TaxRegimeService so it is stored in the canonical
        // form and stamped in the regime history like every other switch.
        String requestedRegime = null;
        if (dto.getTaxRegime() != null && !dto.getTaxRegime().isBlank()) {
            try {
                requestedRegime = TaxRegimeService.normalize(dto.getTaxRegime());
            } catch (IllegalArgumentException e) {
                badRequest("Tax Regime must be New or Old.");
            }
        }
        Employee employee = employeeRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Employee not found"));

        // If dto has self-referential reportingManager (e.g. seeded demo manager),
        // auto-correct to admin@oryfolks.com so it does not block legitimate profile edits.
        if (dto.getReportingManager() != null && (
                dto.getReportingManager().equalsIgnoreCase(dto.getEmail()) ||
                (employee.getEmail() != null && dto.getReportingManager().equalsIgnoreCase(employee.getEmail())) ||
                (dto.getEmployeeId() != null && dto.getReportingManager().equalsIgnoreCase(dto.getEmployeeId())) ||
                (employee.getEmployeeId() != null && dto.getReportingManager().equalsIgnoreCase(employee.getEmployeeId())))) {
            dto.setReportingManager("admin@oryfolks.com");
        }

        validateEmailNotDuplicate(dto.getEmail(), id); // excludeId=id: the record's own unchanged email is not a conflict
        composeName(dto, employee);
        validateNameFormat(dto.getName());
        validateEmailFormat(dto.getEmail());
        validateInteractiveFieldFormats(dto, id);
        // only a changed bank or IFSC is checked, so that an old record can still be edited
        String bankAfter = dto.getBankName() != null ? dto.getBankName() : employee.getBankName();
        String ifscAfter = dto.getIfscCode() != null ? dto.getIfscCode() : employee.getIfscCode();
        if (!java.util.Objects.toString(bankAfter, "").equalsIgnoreCase(java.util.Objects.toString(employee.getBankName(), ""))
                || !java.util.Objects.toString(ifscAfter, "").equalsIgnoreCase(java.util.Objects.toString(employee.getIfscCode(), ""))) {
            validateIfscBelongsToBank(bankAfter, ifscAfter);
        }
        // Reporting Manager: a new value must be someone who can do a manager's work, and it cannot be blanked. The
        // stored value sent back unchanged is left alone, so an old record can still be edited through the API.
        String entered = dto.getReportingManager();
        if (entered != null && !entered.trim().equalsIgnoreCase(java.util.Objects.toString(employee.getReportingManager(), "").trim())) {
            dto.setReportingManager(reportingManagers.require(entered,
                    dto.getEmail() != null ? dto.getEmail() : employee.getEmail(), employee.getEmployeeId()));
        }

        BigDecimal oldSalary = employee.getSalary();
        BigDecimal oldAnnualCtc = employee.getAnnualCtc();
        boolean correction = requirePayMayChange(employee, dto);
        requireConfirmationByReview(employee, dto);
        BankDetailsNotice.Bank bankBefore = BankDetailsNotice.Bank.of(employee);
        String statusBefore = employee.getStatus();

        if (dto.getName() != null)              employee.setName(dto.getName());
        if (dto.getFirstName() != null)         employee.setFirstName(dto.getFirstName());
        if (dto.getLastName() != null)          employee.setLastName(blankToNull(dto.getLastName()));
        if (dto.getEmail() != null)             employee.setEmail(dto.getEmail());
        if (dto.getRole() != null)              employee.setRole(dto.getRole());
        if (dto.getDepartment() != null)        employee.setDepartment(dto.getDepartment());
        if (dto.getJoinDate() != null)          employee.setJoinDate(dto.getJoinDate());
        if (dto.getStatus() != null)            employee.setStatus(dto.getStatus());
        if (dto.getPersonalEmail() != null)     employee.setPersonalEmail(com.ofps.common.PersonalEmail.clean(dto.getPersonalEmail(), employee.getEmail()));
        applyLeaving(employee, statusBefore, dto.getLastWorkingDay());
        if (dto.getSalary() != null)            employee.setSalary(toEntityMoney(dto.getSalary()));
        if (dto.getPhone() != null)             employee.setPhone(dto.getPhone());
        if (dto.getGender() != null)            employee.setGender(dto.getGender());
        if (dto.getDateOfBirth() != null)       employee.setDateOfBirth(dto.getDateOfBirth());
        if (dto.getAadhaarNumber() != null)     employee.setAadhaarNumber(dto.getAadhaarNumber());
        if (dto.getPanNumber() != null)         employee.setPanNumber(dto.getPanNumber());
        if (dto.getEmergencyContact() != null || dto.getEmergencyContactPhone() != null) {
            employee.setEmergencyContact(resolveEmergencyContact(
                dto.getEmergencyContact() != null ? dto.getEmergencyContact() : employee.getEmergencyContact(),
                dto.getEmergencyContactPhone() != null ? dto.getEmergencyContactPhone() : employee.getEmergencyContactPhone(),
                dto.getIfscCode() != null ? dto.getIfscCode() : employee.getIfscCode()));
        }
        if (dto.getPfNumber() != null)          employee.setPfNumber(dto.getPfNumber());
        if (dto.getUan() != null)               employee.setUan(dto.getUan());
        if (dto.getBloodGroup() != null)        employee.setBloodGroup(dto.getBloodGroup());
        if (dto.getDesignation() != null)       employee.setDesignation(dto.getDesignation());
        if (dto.getAddress() != null)           employee.setAddress(dto.getAddress());
        if (dto.getBankAccountNumber() != null) employee.setBankAccountNumber(dto.getBankAccountNumber());
        if (dto.getIfscCode() != null)          employee.setIfscCode(dto.getIfscCode());
        if (dto.getBankName() != null)          employee.setBankName(dto.getBankName());
        if (dto.getReportingManager() != null) {
            String rm = dto.getReportingManager().trim();
            employee.setReportingManager(rm.isBlank() ? com.ofps.config.DataSeeder.DEFAULT_REPORTING_MANAGER : rm);
        }
        if (dto.getEmploymentType() != null)    employee.setEmploymentType(dto.getEmploymentType());
        if (dto.getWorkLocation() != null)      employee.setWorkLocation(dto.getWorkLocation());

        // Payroll compliance fields (V10)
        if (dto.getMaritalStatus() != null)          employee.setMaritalStatus(dto.getMaritalStatus());
        if (dto.getNationality() != null)            employee.setNationality(dto.getNationality());
        if (dto.getProbationEndDate() != null)       employee.setProbationEndDate(dto.getProbationEndDate());
        if (dto.getWorkState() != null)              employee.setWorkState(dto.getWorkState());
        if (dto.getAnnualCtc() != null)              employee.setAnnualCtc(toEntityMoney(dto.getAnnualCtc()));
        // taxRegime: applied after the save, through TaxRegimeService (see requestedRegime above)
        if (dto.getVariablePayPct() != null)         employee.setVariablePayPct(dto.getVariablePayPct());
        if (dto.getEsiNumber() != null)              employee.setEsiNumber(dto.getEsiNumber());
        if (dto.getAccountType() != null)            employee.setAccountType(dto.getAccountType());
        if (dto.getEmergencyContactName() != null)   employee.setEmergencyContactName(dto.getEmergencyContactName());
        if (dto.getEmergencyContactPhone() != null)  employee.setEmergencyContactPhone(dto.getEmergencyContactPhone());
        if (dto.getRelationship() != null)           employee.setRelationship(dto.getRelationship());

        // an intern's internship length (and so its end, which follows the join date); only for someone who is an intern
        applyInternship(employee, dto.getInternshipMonths(), false);
        applyProbationLength(employee, dto.getProbationMonths());
        applyFullTimeTerms(employee, dto.getFullTimeDesignation(), toEntityMoney(dto.getFullTimeMonthlyGross()));
        applyCtcRule(employee, oldSalary, oldAnnualCtc);
        Employee saved = saveEmployee(employee);
        resyncLoginRole(saved);

        if (correction) {
            payCorrections.corrected(saved, oldSalary, oldAnnualCtc, actor, dto.getSalaryChangeReason().trim());
        } else {
            salaryRevisionService.record(saved.getEmployeeId(), oldSalary, saved.getSalary(),
                    oldAnnualCtc, saved.getAnnualCtc(), actor, reason);
        }
        if (bankDetailsNotice != null) bankDetailsNotice.changed(bankBefore, saved, actor);
        // Let go on this screen: they are e-mailed once this is saved. Someone who had already left is not told again.
        if (events != null && !com.ofps.common.EmployeeStatuses.isExited(statusBefore)
                && "Terminated".equalsIgnoreCase(saved.getStatus())) {
            events.publishEvent(new EmploymentEndedEvent(saved.getEmail(), saved.getPersonalEmail(), saved.getName(),
                    saved.getLastWorkingDay(), dto.getTerminationAssetHandover(), dto.getTerminationFnfTimeline()));
        }

        if (requestedRegime != null
                && taxRegimeService.switchRegime(saved.getEmployeeId(), requestedRegime, actor,
                        com.ofps.model.TaxRegimeHistory.SOURCE_HR_OVERRIDE, "Changed in Edit Employee", null, null,
                        java.time.LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS)) != null) {
            // the switch updated the stored row; return the employee as it is now
            saved = employeeRepository.findById(id).orElse(saved);
        }

        return convertToDTO(saved);
    }

    /**
     * An intern's internship: how many months it runs and the day it ends (the join date plus the months). A new intern gets 3 months
     * unless another length is chosen; an existing intern whose length was never recorded stays "not recorded" until someone chooses
     * one, rather than being given a figure nobody picked. Someone who is not an intern keeps whatever internship they had: it is
     * history. An intern's probation runs alongside it from the date of joining and is set like anyone else's.
     *
     * @throws org.springframework.web.server.ResponseStatusException 400 for a length the screens do not offer
     */
    private void applyInternship(Employee employee, Integer requestedMonths, boolean creating) {
        String title = employee.getDesignation() != null ? employee.getDesignation() : employee.getRole();
        if (!com.ofps.common.EmployeeStatuses.isIntern(employee.getEmploymentType(), title)) return;
        Integer months = com.ofps.common.EmploymentPeriods.checkInternship(requestedMonths);
        if (months == null) months = employee.getInternshipMonths();
        if (months == null && creating) months = com.ofps.common.EmploymentPeriods.DEFAULT_INTERNSHIP_MONTHS;
        employee.setInternshipMonths(months);
        employee.setInternshipEndDate(months == null ? null : com.ofps.common.EmploymentPeriods.endOf(employee.getJoinDate(), months));
    }

    /**
     * The role and Monthly Gross an intern moves to by themselves when the internship ends ({@link InternCompletionService}).
     * Ignored for anyone who is not an intern; a figure not sent keeps what is on record.
     *
     * @throws org.springframework.web.server.ResponseStatusException 400 for half a pair, an intern title, paise or a pay cut
     */
    private void applyFullTimeTerms(Employee employee, String role, java.math.BigDecimal gross) {
        String title = !isBlank(employee.getDesignation()) ? employee.getDesignation() : employee.getRole();
        if (!com.ofps.common.EmployeeStatuses.isIntern(employee.getEmploymentType(), title)) return;
        boolean hasRole = !isBlank(role);
        boolean hasGross = gross != null && gross.signum() != 0;
        if (!hasRole && !hasGross) return;
        String newRole = hasRole ? role.trim() : employee.getFullTimeDesignation();
        java.math.BigDecimal newGross = hasGross ? gross : employee.getFullTimeMonthlyGross();
        String problem = null;
        if (isBlank(newRole) || newGross == null) {
            problem = "Enter both the role and the Monthly Gross after the internship.";
        } else if (newRole.length() > 150) {
            problem = "The role after the internship is too long: 150 characters at most.";
        } else if (com.ofps.common.EmployeeStatuses.isIntern(null, newRole)) {
            problem = "\"" + newRole + "\" is an intern title. Enter the role they move to after the internship.";
        } else if (newGross.signum() < 0 || newGross.stripTrailingZeros().scale() > 0) {
            problem = "The Monthly Gross after the internship must be a whole-rupee amount.";
        } else if (employee.getSalary() != null && newGross.compareTo(employee.getSalary()) < 0) {
            problem = "The Monthly Gross after the internship cannot be lower than the intern's Monthly Gross.";
        }
        if (problem != null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, problem);
        }
        employee.setFullTimeDesignation(newRole);
        employee.setFullTimeMonthlyGross(com.ofps.common.Money.of(newGross));
    }

    /**
     * Keeps the person's sign-in role in step with the job they now have. The role is worked out from department and designation
     * ({@link SystemRoleResolver}) and used to be corrected only the next time they signed in, so for a while after an edit the
     * login still had the old role: a "Sales Manager" renamed "Sales Executive" stayed in the Reporting Manager dropdown, and
     * could still approve payroll, until they happened to sign in. An Admin and the seeded system accounts are never changed.
     */
    private void resyncLoginRole(Employee saved) {
        if (isBlank(saved.getEmail()) || userRepository == null || systemRoleResolver == null) return;
        userRepository.findByEmailIgnoreCase(saved.getEmail()).ifPresent(account -> {
            if (account.getRole() == com.ofps.model.Role.ADMIN || SystemRoleResolver.isSystemAccount(account)) return;
            com.ofps.model.Role role = com.ofps.model.Role.valueOf(systemRoleResolver.resolve(saved));
            if (account.getRole() != role) {
                account.setRole(role);
                userRepository.save(account);
            }
        });
    }

    /**
     * What a non-Admin may change directly on their own record: the personal details on the My
     * Profile page, and nothing else. It is a whitelist by construction: only the fields named
     * below are read from the request and the rest is ignored, so a field added to
     * {@link EmployeeDTO} later stays out of reach until someone puts it here on purpose.
     *
     * <p>Left out deliberately, because each one decides pay, standing, authority or where the
     * salary is paid: CTC and gross, variable pay, department, designation, role, status,
     * reporting manager, employment type, work location and state, join and probation dates, tax
     * regime, e-mail, and every statutory or bank identifier. The sign-in role is re-derived from
     * department and designation at login ({@code SystemRoleResolver}), so those two would
     * otherwise let a person change their own access. Bank details have a route of their own: a
     * profile-update request that an Admin approves.
     *
     * <p>Unlike {@link #updateEmployee} this never records a salary revision and never switches the
     * tax regime. Caller (the controller) has already checked the record is the caller's own.
     */
    public EmployeeDTO updateOwnProfile(Long id, EmployeeDTO dto) {
        Employee employee = employeeRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Employee not found"));

        dto.setFirstName(trim(dto.getFirstName()));
        dto.setLastName(trim(dto.getLastName()));
        composeName(dto, employee);
        String name = trim(dto.getName());
        String phone = trim(dto.getPhone());
        String address = trim(dto.getAddress());
        String emergencyContactName = trim(dto.getEmergencyContactName());
        String emergencyContactPhone = trim(dto.getEmergencyContactPhone());

        // The same format rules the Edit Employee form and the approval queue use, for just these fields.
        validateNameFormat(name);
        validatePhoneFormat(phone);
        validateAddressFormat(address);
        validateEmergencyContactNameFormat(emergencyContactName);
        validateEmergencyContactPhoneFormat(emergencyContactPhone);
        validateBloodGroupFormat(dto.getBloodGroup());
        validateDateOfBirth(dto.getDateOfBirth());
        if (dto.getDateOfBirth() != null && employee.getJoinDate() != null
                && !employee.getJoinDate().isAfter(dto.getDateOfBirth())) {
            badRequest("Join Date must be after Date of Birth.");
        }

        // null means "leave as is", as in updateEmployee.
        if (name != null)                      employee.setName(name);
        if (dto.getFirstName() != null)        employee.setFirstName(dto.getFirstName());
        if (dto.getLastName() != null)         employee.setLastName(blankToNull(dto.getLastName()));
        if (dto.getGender() != null)           employee.setGender(dto.getGender());
        if (dto.getDateOfBirth() != null)      employee.setDateOfBirth(dto.getDateOfBirth());
        if (phone != null)                     employee.setPhone(phone);
        if (dto.getMaritalStatus() != null)    employee.setMaritalStatus(dto.getMaritalStatus());
        if (dto.getBloodGroup() != null)       employee.setBloodGroup(dto.getBloodGroup());
        if (address != null)                   employee.setAddress(address);
        if (emergencyContactName != null)      employee.setEmergencyContactName(emergencyContactName);
        if (emergencyContactPhone != null)     employee.setEmergencyContactPhone(emergencyContactPhone);
        if (dto.getRelationship() != null)     employee.setRelationship(dto.getRelationship());
        if (dto.getEmergencyContact() != null || emergencyContactPhone != null) {
            // The legacy single-field emergency contact that older readers still use; derived the
            // same way updateEmployee derives it, against the STORED IFSC (the request's is ignored).
            employee.setEmergencyContact(resolveEmergencyContact(
                    dto.getEmergencyContact() != null ? dto.getEmergencyContact() : employee.getEmergencyContact(),
                    emergencyContactPhone != null ? emergencyContactPhone : employee.getEmergencyContactPhone(),
                    employee.getIfscCode()));
        }

        return convertToDTO(saveEmployee(employee));
    }

    /**
     * Soft-delete leaves {@code status} untouched (previously overwrote it to "Deleted",
     * destroying whatever real status — Active, Terminated, On Leave, etc. — the employee
     * had; restoreEmployee then had no way to bring back anything but a hardcoded "Active").
     * {@code isDeleted} is already the sole authority for "in the Draft Box" everywhere this
     * is read (repository queries, RBAC-adjacent visibility checks), so status is free to
     * keep meaning what it always meant.
     *
     * <p>Also stamps {@code lastWorkingDay} (2026-09-04) — a field the model already had
     * ("Last day physically worked — set on resignation/termination for mid-cycle
     * pro-rata") but that nothing ever actually set, so it always read null. That silence
     * mattered: {@code ActiveRoster.employedDuringCycle} (the roster resolver every
     * attendance template/sync/upload/headcount call goes through) uses it to decide
     * whether someone should still appear in an older pay cycle's re-run, and a soft
     * delete with no {@code lastWorkingDay} used to leave the roster with nothing but
     * {@code deletedAt} — the moment someone clicked Delete, not the day they actually
     * stopped working — to reason about. Defaults to today only if a caller hasn't
     * already set an earlier, more accurate date on the employee first.
     */
    public void softDeleteEmployee(Long id, String adminUsername) {
        softDeleteEmployee(id, adminUsername, false);
    }

    /**
     * As above. Someone who has left, or is leaving, is not moved to the Draft Box while the pay run holding their last working
     * day has not been paid to them (2026-12-15): a person in the Draft Box is on no pay run, so they would never be paid for the
     * days they worked and, with no sign-in either, never see a payslip. {@code confirmUnpaid} is the Admin's "move them anyway"
     * for someone who is not to be paid (a run closed without them long ago, someone who absconded).
     *
     * <p>A leaver's last working day is HR's real date, so a removal neither stamps it with the day of the click nor, on
     * restore, clears it: pay is owed up to it. For anyone else the removal still stamps it and a restore still clears it.
     */
    public void softDeleteEmployee(Long id, String adminUsername, boolean confirmUnpaid) {
        Employee employee = employeeRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Employee not found"));
        if (!confirmUnpaid) {
            String owed = finalPayStillOwed(employee);
            if (owed != null) {
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT, owed);
            }
        }
        employee.setIsDeleted(true);
        employee.setDeletedAt(java.time.LocalDateTime.now());
        employee.setDeletedBy(adminUsername);
        if (employee.getLastWorkingDay() == null && !hasLeftOrIsLeaving(employee)) {
            employee.setLastWorkingDay(java.time.LocalDate.now());
        }
        employeeRepository.save(employee);
    }

    public EmployeeDTO restoreEmployee(Long id) {
        Employee employee = employeeRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Employee not found"));
        employee.setIsDeleted(false);
        employee.setDeletedAt(null);
        employee.setDeletedBy(null);
        if (!hasLeftOrIsLeaving(employee)) {
            employee.setLastWorkingDay(null);
        }
        return convertToDTO(employeeRepository.save(employee));
    }

    /** Terminated, Absconded, Deceased or Notice Period: someone whose last working day is a real date, not a removal stamp. */
    private static boolean hasLeftOrIsLeaving(Employee employee) {
        String status = employee.getStatus() == null ? "" : employee.getStatus().trim();
        return com.ofps.common.EmployeeStatuses.isExited(status) || "Notice Period".equalsIgnoreCase(status);
    }

    /**
     * Why this person cannot go to the Draft Box yet, or {@code null} when they can: they have left (or are leaving) on a
     * recorded last working day and no PAID pay run whose cycle holds that day has a pay record for them.
     */
    private String finalPayStillOwed(Employee employee) {
        java.time.LocalDate lastDay = employee.getLastWorkingDay();
        if (lastDay == null || !hasLeftOrIsLeaving(employee) || Boolean.TRUE.equals(employee.getIsDeleted())) return null;
        boolean paid = payrollRunRepository.findByStatus(com.ofps.model.PayrollRunStatus.PAID).stream()
                .filter(run -> run.getCycleStart() != null && run.getCycleEnd() != null
                        && !lastDay.isBefore(run.getCycleStart()) && !lastDay.isAfter(run.getCycleEnd()))
                .anyMatch(run -> payrollRecordRepository.findByRunIdAndEmployeeId(run.getId(), employee.getEmployeeId()).isPresent());
        if (paid) return null;
        String month = PayPeriodCalculator.payMonthLabel(PayPeriodCalculator.cycleStartContaining(lastDay));
        return employee.getName() + "'s last working day is " + lastDay + ", and no pay has been made to them for the " + month
                + " pay run, which holds that day. Someone in the Draft Box is on no pay run, so they would not be paid for the days "
                + "they worked. Keep them as Terminated until that run is paid, then move them.";
    }

    /**
     * Permanently delete an employee AND the personal/operational data that hangs off
     * them. Every child table keys off a plain {@code employee_id}/email string with no
     * foreign key (see the migrations — nothing references {@code employees(id)}), so a
     * bare {@code deleteById} left orphans behind indefinitely. Worst of these was the
     * {@code users} row: the person's login kept working after they had supposedly been
     * "permanently deleted".
     *
     * <p><b>Deliberately retained:</b> payslips and payroll_records. Those are issued
     * statutory financial records (PF / PT / TDS reporting is built on them and Indian
     * payroll requires multi-year retention), so destroying them to tidy up a directory
     * entry would be the wrong trade. They stay keyed by employeeId and remain available
     * to Reports; only the person's identity, access and working data are removed here.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ofps.repository.ProbationReviewRepository probationReviewRepository;

    @org.springframework.transaction.annotation.Transactional
    public void permanentDeleteEmployee(Long id) {
        Employee employee = employeeRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("Employee not found"));

        String employeeId = employee.getEmployeeId();
        String email = employee.getEmail();

        if (employeeId != null && !employeeId.isBlank()) {
            // Working data — no statutory value once the person is gone.
            attendanceRecordRepository.deleteAll(attendanceRecordRepository.findByEmployeeId(employeeId));
            payrollAttendanceRecordRepository.deleteByEmployeeId(employeeId);
            payrollAttendanceDayRepository.deleteByEmployeeId(employeeId);
            taxDeclarationRepository.deleteByEmployeeId(employeeId);
            payslipDownloadLogRepository.deleteAll(
                    payslipDownloadLogRepository.findByEmployeeIdOrderByDownloadedAtDesc(employeeId));
        }

        if (email != null && !email.isBlank()) {
            // Notifications are addressed by email, not employeeId.
            notificationRepository.deleteAll(
                    notificationRepository.findByRecipientIdOrderByCreatedAtDesc(email));
            // The login account. Without this the "deleted" employee can still sign in.
            userRepository.findByEmailIgnoreCase(email).ifPresent(account -> {
                userRepository.delete(account);
                // A login created later under the same username must not be reachable with this one's tokens.
                tokenRevocationService.revokeAllForUser(account.getUsername());
            });
        }

        if (probationReviewRepository != null) probationReviewRepository.deleteByEmployeeRef(id);   // ratings are personal data
        employeeRepository.deleteById(id);
    }

    public EmployeeDTO getEmployeeByProfileId(String employeeId) {
        Employee employee = employeeRepository.findByEmployeeId(employeeId)
                .orElseThrow(() -> new com.ofps.exception.ResourceNotFoundException("Employee not found with ID: " + employeeId));
        if (Boolean.TRUE.equals(employee.getIsDeleted())) {
            throw new com.ofps.exception.ResourceNotFoundException("Employee not found or has been deleted with ID: " + employeeId);
        }
        return convertToDTO(employee);
    }

    public EmployeeDTO getEmployeeById(Long id) {
        Employee employee = employeeRepository.findById(id)
                .orElseThrow(() -> new com.ofps.exception.ResourceNotFoundException("Employee not found with PK: " + id));
        if (Boolean.TRUE.equals(employee.getIsDeleted())) {
            throw new com.ofps.exception.ResourceNotFoundException("Employee not found or has been deleted with PK: " + id);
        }
        return convertToDTO(employee);
    }

    private EmployeeDTO convertToDTO(Employee employee) {
        EmployeeDTO dto = new EmployeeDTO();
        dto.setId(employee.getId());
        dto.setEmployeeId(employee.getEmployeeId());
        dto.setName(employee.getName());
        dto.setFirstName(employee.getFirstName() != null ? employee.getFirstName() : employee.getName());
        dto.setLastName(employee.getLastName() != null ? employee.getLastName() : "");
        dto.setEmail(employee.getEmail());
        dto.setRole(employee.getRole());
        dto.setDepartment(employee.getDepartment());
        dto.setJoinDate(employee.getJoinDate());
        dto.setStatus(Boolean.TRUE.equals(employee.getIsDeleted()) ? "DELETED" : employee.getStatus());
        dto.setSalary(toDtoMoney(employee.getSalary()));
        dto.setPhone(employee.getPhone());
        dto.setGender(employee.getGender());
        dto.setDateOfBirth(employee.getDateOfBirth());
        dto.setAadhaarNumber(employee.getAadhaarNumber());
        dto.setPanNumber(employee.getPanNumber());
        dto.setEmergencyContact(resolveEmergencyContact(employee.getEmergencyContact(), employee.getEmergencyContactPhone(), employee.getIfscCode()));
        dto.setPfNumber(employee.getPfNumber());
        dto.setUan(employee.getUan());
        dto.setBloodGroup(employee.getBloodGroup());
        dto.setDesignation(employee.getDesignation());
        dto.setAddress(employee.getAddress());
        dto.setBankAccountNumber(employee.getBankAccountNumber());
        dto.setIfscCode(employee.getIfscCode());
        dto.setBankName(employee.getBankName());
        dto.setReportingManager(employee.getReportingManager());
        dto.setWorkLocation(employee.getWorkLocation());
        dto.setEmploymentType(employee.getEmploymentType());

        // Payroll compliance fields (V10)
        dto.setMaritalStatus(employee.getMaritalStatus());
        dto.setNationality(employee.getNationality());
        dto.setProbationEndDate(employee.getProbationEndDate());
        dto.setPersonalEmail(employee.getPersonalEmail());
        dto.setLastWorkingDay(employee.getLastWorkingDay());
        dto.setInternshipMonths(employee.getInternshipMonths());
        dto.setInternshipEndDate(employee.getInternshipEndDate());
        dto.setProbationMonths(employee.getProbationMonths());
        dto.setFullTimeDesignation(employee.getFullTimeDesignation());
        dto.setFullTimeMonthlyGross(toDtoMoney(employee.getFullTimeMonthlyGross()));
        dto.setWorkState(employee.getWorkState());
        dto.setAnnualCtc(toDtoMoney(employee.getAnnualCtc()));
        dto.setTaxRegime(employee.getTaxRegime());
        dto.setVariablePayPct(employee.getVariablePayPct());
        dto.setEsiNumber(employee.getEsiNumber());
        dto.setAccountType(employee.getAccountType());
        dto.setEmergencyContactName(employee.getEmergencyContactName());
        dto.setEmergencyContactPhone(employee.getEmergencyContactPhone());
        dto.setRelationship(employee.getRelationship());

        dto.setIsDeleted(employee.getIsDeleted());
        dto.setDeletedAt(employee.getDeletedAt());
        dto.setDeletedBy(employee.getDeletedBy());
        return dto;
    }

    @org.springframework.transaction.annotation.Transactional
    public int updateAllReportingManagers(String reportingManager) {
        return employeeRepository.updateAllReportingManagers(reportingManager);
    }

    private String resolveEmergencyContact(String emg, String phone, String ifsc) {
        if (emg != null && (emg.matches(".*[a-zA-Z].*") || emg.equals("-") || (ifsc != null && emg.equalsIgnoreCase(ifsc)))) {
            emg = null;
        }
        if (phone != null) {
            String cleanPhone = phone.replaceAll("[^0-9]", "");
            if (cleanPhone.matches("^[6-9][0-9]{9}$")) {
                phone = cleanPhone;
            } else {
                phone = null;
            }
        }
        if ((emg == null || emg.isBlank()) && phone != null && !phone.isBlank()) {
            return phone.trim();
        }
        if (emg != null) {
            emg = emg.replaceAll("[^0-9]", "");
            if (emg.matches("^[6-9][0-9]{9}$")) return emg;
        }
        return phone != null ? phone : null;
    }
}