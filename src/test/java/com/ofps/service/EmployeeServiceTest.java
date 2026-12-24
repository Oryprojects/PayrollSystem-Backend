package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.dto.EmployeeDTO;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RC-10: B21 (duplicate email) and B34 (name length) — both validated in
 * EmployeeService.createEmployee/updateEmployee BEFORE any repository write, mirroring
 * the pre-existing validateWholeRupeeCtc pattern (ResponseStatusException, not a raw DB
 * exception). {@code allowedEmailRepository}/{@code userRepository}/{@code
 * passwordEncoder}/{@code emailService} are deliberately left unmocked (null) —
 * provisionUserAccount() and the whitelist block each catch their own exceptions
 * internally and no-op, so these tests exercise only the validation path.
 */
class EmployeeServiceTest {

    private EmployeeService service;
    private EmployeeRepository employeeRepository;
    /** Created here but injected only by {@link #wireProvisioningDeps()} — the tests
     *  above this point rely on provisioning failing harmlessly on null collaborators. */
    private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    private EmailService emailService;

    private SalaryRevisionService salaryRevisionService;

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        passwordEncoder = mock(org.springframework.security.crypto.password.PasswordEncoder.class);
        emailService = mock(EmailService.class);
        salaryRevisionService = mock(SalaryRevisionService.class);
        service = new EmployeeService();
        ReflectionTestUtils.setField(service, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(service, "salaryRevisionService", salaryRevisionService);
        ReflectionTestUtils.setField(service, "reportingManagers", ReportingManagerFixture.directory());
        when(employeeRepository.save(any(Employee.class))).thenAnswer(i -> i.getArgument(0));
    }

    // ── Reporting Manager: mandatory when adding an employee ──────────────────

    @Test
    @DisplayName("an employee cannot be added without a Reporting Manager: it is no longer filled in for them")
    void createEmployee_withoutReportingManager_rejected() {
        EmployeeDTO d = dto("New Person", "fresh@oryfolks.com");
        d.setReportingManager("  ");

        assertThatThrownBy(() -> service.createEmployee(d)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Reporting Manager is required");
        verify(employeeRepository, never()).save(any());
    }

    @Test
    void createEmployee_reportingManagerWhoIsNotAManager_rejected() {
        EmployeeDTO d = dto("New Person", "fresh@oryfolks.com");
        d.setReportingManager("someone@else.com");

        assertThatThrownBy(() -> service.createEmployee(d)).hasMessageContaining("is not a manager");
        verify(employeeRepository, never()).save(any());
    }

    @Test
    void createEmployee_storesTheChosenManagersEmail() {
        EmployeeDTO d = dto("New Person", "fresh@oryfolks.com");
        d.setReportingManager("MANAGER2@oryfolks.com");

        assertThat(service.createEmployee(d).getReportingManager()).isEqualTo("manager2@oryfolks.com");
    }

    // ── Reporting Manager on edit ─────────────────────────────────────────────

    /** Edits only the Reporting Manager of a stored employee whose current value is {@code stored}. */
    private EmployeeDTO changeManager(String stored, String entered) {
        Employee e = existing(2L, "person@oryfolks.com");
        e.setReportingManager(stored);
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(e));
        EmployeeDTO patch = new EmployeeDTO();
        patch.setReportingManager(entered);
        return service.updateEmployee(2L, patch);
    }

    @Test
    void updateEmployee_changingToSomeoneWhoIsNotAManager_rejected() {
        assertThatThrownBy(() -> changeManager("manager@oryfolks.com", "someone@else.com"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("is not a manager");
        verify(employeeRepository, never()).save(any());
    }

    @Test
    void updateEmployee_theManagerCannotBeBlanked() {
        assertThatThrownBy(() -> changeManager("manager@oryfolks.com", "  "))
                .hasMessageContaining("Reporting Manager is required");
        verify(employeeRepository, never()).save(any());
    }

    @Test
    void updateEmployee_storesTheNewManagersEmail() {
        assertThat(changeManager("manager@oryfolks.com", "Demo Manager Two").getReportingManager())
                .isEqualTo("manager2@oryfolks.com");
    }

    @Test
    @DisplayName("an old value that names no manager may be sent back unchanged: other edits are not blocked by it")
    void updateEmployee_anUnchangedOldValueIsLeftAlone() {
        assertThat(changeManager("Lead Person", "Lead Person").getReportingManager()).isEqualTo("Lead Person");
    }

    /**
     * A complete, payable employee. createEmployee() now refuses a record that could
     * not actually be paid — no PAN means no TDS record or Form 16, no account + IFSC
     * means no NEFT line in the bank file — so the fixture has to clear that gate for
     * the tests that are asserting something else. Aadhaar is deliberately absent:
     * it is not required, and {@link #createEmployee_withoutAadhaar_succeeds} pins that.
     */
    private EmployeeDTO dto(String name, String email) {
        EmployeeDTO d = new EmployeeDTO();
        d.setName(name);
        d.setEmail(email);
        d.setPanNumber("ABCDE1234F");
        d.setAadhaarNumber("284719305648");
        d.setBankName("HDFC Bank");
        d.setBankAccountNumber("50100234567801");
        d.setIfscCode("HDFC0001234");
        d.setEmergencyContactName("Sunitha Kumar");
        d.setEmergencyContactPhone("9849099001");
        d.setRelationship("Parent");
        d.setAddress("12 Gandhi Nagar, Nellore, Andhra Pradesh, 524001");
        d.setWorkLocation("Nellore");
        d.setReportingManager("manager@oryfolks.com");
        return d;
    }

    /** Name + email only — the shape the Add wizard used to be able to submit. */
    private EmployeeDTO bareDto(String name, String email) {
        EmployeeDTO d = new EmployeeDTO();
        d.setName(name);
        d.setEmail(email);
        return d;
    }

    // ── 2026-12-02: the login's role follows an edit to the job straight away, not at the next sign-in ───────────

    private com.ofps.model.User login(String username, String email, com.ofps.model.Role role) {
        com.ofps.model.User u = new com.ofps.model.User();
        u.setUsername(username);
        u.setEmail(email);
        u.setRole(role);
        return u;
    }

    /** Edits the designation of a stored employee whose login has {@code account}'s role; returns the user repository to inspect. */
    private com.ofps.repository.UserRepository editDesignation(String department, String from, String to, com.ofps.model.User account) {
        com.ofps.repository.UserRepository users = mock(com.ofps.repository.UserRepository.class);
        ReflectionTestUtils.setField(service, "userRepository", users);
        ReflectionTestUtils.setField(service, "systemRoleResolver", new SystemRoleResolver());
        Employee e = existing(2L, account.getEmail());
        e.setDepartment(department);
        e.setDesignation(from);
        e.setReportingManager("manager@oryfolks.com");
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(e));
        when(users.findByEmailIgnoreCase(account.getEmail())).thenReturn(Optional.of(account));
        EmployeeDTO patch = new EmployeeDTO();
        patch.setDesignation(to);
        service.updateEmployee(2L, patch);
        return users;
    }

    @Test
    @DisplayName("a Sales Manager renamed Sales Executive loses the Manager login at once, so the Reporting Manager list stops offering them")
    void updateEmployee_aDesignationThatIsNoLongerManager_demotesTheLoginAtOnce() {
        com.ofps.model.User account = login("u.neelakant", "u.neelakant@oryfolks.com", com.ofps.model.Role.MANAGER);

        com.ofps.repository.UserRepository users = editDesignation("Sales", "Sales Manager", "Sales Executive", account);

        assertThat(account.getRole()).isEqualTo(com.ofps.model.Role.EMPLOYEE);
        verify(users).save(account);
    }

    @Test
    @DisplayName("and an employee made a manager gets the Manager login at once")
    void updateEmployee_aDesignationThatIsNowManager_promotesTheLoginAtOnce() {
        com.ofps.model.User account = login("a.person", "a.person@oryfolks.com", com.ofps.model.Role.EMPLOYEE);

        editDesignation("Engineering", "Engineer", "Engineering Manager", account);

        assertThat(account.getRole()).isEqualTo(com.ofps.model.Role.MANAGER);
    }

    @Test
    @DisplayName("an Admin login and the seeded system accounts are never changed by an edit to the job")
    void updateEmployee_neverChangesAnAdminOrASystemAccount() {
        com.ofps.model.User admin = login("boss", "boss@oryfolks.com", com.ofps.model.Role.ADMIN);
        com.ofps.repository.UserRepository users = editDesignation("Management", "Director", "Associate", admin);
        assertThat(admin.getRole()).isEqualTo(com.ofps.model.Role.ADMIN);
        verify(users, never()).save(any());

        com.ofps.model.User system = login("manager", "manager@oryfolks.com", com.ofps.model.Role.MANAGER);
        com.ofps.repository.UserRepository users2 = editDesignation("Engineering", "Engineering Manager", "Engineer", system);
        assertThat(system.getRole()).isEqualTo(com.ofps.model.Role.MANAGER);
        verify(users2, never()).save(any());
    }

    @Test
    @DisplayName("nothing is written when the login already has the role the job gives")
    void updateEmployee_aLoginThatAlreadyMatches_isLeftAlone() {
        com.ofps.model.User account = login("a.person", "a.person@oryfolks.com", com.ofps.model.Role.MANAGER);

        com.ofps.repository.UserRepository users = editDesignation("Sales", "Sales Manager", "Senior Sales Manager", account);

        assertThat(account.getRole()).isEqualTo(com.ofps.model.Role.MANAGER);
        verify(users, never()).save(any());
    }

    private Employee existing(Long id, String email) {
        Employee e = new Employee();
        e.setId(id);
        e.setEmployeeId("EMP001");
        e.setEmail(email);
        e.setName("Existing Person");
        return e;
    }

    // ── B21: duplicate email — create ─────────────────────────────────────────

    @Test
    @DisplayName("B21: creating with an email already used by another employee is rejected with a clean CONFLICT, not a raw DB exception")
    void createEmployee_duplicateEmail_rejectedCleanly() {
        when(employeeRepository.findByEmail("taken@oryfolks.com"))
                .thenReturn(Optional.of(existing(1L, "taken@oryfolks.com")));

        assertThatThrownBy(() -> service.createEmployee(dto("New Person", "taken@oryfolks.com")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Email address already exists")
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("B21: creating with a genuinely new email succeeds")
    void createEmployee_newEmail_succeeds() {
        when(employeeRepository.findByEmail("fresh@oryfolks.com")).thenReturn(Optional.empty());

        EmployeeDTO result = service.createEmployee(dto("New Person", "fresh@oryfolks.com"));

        assertThat(result.getEmail()).isEqualTo("fresh@oryfolks.com");
        verify(employeeRepository).save(any(Employee.class));
    }

    // ── Regime on create: the one picked on the form is the one payroll applies ─────────────────────────────────

    @org.junit.jupiter.params.ParameterizedTest(name = "regime \"{0}\" on the form is stored as {1}")
    @org.junit.jupiter.params.provider.CsvSource({"Old,OLD_REGIME", "New,NEW_REGIME", "OLD_REGIME,OLD_REGIME", "NEW_REGIME,NEW_REGIME", "' old ',OLD_REGIME"})
    void createEmployee_storesTheChosenRegimeInTheCanonicalForm(String chosen, String stored) {
        // The add-employee form sends "New" / "Old". Stored as typed, an "Old" was silently taxed as the New Regime
        // because payroll only recognises OLD_REGIME.
        when(employeeRepository.findByEmail("fresh@oryfolks.com")).thenReturn(Optional.empty());
        EmployeeDTO d = dto("New Person", "fresh@oryfolks.com");
        d.setTaxRegime(chosen);

        service.createEmployee(d);

        org.mockito.ArgumentCaptor<Employee> saved = org.mockito.ArgumentCaptor.forClass(Employee.class);
        verify(employeeRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        assertThat(saved.getValue().getTaxRegime()).isEqualTo(stored);
    }

    @Test
    @DisplayName("creating with no regime starts on the New Regime (the statutory default)")
    void createEmployee_noRegime_defaultsToNewRegime() {
        when(employeeRepository.findByEmail("fresh@oryfolks.com")).thenReturn(Optional.empty());
        EmployeeDTO d = dto("New Person", "fresh@oryfolks.com");
        d.setTaxRegime(null);

        service.createEmployee(d);

        org.mockito.ArgumentCaptor<Employee> saved = org.mockito.ArgumentCaptor.forClass(Employee.class);
        verify(employeeRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        assertThat(saved.getValue().getTaxRegime()).isEqualTo("NEW_REGIME");
    }

    @Test
    @DisplayName("creating with a regime that is neither New nor Old is rejected, nothing is saved")
    void createEmployee_unknownRegime_isRejected() {
        when(employeeRepository.findByEmail("fresh@oryfolks.com")).thenReturn(Optional.empty());
        EmployeeDTO d = dto("New Person", "fresh@oryfolks.com");
        d.setTaxRegime("Middle");

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Tax Regime must be New or Old");
        verify(employeeRepository, never()).save(any());
    }

    // ── Default status on create: derived from probationEndDate ─────────────────

    @Test
    @DisplayName("creating with a future probationEndDate and no explicit status defaults to Probation")
    void createEmployee_futureProbationEndDate_defaultsToProbationStatus() {
        when(employeeRepository.findByEmail("fresh@oryfolks.com")).thenReturn(Optional.empty());
        EmployeeDTO d = dto("New Person", "fresh@oryfolks.com");
        d.setProbationEndDate(java.time.LocalDate.now().plusMonths(3));

        EmployeeDTO result = service.createEmployee(d);

        assertThat(result.getStatus()).isEqualTo("Probation");
    }

    @Test
    @DisplayName("creating with no probationEndDate and no explicit status defaults to Active")
    void createEmployee_noProbationEndDate_defaultsToActiveStatus() {
        when(employeeRepository.findByEmail("fresh@oryfolks.com")).thenReturn(Optional.empty());

        EmployeeDTO result = service.createEmployee(dto("New Person", "fresh@oryfolks.com"));

        assertThat(result.getStatus()).isEqualTo("Active");
    }

    @Test
    @DisplayName("creating a recent joiner with no probationEndDate defaults to Probation, end date = join date + 6 months")
    void createEmployee_recentJoinDate_defaultsToProbation() {
        when(employeeRepository.findByEmail("fresh@oryfolks.com")).thenReturn(Optional.empty());
        EmployeeDTO d = dto("New Person", "fresh@oryfolks.com");
        java.time.LocalDate join = java.time.LocalDate.now().minusDays(2);
        d.setJoinDate(join);

        EmployeeDTO result = service.createEmployee(d);

        assertThat(result.getStatus()).isEqualTo("Probation");
        assertThat(result.getProbationEndDate()).isEqualTo(join.plusMonths(6));
    }

    @Test
    @DisplayName("creating someone who joined long ago with no probationEndDate stays Active")
    void createEmployee_oldJoinDate_defaultsToActive() {
        when(employeeRepository.findByEmail("fresh@oryfolks.com")).thenReturn(Optional.empty());
        EmployeeDTO d = dto("New Person", "fresh@oryfolks.com");
        d.setJoinDate(java.time.LocalDate.now().minusYears(2));

        assertThat(service.createEmployee(d).getStatus()).isEqualTo("Active");
    }

    @Test
    @DisplayName("creating with an explicit status is never overridden by the probationEndDate default")
    void createEmployee_explicitStatus_notOverridden() {
        when(employeeRepository.findByEmail("fresh@oryfolks.com")).thenReturn(Optional.empty());
        EmployeeDTO d = dto("New Person", "fresh@oryfolks.com");
        d.setProbationEndDate(java.time.LocalDate.now().plusMonths(3));
        d.setStatus("Terminated");

        EmployeeDTO result = service.createEmployee(d);

        assertThat(result.getStatus()).isEqualTo("Terminated");
    }

    // ── B21: duplicate email — update, self-exclusion ───────────────────────────

    @Test
    @DisplayName("B21: updating an employee to an email used by a DIFFERENT employee is rejected")
    void updateEmployee_emailBelongsToDifferentEmployee_rejected() {
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(existing(2L, "self@oryfolks.com")));
        when(employeeRepository.findByEmail("taken@oryfolks.com"))
                .thenReturn(Optional.of(existing(1L, "taken@oryfolks.com"))); // a DIFFERENT id

        assertThatThrownBy(() -> service.updateEmployee(2L, dto("Self", "taken@oryfolks.com")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Email address already exists")
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("B21: updating an employee with THEIR OWN unchanged email succeeds (self-exclusion)")
    void updateEmployee_ownUnchangedEmail_succeeds() {
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(existing(2L, "self@oryfolks.com")));
        when(employeeRepository.findByEmail("self@oryfolks.com"))
                .thenReturn(Optional.of(existing(2L, "self@oryfolks.com"))); // SAME id as excludeId

        EmployeeDTO result = service.updateEmployee(2L, dto("Self Renamed", "self@oryfolks.com"));

        assertThat(result.getEmail()).isEqualTo("self@oryfolks.com");
        verify(employeeRepository).save(any(Employee.class));
    }

    @Test
    @DisplayName("B21: updating without changing the email (dto.email null) never even queries for a duplicate")
    void updateEmployee_emailNotProvided_skipsDuplicateCheck() {
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(existing(2L, "self@oryfolks.com")));

        EmployeeDTO patch = new EmployeeDTO();
        patch.setDepartment("Engineering"); // no name/email in this partial update

        service.updateEmployee(2L, patch);

        verify(employeeRepository, never()).findByEmail(any());
        verify(employeeRepository).save(any(Employee.class));
    }

    // ── B21: race-condition safety net (DB constraint fires despite the pre-check) ──

    @Test
    @DisplayName("B21: a DataIntegrityViolationException from save() is translated to the same clean CONFLICT, never leaked raw")
    void createEmployee_raceConditionAtSave_translatedToCleanError() {
        when(employeeRepository.findByEmail("fresh@oryfolks.com")).thenReturn(Optional.empty()); // pre-check passes
        when(employeeRepository.save(any(Employee.class)))
                .thenThrow(new DataIntegrityViolationException(
                        "could not execute statement [ERROR: duplicate key value violates unique constraint \"employees_email_key\"]"));

        assertThatThrownBy(() -> service.createEmployee(dto("New Person", "fresh@oryfolks.com")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Email address already exists")
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
        // The raw "duplicate key value violates..." text must never appear in what's thrown.
    }

    // ── B34: name length — create ────────────────────────────────────────────
    // Superseded 2026-08-13: the Name cap moved from 255 (the DB column's real
    // capacity) to 35, per an explicit product decision — see CLAUDE.md §11. "A"
    // repeated is no longer a valid boundary probe on its own merit alone (the new
    // rule also restricts the character set), but plain letters still satisfy both
    // the length AND the charset check, so it remains a clean boundary case.

    @Test
    @DisplayName("B34: name of exactly 35 characters (boundary) is accepted")
    void createEmployee_name35Chars_accepted() {
        String name35 = "A".repeat(17) + " " + "B".repeat(17);
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());

        EmployeeDTO result = service.createEmployee(dto(name35, "someone@oryfolks.com"));

        assertThat(result.getName()).hasSize(35);
        verify(employeeRepository).save(any(Employee.class));
    }

    @Test
    @DisplayName("B34: name of 36 characters (one over the boundary) is rejected")
    void createEmployee_name36Chars_rejected() {
        String name36 = "A".repeat(36);

        assertThatThrownBy(() -> service.createEmployee(dto(name36, "someone@oryfolks.com")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("must not exceed 35 characters")
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("B34: a name containing digits is rejected regardless of length")
    void createEmployee_nameWithDigits_rejected() {
        assertThatThrownBy(() -> service.createEmployee(dto("Siva123", "someone@oryfolks.com")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("only letters, spaces, hyphens, or apostrophes");

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("B34: a hyphenated, apostrophe'd name is accepted")
    void createEmployee_hyphenatedApostrophedName_accepted() {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());

        EmployeeDTO result = service.createEmployee(dto("Mary-Jane D'Souza", "maryjane@oryfolks.com"));

        assertThat(result.getName()).isEqualTo("Mary-Jane D'Souza");
    }

    // ── Email format — QA sweep, 2026-08-13 ──────────────────────────────────
    // `[a-z0-9._%+-]+` alone never rejects a leading dot, a trailing dot, or
    // consecutive dots — a manual QA pass found "..........hd.g@oryfolks.com" was
    // accepted with no error. The frontend had the identical regex and the same hole.

    @Test
    @DisplayName("Email QA sweep: a leading run of dots in the local part is rejected")
    void createEmployee_emailWithLeadingDots_rejected() {
        assertThatThrownBy(() -> service.createEmployee(dto("Leading Dots", "..........hd.g@oryfolks.com")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("valid lowercase @oryfolks.com email address")
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("Email QA sweep: a trailing dot before @ is rejected")
    void createEmployee_emailWithTrailingDot_rejected() {
        assertThatThrownBy(() -> service.createEmployee(dto("Trailing Dot", "trailing.@oryfolks.com")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("valid lowercase @oryfolks.com email address");
    }

    @Test
    @DisplayName("Email QA sweep: consecutive dots in the local part are rejected")
    void createEmployee_emailWithConsecutiveDots_rejected() {
        assertThatThrownBy(() -> service.createEmployee(dto("Double Dot", "double..dot@oryfolks.com")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("valid lowercase @oryfolks.com email address");
    }

    @Test
    @DisplayName("Email QA sweep: a single interior dot is still accepted")
    void createEmployee_emailWithSingleDot_accepted() {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());

        EmployeeDTO result = service.createEmployee(dto("Valid Dot", "valid.name@oryfolks.com"));

        assertThat(result.getEmail()).isEqualTo("valid.name@oryfolks.com");
    }

    // ── Date sanity — QA sweep, 2026-08-13 ───────────────────────────────────
    // A native <input type="date">'s year segment isn't capped at 4 digits in every
    // browser — a fast/odd keystroke sequence can leave a value like year 275760 in
    // the field (coincidentally, JS's own Date max year). That specific direction
    // was already caught by the existing future-date check ("obviously in the
    // future") — the real gap was the OTHER direction, an absurdly old year, which
    // "not in the future" alone never rejects.

    @Test
    @DisplayName("Date sweep: an absurdly old date of birth is rejected")
    void createEmployee_absurdlyOldDob_rejected() {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());
        EmployeeDTO d = dto("Old Dob", "olddob@oryfolks.com");
        d.setDateOfBirth(java.time.LocalDate.of(27, 6, 5));

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("valid date of birth");
    }

    @Test
    @DisplayName("Date sweep: an absurdly large DOB year is still caught by the existing future-date check")
    void createEmployee_absurdlyLargeDobYear_rejectedAsFuture() {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());
        EmployeeDTO d = dto("Future Dob", "futuredob@oryfolks.com");
        d.setDateOfBirth(java.time.LocalDate.of(275760, 6, 5));

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("cannot be a future date");
    }

    @Test
    @DisplayName("Date sweep: an absurdly old join date is rejected")
    void createEmployee_absurdlyOldJoinDate_rejected() {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());
        EmployeeDTO d = dto("Old Join", "oldjoin@oryfolks.com");
        d.setJoinDate(java.time.LocalDate.of(27, 6, 5));

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("valid join date");
    }

    // ── Minimum employment age — QA sweep, 2026-08-14 ────────────────────────
    // Neither the Add wizard nor Edit modal enforced a minimum age: validateDateOfBirth
    // only checked "not absurdly old" and "not in the future", so a DOB from last year
    // passed both client-side and here. Added an explicit floor on both create and
    // update — Period.between(...).getYears() so the boundary is calendar-aware (a DOB
    // exactly 18 years ago today must pass, not just "18 * 365 days ago").

    @Test
    @DisplayName("Age sweep: a date of birth under 18 years ago is rejected on create")
    void createEmployee_under18_rejected() {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());
        EmployeeDTO d = dto("Too Young", "tooyoung@oryfolks.com");
        d.setDateOfBirth(java.time.LocalDate.now().minusYears(17));

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("at least 18 years old");

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("Age sweep: a date of birth under 18 years ago is rejected on update, not just create")
    void updateEmployee_under18_rejected() {
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(existing(2L, "self@oryfolks.com")));
        EmployeeDTO patch = dto("Self", null);
        patch.setDateOfBirth(java.time.LocalDate.now().minusYears(10));

        assertThatThrownBy(() -> service.updateEmployee(2L, patch))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("at least 18 years old");

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("Age sweep: a date of birth exactly 18 years ago today is accepted (calendar-aware boundary)")
    void createEmployee_exactly18_accepted() {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());
        EmployeeDTO d = dto("Just Turned Eighteen", "justeighteen@oryfolks.com");
        d.setDateOfBirth(java.time.LocalDate.now().minusYears(18));

        EmployeeDTO result = service.createEmployee(d);

        assertThat(result.getDateOfBirth()).isEqualTo(java.time.LocalDate.now().minusYears(18));
        verify(employeeRepository).save(any(Employee.class));
    }

    @Test
    @DisplayName("B34: a short, valid name is accepted")
    void createEmployee_shortName_accepted() {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());

        EmployeeDTO result = service.createEmployee(dto("Rahul Sharma", "rahul@oryfolks.com"));

        assertThat(result.getName()).isEqualTo("Rahul Sharma");
    }

    // ── B34: name length — update ────────────────────────────────────────────

    @Test
    @DisplayName("B34: updating a name to 36 characters is rejected")
    void updateEmployee_name36Chars_rejected() {
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(existing(2L, "self@oryfolks.com")));
        String name36 = "B".repeat(36);

        assertThatThrownBy(() -> service.updateEmployee(2L, dto(name36, null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("must not exceed 35 characters");

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("B34: updating without changing the name (dto.name null) skips the length check")
    void updateEmployee_nameNotProvided_skipsLengthCheck() {
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(existing(2L, "self@oryfolks.com")));

        EmployeeDTO patch = new EmployeeDTO();
        patch.setDepartment("Sales");

        service.updateEmployee(2L, patch);

        verify(employeeRepository).save(any(Employee.class));
    }

    // ── Salary Revision History (V53) ────────────────────────────────────────

    private Employee existingWithComp(Long id, Double salary, Double ctc) {
        Employee e = existing(id, "self@oryfolks.com");
        e.setSalary(bd(salary));
        e.setAnnualCtc(bd(ctc));
        return e;
    }

    /** Scale-2 to match EmployeeService's Money.of(...) bridge — plain
     *  BigDecimal.valueOf(45000.0) (scale 1) would fail Mockito's equals()-based
     *  verify() against the scale-2 value the service actually passes. */
    private static BigDecimal bd(Double v) {
        return v == null ? null : Money.of(BigDecimal.valueOf(v));
    }

    @Test
    @DisplayName("updateEmployee(id, dto, actor, reason): the first pay entry records exactly one revision")
    void updateEmployee_salaryChange_recordsOneRevision() {
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(existingWithComp(2L, null, null)));
        EmployeeDTO patch = new EmployeeDTO();
        patch.setSalary(50000.0);

        service.updateEmployee(2L, patch, "hr.jane", "First pay entry");

        // the CTC follows the gross under the CTC rule: (50,000 + 1,800 PF + 1,000) x 12
        verify(salaryRevisionService).record("EMP001", null, bd(50000.0), null, bd(633600.0), "hr.jane", "First pay entry");
    }

    @Test
    @DisplayName("updateEmployee: pay on record cannot be changed here, by gross or by CTC; sending it back unchanged is fine")
    void updateEmployee_payOnRecord_isLocked() {
        Employee stored = existingWithComp(2L, 45000.0, 540000.0);
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(stored));
        EmployeeDTO gross = new EmployeeDTO();
        gross.setSalary(50000.0);
        EmployeeDTO ctc = new EmployeeDTO();
        ctc.setAnnualCtc(600000.0);

        for (EmployeeDTO patch : java.util.List.of(gross, ctc)) {
            assertThatThrownBy(() -> service.updateEmployee(2L, patch, "admin", null))
                    .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Propose a raise");
        }
        verify(employeeRepository, never()).save(any());

        EmployeeDTO same = new EmployeeDTO();
        same.setSalary(45000.0);
        same.setAnnualCtc(540000.0);
        service.updateEmployee(2L, same);
        assertThat(stored.getSalary()).isEqualByComparingTo("45000");
    }

    @Test
    @DisplayName("updateEmployee: someone awaiting their probation review cannot be confirmed by an edit")
    void updateEmployee_probationer_notConfirmedByEdit() {
        Employee stored = existingWithComp(2L, 45000.0, 540000.0);
        stored.setProbationPending(true);
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(stored));
        EmployeeDTO patch = new EmployeeDTO();
        patch.setStatus("Active");

        assertThatThrownBy(() -> service.updateEmployee(2L, patch, "admin", null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Probation Reviews");
        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateEmployee: a field-only change (no salary/CTC delta) still calls record(), which itself no-ops")
    void updateEmployee_unrelatedFieldChange_stillDelegatesToRevisionService() {
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(existingWithComp(2L, 45000.0, 540000.0)));
        EmployeeDTO patch = new EmployeeDTO();
        patch.setDepartment("Engineering");

        service.updateEmployee(2L, patch);

        // EmployeeService always calls through — SalaryRevisionService itself decides whether
        // old==new warrants a row (see SalaryRevisionServiceTest), so unrelated edits don't
        // silently skip the call, they skip the write inside the collaborator.
        verify(salaryRevisionService).record("EMP001", bd(45000.0), bd(45000.0), bd(540000.0), bd(540000.0), "system", null);
    }

    // ── Regime change made through Edit Employee (Admin) is a stamped switch, in the canonical form ──────────
    private TaxRegimeService wireRegimeService() {
        TaxRegimeService regimes = org.mockito.Mockito.mock(TaxRegimeService.class);
        ReflectionTestUtils.setField(service, "taxRegimeService", regimes);
        return regimes;
    }

    @Test
    @DisplayName("updateEmployee: a regime from the edit form is switched through TaxRegimeService, canonical and attributed")
    void updateEmployee_regimeChange_goesThroughTheRegimeServiceAndIsStamped() {
        TaxRegimeService regimes = wireRegimeService();
        Employee emp = existingWithComp(2L, 45000.0, 540000.0);
        emp.setTaxRegime("NEW_REGIME");
        Employee switched = existingWithComp(2L, 45000.0, 540000.0);
        switched.setTaxRegime("OLD_REGIME");
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(emp), Optional.of(switched));
        when(regimes.switchRegime(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new com.ofps.model.TaxRegimeHistory());
        EmployeeDTO patch = new EmployeeDTO();
        patch.setTaxRegime("Old");                       // the form's spelling

        EmployeeDTO result = service.updateEmployee(2L, patch, "admin", null);

        verify(regimes).switchRegime(org.mockito.ArgumentMatchers.eq("EMP001"), org.mockito.ArgumentMatchers.eq("OLD_REGIME"),
                org.mockito.ArgumentMatchers.eq("admin"), org.mockito.ArgumentMatchers.eq("HR_OVERRIDE"),
                org.mockito.ArgumentMatchers.eq("Changed in Edit Employee"), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.isNull(), any(java.time.LocalDateTime.class));
        assertThat(emp.getTaxRegime()).isEqualTo("NEW_REGIME");          // the raw string was not written onto the entity
        assertThat(result.getTaxRegime()).isEqualTo("OLD_REGIME");       // the response shows the regime as it is now
    }

    @Test
    @DisplayName("updateEmployee: an unknown regime is rejected before anything is saved")
    void updateEmployee_unknownRegime_isRejectedBeforeSaving() {
        wireRegimeService();
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(existingWithComp(2L, 45000.0, 540000.0)));
        EmployeeDTO patch = new EmployeeDTO();
        patch.setDepartment("Engineering");
        patch.setTaxRegime("Middle");

        assertThatThrownBy(() -> service.updateEmployee(2L, patch, "admin", null))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode().value()).isEqualTo(400);        // a clean 400, not a 500
                    assertThat(e.getReason()).isEqualTo("Tax Regime must be New or Old.");
                });
        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateEmployee: no regime in the edit, or a blank one, leaves the regime service alone")
    void updateEmployee_noRegime_doesNotTouchTheRegimeService() {
        TaxRegimeService regimes = wireRegimeService();
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(existingWithComp(2L, 45000.0, 540000.0)));
        EmployeeDTO patch = new EmployeeDTO();
        patch.setDepartment("Engineering");
        patch.setTaxRegime("  ");

        service.updateEmployee(2L, patch, "admin", null);

        org.mockito.Mockito.verifyNoInteractions(regimes);
    }

    @Test
    @DisplayName("updateEmployee: sending the regime they are already on changes and records nothing")
    void updateEmployee_sameRegime_isANoOp() {
        TaxRegimeService regimes = wireRegimeService();
        Employee emp = existingWithComp(2L, 45000.0, 540000.0);
        emp.setTaxRegime("NEW_REGIME");
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(emp));
        when(regimes.switchRegime(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn(null);   // already there
        EmployeeDTO patch = new EmployeeDTO();
        patch.setTaxRegime("NEW_REGIME");

        EmployeeDTO result = service.updateEmployee(2L, patch, "admin", null);

        assertThat(result.getTaxRegime()).isEqualTo("NEW_REGIME");
        verify(employeeRepository, org.mockito.Mockito.times(1)).findById(2L);   // no re-read: nothing changed
    }

    @Test
    @DisplayName("updateEmployee: gross and CTC both changed but not going together under the CTC rule is refused, naming what each gives")
    void updateEmployee_grossAndCtcThatDisagree_refused() {
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(existingWithComp(2L, null, null)));
        EmployeeDTO patch = new EmployeeDTO();
        patch.setSalary(50000.0);
        patch.setAnnualCtc(600000.0);

        assertThatThrownBy(() -> service.updateEmployee(2L, patch, "admin", null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("do not go together")
                .hasMessageContaining("a Monthly Gross of ₹50,000 is a CTC of ₹6,33,600")
                .hasMessageContaining("a CTC of ₹6,00,000 is a Monthly Gross of ₹47,200");
        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateEmployee: figures from before the CTC rule are not re-checked when only another field changes")
    void updateEmployee_oldFiguresUntouched_notRechecked() {
        Employee e = existingWithComp(2L, 45000.0, 540000.0);         // 12 x gross: does not go together under the rule
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(e));
        EmployeeDTO patch = new EmployeeDTO();
        patch.setDepartment("Engineering");

        service.updateEmployee(2L, patch);

        assertThat(e.getSalary()).isEqualByComparingTo("45000");
        assertThat(e.getAnnualCtc()).isEqualByComparingTo("540000");
    }

    @Test
    @DisplayName("updateEmployee: CTC-only change is passed through with the unchanged salary")
    void updateEmployee_ctcOnlyChange_derivesTheGross() {
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(existingWithComp(2L, null, null)));
        EmployeeDTO patch = new EmployeeDTO();
        patch.setAnnualCtc(600000.0);

        service.updateEmployee(2L, patch, "admin", null);

        // the gross follows the CTC under the CTC rule: 6,00,000 / 12 - 1,800 PF - 1,000
        verify(salaryRevisionService).record("EMP001", null, bd(47200.0), null, bd(600000.0), "admin", null);
    }

    // ── Payroll-critical completeness ─────────────────────────────────────────
    // EMP012 was created through the wizard with an entirely empty Compliance &
    // Banking tab: the client checked FORMAT only and skipped the check whenever a
    // field was blank. The employee could not be paid and nothing said so until a
    // bank file silently omitted them.

    @Test
    @DisplayName("createEmployee names every missing payroll-critical field and writes nothing")
    void createEmployee_missingPayrollCriticalFields_rejected() {
        when(employeeRepository.findByEmail("fresh@oryfolks.com")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createEmployee(bareDto("New Person", "fresh@oryfolks.com")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("PAN number")
                .hasMessageContaining("bank name")
                .hasMessageContaining("bank account number")
                .hasMessageContaining("IFSC code")
                .hasMessageContaining("emergency contact name")
                .hasMessageContaining("emergency contact phone")
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("Aadhaar is mandatory — creating an employee without Aadhaar is rejected")
    void createEmployee_withoutAadhaar_rejected() {
        EmployeeDTO d = dto("New Person", "fresh@oryfolks.com");
        d.setAadhaarNumber(null);

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Aadhaar number");

        verify(employeeRepository, never()).save(any());
    }

    // ── Statutory ID fake-pattern checks ────────────────────────────────────────
    // Aadhaar/UAN/account numbers are format-only (digit count), which a sequential
    // or all-same-digit string satisfies just as easily as a real ID. QA reported the
    // form silently accepting exactly these shapes (2026-08-31); these pin the fix.

    @Test
    @DisplayName("An Aadhaar starting with 0 or 1 is rejected — UIDAI never issues one that way")
    void createEmployee_aadhaarStartsWithZeroOrOne_rejected() {
        EmployeeDTO d = dto("Test Person", "test.aadhaar1@oryfolks.com");
        d.setAadhaarNumber("123456789001");

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("never start with 0 or 1");

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("An all-same-digit Aadhaar is rejected as an obvious placeholder")
    void createEmployee_aadhaarAllSameDigit_rejected() {
        EmployeeDTO d = dto("Test Person", "test.aadhaar2@oryfolks.com");
        d.setAadhaarNumber("222222222222");

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("looks like a placeholder");

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("A sequential UAN is rejected as an obvious placeholder")
    void createEmployee_uanSequential_rejected() {
        EmployeeDTO d = dto("Test Person", "test.uan@oryfolks.com");
        d.setUan("234567890123");

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("looks like a placeholder");

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("A descending-sequential bank account number is rejected as an obvious placeholder")
    void createEmployee_bankAccountSequentialDescending_rejected() {
        EmployeeDTO d = dto("Test Person", "test.bank@oryfolks.com");
        d.setBankAccountNumber("987654321");

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("looks like a placeholder");

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("A realistic, non-sequential Aadhaar/UAN/account number is still accepted")
    void createEmployee_realisticStatutoryIds_accepted() {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());
        EmployeeDTO d = dto("Test Person", "test.ok@oryfolks.com");
        d.setAadhaarNumber("284719305648");
        d.setUan("100812345678");

        assertThat(service.createEmployee(d).getEmail()).isEqualTo("test.ok@oryfolks.com");
        verify(employeeRepository).save(any(Employee.class));
    }

    @Test
    @DisplayName("An Aadhaar containing spaces is rejected")
    void createEmployee_aadhaarContainsSpaces_rejected() {
        EmployeeDTO d = dto("Test Person", "test.aadhaar.spaces@oryfolks.com");
        d.setAadhaarNumber("2847 1930 5648");

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("must not contain spaces");

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("A bank account number containing spaces is rejected")
    void createEmployee_bankAccountContainsSpaces_rejected() {
        EmployeeDTO d = dto("Test Person", "test.bank.spaces@oryfolks.com");
        d.setBankAccountNumber("5010 0234 5678");

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("must not contain spaces");

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("An emergency contact phone containing alphabets is rejected")
    void createEmployee_emergencyContactPhoneContainsAlphabets_rejected() {
        EmployeeDTO d = dto("Test Person", "test.emg.alpha@oryfolks.com");
        d.setEmergencyContactPhone("98490ABCD1");

        assertThatThrownBy(() -> service.createEmployee(d))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("cannot contain letters or alphabets");

        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("Completeness is checked LAST — an already-rejected input keeps its original error")
    void createEmployee_duplicateEmailAndIncomplete_stillReportsTheDuplicate() {
        when(employeeRepository.findByEmail("taken@oryfolks.com"))
                .thenReturn(Optional.of(existing(1L, "taken@oryfolks.com")));

        assertThatThrownBy(() -> service.createEmployee(bareDto("New Person", "taken@oryfolks.com")))
                .hasMessageContaining("Email address already exists")
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    @DisplayName("Bulk import still accepts a partial record — gating it would drop rows silently")
    void bulkCreateEmployees_partialRecord_stillAccepted() {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());

        // bulkCreateEmployees swallows per-row exceptions into nulls and filters them
        // out, so a rejected row would vanish from the result with no error anywhere.
        assertThat(service.bulkCreateEmployees(
                java.util.List.of(bareDto("Imported Person", "imported@oryfolks.com"))))
                .hasSize(1);
    }

    // ── Employee code generation ──────────────────────────────────────────────
    // OF-IT-<surname initial><first name initial>-<serial>: Thanusree Challagundla is OF-IT-CT-016. One serial for the
    // whole company, carried on from the highest given. Existing codes are never rewritten.

    private String codeFor(String first, String last) {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());
        EmployeeDTO d = dto(null, "fresh@oryfolks.com");
        d.setFirstName(first);
        d.setLastName(last);
        return service.createEmployee(d).getEmployeeId();
    }

    @Test
    @DisplayName("A new code is the surname's initial, the first name's initial and the next serial")
    void createEmployee_generatesCompanyCode() {
        when(employeeRepository.findCompanyEmployeeIds())
                .thenReturn(java.util.List.of("OF-IT-CS-001", "OF-IT-CR-020", "OF-IT-BM-018"));

        assertThat(codeFor("thanusree", "challagundla")).isEqualTo("OF-IT-CT-021");
    }

    @Test
    @DisplayName("With nobody on the scheme yet the serial starts at 001; codes of other shapes are not counted")
    void createEmployee_firstCompanyCode() {
        when(employeeRepository.findCompanyEmployeeIds()).thenReturn(java.util.List.of("OF-IT-OLD", "OF-IT-9-500"));

        assertThat(codeFor("Manisha", "Bathala")).isEqualTo("OF-IT-BM-001");
    }

    @Test
    @DisplayName("A code already taken is skipped")
    void createEmployee_skipsTakenCodes() {
        when(employeeRepository.findCompanyEmployeeIds()).thenReturn(java.util.List.of("OF-IT-CR-020"));
        when(employeeRepository.findByEmployeeId("OF-IT-PN-021"))
                .thenReturn(Optional.of(existing(1L, "a@oryfolks.com")));

        assertThat(codeFor("New", "Person")).isEqualTo("OF-IT-PN-022");
    }

    @Test
    @DisplayName("First and last name make the full name, and a new employee needs both")
    void createEmployee_needsFirstAndLastName() {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());
        EmployeeDTO both = dto(null, "fresh@oryfolks.com");
        both.setFirstName("  Siva   Kumar ");
        both.setLastName("Chundru");
        EmployeeDTO out = service.createEmployee(both);
        assertThat(out.getName()).isEqualTo("Siva Kumar Chundru");
        assertThat(out.getFirstName()).isEqualTo("Siva Kumar");
        assertThat(out.getLastName()).isEqualTo("Chundru");

        assertThatThrownBy(() -> service.createEmployee(dto("Venkat", "venkat@oryfolks.com")))
                .hasMessageContaining("last name");
    }

    @Test
    @DisplayName("An explicitly supplied code is honoured, so imports keep their own codes")
    void createEmployee_explicitCodeHonoured() {
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());
        EmployeeDTO d = dto("Legacy Person", "legacy@oryfolks.com");
        d.setEmployeeId("EMP-2024-009");

        assertThat(service.createEmployee(d).getEmployeeId()).isEqualTo("EMP-2024-009");
    }

    // ── Login provisioning ────────────────────────────────────────────────────
    // "Confirm & Create Employee" created the employee but no login and no email,
    // while the wizard still said "added successfully". provisionUserAccount returned
    // a bare null for THREE unrelated situations — no email, an account that already
    // existed, and an exception — so none of them were distinguishable from success.

    /** Wire the collaborators provisioning needs; returns the mocked user repository. */
    private com.ofps.repository.UserRepository wireProvisioningDeps() {
        com.ofps.repository.UserRepository userRepo = mock(com.ofps.repository.UserRepository.class);
        ReflectionTestUtils.setField(service, "userRepository", userRepo);
        ReflectionTestUtils.setField(service, "passwordEncoder", passwordEncoder);
        ReflectionTestUtils.setField(service, "emailService", emailService);
        ReflectionTestUtils.setField(service, "systemRoleResolver", new SystemRoleResolver());
        ReflectionTestUtils.setField(service, "allowedEmailRepository",
                mock(com.ofps.repository.AllowedEmailRepository.class));
        when(passwordEncoder.encode(any())).thenReturn("hashed");
        when(employeeRepository.findByEmail(any())).thenReturn(Optional.empty());
        return userRepo;
    }

    private EmployeeDTO payableEngineer(String name, String email) {
        EmployeeDTO d = dto(name, email);
        d.setDepartment("Engineering");
        d.setDesignation("Software Engineer");
        return d;
    }

    @Test
    @DisplayName("With no existing login, an account is created and credentials are emailed")
    void createEmployee_noExistingLogin_createsAccountAndMailsCredentials() {
        com.ofps.repository.UserRepository userRepo = wireProvisioningDeps();
        when(userRepo.findByEmailIgnoreCase(any())).thenReturn(Optional.empty());
        when(userRepo.findByUsernameIgnoreCase(any())).thenReturn(Optional.empty());

        EmployeeDTO out = service.createEmployee(payableEngineer("New Person", "fresh@oryfolks.com"));

        assertThat(out.getProvisionStatus()).isEqualTo("CREATED");
        assertThat(out.getProvisionedUsername()).isEqualTo("fresh");
        assertThat(out.getCredentialsEmailSent()).isTrue();
        // Password lives only in the employee's inbox when the mail actually went.
        assertThat(out.getTempPassword()).isNull();

        ArgumentCaptor<com.ofps.model.User> saved = ArgumentCaptor.forClass(com.ofps.model.User.class);
        verify(userRepo).save(saved.capture());
        assertThat(saved.getValue().isMustChangePassword()).isTrue();
    }

    /**
     * THE reported bug. The employee's email is auto-whitelisted, so they can
     * self-register before HR adds them — creating a users row with no employees row.
     * validateEmailNotDuplicate looks at the employees table only, so the create
     * succeeds, and provisioning then found the stray account and returned null.
     */
    @Test
    @DisplayName("A self-registered email links the existing login instead of silently skipping")
    void createEmployee_selfRegisteredEmail_linksExistingLogin() {
        com.ofps.repository.UserRepository userRepo = wireProvisioningDeps();
        com.ofps.model.User selfRegistered = new com.ofps.model.User();
        selfRegistered.setUsername("venkat");
        selfRegistered.setEmail("venkat@oryfolks.com");
        selfRegistered.setPassword("their-own-hash");
        selfRegistered.setRole(com.ofps.model.Role.EMPLOYEE);
        when(userRepo.findByEmailIgnoreCase("venkat@oryfolks.com")).thenReturn(Optional.of(selfRegistered));

        EmployeeDTO d = dto("Venkat Ramana", "venkat@oryfolks.com");
        d.setDepartment("Sales");
        d.setDesignation("Sales Manager");   // should re-sync the account to MANAGER

        EmployeeDTO out = service.createEmployee(d);

        assertThat(out.getProvisionStatus()).isEqualTo("LINKED_EXISTING");
        assertThat(out.getProvisionedUsername()).isEqualTo("venkat");
        assertThat(out.getCredentialsEmailSent()).isFalse();
        assertThat(out.getProvisionMessage()).contains("already had a login");

        // Access is re-synced to the profile we just created…
        assertThat(selfRegistered.getRole()).isEqualTo(com.ofps.model.Role.MANAGER);
        // …but the password they are already signing in with is never touched, and no
        // misleading "here are your new credentials" mail goes out.
        assertThat(selfRegistered.getPassword()).isEqualTo("their-own-hash");
        verify(passwordEncoder, never()).encode(any());
        verify(emailService, never()).sendWelcomeCredentials(any(), any(), any(), any());
    }

    @Test
    @DisplayName("An ADMIN account is never demoted by the job title on a new employee record")
    void createEmployee_existingAdminLogin_notDemoted() {
        com.ofps.repository.UserRepository userRepo = wireProvisioningDeps();
        com.ofps.model.User admin = new com.ofps.model.User();
        admin.setUsername("boss");
        admin.setEmail("boss@oryfolks.com");
        admin.setRole(com.ofps.model.Role.ADMIN);
        when(userRepo.findByEmailIgnoreCase("boss@oryfolks.com")).thenReturn(Optional.of(admin));

        service.createEmployee(payableEngineer("Big Boss", "boss@oryfolks.com"));

        assertThat(admin.getRole()).isEqualTo(com.ofps.model.Role.ADMIN);
    }

    @Test
    @DisplayName("When the credentials email fails, the temp password comes back for manual handover")
    void createEmployee_mailFails_returnsTempPasswordForHandover() {
        com.ofps.repository.UserRepository userRepo = wireProvisioningDeps();
        when(userRepo.findByEmailIgnoreCase(any())).thenReturn(Optional.empty());
        when(userRepo.findByUsernameIgnoreCase(any())).thenReturn(Optional.empty());
        org.mockito.Mockito.doThrow(new RuntimeException("SMTP connection refused"))
                .when(emailService).sendWelcomeCredentials(any(), any(), any(), any());

        EmployeeDTO out = service.createEmployee(payableEngineer("New Person", "fresh@oryfolks.com"));

        assertThat(out.getProvisionStatus()).isEqualTo("CREATED");
        assertThat(out.getCredentialsEmailSent()).isFalse();
        assertThat(out.getTempPassword()).isNotBlank();
        assertThat(out.getProvisionMessage()).contains("could not be delivered");
    }

    @Test
    @DisplayName("Provisioning blowing up is reported as FAILED, never as a silent success")
    void createEmployee_provisioningThrows_reportedAsFailure() {
        com.ofps.repository.UserRepository userRepo = wireProvisioningDeps();
        when(userRepo.findByEmailIgnoreCase(any())).thenThrow(new RuntimeException("users table unreachable"));

        EmployeeDTO out = service.createEmployee(payableEngineer("New Person", "fresh@oryfolks.com"));

        // The employee is still created — provisioning is deliberately non-blocking…
        assertThat(out.getEmail()).isEqualTo("fresh@oryfolks.com");
        // …but the admin is told, rather than shown "added successfully".
        assertThat(out.getProvisionStatus()).isEqualTo("FAILED");
        assertThat(out.getProvisionMessage()).contains("could not be created");
    }

    @Test
    @DisplayName("An employee with no email reports NO_EMAIL rather than looking provisioned")
    void createEmployee_noEmail_reportsNoEmail() {
        wireProvisioningDeps();

        EmployeeDTO d = dto("No Mail Person", null);
        EmployeeDTO out = service.createEmployee(d);

        assertThat(out.getProvisionStatus()).isEqualTo("NO_EMAIL");
        assertThat(out.getProvisionedUsername()).isNull();
    }

    // ── Permanent delete cascade ──────────────────────────────────────────────
    // No table in the schema has a foreign key to employees(id) — every child row keys
    // off a plain employee_id/email string — so nothing is removed for us. The bare
    // deleteById left orphans behind, most seriously the users row, which meant a
    // "permanently deleted" employee could still log in.

    @Test
    @DisplayName("Permanent delete removes the login account, so a deleted employee cannot sign in")
    void permanentDelete_removesLoginAccount() {
        com.ofps.repository.UserRepository userRepo = mock(com.ofps.repository.UserRepository.class);
        com.ofps.model.User login = new com.ofps.model.User();
        login.setUsername("gone");
        login.setEmail("gone@oryfolks.com");
        when(userRepo.findByEmailIgnoreCase("gone@oryfolks.com")).thenReturn(Optional.of(login));
        com.ofps.security.TokenRevocationService sessions = mock(com.ofps.security.TokenRevocationService.class);

        wireDeleteDeps(userRepo);
        ReflectionTestUtils.setField(service, "tokenRevocationService", sessions);
        when(employeeRepository.findById(9L)).thenReturn(Optional.of(deletable(9L, "EMP-009", "gone@oryfolks.com")));

        service.permanentDeleteEmployee(9L);

        verify(userRepo).delete(login);
        verify(employeeRepository).deleteById(9L);
        // A later login under the same username must not be reachable with the deleted person's tokens.
        verify(sessions).revokeAllForUser("gone");
    }

    @Test
    @DisplayName("Permanent delete clears working data but PRESERVES payslips/payroll records (statutory)")
    void permanentDelete_preservesStatutoryRecords() {
        com.ofps.repository.PayrollAttendanceRecordRepository payAttRepo =
                mock(com.ofps.repository.PayrollAttendanceRecordRepository.class);
        com.ofps.repository.TaxDeclarationRepository taxRepo =
                mock(com.ofps.repository.TaxDeclarationRepository.class);
        com.ofps.repository.PayslipRepository payslipRepo =
                mock(com.ofps.repository.PayslipRepository.class);
        com.ofps.repository.PayrollRecordRepository payrollRecRepo =
                mock(com.ofps.repository.PayrollRecordRepository.class);

        com.ofps.repository.PayrollAttendanceDayRepository dayRepo =
                mock(com.ofps.repository.PayrollAttendanceDayRepository.class);

        wireDeleteDeps(mock(com.ofps.repository.UserRepository.class));
        ReflectionTestUtils.setField(service, "payrollAttendanceRecordRepository", payAttRepo);
        ReflectionTestUtils.setField(service, "payrollAttendanceDayRepository", dayRepo);
        ReflectionTestUtils.setField(service, "taxDeclarationRepository", taxRepo);
        when(employeeRepository.findById(9L)).thenReturn(Optional.of(deletable(9L, "EMP-009", "gone@oryfolks.com")));

        service.permanentDeleteEmployee(9L);

        // Working data goes…
        verify(payAttRepo).deleteByEmployeeId("EMP-009");
        verify(dayRepo).deleteByEmployeeId("EMP-009");     // the day-by-day rows go with the monthly ones
        verify(taxRepo).deleteByEmployeeId("EMP-009");
        // …but issued payslips and the computed payroll register are never touched:
        // PF/PT/TDS reporting is built on them and they carry a retention obligation.
        verify(payslipRepo, never()).deleteAll(any());
        verify(payrollRecRepo, never()).deleteAll(any());
    }

    @Test
    @DisplayName("Permanent delete on a missing employee throws instead of silently succeeding")
    void permanentDelete_missingEmployee_throws() {
        wireDeleteDeps(mock(com.ofps.repository.UserRepository.class));
        when(employeeRepository.findById(404L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.permanentDeleteEmployee(404L))
                .hasMessageContaining("Employee not found");

        verify(employeeRepository, never()).deleteById(any());
    }

    /** Mock every child repo the cascade touches so the method can run end-to-end. */
    private void wireDeleteDeps(com.ofps.repository.UserRepository userRepo) {
        ReflectionTestUtils.setField(service, "userRepository", userRepo);
        ReflectionTestUtils.setField(service, "attendanceRecordRepository",
                mock(com.ofps.repository.AttendanceRecordRepository.class));
        ReflectionTestUtils.setField(service, "payrollAttendanceRecordRepository",
                mock(com.ofps.repository.PayrollAttendanceRecordRepository.class));
        ReflectionTestUtils.setField(service, "payrollAttendanceDayRepository",
                mock(com.ofps.repository.PayrollAttendanceDayRepository.class));
        ReflectionTestUtils.setField(service, "taxDeclarationRepository",
                mock(com.ofps.repository.TaxDeclarationRepository.class));
        ReflectionTestUtils.setField(service, "payslipDownloadLogRepository",
                mock(com.ofps.repository.PayslipDownloadLogRepository.class));
        ReflectionTestUtils.setField(service, "notificationRepository",
                mock(com.ofps.repository.NotificationRepository.class));
    }

    private Employee deletable(Long id, String employeeId, String email) {
        Employee e = new Employee();
        e.setId(id);
        e.setEmployeeId(employeeId);
        e.setEmail(email);
        e.setName("Gone Person");
        return e;
    }

    // ── Soft-delete / restore must preserve the employee's real status ─────────────────
    // (found during the 2026-08-21 Employees-data QA pass: softDeleteEmployee used to force
    // status to "Deleted" and restoreEmployee always forced it back to "Active" regardless
    // of what it was before deletion — a Terminated employee restored as if newly Active.)

    @Test
    @DisplayName("softDeleteEmployee sets isDeleted/deletedAt/deletedBy but leaves status untouched")
    void softDelete_preservesStatus() {
        Employee e = existing(10L, "term@oryfolks.com");
        e.setStatus("Terminated");
        when(employeeRepository.findById(10L)).thenReturn(Optional.of(e));

        service.softDeleteEmployee(10L, "admin");

        assertThat(e.getIsDeleted()).isTrue();
        assertThat(e.getDeletedAt()).isNotNull();
        assertThat(e.getDeletedBy()).isEqualTo("admin");
        assertThat(e.getStatus()).isEqualTo("Terminated");
    }

    @Test
    @DisplayName("restoreEmployee clears isDeleted/deletedAt/deletedBy and does NOT force status back to Active")
    void restore_doesNotResetStatusToActive() {
        Employee e = existing(11L, "onleave@oryfolks.com");
        e.setStatus("On Leave");
        e.setIsDeleted(true);
        e.setDeletedAt(java.time.LocalDateTime.now());
        e.setDeletedBy("admin");
        when(employeeRepository.findById(11L)).thenReturn(Optional.of(e));

        service.restoreEmployee(11L);

        assertThat(e.getIsDeleted()).isFalse();
        assertThat(e.getDeletedAt()).isNull();
        assertThat(e.getDeletedBy()).isNull();
        assertThat(e.getStatus()).isEqualTo("On Leave"); // NOT forced to "Active"
    }

    // ── Draft Box and someone who has left (2026-12-15) ────────────────────────────────
    // A person in the Draft Box is on no pay run, so moving a leaver there before the pay run holding their last
    // working day is paid means they are never paid for the days they worked, and (a record in the Draft Box gets no
    // sign-in) never see a payslip. The move is refused until that run is paid, unless the Admin confirms.

    private com.ofps.repository.PayrollRunRepository runs;
    private com.ofps.repository.PayrollRecordRepository records;

    private void wirePayrollLookups() {
        runs = mock(com.ofps.repository.PayrollRunRepository.class);
        records = mock(com.ofps.repository.PayrollRecordRepository.class);
        ReflectionTestUtils.setField(service, "payrollRunRepository", runs);
        ReflectionTestUtils.setField(service, "payrollRecordRepository", records);
    }

    private Employee leaverRow(Long id, String status, java.time.LocalDate lastWorkingDay) {
        Employee e = existing(id, "leaver" + id + "@oryfolks.com");
        e.setEmployeeId("EMP-L-" + id);
        e.setName("Leaver " + id);
        e.setStatus(status);
        e.setLastWorkingDay(lastWorkingDay);
        when(employeeRepository.findById(id)).thenReturn(Optional.of(e));
        return e;
    }

    private com.ofps.model.PayrollRun paidRun(java.time.LocalDate start, java.time.LocalDate end) {
        com.ofps.model.PayrollRun run = new com.ofps.model.PayrollRun();
        run.setId(java.util.UUID.randomUUID());
        run.setStatus(com.ofps.model.PayrollRunStatus.PAID);
        run.setCycleStart(start);
        run.setCycleEnd(end);
        return run;
    }

    @Test
    @DisplayName("a leaver whose last pay run has not been paid cannot be moved to the Draft Box")
    void softDelete_leaverNotYetPaidForTheirLastCycle_isRefused() {
        wirePayrollLookups();
        Employee e = leaverRow(20L, "Terminated", java.time.LocalDate.of(2026, 12, 10));
        when(runs.findByStatus(com.ofps.model.PayrollRunStatus.PAID)).thenReturn(List.of());

        assertThatThrownBy(() -> service.softDeleteEmployee(20L, "admin"))
                .isInstanceOfSatisfying(ResponseStatusException.class, ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT))
                .hasMessageContaining("Leaver 20").hasMessageContaining("2026-12-10").hasMessageContaining("DEC 2026")
                .hasMessageContaining("Draft Box");
        assertThat(e.getIsDeleted()).isNotEqualTo(true);
        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("a paid run that holds their last day but has no pay record for them does not count as paid")
    void softDelete_runPaidWithoutThem_isStillRefused() {
        wirePayrollLookups();
        leaverRow(21L, "Terminated", java.time.LocalDate.of(2026, 12, 10));
        com.ofps.model.PayrollRun run = paidRun(java.time.LocalDate.of(2026, 11, 21), java.time.LocalDate.of(2026, 12, 20));
        when(runs.findByStatus(com.ofps.model.PayrollRunStatus.PAID)).thenReturn(List.of(run));
        when(records.findByRunIdAndEmployeeId(run.getId(), "EMP-L-21")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.softDeleteEmployee(21L, "admin")).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    @DisplayName("once the run holding their last day is paid to them, the move is allowed and the real last working day is kept")
    void softDelete_leaverPaidForTheirLastCycle_isAllowed() {
        wirePayrollLookups();
        Employee e = leaverRow(22L, "Terminated", java.time.LocalDate.of(2026, 12, 10));
        com.ofps.model.PayrollRun run = paidRun(java.time.LocalDate.of(2026, 11, 21), java.time.LocalDate.of(2026, 12, 20));
        com.ofps.model.PayrollRun elsewhere = paidRun(java.time.LocalDate.of(2026, 10, 21), java.time.LocalDate.of(2026, 11, 20));
        when(runs.findByStatus(com.ofps.model.PayrollRunStatus.PAID)).thenReturn(List.of(elsewhere, run));
        when(records.findByRunIdAndEmployeeId(run.getId(), "EMP-L-22")).thenReturn(Optional.of(new com.ofps.model.PayrollRecord()));

        service.softDeleteEmployee(22L, "admin");

        assertThat(e.getIsDeleted()).isTrue();
        assertThat(e.getLastWorkingDay()).isEqualTo(java.time.LocalDate.of(2026, 12, 10));
    }

    @Test
    @DisplayName("the Admin can confirm the move for a leaver who is not to be paid")
    void softDelete_confirmedByTheAdmin_goesThrough() {
        wirePayrollLookups();
        Employee e = leaverRow(23L, "Absconded", java.time.LocalDate.of(2026, 12, 10));
        when(runs.findByStatus(com.ofps.model.PayrollRunStatus.PAID)).thenReturn(List.of());

        service.softDeleteEmployee(23L, "admin", true);

        assertThat(e.getIsDeleted()).isTrue();
        assertThat(e.getLastWorkingDay()).isEqualTo(java.time.LocalDate.of(2026, 12, 10));
    }

    @Test
    @DisplayName("someone in their notice period is held to the same rule")
    void softDelete_noticePeriodWithALastDay_isHeld() {
        wirePayrollLookups();
        leaverRow(24L, "Notice Period", java.time.LocalDate.of(2026, 12, 31));
        when(runs.findByStatus(com.ofps.model.PayrollRunStatus.PAID)).thenReturn(List.of());

        assertThatThrownBy(() -> service.softDeleteEmployee(24L, "admin")).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    @DisplayName("an employee who has not left, or a leaver with no recorded last day, is moved as before and nothing is looked up")
    void softDelete_everyoneElse_isUnchanged() {
        wirePayrollLookups();
        Employee active = leaverRow(25L, "Active", null);
        Employee undated = leaverRow(26L, "Terminated", null);

        service.softDeleteEmployee(25L, "admin");
        service.softDeleteEmployee(26L, "admin");

        assertThat(active.getIsDeleted()).isTrue();
        assertThat(active.getLastWorkingDay()).isNotNull();              // a plain removal still stamps the day it happened
        assertThat(undated.getIsDeleted()).isTrue();
        assertThat(undated.getLastWorkingDay()).isNull();                // a leaver's date is HR's to give, never the click day
        verify(runs, never()).findByStatus(any());
    }

    @Test
    @DisplayName("restoring a leaver keeps their last working day; restoring anyone else clears the removal stamp")
    void restore_keepsALeaversLastWorkingDay() {
        Employee leaver = leaverRow(27L, "Terminated", java.time.LocalDate.of(2026, 12, 10));
        leaver.setIsDeleted(true);
        leaver.setDeletedAt(java.time.LocalDateTime.of(2026, 12, 12, 9, 0));
        Employee notice = leaverRow(28L, "Notice Period", java.time.LocalDate.of(2026, 12, 31));
        notice.setIsDeleted(true);
        Employee active = leaverRow(29L, "Active", java.time.LocalDate.of(2026, 12, 12));   // the stamp a removal leaves
        active.setIsDeleted(true);

        service.restoreEmployee(27L);
        service.restoreEmployee(28L);
        service.restoreEmployee(29L);

        assertThat(leaver.getIsDeleted()).isFalse();
        assertThat(leaver.getLastWorkingDay()).isEqualTo(java.time.LocalDate.of(2026, 12, 10));
        assertThat(notice.getLastWorkingDay()).isEqualTo(java.time.LocalDate.of(2026, 12, 31));
        assertThat(active.getLastWorkingDay()).isNull();
    }

    // ── updateEmployee: every exit status needs a last working day (workflow rules, 2026-12-16) ──

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"Terminated", "Absconded", "Deceased"})
    @DisplayName("updateEmployee: nobody is marked as gone without a last working day")
    void updateEmployee_anExitStatusNeedsALastWorkingDay(String status) {
        Employee e = existing(31L, "gone@oryfolks.com");
        e.setStatus("Active");
        when(employeeRepository.findById(31L)).thenReturn(Optional.of(e));
        EmployeeDTO patch = new EmployeeDTO();
        patch.setStatus(status);

        assertThatThrownBy(() -> service.updateEmployee(31L, patch))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        x -> assertThat(x.getReason()).contains("last working day"));
    }

    @Test
    @DisplayName("updateEmployee: someone already gone with no date (a bulk upload) can be given one on its own")
    void updateEmployee_aMissingLastWorkingDayCanBeAddedLater() {
        Employee e = existing(32L, "bulk@oryfolks.com");
        e.setStatus("Terminated");
        e.setJoinDate(java.time.LocalDate.of(2025, 1, 6));
        when(employeeRepository.findById(32L)).thenReturn(Optional.of(e));
        EmployeeDTO patch = new EmployeeDTO();
        patch.setStatus("Terminated");
        patch.setLastWorkingDay(java.time.LocalDate.of(2026, 12, 10));

        service.updateEmployee(32L, patch);

        assertThat(e.getLastWorkingDay()).isEqualTo(java.time.LocalDate.of(2026, 12, 10));
    }

    // ── updateEmployee: a partial PUT body must not null out workLocation ──────────────
    // (workLocation was the one field-setter in updateEmployee not null-guarded like every
    // other field, so omitting it from a PUT payload silently erased the existing value.)

    @Test
    @DisplayName("updateEmployee: omitting workLocation from the PUT body leaves the existing value unchanged")
    void updateEmployee_omittedWorkLocation_isPreserved() {
        Employee e = existing(12L, "wl@oryfolks.com");
        e.setWorkLocation("Nellore");
        when(employeeRepository.findById(12L)).thenReturn(Optional.of(e));

        EmployeeDTO patch = new EmployeeDTO();
        patch.setDepartment("Engineering"); // no name/email/workLocation — a partial update

        service.updateEmployee(12L, patch);

        assertThat(e.getWorkLocation()).isEqualTo("Nellore");
    }

    // ── validateSelfServiceFieldUpdate ──────────────────────────────────────────
    // QA bug found 2026-08-21 (Employee Profile sub-area): the self-service profile-
    // update-request approval path wrote an approved field straight to the Employee
    // entity with no validation at all. This new method reuses the SAME private
    // validators the Add/Edit wizard path uses, so an approved request can't write an
    // invalid value to a payroll-critical record.

    @Test
    @DisplayName("validateSelfServiceFieldUpdate: rejects an invalid phone number")
    void validateSelfServiceFieldUpdate_rejectsInvalidPhone() {
        assertThatThrownBy(() -> service.validateSelfServiceFieldUpdate("phone", "12345", null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("10-digit");
    }

    @Test
    @DisplayName("validateSelfServiceFieldUpdate: accepts a valid phone number")
    void validateSelfServiceFieldUpdate_acceptsValidPhone() {
        assertThatCode(() -> service.validateSelfServiceFieldUpdate("phone", "9849099001", null))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("validateSelfServiceFieldUpdate: rejects a malformed PAN")
    void validateSelfServiceFieldUpdate_rejectsMalformedPan() {
        assertThatThrownBy(() -> service.validateSelfServiceFieldUpdate("pannumber", "NOTAPAN", null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("PAN");
    }

    @Test
    @DisplayName("validateSelfServiceFieldUpdate: rejects a PAN already registered to another employee")
    void validateSelfServiceFieldUpdate_rejectsDuplicatePan() {
        Employee other = new Employee();
        other.setId(99L);
        when(employeeRepository.findByPanNumberIgnoreCase("ABCDE1234F")).thenReturn(Optional.of(other));

        assertThatThrownBy(() -> service.validateSelfServiceFieldUpdate("pannumber", "ABCDE1234F", 1L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("already registered");
    }

    @Test
    @DisplayName("validateSelfServiceFieldUpdate: does not flag the employee's own unchanged PAN as a duplicate")
    void validateSelfServiceFieldUpdate_ownPanIsNotADuplicate() {
        Employee self = new Employee();
        self.setId(1L);
        when(employeeRepository.findByPanNumberIgnoreCase("ABCDE1234F")).thenReturn(Optional.of(self));

        assertThatCode(() -> service.validateSelfServiceFieldUpdate("pannumber", "ABCDE1234F", 1L))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("validateSelfServiceFieldUpdate: rejects an unparsable date of birth")
    void validateSelfServiceFieldUpdate_rejectsUnparsableDateOfBirth() {
        assertThatThrownBy(() -> service.validateSelfServiceFieldUpdate("dateofbirth", "not-a-date", null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("valid date of birth");
    }

    @Test
    @DisplayName("validateSelfServiceFieldUpdate: rejects a date of birth under the minimum employment age")
    void validateSelfServiceFieldUpdate_rejectsUnderageDateOfBirth() {
        String tooYoung = java.time.LocalDate.now().minusYears(10).toString();
        assertThatThrownBy(() -> service.validateSelfServiceFieldUpdate("dateofbirth", tooYoung, null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("18 years");
    }

    @Test
    @DisplayName("validateSelfServiceFieldUpdate: a field with no established format rule (e.g. gender) is never rejected")
    void validateSelfServiceFieldUpdate_unconstrainedFieldPassesThrough() {
        assertThatCode(() -> service.validateSelfServiceFieldUpdate("gender", "Anything at all", null))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("getEmployeeById: cleanses contaminated IFSC codes in emergencyContact and falls back to emergencyContactPhone")
    void getEmployeeById_cleansesIfscFromEmergencyContact() {
        Employee emp = existing(1L, "emp@oryfolks.com");
        emp.setIfscCode("HDFC0001234");
        emp.setEmergencyContact("HDFC0001234");
        emp.setEmergencyContactName("Lakshmi Bathala");
        emp.setEmergencyContactPhone("9701099006");

        when(employeeRepository.findById(1L)).thenReturn(Optional.of(emp));

        EmployeeDTO dto = service.getEmployeeById(1L);
        assertThat(dto.getEmergencyContact()).isEqualTo("9701099006");
        assertThat(dto.getEmergencyContactName()).isEqualTo("Lakshmi Bathala");
        assertThat(dto.getEmergencyContactPhone()).isEqualTo("9701099006");
    }

    @Test
    @DisplayName("createEmployee: IFSC in emergencyContact falls back to emergencyContactPhone on save")
    void createEmployee_ifscInEmergencyContactFallsBackToPhone() {
        EmployeeDTO d = dto("Jane Doe", "jane.doe@oryfolks.com");
        d.setIfscCode("HDFC0001234");
        d.setEmergencyContact("HDFC0001234");
        d.setEmergencyContactPhone("9849099001");

        EmployeeDTO created = service.createEmployee(d);
        assertThat(created.getEmergencyContact()).isEqualTo("9849099001");
    }

    @Test
    @DisplayName("PAN format validation enforces exact 10-character structure ABCDE1234F")
    void validatePanFormat_enforcesExactStructure() {
        EmployeeDTO invalidPan = dto("Jane Doe", "jane.doe@oryfolks.com");
        invalidPan.setPanNumber("ABCDE1234FRE"); // 11 characters

        assertThatThrownBy(() -> service.createEmployee(invalidPan))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Enter a valid 10-character PAN in the format ABCDE1234F.");
    }

    @Test
    @DisplayName("Bank account format validation enforces 9 to 18 digits")
    void validateBankAccountFormat_enforces9To18Digits() {
        EmployeeDTO shortAcct = dto("Jane Doe", "jane.doe@oryfolks.com");
        shortAcct.setBankAccountNumber("12345"); // < 9 digits

        assertThatThrownBy(() -> service.createEmployee(shortAcct))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Bank account number must contain 9 to 18 digits");
    }

    @Test
    @DisplayName("getEmployeeById: throws ResourceNotFoundException when employee is soft deleted")
    void getEmployeeById_deletedEmployee_throwsNotFound() {
        Employee emp = existing(2L, "deleted@oryfolks.com");
        emp.setIsDeleted(true);
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(emp));

        assertThatThrownBy(() -> service.getEmployeeById(2L))
                .isInstanceOf(com.ofps.exception.ResourceNotFoundException.class)
                .hasMessageContaining("deleted");
    }

    @Test
    @DisplayName("getEmployeeByProfileId: throws ResourceNotFoundException when employee is soft deleted")
    void getEmployeeByProfileId_deletedEmployee_throwsNotFound() {
        Employee emp = existing(2L, "deleted@oryfolks.com");
        emp.setEmployeeId("EMP002");
        emp.setIsDeleted(true);
        when(employeeRepository.findByEmployeeId("EMP002")).thenReturn(Optional.of(emp));

        assertThatThrownBy(() -> service.getEmployeeByProfileId("EMP002"))
                .isInstanceOf(com.ofps.exception.ResourceNotFoundException.class)
                .hasMessageContaining("deleted");
    }

    @Test
    @DisplayName("getDeletedEmployees: returns DELETED status for soft-deleted employees")
    void getDeletedEmployees_returnsStatusDeleted() {
        Employee emp = existing(2L, "deleted@oryfolks.com");
        emp.setStatus("Active");
        emp.setIsDeleted(true);
        when(employeeRepository.findByIsDeletedTrue()).thenReturn(List.of(emp));

        List<EmployeeDTO> result = service.getDeletedEmployees();
        assertThat(result).hasSize(1);
        assertThat(result.get(0).getStatus()).isEqualTo("DELETED");
        assertThat(result.get(0).getIsDeleted()).isTrue();
    }

    // ── updateOwnProfile: a non-Admin's own record — the personal details on My Profile, nothing else ──

    /** A manager's stored record with every kind of field filled in, so "nothing else changed" means something. */
    private Employee storedManager() {
        Employee e = existing(7L, "meera@oryfolks.com");
        e.setName("Meera Manager");
        e.setDepartment("Engineering");
        e.setDesignation("Engineering Manager");
        e.setRole("Engineering Manager");
        e.setStatus("Active");
        e.setSalary(new BigDecimal("100000.00"));
        e.setAnnualCtc(new BigDecimal("1200000.00"));
        e.setVariablePayPct(10.0);
        e.setReportingManager("admin@oryfolks.com");
        e.setEmploymentType("Full-time");
        e.setWorkLocation("Hyderabad");
        e.setWorkState("Telangana");
        e.setNationality("Indian");
        e.setJoinDate(java.time.LocalDate.of(2022, 4, 1));
        e.setProbationEndDate(java.time.LocalDate.of(2022, 10, 1));
        e.setTaxRegime("NEW_REGIME");
        e.setBankName("State Bank");
        e.setBankAccountNumber("604820931756");
        e.setIfscCode("SBIN0001234");
        e.setAccountType("Savings");
        e.setPanNumber("ABCDE1234F");
        e.setAadhaarNumber("284719305648");
        e.setUan("100200300400");
        e.setPfNumber("TS/HYD/0012345");
        e.setEsiNumber("1234567890");
        e.setPhone("9876500001");
        e.setGender("Female");
        e.setDateOfBirth(java.time.LocalDate.of(1985, 6, 15));
        e.setMaritalStatus("Married");
        e.setBloodGroup("O+");
        e.setAddress("10 Old Road");
        e.setEmergencyContactName("Ravi Kumar");
        e.setEmergencyContactPhone("9876500002");
        e.setRelationship("Spouse");
        e.setIsDeleted(false);
        return e;
    }

    /** The properties updateOwnProfile is allowed to write. Everything else on the record must come back identical. */
    private static final String[] PERSONAL_FIELDS = {
        "name", "gender", "dateOfBirth", "phone", "maritalStatus", "bloodGroup", "address",
        "emergencyContactName", "emergencyContactPhone", "relationship", "emergencyContact"
    };

    /** A body that tries to change every personal field, and then everything else too. */
    private EmployeeDTO personalChangesPlusEverythingElse() {
        EmployeeDTO b = new EmployeeDTO();
        b.setName("Meera M Manager");
        b.setGender("Other");
        b.setDateOfBirth(java.time.LocalDate.of(1986, 7, 20));
        b.setPhone("9123456780");
        b.setMaritalStatus("Single");
        b.setBloodGroup("A+");
        b.setAddress("22 New Street");
        b.setEmergencyContactName("Sita Devi");
        b.setEmergencyContactPhone("9123456781");
        b.setRelationship("Mother");
        // not theirs to change:
        b.setEmployeeId("EMP999");
        b.setEmail("renamed@oryfolks.com");
        b.setSalary(200000.0);
        b.setAnnualCtc(2400000.0);
        b.setVariablePayPct(40.0);
        b.setDepartment("Human Resources");
        b.setDesignation("Director");
        b.setRole("Director");
        b.setStatus("Inactive");
        b.setReportingManager("someone.else@oryfolks.com");
        b.setEmploymentType("Contract");
        b.setWorkLocation("Mumbai");
        b.setWorkState("Maharashtra");
        b.setNationality("Other");
        b.setJoinDate(java.time.LocalDate.of(2020, 1, 1));
        b.setProbationEndDate(java.time.LocalDate.of(2030, 1, 1));
        b.setTaxRegime("OLD_REGIME");
        b.setBankName("Other Bank");
        b.setBankAccountNumber("999988887777");
        b.setIfscCode("HDFC0000001");
        b.setAccountType("Current");
        b.setPanNumber("ZZZZZ9999Z");
        b.setAadhaarNumber("111122223333");
        b.setUan("999888777666");
        b.setPfNumber("XX/YYY/000");
        b.setEsiNumber("9999999999");
        b.setIsDeleted(true);
        b.setDeletedBy("mallory");
        return b;
    }

    private Employee savedBy(EmployeeRepository repo) {
        ArgumentCaptor<Employee> saved = ArgumentCaptor.forClass(Employee.class);
        verify(repo).save(saved.capture());
        return saved.getValue();
    }

    @Test
    @DisplayName("updateOwnProfile: writes the personal details")
    void updateOwnProfile_writesThePersonalDetails() {
        when(employeeRepository.findById(7L)).thenReturn(Optional.of(storedManager()));

        EmployeeDTO shown = service.updateOwnProfile(7L, personalChangesPlusEverythingElse());

        Employee e = savedBy(employeeRepository);
        assertThat(e.getName()).isEqualTo("Meera M Manager");
        assertThat(e.getGender()).isEqualTo("Other");
        assertThat(e.getDateOfBirth()).isEqualTo(java.time.LocalDate.of(1986, 7, 20));
        assertThat(e.getPhone()).isEqualTo("9123456780");
        assertThat(e.getMaritalStatus()).isEqualTo("Single");
        assertThat(e.getBloodGroup()).isEqualTo("A+");
        assertThat(e.getAddress()).isEqualTo("22 New Street");
        assertThat(e.getEmergencyContactName()).isEqualTo("Sita Devi");
        assertThat(e.getEmergencyContactPhone()).isEqualTo("9123456781");
        assertThat(e.getRelationship()).isEqualTo("Mother");
        assertThat(shown.getPhone()).isEqualTo("9123456780");
    }

    @Test
    @DisplayName("updateOwnProfile: every other field on the record comes back exactly as stored")
    void updateOwnProfile_leavesEverythingElseExactlyAsStored() {
        when(employeeRepository.findById(7L)).thenReturn(Optional.of(storedManager()));

        service.updateOwnProfile(7L, personalChangesPlusEverythingElse());

        // Pay, rank, status, reporting line, terms, regime, e-mail, ids and the whole bank block:
        // a recursive comparison, so a field added to Employee later is covered without being listed here.
        assertThat(savedBy(employeeRepository)).usingRecursiveComparison()
                .ignoringFields(PERSONAL_FIELDS)
                .isEqualTo(storedManager());
    }

    @Test
    @DisplayName("updateOwnProfile: no salary revision is recorded and the tax regime is not switched")
    void updateOwnProfile_neverRecordsARevisionOrSwitchesTheRegime() {
        when(employeeRepository.findById(7L)).thenReturn(Optional.of(storedManager()));

        // taxRegimeService is not wired in this test: touching it would throw, so a pass also proves it is not called.
        service.updateOwnProfile(7L, personalChangesPlusEverythingElse());

        org.mockito.Mockito.verifyNoInteractions(salaryRevisionService);
    }

    @Test
    @DisplayName("updateOwnProfile: an empty body changes nothing")
    void updateOwnProfile_emptyBodyChangesNothing() {
        when(employeeRepository.findById(7L)).thenReturn(Optional.of(storedManager()));

        service.updateOwnProfile(7L, new EmployeeDTO());

        assertThat(savedBy(employeeRepository)).usingRecursiveComparison().isEqualTo(storedManager());
    }

    @Test
    @DisplayName("updateOwnProfile: text is trimmed before it is checked and stored")
    void updateOwnProfile_trimsText() {
        when(employeeRepository.findById(7L)).thenReturn(Optional.of(storedManager()));

        EmployeeDTO body = new EmployeeDTO();
        body.setName("  Meera Rao  ");
        body.setPhone(" 9123456780 ");
        service.updateOwnProfile(7L, body);

        Employee e = savedBy(employeeRepository);
        assertThat(e.getName()).isEqualTo("Meera Rao");
        assertThat(e.getPhone()).isEqualTo("9123456780");
    }

    @Test
    @DisplayName("updateOwnProfile: the old single-field emergency contact follows the new emergency phone")
    void updateOwnProfile_legacyEmergencyContactFollowsThePhone() {
        Employee stored = storedManager();
        stored.setEmergencyContact(null);
        when(employeeRepository.findById(7L)).thenReturn(Optional.of(stored));

        EmployeeDTO body = new EmployeeDTO();
        body.setEmergencyContactPhone("9123456781");
        service.updateOwnProfile(7L, body);

        assertThat(savedBy(employeeRepository).getEmergencyContact()).isEqualTo("9123456781");
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.CsvSource({
        "phone,12345,10-digit",
        "emergencyContactPhone,98765abcde,letters",
        "bloodGroup,Z+,Blood Group must be one of",
        "name,R2D2,Name",
        "address,<script>,Address may only contain"
    })
    void updateOwnProfile_rejectsABadValue_andSavesNothing(String field, String value, String messagePart) {
        when(employeeRepository.findById(7L)).thenReturn(Optional.of(storedManager()));

        EmployeeDTO body = new EmployeeDTO();
        switch (field) {
            case "phone" -> body.setPhone(value);
            case "emergencyContactPhone" -> body.setEmergencyContactPhone(value);
            case "bloodGroup" -> body.setBloodGroup(value);
            case "name" -> body.setName(value);
            case "address" -> body.setAddress(value);
            default -> throw new IllegalArgumentException(field);
        }

        assertThatThrownBy(() -> service.updateOwnProfile(7L, body))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining(messagePart)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateOwnProfile: a birth date on or after the stored join date is refused")
    void updateOwnProfile_birthDateMustPrecedeTheStoredJoinDate() {
        Employee stored = storedManager();
        stored.setJoinDate(java.time.LocalDate.of(1990, 1, 1));   // long-serving, so only the join-date rule can fire
        when(employeeRepository.findById(7L)).thenReturn(Optional.of(stored));

        EmployeeDTO body = new EmployeeDTO();
        body.setDateOfBirth(java.time.LocalDate.of(1995, 1, 1));

        assertThatThrownBy(() -> service.updateOwnProfile(7L, body))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Join Date must be after Date of Birth");
        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("updateOwnProfile: an unknown employee is reported, nothing is saved")
    void updateOwnProfile_unknownEmployee() {
        assertThatThrownBy(() -> service.updateOwnProfile(404L, new EmployeeDTO()))
                .hasMessage("Employee not found");
        verify(employeeRepository, never()).save(any());
    }

    // ── 2026-12-02: the internship length of an intern ───────────────────────────────────────────────────────

    private EmployeeDTO internDto(Integer months) {
        EmployeeDTO d = dto("New Intern", "new.intern@oryfolks.com");
        d.setEmploymentType("Intern");
        d.setDesignation("Software Intern");
        d.setJoinDate(java.time.LocalDate.of(2026, 11, 2));
        d.setInternshipMonths(months);
        return d;
    }

    @Test
    @DisplayName("a new intern gets a 3 month internship unless another length is chosen, on probation from the date of joining")
    void createEmployee_anInternDefaultsToThreeMonths() {
        EmployeeDTO saved = service.createEmployee(internDto(null));

        assertThat(saved.getInternshipMonths()).isEqualTo(3);
        assertThat(saved.getInternshipEndDate()).isEqualTo(java.time.LocalDate.of(2027, 2, 2));
        java.time.LocalDate end = java.time.LocalDate.of(2027, 5, 2);
        assertThat(saved.getProbationEndDate()).as("probation runs alongside the internship").isEqualTo(end);
        assertThat(saved.getStatus()).isEqualTo(end.isBefore(java.time.LocalDate.now()) ? "Active" : "Probation");
    }

    @Test
    @DisplayName("the chosen length is kept and the end follows the join date; a probation date agreed for an intern is kept")
    void createEmployee_theChosenInternshipLengthIsKept() {
        EmployeeDTO d = internDto(6);
        d.setProbationEndDate(java.time.LocalDate.of(2027, 5, 2));

        EmployeeDTO saved = service.createEmployee(d);

        assertThat(saved.getInternshipMonths()).isEqualTo(6);
        assertThat(saved.getInternshipEndDate()).isEqualTo(java.time.LocalDate.of(2027, 5, 2));
        assertThat(saved.getProbationEndDate()).isEqualTo(java.time.LocalDate.of(2027, 5, 2));
    }

    @Test
    @DisplayName("an intern named only by the designation (the type left as Full-Time) is an intern here too")
    void createEmployee_aDesignationThatNamesAnIntern_isAnIntern() {
        EmployeeDTO d = internDto(null);
        d.setEmploymentType("Full-Time");

        assertThat(service.createEmployee(d).getInternshipMonths()).isEqualTo(3);
    }

    @Test
    @DisplayName("a length the dropdown does not offer is refused, and nothing is stored")
    void createEmployee_anInternshipLengthNotOnTheListIsRefused() {
        assertThatThrownBy(() -> service.createEmployee(internDto(4))).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("An internship can be 1, 2, 3, 6, 9 or 12 months");
        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("someone who is not an intern has no internship, and keeps the usual probation default")
    void createEmployee_aFullTimeEmployeeHasNoInternship() {
        EmployeeDTO d = dto("Asha Rao", "asha@oryfolks.com");
        d.setEmploymentType("Full-Time");
        d.setDesignation("Engineer");
        d.setJoinDate(java.time.LocalDate.now().minusDays(10));
        d.setInternshipMonths(9);

        EmployeeDTO saved = service.createEmployee(d);

        assertThat(saved.getInternshipMonths()).isNull();
        assertThat(saved.getInternshipEndDate()).isNull();
        assertThat(saved.getStatus()).isEqualTo("Probation");
        assertThat(saved.getProbationEndDate()).isNotNull();
    }

    private Employee storedIntern(Integer months) {
        Employee e = existing(2L, "intern@oryfolks.com");
        e.setEmploymentType("Intern");
        e.setDesignation("Intern");
        e.setDepartment("Engineering");
        e.setJoinDate(java.time.LocalDate.of(2026, 11, 2));
        e.setReportingManager("manager@oryfolks.com");
        e.setInternshipMonths(months);
        e.setInternshipEndDate(months == null ? null : java.time.LocalDate.of(2026, 11, 2).plusMonths(months));
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(e));
        return e;
    }

    @Test
    @DisplayName("editing an intern's length moves the end date; a new join date moves it too")
    void updateEmployee_changingTheInternshipLengthOrJoinDateMovesTheEnd() {
        Employee e = storedIntern(3);
        EmployeeDTO patch = new EmployeeDTO();
        patch.setInternshipMonths(9);
        service.updateEmployee(2L, patch);
        assertThat(e.getInternshipMonths()).isEqualTo(9);
        assertThat(e.getInternshipEndDate()).isEqualTo(java.time.LocalDate.of(2027, 8, 2));

        EmployeeDTO moved = new EmployeeDTO();
        moved.setJoinDate(java.time.LocalDate.of(2026, 12, 1));
        service.updateEmployee(2L, moved);
        assertThat(e.getInternshipEndDate()).isEqualTo(java.time.LocalDate.of(2027, 9, 1));
    }

    @Test
    @DisplayName("an existing intern whose length was never recorded stays not recorded until someone chooses one")
    void updateEmployee_anInternWithNoLengthIsNotGivenOne() {
        Employee e = storedIntern(null);
        EmployeeDTO patch = new EmployeeDTO();
        patch.setName("Renamed Intern");

        service.updateEmployee(2L, patch);

        assertThat(e.getInternshipMonths()).isNull();
        assertThat(e.getInternshipEndDate()).isNull();
    }

    @Test
    @DisplayName("an intern who has been made Full-Time keeps the internship as history, and it no longer changes")
    void updateEmployee_aFormerInternKeepsTheInternshipAsHistory() {
        Employee e = storedIntern(3);
        e.setEmploymentType("Full-Time");
        e.setDesignation("Software Engineer");
        EmployeeDTO patch = new EmployeeDTO();
        patch.setInternshipMonths(12);

        service.updateEmployee(2L, patch);

        assertThat(e.getInternshipMonths()).isEqualTo(3);
        assertThat(e.getInternshipEndDate()).isEqualTo(java.time.LocalDate.of(2027, 2, 2));
    }

    // ── 2026-12-02: the probation of a new hire is a length chosen from a list ───────────────────────────────

    private EmployeeDTO hireDto(Integer probationMonths) {
        EmployeeDTO d = dto("New Hire", "new.hire@oryfolks.com");
        d.setEmploymentType("Full-Time");
        d.setDesignation("Software Engineer");
        d.setJoinDate(java.time.LocalDate.now().minusDays(2));
        d.setProbationMonths(probationMonths);
        return d;
    }

    @Test
    @DisplayName("a chosen probation length sets the day it ends from the join date, and the person is on Probation")
    void createEmployee_aChosenProbationLengthSetsTheEnd() {
        EmployeeDTO d = hireDto(3);

        EmployeeDTO saved = service.createEmployee(d);

        assertThat(saved.getProbationEndDate()).isEqualTo(d.getJoinDate().plusMonths(3));
        assertThat(saved.getStatus()).isEqualTo("Probation");
    }

    @Test
    @DisplayName("any length on the list works, 12 months too, and the length chosen wins over a date sent beside it")
    void createEmployee_theChosenLengthWinsOverADate() {
        EmployeeDTO d = hireDto(12);
        d.setProbationEndDate(java.time.LocalDate.now().plusMonths(1));

        EmployeeDTO saved = service.createEmployee(d);

        assertThat(saved.getProbationEndDate()).isEqualTo(d.getJoinDate().plusMonths(12));
    }

    @Test
    @DisplayName("probation not applicable (0) means Active from day one with no probation date, even for a joiner of this week")
    void createEmployee_probationNotApplicableIsActive() {
        EmployeeDTO saved = service.createEmployee(hireDto(0));

        assertThat(saved.getStatus()).isEqualTo("Active");
        assertThat(saved.getProbationEndDate()).isNull();
    }

    @Test
    @DisplayName("a probation length that is not on the list is refused, and nothing is saved")
    void createEmployee_aProbationLengthNotOnTheListIsRefused() {
        assertThatThrownBy(() -> service.createEmployee(hireDto(4)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Probation can be not applicable, 1, 2, 3, 6, 9 or 12 months");
        verify(employeeRepository, never()).save(any());
    }

    @Test
    @DisplayName("a length that has already run out by the join date leaves the person Active, with the end date kept")
    void createEmployee_aProbationThatIsAlreadyOverIsActive() {
        EmployeeDTO d = hireDto(1);
        d.setJoinDate(java.time.LocalDate.now().minusMonths(3));

        EmployeeDTO saved = service.createEmployee(d);

        assertThat(saved.getStatus()).isEqualTo("Active");
        assertThat(saved.getProbationEndDate()).isEqualTo(d.getJoinDate().plusMonths(1));
    }

    @Test
    @DisplayName("no length sent (bulk creation, an older caller) keeps the date sent, or the company default")
    void createEmployee_noLengthKeepsTheOldBehaviour() {
        EmployeeDTO withDate = hireDto(null);
        withDate.setProbationEndDate(java.time.LocalDate.now().plusMonths(2));
        assertThat(service.createEmployee(withDate).getProbationEndDate()).isEqualTo(withDate.getProbationEndDate());

        EmployeeDTO plain = hireDto(null);
        plain.setEmail("plain.hire@oryfolks.com");
        assertThat(service.createEmployee(plain).getProbationEndDate()).isEqualTo(plain.getJoinDate().plusMonths(6));
    }

    @Test
    @DisplayName("an intern's probation runs from the date of joining, for the length chosen")
    void createEmployee_anInternsProbationRunsFromJoining() {
        EmployeeDTO d = internDto(null);
        d.setProbationMonths(9);

        EmployeeDTO saved = service.createEmployee(d);

        assertThat(saved.getProbationEndDate()).isEqualTo(java.time.LocalDate.of(2027, 8, 2));
        assertThat(saved.getProbationMonths()).isEqualTo(9);
    }

    @Test
    @DisplayName("the role and Monthly Gross after the internship are kept for an intern")
    void createEmployee_keepsTheFullTimeTerms() {
        EmployeeDTO d = internDto(null);
        d.setFullTimeDesignation("  Software Engineer ");
        d.setFullTimeMonthlyGross(40000.0);

        EmployeeDTO saved = service.createEmployee(d);

        assertThat(saved.getFullTimeDesignation()).isEqualTo("Software Engineer");
        assertThat(saved.getFullTimeMonthlyGross()).isEqualTo(40000.0);
    }

    @Test
    @DisplayName("half a pair, an intern title, paise or a pay cut after the internship is refused; a non-intern's terms are ignored")
    void createEmployee_refusesBadFullTimeTerms() {
        Object[][] bad = { {"Software Engineer", null}, {null, 40000.0}, {"Senior Intern", 40000.0},
                {"Software Engineer", 40000.5}, {"Software Engineer", 1.0} };
        for (Object[] terms : bad) {
            EmployeeDTO d = internDto(null);
            d.setSalary(15000.0);
            d.setAnnualCtc(180000.0);
            d.setFullTimeDesignation((String) terms[0]);
            d.setFullTimeMonthlyGross((Double) terms[1]);
            assertThatThrownBy(() -> service.createEmployee(d)).as("%s / %s", terms[0], terms[1])
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        }
        EmployeeDTO plain = hireDto(null);
        plain.setFullTimeDesignation("Software Engineer");
        plain.setFullTimeMonthlyGross(40000.0);
        assertThat(service.createEmployee(plain).getFullTimeDesignation()).isNull();
    }

    @Test
    @DisplayName("the length is only used to work out the end: the record does not keep a length that a later date edit would contradict")
    void createEmployee_theLengthIsNotKept() {
        assertThat(service.createEmployee(hireDto(9)).getProbationMonths()).isNull();
    }

    // ── 2026-12-02: a probation length chosen in Edit Employee ───────────────────────────────────────────────

    private Employee storedHire(String status, java.time.LocalDate probationEnd) {
        Employee e = existing(2L, "hire@oryfolks.com");
        e.setEmploymentType("Full-Time");
        e.setDesignation("Software Engineer");
        e.setDepartment("Engineering");
        e.setReportingManager("manager@oryfolks.com");
        e.setJoinDate(java.time.LocalDate.of(2026, 11, 2));
        e.setStatus(status);
        e.setProbationEndDate(probationEnd);
        when(employeeRepository.findById(2L)).thenReturn(Optional.of(e));
        return e;
    }

    private EmployeeDTO probationPatch(Integer months) {
        EmployeeDTO p = new EmployeeDTO();
        p.setProbationMonths(months);
        return p;
    }

    @Test
    @DisplayName("editing: a chosen probation length moves the end to that long after the join date")
    void updateEmployee_aChosenProbationLengthMovesTheEnd() {
        Employee e = storedHire("Probation", java.time.LocalDate.of(2027, 5, 2));

        service.updateEmployee(2L, probationPatch(12));

        assertThat(e.getProbationEndDate()).isEqualTo(java.time.LocalDate.of(2027, 11, 2));
        assertThat(e.getStatus()).isEqualTo("Probation");
    }

    @Test
    @DisplayName("editing: the length counts from the join date sent in the same edit")
    void updateEmployee_theLengthCountsFromTheNewJoinDate() {
        Employee e = storedHire("Probation", java.time.LocalDate.of(2027, 5, 2));
        EmployeeDTO p = probationPatch(3);
        p.setJoinDate(java.time.LocalDate.of(2026, 12, 1));

        service.updateEmployee(2L, p);

        assertThat(e.getProbationEndDate()).isEqualTo(java.time.LocalDate.of(2027, 3, 1));
    }

    @Test
    @DisplayName("editing: not applicable clears the end, and someone on Probation becomes Active")
    void updateEmployee_notApplicableClearsTheEndAndEndsProbation() {
        Employee e = storedHire("Probation", java.time.LocalDate.of(2027, 5, 2));

        service.updateEmployee(2L, probationPatch(0));

        assertThat(e.getProbationEndDate()).isNull();
        assertThat(e.getStatus()).isEqualTo("Active");
    }

    @Test
    @DisplayName("editing: not applicable leaves any other status alone")
    void updateEmployee_notApplicableKeepsAnotherStatus() {
        Employee e = storedHire("On Leave", java.time.LocalDate.of(2027, 5, 2));

        service.updateEmployee(2L, probationPatch(0));

        assertThat(e.getProbationEndDate()).isNull();
        assertThat(e.getStatus()).isEqualTo("On Leave");
    }

    @Test
    @DisplayName("editing: a length sent back unchanged leaves the end alone (a former intern's probation does not count from the join date)")
    void updateEmployee_aLengthSentBackUnchangedLeavesTheEnd() {
        Employee e = storedHire("Probation", java.time.LocalDate.of(2027, 2, 21));
        e.setProbationMonths(6);   // set when they were made Full-Time

        service.updateEmployee(2L, probationPatch(6));

        assertThat(e.getProbationEndDate()).isEqualTo(java.time.LocalDate.of(2027, 2, 21));
    }

    @Test
    @DisplayName("editing: no length sent leaves the end alone")
    void updateEmployee_noLengthLeavesTheEnd() {
        Employee e = storedHire("Probation", java.time.LocalDate.of(2027, 3, 15));
        EmployeeDTO p = new EmployeeDTO();
        p.setName("Renamed Person");

        service.updateEmployee(2L, p);

        assertThat(e.getProbationEndDate()).isEqualTo(java.time.LocalDate.of(2027, 3, 15));
    }

    @Test
    @DisplayName("editing: an intern's probation length sets the end from the date of joining")
    void updateEmployee_anInternsProbationCountsFromJoining() {
        Employee e = storedIntern(3);

        service.updateEmployee(2L, probationPatch(6));

        assertThat(e.getProbationEndDate()).isEqualTo(java.time.LocalDate.of(2027, 5, 2));
        assertThat(e.getProbationMonths()).isEqualTo(6);
    }

    @Test
    @DisplayName("editing: a length that is not on the list is refused, and nothing is saved")
    void updateEmployee_aLengthNotOnTheListIsRefused() {
        storedHire("Probation", java.time.LocalDate.of(2027, 5, 2));

        assertThatThrownBy(() -> service.updateEmployee(2L, probationPatch(4)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Probation can be not applicable, 1, 2, 3, 6, 9 or 12 months");
        verify(employeeRepository, never()).save(any());
    }
}
