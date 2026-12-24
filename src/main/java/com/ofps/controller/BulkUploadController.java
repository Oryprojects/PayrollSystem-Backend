package com.ofps.controller;

import com.ofps.common.BankIfsc;
import com.ofps.common.EmployeeChoices;
import com.ofps.common.EmployeeStatuses;
import com.ofps.common.EmployeeTemplate;
import com.ofps.common.EmployeeTemplate.Column;
import com.ofps.common.EmployeeTemplate.Field;
import com.ofps.common.EmploymentPeriods;
import com.ofps.common.Money;
import com.ofps.common.PersonName;
import com.ofps.common.SalaryStructure;
import com.ofps.model.Employee;
import com.ofps.model.TaxRegimeHistory;
import com.ofps.repository.EmployeeRepository;
import com.ofps.service.EmployeeService;
import com.ofps.service.TaxRegimeService;
import org.apache.poi.ss.usermodel.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static com.ofps.common.EmployeeTemplate.Field.*;

// Found 2026-08-21: this was ADMIN-only with no comment explaining why, while every
// other employee-CRUD action (create, edit, soft-delete, restore, export — see
// EmployeeController) is HR+ADMIN. HrEmployees.jsx has always offered an "Import"
// button wired to this exact endpoint, so HR got a silent 403 every time — the UI made
// a promise the backend never honoured. Widened to match the rest of the surface HR
// already has full, unrestricted access to (creating/editing/deleting employees one at
// a time carries the same authority as doing it in bulk; there was no security boundary
// being enforced here, just an oversight).
@RestController
@RequestMapping("/api/employees")
// ADMIN-only — bulk-creating employees is a write; HR's Employee Management access
// is read-only (see EmployeeController).
@PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
public class BulkUploadController {

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private com.ofps.service.ReportingManagerDirectory reportingManagers;

    @Autowired
    private com.ofps.util.FileValidationUtil fileValidationUtil;

    @Autowired
    private com.ofps.service.AuditLogService auditLogService;

    @Autowired
    private com.ofps.service.SalaryRevisionService salaryRevisionService;

    @Autowired(required = false)
    private com.ofps.service.BankDetailsNotice bankDetailsNotice;

    @Autowired
    private TaxRegimeService taxRegimeService;

    @Autowired
    private EmployeeService employeeService;

    /**
     * Creates or updates one employee per row of the bulk upload template (EmployeeTemplate: the Add Employee form's fields).
     *
     * <p>Rules, the same as the form's where the form has one:
     * <ul>
     *   <li>A new joiner leaves Employee ID blank and it is made from the initials (EmployeeService.nextEmployeeId); that
     *       row needs a First Name, a Last Name and an email. An Employee ID is given to update someone on record (or to
     *       keep a code they already have). A real Reporting Manager is always needed, or the row is not imported. An older
     *       sheet's single "Full Name" column is still read.</li>
     *   <li>A value the form would refuse (a state or department not on its list, a PAN not shaped ABCDE1234F, a CTC below
     *       Monthly Gross x 12, ...) is not saved and is reported; the rest of the row is.</li>
     *   <li>A blank cell, or "-" (what the Employee Export prints for nothing), never erases what is stored, and a column the
     *       sheet does not have is left alone. A new employee gets the form's defaults: Full-Time, New tax regime, Indian,
     *       Savings, a 6-month probation (a 3-month internship for an intern) and Probation or Active from the join date.</li>
     *   <li>No Annual CTC: the form's own figure for the Monthly Gross (SalaryStructure), for a new employee, a changed gross
     *       or an employee without one; the template's formula fills in the same.</li>
     *   <li>A row that still lacks something the form requires is imported, and the message lists what.</li>
     *   <li>A changed Monthly Gross or CTC is logged as a salary revision, and a changed tax regime goes through the regime
     *       history, as in Edit Employee.</li>
     *   <li>A new employee gets a login and the welcome email with a temporary password, as from Add Employee (not someone
     *       whose status says they have left). An existing employee is never emailed; one without a login is listed.</li>
     *   <li>The email is the sign-in: an upload never changes an employee's email (Edit Employee locks it too), and a row
     *       whose email is someone else's is not imported.</li>
     * </ul>
     */
    @PostMapping("/bulk")
    public ResponseEntity<?> bulkUploadEmployees(@RequestParam("file") MultipartFile file,
            java.security.Principal principal) {
        try {
            fileValidationUtil.validateExcel(file);
        } catch (IllegalArgumentException | java.io.IOException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
        try (InputStream is = file.getInputStream();
             Workbook workbook = WorkbookFactory.create(is)) {

            Sheet sheet = workbook.getSheetAt(0);
            DataFormatter formatter = new DataFormatter();
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            String actor = (principal != null) ? principal.getName() : "system";
            List<String> errors = new ArrayList<>();
            int imported = 0;
            int updated = 0;
            Logins logins = new Logins();

            // Columns are located by their HEADER NAME (so a sheet whose columns are in a different order, or
            // has an extra column, still lands every value in the right field). A file with no recognisable
            // header row falls back to the template's own order, data starting at row 6 (index 5).
            // A fixed order read a Join Date sitting in the Status column as the status "01/08/2026", which left the
            // employee with no join date and out of every attendance template and payroll run.
            int headerRow = -1;
            Map<String, Integer> hdr = new HashMap<>();
            for (int r = 0; r <= Math.min(8, sheet.getLastRowNum()) && headerRow < 0; r++) {
                Row hr = sheet.getRow(r);
                if (hr == null) continue;
                Map<String, Integer> found = new HashMap<>();
                for (Cell c : hr) found.putIfAbsent(EmployeeTemplate.key(formatter.formatCellValue(c)), c.getColumnIndex());
                if (found.containsKey("employee id")) { headerRow = r; hdr = found; }
            }
            // older templates and exports have one column for the whole name
            Integer fullNameAt = null;
            for (String k : new String[] {"full name", "name", "employee name"}) {
                fullNameAt = hdr.get(k);
                if (fullNameAt != null) break;
            }
            // A sheet with a header row is read by header only: a column it does not have is not read from another column's
            // position (the Employee Export has no Work Location, and position 14 was its Reporting Manager's e-mail).
            Map<Field, Integer> at = new EnumMap<>(Field.class);
            for (Column col : EmployeeTemplate.COLUMNS) {
                Integer idx = null;
                if (headerRow < 0) {
                    idx = EmployeeTemplate.indexOf(col.field());
                } else {
                    for (String k : col.keys()) { idx = hdr.get(k); if (idx != null) break; }
                }
                if (idx != null) at.put(col.field(), idx);
            }
            int dataStart = headerRow >= 0 ? headerRow + 1 : 5;

            for (int i = dataStart; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) continue;
                Cells cells = new Cells(row, at, formatter, evaluator);

                String employeeId = given(cells.get(EMPLOYEE_ID));
                String first = given(cells.get(FIRST_NAME));
                String last = given(cells.get(LAST_NAME));
                String wholeName = fullNameAt == null ? ""
                        : given(getCellString(row.getCell(fullNameAt), formatter, evaluator).trim());
                String name = first.isEmpty() && last.isEmpty() ? wholeName : PersonName.full(first, last);

                // Skip example row if left in template
                if (name.toLowerCase().startsWith("venkata") && ("EMP001".equalsIgnoreCase(employeeId)
                        || "venkata.ramana@oryfolks.com".equalsIgnoreCase(cells.get(EMAIL)))) continue;
                // The export closes its list with a "TOTAL: n Active Employees" line, which comes back with the file.
                if (employeeId.startsWith("TOTAL:") && name.isEmpty()) continue;
                // Skip completely empty rows (such as pre-formatted template rows)
                if (employeeId.isEmpty() && name.isEmpty()) continue;
                Optional<Employee> byId = employeeId.isEmpty() ? Optional.empty()
                        : employeeRepository.findByEmployeeId(employeeId);
                if (first.isEmpty() && last.isEmpty() && !wholeName.isEmpty() && byId.isEmpty()) {
                    var parts = PersonName.split(wholeName);
                    first = parts.first();
                    last = parts.last();
                }
                if (employeeId.isEmpty() && (first.isEmpty() || last.isEmpty())) {
                    errors.add("Row " + (i + 1) + ": First Name and Last Name are both needed to make a new joiner's "
                            + "Employee ID. Row not imported.");
                    continue;
                }
                if (byId.isEmpty() && name.isEmpty()) {
                    errors.add("Row " + (i + 1) + " (" + employeeId + "): First Name is required. Row not imported.");
                    continue;
                }
                String where = "Row " + (i + 1) + " (" + (employeeId.isEmpty() ? name : employeeId) + "): ";

                String storedEmail = byId.map(Employee::getEmail).filter(s -> !blank(s)).orElse(null);
                String typedEmail = cells.get(EMAIL);
                String email = typedEmail.toLowerCase(Locale.ROOT);
                boolean emailRefused = false;
                if (storedEmail != null && !email.isEmpty() && !email.equalsIgnoreCase(storedEmail)) {
                    // As in Edit Employee, where the field is locked: the email is the sign-in and what links the login
                    // to this record, so changing it here would leave the person signing in to nobody's payslips.
                    errors.add(where + "Email cannot be changed by an upload (it is their sign-in) - kept " + storedEmail + ".");
                    email = "";
                } else if (storedEmail == null && !email.isEmpty() && !EmployeeService.isValidEmail(email)) {
                    errors.add(where + "Email '" + typedEmail + "' is not a valid @oryfolks.com address - not saved, so no login was created.");
                    email = "";
                    emailRefused = true;
                }
                // An email is one person. This row used to update whoever had the email and write the row's Employee ID
                // over theirs, which cut them off from their payslips, attendance and salary history (all kept by that ID).
                Optional<Employee> byEmail = email.isEmpty() || storedEmail != null ? Optional.empty() : employeeRepository.findByEmail(email);
                if (byEmail.isPresent() && !employeeId.equals(byEmail.get().getEmployeeId())) {
                    errors.add(where + "Email " + email + " already belongs to " + byEmail.get().getEmployeeId() + " ("
                            + byEmail.get().getName() + "). Row not imported: use their Employee ID to update them,"
                            + " or give this person their own email.");
                    continue;
                }
                // a row with no Employee ID and no usable email would be added again on every upload of the sheet
                if (employeeId.isEmpty() && email.isEmpty()) {
                    errors.add(where + "a new joiner without an Employee ID needs a valid @oryfolks.com email. Row not imported.");
                    continue;
                }
                // Reporting Manager is mandatory: a row without a real manager is left out and reported, never saved
                // with a blank or made-up one.
                String reportingManager;
                try {
                    reportingManager = reportingManagers.require(cells.get(REPORTING_MANAGER),
                            storedEmail != null ? storedEmail : email, employeeId);
                } catch (org.springframework.web.server.ResponseStatusException e) {
                    errors.add(where + e.getReason() + " Row not imported.");
                    continue;
                }

                Employee employee = byId.orElse(new Employee());
                boolean creating = employee.getId() == null;
                if (creating) imported++; else updated++;
                BigDecimal oldGross = employee.getSalary();
                BigDecimal oldCtc = employee.getAnnualCtc();
                var bankBefore = creating ? null : com.ofps.service.BankDetailsNotice.Bank.of(employee);

                if (employeeId.isEmpty()) employeeId = employeeService.nextEmployeeId(first, last);
                employee.setEmployeeId(employeeId);
                readName(employee, first, last, wholeName);
                if (!email.isEmpty()) employee.setEmail(email);
                employee.setReportingManager(reportingManager);
                readPersonal(cells, employee, creating, where, errors);
                readProfessional(cells, employee, creating, where, errors);
                String regime = readSalary(cells, employee, creating, oldGross, where, errors);
                readBankAndId(cells, employee, creating, where, errors);
                readEmergency(cells, employee, where, errors);

                Employee saved = employeeRepository.save(employee);
                if (creating) {
                    giveLogin(saved, where, errors, logins, emailRefused);
                } else {
                    if (bankDetailsNotice != null) bankDetailsNotice.changed(bankBefore, saved, actor);
                    // as Edit Employee does: a pay change leaves a salary revision, a regime change a regime history row
                    salaryRevisionService.record(saved.getEmployeeId(), oldGross, saved.getSalary(),
                            oldCtc, saved.getAnnualCtc(), actor, "Bulk upload");
                    if (regime != null && taxRegimeService.switchRegime(saved.getEmployeeId(), regime, actor,
                            TaxRegimeHistory.SOURCE_HR_OVERRIDE, "Changed in bulk upload", null, null,
                            LocalDateTime.now().truncatedTo(ChronoUnit.MICROS)) != null) {
                        saved.setTaxRegime(regime);
                    }
                    // Not given one here: they were not expecting an email from this upload. Older uploads made no logins.
                    if (!blank(saved.getEmail()) && !EmployeeStatuses.isExited(saved.getStatus())
                            && !employeeService.hasLogin(saved.getEmail())) {
                        errors.add(where + "has no login yet. Use Resend Credentials on their profile to create one and email it.");
                    }
                }
                List<String> missing = stillMissing(saved);
                // the four address boxes are one stored address, so a new row's gaps are seen in the sheet
                if (creating) {
                    for (Field part : new Field[] {CITY, STATE, PINCODE}) {
                        if (at.containsKey(part) && given(cells.get(part)).isEmpty()) {
                            missing.add(EmployeeTemplate.column(part).label());
                        }
                    }
                }
                if (!missing.isEmpty()) {
                    errors.add(where + "saved, but still missing what Add Employee requires: " + String.join(", ", missing) + ".");
                }
            }
            Map<String, Object> resp = new HashMap<>();
            resp.put("imported", imported);
            resp.put("updated", updated);
            resp.put("total", imported + updated);
            resp.put("loginsCreated", logins.created);
            resp.put("welcomeEmailsSent", logins.mailed);
            resp.put("errors", errors);

            auditLogService.log(actor, "EMPLOYEE_BULK_UPLOAD", "EMPLOYEE",
                    "Bulk upload processed by " + actor + ": " + imported + " created, "
                            + updated + " updated, " + logins.created + " login(s) created, "
                            + logins.mailed + " welcome email(s) sent"
                            + (errors.isEmpty() ? "" : ", " + errors.size() + " row note(s)"));

            return ResponseEntity.ok(resp);
        } catch (Exception e) {
            e.printStackTrace();
            return ResponseEntity.badRequest().body("Error parsing Excel: " + e.getMessage());
        }
    }

    // ── Login ───────────────────────────────────────────────────────────────────────────────────────

    /** How many logins this upload made, and to how many of them the welcome email went. */
    private static final class Logins {
        int created;
        int mailed;
    }

    /**
     * Add Employee's onboarding for a row that created an employee: a login with a temporary password and the welcome email
     * (EmployeeService.createLoginForImported). Only what went wrong, or was not done, is listed; the temporary password is
     * never shown, so a failed email is put right with Resend Credentials, which issues a new one.
     */
    private void giveLogin(Employee saved, String where, List<String> errors, Logins logins, boolean emailRefused) {
        if (emailRefused) return;   // its note already says no login was created
        if (EmployeeStatuses.isExited(saved.getStatus())) {
            errors.add(where + "no login created: their status is " + saved.getStatus() + ".");
            return;
        }
        EmployeeService.ImportedLogin login = employeeService.createLoginForImported(saved);
        switch (login.status()) {
            case CREATED -> {
                logins.created++;
                if (login.mailSent()) logins.mailed++;
                // The mail server's own error (kept in the email log) means nothing to the Admin; what to do next does.
                else errors.add(where + "login " + login.username() + " created, but the welcome email was not sent."
                        + " Use Resend Credentials on their profile to send new login details.");
            }
            case LINKED_EXISTING -> errors.add(where + login.message());
            case NO_EMAIL -> errors.add(where + "no email, so no login was created. Add their email, then use Resend Credentials"
                    + " on their profile.");
            case FAILED -> errors.add(where + login.message() + " Use Resend Credentials on their profile to try again.");
        }
    }

    // ── Name ────────────────────────────────────────────────────────────────────────────────────────

    /** First and last name make the full name; a blank cell keeps what is on record, as for every other column. */
    private static void readName(Employee e, String first, String last, String wholeName) {
        if (first.isEmpty() && last.isEmpty()) {
            // an older sheet's one name column, for someone on record: the parts follow it
            if (!wholeName.isEmpty()) e.setName(wholeName);
            return;
        }
        String f = !first.isEmpty() ? first
                : PersonName.clean(e.getFirstName() != null ? e.getFirstName() : e.getName());
        String l = !last.isEmpty() ? last : PersonName.clean(e.getLastName());
        e.setFirstName(f);
        e.setLastName(l.isEmpty() ? null : l);
        e.setName(PersonName.full(f, l));
    }

    /** A cell's text, with "-" (the export's "nothing") read as blank. */
    private static String given(String cell) {
        return blank(cell) ? "" : cell.trim();
    }

    // ── Personal Info ───────────────────────────────────────────────────────────────────────────────

    private void readPersonal(Cells cells, Employee e, boolean creating, String where, List<String> errors) {
        String rawPhone = cells.get(PHONE);
        if (!blank(rawPhone)) {
            // Phone: limit to 10 digits (strip 91 / 0 prefixes if 12 or 11 digits)
            e.setPhone(tenDigits(rawPhone));
        }
        LocalDate dob = date(cells, DATE_OF_BIRTH, where, errors);
        if (dob != null) {
            if (dob.plusYears(18).isAfter(LocalDate.now())) {
                errors.add(where + "Date of Birth " + cells.get(DATE_OF_BIRTH) + " makes them under 18 - not saved.");
            } else {
                e.setDateOfBirth(dob);
            }
        }
        setIf(choice(cells, GENDER, EmployeeChoices.GENDERS, where, errors), e::setGender);
        setIf(choice(cells, MARITAL_STATUS, EmployeeChoices.MARITAL_STATUSES, where, errors), e::setMaritalStatus);
        String nationality = choice(cells, NATIONALITY, EmployeeChoices.NATIONALITIES, where, errors);
        setIf(nationality != null ? nationality : (creating ? "Indian" : null), e::setNationality);
        setIf(choice(cells, BLOOD_GROUP, EmployeeChoices.BLOOD_GROUPS, where, errors), e::setBloodGroup);

        // The form writes one address from its four boxes: "street, city, state, pincode". An older sheet's single
        // "Address" column is the street box here, so it is saved as it is.
        String street = cells.get(STREET_ADDRESS);
        String city = cells.get(CITY);
        String state = choice(cells, STATE, EmployeeChoices.STATES, where, errors);
        String pin = cells.get(PINCODE).replaceAll("\\s+", "");
        if (!blank(pin) && !pin.matches("^[0-9]{6}$")) {
            errors.add(where + "Pincode '" + cells.get(PINCODE) + "' is not 6 digits - left out of the address.");
            pin = "";
        }
        List<String> parts = new ArrayList<>();
        for (String p : new String[] {street, city, state, pin}) if (!blank(p)) parts.add(p.trim());
        if (!parts.isEmpty()) e.setAddress(String.join(", ", parts));
    }

    // ── Professional ────────────────────────────────────────────────────────────────────────────────

    private void readProfessional(Cells cells, Employee e, boolean creating, String where, List<String> errors) {
        setIf(choice(cells, DEPARTMENT, EmployeeChoices.DEPARTMENTS, where, errors), e::setDepartment);
        String designation = cells.get(DESIGNATION);
        if (!blank(designation)) {
            e.setDesignation(designation);
            e.setRole(designation);
        }
        LocalDate join = date(cells, DATE_OF_JOINING, where, errors);
        if (join != null) e.setJoinDate(join);

        // Status. "Intern" / "Full-Time" in the Status column is an employment type, not a status (older sheets put it
        // there): keep the person Active (so they stay in attendance templates and payroll) and record the type.
        String status = cells.get(STATUS);
        String statusGiven = null;
        String typeFromStatus = null;
        if (!blank(status)) {
            typeFromStatus = EmployeeStatuses.employmentTypeOf(status);
            if (typeFromStatus != null) {
                statusGiven = "Active";
            } else {
                statusGiven = EmployeeChoices.canonical(EmployeeChoices.STATUSES, status);
                if (statusGiven == null) {
                    // Anything else (a stray date, a typo) would silently take the employee out of attendance and
                    // payroll: keep them Active and tell the uploader instead.
                    errors.add(where + "unrecognised status '" + status + "' - set to Active. Allowed: "
                            + String.join(", ", EmployeeChoices.STATUSES));
                    statusGiven = "Active";
                }
            }
        }
        String type = choice(cells, EMPLOYMENT_TYPE, EmployeeChoices.EMPLOYMENT_TYPES, where, errors);
        if (type == null) type = typeFromStatus;
        if (type == null && creating) type = "Full-Time";   // the form's default
        setIf(type, e::setEmploymentType);

        // Someone still on probation is confirmed by the probation review, never by a sheet.
        boolean unconfirmed = !creating && e.isProbationPending();
        boolean confirms = "Active".equals(statusGiven);

        // An intern has an internship (3 months unless chosen) and no probation until made Full-Time; anyone else a
        // probation (6 months unless chosen, "Not applicable" for none), its end counted from the join date. As the form.
        boolean intern = EmployeeStatuses.isIntern(e.getEmploymentType(),
                !blank(e.getDesignation()) ? e.getDesignation() : e.getRole());
        Integer internship = months(cells, INTERNSHIP_DURATION, EmploymentPeriods.INTERNSHIP_MONTHS, where, errors);
        Integer probation = months(cells, PROBATION_PERIOD, EmploymentPeriods.PROBATION_MONTHS, where, errors);
        if (unconfirmed && (confirms || Integer.valueOf(0).equals(probation))) {
            errors.add(where + "is on probation: they are confirmed by the probation review, not by an upload - status kept.");
            if (confirms) statusGiven = null;
            if (Integer.valueOf(0).equals(probation)) probation = null;
        }
        if (intern) {
            Integer m = internship != null ? internship : e.getInternshipMonths();
            if (m == null) m = EmploymentPeriods.DEFAULT_INTERNSHIP_MONTHS;
            if (internship != null || creating || join != null || e.getInternshipEndDate() == null) {
                e.setInternshipMonths(m);
                e.setInternshipEndDate(EmploymentPeriods.endOf(e.getJoinDate(), m));
            }
            if (probation != null) e.setProbationMonths(probation);
        }
        // an intern's probation is no different: it runs alongside the internship, from the date of joining
        if (probation == null && creating) probation = EmploymentPeriods.DEFAULT_PROBATION_MONTHS;
        if (probation != null) {
            e.setProbationEndDate(probation == 0 ? null : EmploymentPeriods.endOf(e.getJoinDate(), probation));
            if (probation == 0 && "Probation".equals(e.getStatus()) && statusGiven == null) e.setStatus("Active");
        }
        if (statusGiven != null) {
            e.setStatus(statusGiven);
        } else if (creating) {
            // the form's rule: on probation while its end is today or later, Active otherwise
            LocalDate end = e.getProbationEndDate();
            e.setStatus(end != null && !end.isBefore(LocalDate.now()) ? "Probation" : "Active");
        }

        setIf(choice(cells, WORK_STATE, EmployeeChoices.STATES, where, errors), e::setWorkState);
        String location = cells.get(WORK_LOCATION);
        if (!blank(location)) {
            if (location.contains("@")) {
                errors.add(where + "Work Location '" + location + "' looks like an e-mail address - not saved.");
            } else {
                e.setWorkLocation(location);
            }
        }
        String pf = cells.get(PF_NUMBER);
        if (!blank(pf)) {
            if (pf.length() > 30 || !pf.matches("^[A-Za-z0-9/\\-]+$")) {
                errors.add(where + "PF Number '" + pf + "' may only have letters, numbers, / and - (30 at most) - not saved.");
            } else {
                e.setPfNumber(pf);
            }
        }
        // UAN: 12 digits (anything after the twelfth is dropped, as before)
        String uan = cells.get(UAN).replaceAll("[^0-9]", "");
        if (uan.length() > 12) uan = uan.substring(0, 12);
        if (!uan.isEmpty()) {
            if (uan.length() != 12) errors.add(where + "UAN '" + cells.get(UAN) + "' is not 12 digits - not saved.");
            else e.setUan(uan);
        }
    }

    // ── Salary ──────────────────────────────────────────────────────────────────────────────────────

    /** @return the tax regime to switch an existing employee to (through the regime history), or null for none */
    private String readSalary(Cells cells, Employee e, boolean creating, BigDecimal oldGross, String where, List<String> errors) {
        String rawGross = cells.get(MONTHLY_GROSS);
        // Once pay is on record, only an approved raise moves it: an upload keeps it and says so.
        boolean locked = !creating && (positive(oldGross) || positive(e.getAnnualCtc()));
        if (locked) {
            if (differs(rawGross, oldGross)) {
                errors.add(where + "Monthly Gross not changed: pay moves only through a raise in Compensation (a typing mistake before the first payslip is corrected on the Edit screen).");
            }
            if (differs(cells.get(ANNUAL_CTC), e.getAnnualCtc())) {
                errors.add(where + "Annual CTC not changed: pay moves only through a raise in Compensation (a typing mistake before the first payslip is corrected on the Edit screen).");
            }
        } else if (!blank(rawGross)) {
            BigDecimal gross = amount(rawGross);
            if (gross == null || gross.signum() <= 0 || gross.stripTrailingZeros().scale() > 2) {
                errors.add(where + "invalid Monthly Gross Salary '" + rawGross + "' - not saved.");
            } else {
                e.setSalary(Money.of(gross));
            }
        }
        boolean grossChanged = e.getSalary() != null && (oldGross == null || e.getSalary().compareTo(oldGross) != 0);
        BigDecimal oldCtc = creating ? null : e.getAnnualCtc();

        String rawCtc = locked ? "" : cells.get(ANNUAL_CTC);
        if (!blank(rawCtc)) {
            BigDecimal ctc = amount(rawCtc);
            if (ctc == null || ctc.signum() <= 0) {
                errors.add(where + "invalid Annual CTC '" + rawCtc + "' - not saved.");
            } else if (ctc.stripTrailingZeros().scale() > 0) {
                errors.add(where + "Annual CTC " + rawCtc + " must be whole rupees - not saved.");
            } else if (e.getSalary() != null && (grossChanged || oldCtc == null || ctc.compareTo(oldCtc) != 0)
                    && !SalaryStructure.agrees(e, e.getSalary(), ctc)) {
                // checked only when the pay changes, as in Edit Employee: figures from before the rule are not refused unchanged
                errors.add(where + SalaryStructure.disagreement(e, e.getSalary(), ctc)
                        + " Correct one of them, or leave Annual CTC blank to have it worked out - not saved.");
            } else {
                e.setAnnualCtc(Money.of(ctc));
                if (e.getSalary() == null) e.setSalary(Money.of(SalaryStructure.monthlyGrossFor(e, ctc)));
            }
        } else if (!locked && e.getSalary() != null && (creating || grossChanged || e.getAnnualCtc() == null)) {
            // what the form fills in as the gross is typed
            e.setAnnualCtc(Money.of(SalaryStructure.annualCtcFor(e, e.getSalary())));
        }

        String regime = null;
        String typed = choice(cells, TAX_REGIME, EmployeeChoices.TAX_REGIMES, where, errors);
        if (typed != null) regime = TaxRegimeService.normalize(typed);
        if (creating) {
            e.setTaxRegime(regime != null ? regime : TaxRegimeService.NEW_REGIME);   // the form's default
            regime = null;
        }

        String rawPct = cells.get(VARIABLE_PAY);
        if (!blank(rawPct)) {
            BigDecimal pct = amount(rawPct);
            if (pct == null || pct.compareTo(BigDecimal.ZERO) < 0 || pct.compareTo(BigDecimal.valueOf(100)) > 0) {
                errors.add(where + "Variable Pay % '" + rawPct + "' must be between 0 and 100 - not saved.");
            } else {
                e.setVariablePayPct(pct.doubleValue());
            }
        }
        return regime;
    }

    // ── Bank & ID ───────────────────────────────────────────────────────────────────────────────────

    private void readBankAndId(Cells cells, Employee e, boolean creating, String where, List<String> errors) {
        // Aadhaar: 12 digits (numeric string, no spaces; anything after the twelfth is dropped, as before)
        String aadhaar = cells.get(AADHAAR).replaceAll("[^0-9]", "");
        if (aadhaar.length() > 12) aadhaar = aadhaar.substring(0, 12);
        if (!aadhaar.isEmpty()) {
            if (aadhaar.length() != 12) errors.add(where + "Aadhaar Number '" + cells.get(AADHAAR) + "' is not 12 digits - not saved.");
            else e.setAadhaarNumber(aadhaar);
        }

        // PAN: exactly 10 characters (format: ABCDE1234F: 5 uppercase letters, 4 digits, 1 uppercase letter)
        String pan = cells.get(PAN).replaceAll("[^A-Za-z0-9]", "").toUpperCase();
        if (pan.length() > 10) pan = pan.substring(0, 10);
        if (!pan.isEmpty()) {
            if (!pan.matches("^[A-Z]{5}[0-9]{4}[A-Z]$")) {
                errors.add(where + "invalid PAN '" + pan + "' - must follow format ABCDE1234F (10 characters) - not saved.");
            } else {
                e.setPanNumber(pan);
            }
        }

        // Bank name, account and IFSC belong together (Bug-012): all three are read before any is saved, and the IFSC is checked
        // against the bank of the row, or the one on record when the row names none.
        String bankName = blank(cells.get(BANK_NAME)) ? null : cells.get(BANK_NAME);

        // Bank Account: 9 to 18 digits (numbers only, no spaces or letters)
        String account = cells.get(ACCOUNT_NUMBER).replaceAll("[^0-9]", "");
        if (account.length() > 18) account = account.substring(0, 18);
        if (!account.isEmpty() && account.length() < 9) {
            errors.add(where + "invalid bank account number '" + account + "' - must be between 9 and 18 digits - not saved.");
            account = "";
        }

        // IFSC Code: first 4 characters letters, 5th character '0', last 6 letters or digits (11 characters)
        String ifsc = cells.get(IFSC).replaceAll("\\s+", "").toUpperCase();
        if (ifsc.length() > 11) ifsc = ifsc.substring(0, 11);
        String bank = bankName != null ? bankName : e.getBankName();
        String refusedIfsc = null;
        if (!blank(ifsc) && !ifsc.matches("^[A-Z]{4}0[A-Z0-9]{6}$")) {
            refusedIfsc = "IFSC Code '" + ifsc + "' must look like " + BankIfsc.example(bank);
        } else if (changes(ifsc, e.getIfscCode()) || changes(bankName, e.getBankName())) {
            refusedIfsc = BankIfsc.problem(bank, blank(ifsc) ? e.getIfscCode() : ifsc);
        }

        // with an IFSC on record, a refused one leaves the bank and account as they were: they must not sit beside it
        boolean holdBack = refusedIfsc != null && !blank(e.getIfscCode());
        if (refusedIfsc != null) {
            boolean alsoChanged = changes(bankName, e.getBankName()) || changes(account, e.getBankAccountNumber());
            errors.add(where + refusedIfsc + " - not saved."
                    + (holdBack && alsoChanged ? " The bank name and account number were left as they were." : ""));
        }
        if (!holdBack) {
            if (bankName != null) e.setBankName(bankName);
            if (!account.isEmpty()) e.setBankAccountNumber(account);
        }
        if (refusedIfsc == null && !blank(ifsc)) e.setIfscCode(ifsc);

        String accountType = choice(cells, ACCOUNT_TYPE, EmployeeChoices.ACCOUNT_TYPES, where, errors);
        setIf(accountType != null ? accountType : (creating ? "Savings" : null), e::setAccountType);

        String esi = cells.get(ESI_NUMBER).replaceAll("[^0-9]", "");
        if (!esi.isEmpty()) {
            if (esi.length() != 10) errors.add(where + "ESI Number '" + cells.get(ESI_NUMBER) + "' is not 10 digits - not saved.");
            else e.setEsiNumber(esi);
        }
    }

    /** Whether the row gives a value that differs from the one on record. A blank cell changes nothing. */
    private static boolean changes(String given, String onRecord) {
        return given != null && !given.isBlank() && !given.equalsIgnoreCase(onRecord);
    }

    // ── Emergency ───────────────────────────────────────────────────────────────────────────────────

    private void readEmergency(Cells cells, Employee e, String where, List<String> errors) {
        String contactName = cells.get(CONTACT_NAME);
        String rawPhone = cells.get(CONTACT_PHONE);
        if ("-".equals(contactName)) contactName = "";
        if ("-".equals(rawPhone)) rawPhone = "";

        // If emergency contact name and phone were swapped or either column contains digits vs letters:
        if (contactName.matches("^[0-9+() -]+$") && rawPhone.matches(".*[a-zA-Z].*")) {
            String tmp = contactName;
            contactName = rawPhone;
            rawPhone = tmp;
        }
        // an IFSC code is not a phone number (the old misaligned upload put one here)
        String ifsc = e.getIfscCode() == null ? "" : e.getIfscCode();
        if (rawPhone.equalsIgnoreCase(ifsc) || rawPhone.matches("^[A-Z]{4}0[A-Z0-9]{6}$")) rawPhone = "";
        // The export's single "Emergency Contact" cell is "Name (phone)": take the name from it when there is no name column
        if (contactName.isEmpty() && rawPhone.matches(".*[a-zA-Z].*")) {
            String nameCandidate = rawPhone.replaceAll("[0-9()+-]", "").trim();
            if (!nameCandidate.isEmpty() && !nameCandidate.equalsIgnoreCase(ifsc)) contactName = nameCandidate;
        }
        String digits = tenDigits(rawPhone);

        if (!contactName.isEmpty()) e.setEmergencyContactName(contactName);
        if (!digits.isEmpty()) {
            e.setEmergencyContact(digits);
            e.setEmergencyContactPhone(digits);
        }
        setIf(choice(cells, RELATIONSHIP, EmployeeChoices.RELATIONSHIPS, where, errors), e::setRelationship);
    }

    // ── What the form requires and the record still lacks ──────────────────────────────────────────

    private static List<String> stillMissing(Employee e) {
        List<String> missing = new ArrayList<>();
        Map<Field, Object> values = new LinkedHashMap<>();
        values.put(LAST_NAME, e.getLastName());
        values.put(EMAIL, e.getEmail());
        values.put(PHONE, e.getPhone());
        values.put(DATE_OF_BIRTH, e.getDateOfBirth());
        values.put(GENDER, e.getGender());
        values.put(NATIONALITY, e.getNationality());
        values.put(STREET_ADDRESS, e.getAddress());
        values.put(DEPARTMENT, e.getDepartment());
        values.put(DESIGNATION, e.getDesignation());
        values.put(DATE_OF_JOINING, e.getJoinDate());
        values.put(WORK_STATE, e.getWorkState());
        values.put(WORK_LOCATION, e.getWorkLocation());
        values.put(MONTHLY_GROSS, e.getSalary());
        values.put(ANNUAL_CTC, e.getAnnualCtc());
        values.put(AADHAAR, e.getAadhaarNumber());
        values.put(PAN, e.getPanNumber());
        values.put(BANK_NAME, e.getBankName());
        values.put(ACCOUNT_NUMBER, e.getBankAccountNumber());
        values.put(IFSC, e.getIfscCode());
        values.put(CONTACT_NAME, e.getEmergencyContactName());
        values.put(CONTACT_PHONE, !blank(e.getEmergencyContactPhone()) ? e.getEmergencyContactPhone() : e.getEmergencyContact());
        values.put(RELATIONSHIP, e.getRelationship());
        values.forEach((field, v) -> {
            if (v == null || (v instanceof String s && s.isBlank())) missing.add(EmployeeTemplate.column(field).label());
        });
        return missing;
    }

    // ── Reading cells ───────────────────────────────────────────────────────────────────────────────

    /** One row's cells, by field. A field the sheet has no column for reads as "". */
    private static final class Cells {
        private final Row row;
        private final Map<Field, Integer> at;
        private final DataFormatter formatter;
        private final FormulaEvaluator evaluator;

        Cells(Row row, Map<Field, Integer> at, DataFormatter formatter, FormulaEvaluator evaluator) {
            this.row = row;
            this.at = at;
            this.formatter = formatter;
            this.evaluator = evaluator;
        }

        String get(Field f) {
            Integer idx = at.get(f);
            return idx == null ? "" : getCellString(row.getCell(idx), formatter, evaluator).trim();
        }

        Cell cell(Field f) {
            Integer idx = at.get(f);
            return idx == null ? null : row.getCell(idx);
        }
    }

    private static boolean positive(BigDecimal v) {
        return v != null && v.signum() > 0;
    }

    /** A filled cell whose figure is not the one on record. */
    private static boolean differs(String raw, BigDecimal stored) {
        if (blank(raw)) return false;
        BigDecimal value = amount(raw);
        return value == null || stored == null || value.compareTo(stored) != 0;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank() || "-".equals(v.trim());
    }

    private static void setIf(String value, java.util.function.Consumer<String> setter) {
        if (value != null) setter.accept(value);
    }

    /** The list's own spelling of the cell's value; null for a blank cell, or for a value not on the list (reported). */
    private static String choice(Cells cells, Field f, List<String> choices, String where, List<String> errors) {
        String typed = cells.get(f);
        if (blank(typed)) return null;
        String known = EmployeeChoices.canonical(choices, typed);
        if (known == null) {
            errors.add(where + "unrecognised " + EmployeeTemplate.column(f).label() + " '" + typed
                    + "' - not saved. Pick it from the dropdown in that column.");
        }
        return known;
    }

    private static Integer months(Cells cells, Field f, List<Integer> allowed, String where, List<String> errors) {
        String typed = cells.get(f);
        if (blank(typed)) return null;
        Integer m = EmployeeChoices.months(typed, allowed);
        if (m == null) {
            errors.add(where + "unrecognised " + EmployeeTemplate.column(f).label() + " '" + typed
                    + "' - not saved. Pick it from the dropdown in that column.");
        }
        return m;
    }

    /** A date in the cell; null for a blank cell, or for one that is not a date (reported). */
    private static LocalDate date(Cells cells, Field f, String where, List<String> errors) {
        String typed = cells.get(f);
        if (blank(typed)) return null;
        LocalDate d = extractDate(cells.cell(f), cells.formatter, cells.evaluator);
        if (d == null) {
            errors.add(where + EmployeeTemplate.column(f).label() + " '" + typed + "' is not a date (DD/MM/YYYY) - not saved.");
        }
        return d;
    }

    /** "₹55,000", "55000.50" -> the number; null when there is none. */
    private static BigDecimal amount(String raw) {
        String digits = raw.replaceAll("[^0-9.]", "");
        if (digits.isEmpty() || digits.chars().filter(ch -> ch == '.').count() > 1) return null;
        try {
            return new BigDecimal(digits);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A phone number as its last ten digits: a 91 or 0 prefix is dropped, anything after the tenth digit too. */
    private static String tenDigits(String raw) {
        String phone = raw == null ? "" : raw.replaceAll("[^0-9]", "");
        if (phone.length() == 12 && phone.startsWith("91")) {
            phone = phone.substring(2);
        } else if (phone.length() == 11 && phone.startsWith("0")) {
            phone = phone.substring(1);
        } else if (phone.length() > 10) {
            phone = phone.substring(0, 10);
        }
        return phone;
    }

    private static LocalDate extractDate(Cell cell, DataFormatter formatter, FormulaEvaluator evaluator) {
        if (cell == null) return null;
        if (cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
            try { return cell.getLocalDateTimeCellValue().toLocalDate(); } catch (Exception ignored) {}
        }
        String dateStr = getCellString(cell, formatter, evaluator).trim();
        if (dateStr.isEmpty()) return null;
        try {
            if (dateStr.contains("/")) {
                return LocalDate.parse(dateStr, DateTimeFormatter.ofPattern("dd/MM/yyyy"));
            } else if (dateStr.contains("-")) {
                if (dateStr.split("-")[0].length() == 4) {
                    return LocalDate.parse(dateStr, DateTimeFormatter.ofPattern("yyyy-MM-dd"));
                }
                return LocalDate.parse(dateStr, DateTimeFormatter.ofPattern("dd-MM-yyyy"));
            }
        } catch (Exception e) {}
        return null;
    }

    /**
     * Extracts text from an Excel cell without scientific notation (e.g. 1E+13 -> 10000000000000, 999999999999.0 -> 999999999999).
     * Prevents long numeric identifiers (Aadhaar, UAN, Account Number, Phone) from getting corrupted. A formula (the
     * template's Annual CTC) is worked out from the sheet; one that cannot be is read from the value Excel saved with it.
     */
    private static String getCellString(Cell cell, DataFormatter formatter, FormulaEvaluator evaluator) {
        if (cell == null) return "";
        if (cell.getCellType() == CellType.FORMULA) {
            CellValue v;
            try {
                v = evaluator.evaluate(cell);
            } catch (RuntimeException e) {
                v = null;
            }
            CellType type = v != null ? v.getCellType() : cell.getCachedFormulaResultType();
            if (type == CellType.NUMERIC) {
                return plainNumber(v != null ? v.getNumberValue() : cell.getNumericCellValue());
            }
            if (type == CellType.STRING) return v != null ? v.getStringValue() : cell.getStringCellValue();
            return "";
        }
        if (cell.getCellType() == CellType.NUMERIC) {
            if (DateUtil.isCellDateFormatted(cell)) {
                return formatter.formatCellValue(cell).trim();
            }
            double val = cell.getNumericCellValue();
            if (val == Math.floor(val) && !Double.isInfinite(val)) return plainNumber(val);
        }
        String str = formatter.formatCellValue(cell).trim();
        if (str.matches("^[0-9]+(\\.[0-9]+)?[eE]\\+?[0-9]+$")) {
            try {
                return new BigDecimal(str).toPlainString();
            } catch (Exception ignored) {}
        }
        return str;
    }

    private static String plainNumber(double val) {
        if (val == Math.floor(val) && !Double.isInfinite(val)) {
            return new java.text.DecimalFormat("0", java.text.DecimalFormatSymbols.getInstance(java.util.Locale.US)).format(val);
        }
        return BigDecimal.valueOf(val).toPlainString();
    }
}
