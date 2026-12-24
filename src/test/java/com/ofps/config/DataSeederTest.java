package com.ofps.config;

import com.ofps.model.Employee;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.AuthService;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Regression coverage for the DataSeeder bug found while testing Reports & Compliance
 * (2026-08-21): upsertRealEmployee() ran unconditionally on every boot and reset a
 * soft-deleted seed employee's status/isDeleted back to Active/false without touching
 * deletedAt/deletedBy, silently un-deleting an admin's soft-delete action and leaving an
 * inconsistent record (isDeleted=false with deletedAt still populated). That corrupted
 * "current" employee state is what then leaked into the PT/PF/TDS/Payroll-Summary reports.
 */
class DataSeederTest {

    private EmployeeRepository employeeRepository;
    private DataSeeder seeder;

    private void wire(Employee existing) {
        employeeRepository = mock(EmployeeRepository.class);
        when(employeeRepository.findByEmployeeId(anyString())).thenReturn(Optional.ofNullable(existing));
        when(employeeRepository.findByEmail(anyString())).thenReturn(Optional.ofNullable(existing));
        when(employeeRepository.save(any(Employee.class))).thenAnswer(i -> i.getArgument(0));

        UserRepository userRepository = mock(UserRepository.class);
        when(userRepository.findByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());
        when(userRepository.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.empty());

        PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
        when(passwordEncoder.encode(anyString())).thenReturn("hashed");

        seeder = new DataSeeder();
        ReflectionTestUtils.setField(seeder, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(seeder, "userRepository", userRepository);
        ReflectionTestUtils.setField(seeder, "passwordEncoder", passwordEncoder);
    }

    private void upsertEmp2024005(Employee existing) {
        wire(existing);
        seeder.upsertRealEmployee("EMP-2024-005", "Neelakant Chandrasekhar Ullagaddi", "u.neelakant@oryfolks.com",
                "Male", "B+", java.time.LocalDate.of(1991, 11, 9), java.time.LocalDate.of(2023, 3, 20),
                "Sales", "Sales Manager", 80000.0, 960000.0, "NEW_REGIME", "Married",
                "9701055667", "EMKPK5678E", "786789012345", "AP/NLR/0011227/005", "100200300405",
                "HDFC Bank", "50100234567805", "HDFC0001234", "Savings",
                "12-7-330, Santhapet, Nellore, Andhra Pradesh - 524001",
                "Ayesha Kareem", "9701099005", "Spouse");
    }

    @Test
    void softDeletedEmployee_isNotResurrectedOnReseed() {
        LocalDateTime deletedAt = LocalDateTime.of(2026, 7, 14, 3, 58, 15);
        Employee existing = new Employee();
        existing.setEmployeeId("EMP-2024-005");
        existing.setEmail("u.neelakant@oryfolks.com");
        existing.setIsDeleted(true);
        existing.setStatus("Deleted");
        existing.setDeletedAt(deletedAt);
        existing.setDeletedBy("admin");

        upsertEmp2024005(existing);

        assertThat(existing.getIsDeleted()).as("isDeleted must stay true for a soft-deleted employee").isTrue();
        assertThat(existing.getStatus()).as("status must stay Deleted, not be reset to Active").isEqualTo("Deleted");
        assertThat(existing.getDeletedAt()).isEqualTo(deletedAt);
        assertThat(existing.getDeletedBy()).isEqualTo("admin");
        // Descriptive fields still resync as normal (idempotent upsert is otherwise unchanged).
        assertThat(existing.getDepartment()).isEqualTo("Sales");
    }

    @Test
    void activeEmployee_staysActive() {
        Employee existing = new Employee();
        existing.setEmployeeId("EMP-2024-005");
        existing.setEmail("u.neelakant@oryfolks.com");
        existing.setIsDeleted(false);
        existing.setStatus("Active");

        upsertEmp2024005(existing);

        assertThat(existing.getIsDeleted()).isFalse();
        assertThat(existing.getStatus()).isEqualTo("Active");
    }

    @Test
    void newEmployee_isSeededAsActive() {
        upsertEmp2024005(null);

        // save() is invoked with the freshly-created employee; capture via mock args.
        org.mockito.ArgumentCaptor<Employee> captor = org.mockito.ArgumentCaptor.forClass(Employee.class);
        org.mockito.Mockito.verify(employeeRepository).save(captor.capture());
        Employee saved = captor.getValue();

        assertThat(saved.getIsDeleted()).isFalse();
        assertThat(saved.getStatus()).isEqualTo("Active");
    }

    // ── the profile fields are HR's after the first seed ─────────────────────────────────────────────────────────────
    // upsertRealEmployee used to write the seed's name, department, designation, contact details, PAN, Aadhaar, PF/UAN, bank
    // account and IFSC onto each real employee on every start, so a corrected bank account, a new PAN or a transfer was undone
    // by the next restart or deploy.

    /** An existing EMP-2024-005 in which HR has changed every field the seeder used to rewrite, and every one differs from the seed. */
    private Employee employeeEditedByHr() {
        Employee e = new Employee();
        e.setEmployeeId("EMP-2024-005");
        e.setEmail("u.neelakant@oryfolks.com");
        e.setName("Neelakant C. Ullagaddi");
        e.setDesignation("Regional Sales Head");
        e.setRole("Regional Sales Head");
        e.setDepartment("Management");
        e.setSalary(new java.math.BigDecimal("90000.00"));
        e.setAnnualCtc(new java.math.BigDecimal("1080000.00"));
        e.setStatus("Inactive");
        e.setEmploymentType("Contract");
        e.setJoinDate(java.time.LocalDate.of(2022, 4, 4));
        e.setGender("Female");
        e.setBloodGroup("O-");
        e.setDateOfBirth(java.time.LocalDate.of(1990, 1, 2));
        e.setPhone("9000011111");
        e.setMaritalStatus("Single");
        e.setNationality("Nepali");
        e.setAddress("HR-corrected address, Kavali");
        e.setPanNumber("ZZZZZ9999Z");
        e.setAadhaarNumber("111122223333");
        e.setPfNumber("AP/KVL/0000001/009");
        e.setUan("100000000001");
        e.setBankName("State Bank of India");
        e.setBankAccountNumber("30000000000001");
        e.setIfscCode("SBIN0000001");
        e.setAccountType("Current");
        e.setTaxRegime("OLD_REGIME");
        e.setWorkLocation("Hyderabad");
        e.setWorkState("Telangana");
        e.setReportingManager("manager2@oryfolks.com");
        e.setEmergencyContact("9000022222");
        e.setEmergencyContactName("HR-corrected contact");
        e.setEmergencyContactPhone("9000022222");
        e.setRelationship("Sibling");
        e.setIsDeleted(false);
        return e;
    }

    @Test
    void seededProfile_onlyForANewEmployeeOrAFieldWithNothingInIt() {
        assertThat(DataSeeder.seededProfile(true, "HR's value", "seed")).isEqualTo("seed");
        assertThat(DataSeeder.seededProfile(false, null, "seed")).isEqualTo("seed");
        assertThat(DataSeeder.seededProfile(false, "", "seed")).isEqualTo("seed");
        assertThat(DataSeeder.seededProfile(false, "   ", "seed")).isEqualTo("seed");
        assertThat(DataSeeder.seededProfile(false, "HR's value", "seed")).isEqualTo("HR's value");
        assertThat(DataSeeder.seededProfile(false, " kept as typed ", "seed")).as("not trimmed or normalised").isEqualTo(" kept as typed ");

        java.time.LocalDate stored = java.time.LocalDate.of(2020, 1, 2);
        java.time.LocalDate seeded = java.time.LocalDate.of(2023, 3, 20);
        assertThat(DataSeeder.seededProfile(false, stored, seeded)).isEqualTo(stored);
        assertThat(DataSeeder.seededProfile(false, null, seeded)).isEqualTo(seeded);
        assertThat(DataSeeder.seededProfile(true, stored, seeded)).isEqualTo(seeded);
    }

    @Test
    void anExistingEmployee_isLeftExactlyAsHrHasIt() {
        Employee existing = employeeEditedByHr();

        upsertEmp2024005(existing);

        // Every field the upsert touches is filled and differs from the seed, so nothing at all may change. A field added to the
        // upsert later that is written unconditionally fails here, naming the field.
        assertThat(existing).usingRecursiveComparison().isEqualTo(employeeEditedByHr());
    }

    @Test
    void theBankDetailsPanAndDepartmentAreNamedBecauseTheyAreTheOnesThatMatterMost() {
        Employee existing = employeeEditedByHr();

        upsertEmp2024005(existing);

        assertThat(existing.getBankAccountNumber()).isEqualTo("30000000000001");
        assertThat(existing.getIfscCode()).isEqualTo("SBIN0000001");
        assertThat(existing.getBankName()).isEqualTo("State Bank of India");
        assertThat(existing.getPanNumber()).isEqualTo("ZZZZZ9999Z");
        assertThat(existing.getAadhaarNumber()).isEqualTo("111122223333");
        assertThat(existing.getDepartment()).as("a transfer made by HR").isEqualTo("Management");
        assertThat(existing.getDesignation()).as("a promotion made by HR").isEqualTo("Regional Sales Head");
        assertThat(existing.getStatus()).as("an employee HR marked Inactive is not reactivated by a restart").isEqualTo("Inactive");
    }

    @Test
    void anExistingEmployee_hasOnlyTheBlankFieldsFilled() {
        Employee existing = employeeEditedByHr();
        existing.setPanNumber("");
        existing.setBankAccountNumber(null);
        existing.setIfscCode("   ");
        existing.setJoinDate(null);

        upsertEmp2024005(existing);

        assertThat(existing.getPanNumber()).as("blank, so filled").isEqualTo("EMKPK5678E");
        assertThat(existing.getBankAccountNumber()).as("null, so filled").isEqualTo("50100234567805");
        assertThat(existing.getIfscCode()).as("whitespace only, so filled").isEqualTo("HDFC0001234");
        assertThat(existing.getJoinDate()).as("no date, so filled").isEqualTo(java.time.LocalDate.of(2023, 3, 20));
        assertThat(existing.getBankName()).as("the rest is still HR's").isEqualTo("State Bank of India");
        assertThat(existing.getDepartment()).isEqualTo("Management");
    }

    @Test
    void aNewEmployee_getsTheWholeSeed() {
        upsertEmp2024005(null);

        org.mockito.ArgumentCaptor<Employee> captor = org.mockito.ArgumentCaptor.forClass(Employee.class);
        org.mockito.Mockito.verify(employeeRepository).save(captor.capture());
        Employee saved = captor.getValue();

        assertThat(saved.getName()).isEqualTo("Neelakant Chandrasekhar Ullagaddi");
        assertThat(saved.getDepartment()).isEqualTo("Sales");
        assertThat(saved.getDesignation()).isEqualTo("Sales Manager");
        assertThat(saved.getRole()).isEqualTo("Sales Manager");
        assertThat(saved.getPanNumber()).isEqualTo("EMKPK5678E");
        assertThat(saved.getAadhaarNumber()).isEqualTo("786789012345");
        assertThat(saved.getBankName()).isEqualTo("HDFC Bank");
        assertThat(saved.getBankAccountNumber()).isEqualTo("50100234567805");
        assertThat(saved.getIfscCode()).isEqualTo("HDFC0001234");
        assertThat(saved.getAccountType()).isEqualTo("Savings");
        assertThat(saved.getPhone()).isEqualTo("9701055667");
        assertThat(saved.getJoinDate()).isEqualTo(java.time.LocalDate.of(2023, 3, 20));
        assertThat(saved.getNationality()).isEqualTo("Indian");
        assertThat(saved.getWorkLocation()).isEqualTo("Nellore");
        assertThat(saved.getWorkState()).isEqualTo("Andhra Pradesh");
        assertThat(saved.getEmergencyContactName()).isEqualTo("Ayesha Kareem");
        assertThat(saved.getRelationship()).isEqualTo("Spouse");
    }

    // ── BuG-003: the seeder used to write "Full-Time" onto every seeded employee on every start ─────────────────

    private void upsertManisha(Employee existing) {
        wire(existing);
        seeder.upsertRealEmployee("EMP-2026-001", "Manisha Bathala", "b.manisha@oryfolks.com",
                "Female", "O+", java.time.LocalDate.of(2003, 5, 12), java.time.LocalDate.of(2026, 8, 1),
                "Engineering", "Intern", 15000.0, 180000.0, "NEW_REGIME", "Single",
                "9701055668", "GHRPB7890G", "786789012346", "AP/NLR/0011228/006", "100200300406",
                "HDFC Bank", "50100234567806", "HDFC0001234", "Savings",
                "7-2-14, Ramalingapuram, Nellore, Andhra Pradesh - 524002",
                "Lakshmi Bathala", "9701099006", "Mother");
    }

    @Test
    void anEmploymentTypeHrChoseIsNotResetToFullTimeOnReseed() {
        Employee existing = new Employee();
        existing.setEmployeeId("EMP-2026-001");
        existing.setEmail("b.manisha@oryfolks.com");
        existing.setEmploymentType("Intern");

        upsertManisha(existing);

        assertThat(existing.getEmploymentType()).isEqualTo("Intern");   // used to be overwritten with Full-Time every start
        assertThat(existing.getDepartment()).isEqualTo("Engineering");   // the rest of the profile still resyncs
    }

    @Test
    void aNewEmployeeIsSeededWithTheTypeThatFitsTheirDesignation() {
        upsertManisha(null);
        org.mockito.ArgumentCaptor<Employee> intern = org.mockito.ArgumentCaptor.forClass(Employee.class);
        org.mockito.Mockito.verify(employeeRepository).save(intern.capture());
        assertThat(intern.getValue().getEmploymentType()).isEqualTo("Intern");

        upsertEmp2024005(null);
        org.mockito.ArgumentCaptor<Employee> manager = org.mockito.ArgumentCaptor.forClass(Employee.class);
        org.mockito.Mockito.verify(employeeRepository).save(manager.capture());
        assertThat(manager.getValue().getEmploymentType()).isEqualTo("Full-Time");
    }

    @Test
    void seededEmploymentType_onlyForANewEmployeeOrOneWithNone() {
        assertThat(DataSeeder.seededEmploymentType(true, null, "Intern")).isEqualTo("Intern");
        assertThat(DataSeeder.seededEmploymentType(true, "Contract", "Sales Manager")).isEqualTo("Full-Time");
        assertThat(DataSeeder.seededEmploymentType(false, null, "Intern")).isEqualTo("Intern");
        assertThat(DataSeeder.seededEmploymentType(false, "  ", "Sales Manager")).isEqualTo("Full-Time");
        // an existing employee's stored type is HR's, whatever the designation says
        assertThat(DataSeeder.seededEmploymentType(false, "Contract", "Intern")).isEqualTo("Contract");
        assertThat(DataSeeder.seededEmploymentType(false, "Full-Time", "Sales Manager")).isEqualTo("Full-Time");
    }

    @Test
    void historyBackfill_neverInventsMonthsAfterTheLatestPaidRun() {
        wire(null);
        Employee emp = new Employee();
        emp.setEmployeeId("EMP-2024-005");
        emp.setJoinDate(java.time.LocalDate.of(2026, 6, 1));
        emp.setSalary(com.ofps.common.Money.of(new java.math.BigDecimal("80000")));
        when(employeeRepository.findByEmployeeId("EMP-2024-005")).thenReturn(Optional.of(emp));

        com.ofps.model.PayrollRun paidAug = new com.ofps.model.PayrollRun();
        paidAug.setStatus(com.ofps.model.PayrollRunStatus.PAID);
        paidAug.setCycleEnd(java.time.LocalDate.of(2026, 8, 20));
        com.ofps.model.PayrollRun draftSep = new com.ofps.model.PayrollRun();
        draftSep.setStatus(com.ofps.model.PayrollRunStatus.DRAFT);
        draftSep.setCycleEnd(java.time.LocalDate.of(2026, 9, 20));
        com.ofps.repository.PayrollRunRepository runs = mock(com.ofps.repository.PayrollRunRepository.class);
        when(runs.findAll()).thenReturn(java.util.List.of(paidAug, draftSep));
        com.ofps.repository.PayslipRepository slips = mock(com.ofps.repository.PayslipRepository.class);
        when(slips.findByEmployeeIdAndMonthAndYear(anyString(), anyString(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(Optional.of(new com.ofps.model.Payslip()));
        ReflectionTestUtils.setField(seeder, "payrollRunRepository", runs);
        ReflectionTestUtils.setField(seeder, "payslipRepository", slips);

        ReflectionTestUtils.invokeMethod(seeder, "backfillEmployeeHistory", "EMP-2024-005");

        org.mockito.Mockito.verify(slips).findByEmployeeIdAndMonthAndYear("EMP-2024-005", "August", 2026);
        org.mockito.Mockito.verify(slips, org.mockito.Mockito.never())
                .findByEmployeeIdAndMonthAndYear("EMP-2024-005", "September", 2026);
    }

    @Test
    void historyBackfill_leavesMonthsOwnedByAPaidRunAlone() {
        wire(null);
        Employee emp = new Employee();
        emp.setEmployeeId("EMP-2024-005");
        emp.setJoinDate(java.time.LocalDate.of(2026, 6, 1));
        emp.setSalary(com.ofps.common.Money.of(new java.math.BigDecimal("80000")));
        when(employeeRepository.findByEmployeeId("EMP-2024-005")).thenReturn(Optional.of(emp));

        com.ofps.model.PayrollRun paidJul = new com.ofps.model.PayrollRun();
        paidJul.setStatus(com.ofps.model.PayrollRunStatus.PAID);
        paidJul.setMonth("July");
        paidJul.setYear(2026);
        paidJul.setCycleEnd(java.time.LocalDate.of(2026, 7, 20));
        com.ofps.repository.PayrollRunRepository runs = mock(com.ofps.repository.PayrollRunRepository.class);
        when(runs.findAll()).thenReturn(java.util.List.of(paidJul));
        com.ofps.repository.PayslipRepository slips = mock(com.ofps.repository.PayslipRepository.class);
        when(slips.findByEmployeeIdAndMonthAndYear(anyString(), anyString(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(Optional.of(new com.ofps.model.Payslip()));
        ReflectionTestUtils.setField(seeder, "payrollRunRepository", runs);
        ReflectionTestUtils.setField(seeder, "payslipRepository", slips);

        ReflectionTestUtils.invokeMethod(seeder, "backfillEmployeeHistory", "EMP-2024-005");

        org.mockito.Mockito.verify(slips).findByEmployeeIdAndMonthAndYear("EMP-2024-005", "June", 2026);
        org.mockito.Mockito.verify(slips, org.mockito.Mockito.never())
                .findByEmployeeIdAndMonthAndYear("EMP-2024-005", "July", 2026);
    }

    /** Seen on a copy of the server: September being run again while October was already paid, and August deleted. A restart
     *  must not invent payslips for either: from the first run on, months come from payroll. */
    @Test
    void historyBackfill_inventsNothingFromTheFirstPayrollRunOn() {
        wire(null);
        Employee emp = new Employee();
        emp.setEmployeeId("EMP-2024-005");
        emp.setJoinDate(java.time.LocalDate.of(2026, 5, 1));
        emp.setSalary(com.ofps.common.Money.of(new java.math.BigDecimal("80000")));
        when(employeeRepository.findByEmployeeId("EMP-2024-005")).thenReturn(Optional.of(emp));

        com.ofps.repository.PayrollRunRepository runs = mock(com.ofps.repository.PayrollRunRepository.class);
        when(runs.findAll()).thenReturn(java.util.List.of(
                run("July", 7, com.ofps.model.PayrollRunStatus.PAID),
                run("September", 9, com.ofps.model.PayrollRunStatus.MANAGER_REVIEW),
                run("October", 10, com.ofps.model.PayrollRunStatus.PAID)));     // August has no run at all
        com.ofps.repository.PayslipRepository slips = mock(com.ofps.repository.PayslipRepository.class);
        when(slips.findByEmployeeIdAndMonthAndYear(anyString(), anyString(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(Optional.of(new com.ofps.model.Payslip()));
        ReflectionTestUtils.setField(seeder, "payrollRunRepository", runs);
        ReflectionTestUtils.setField(seeder, "payslipRepository", slips);

        ReflectionTestUtils.invokeMethod(seeder, "backfillEmployeeHistory", "EMP-2024-005");

        org.mockito.ArgumentCaptor<String> months = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(slips, org.mockito.Mockito.atLeastOnce()).findByEmployeeIdAndMonthAndYear(
                org.mockito.ArgumentMatchers.eq("EMP-2024-005"), months.capture(), org.mockito.ArgumentMatchers.anyInt());
        org.assertj.core.api.Assertions.assertThat(months.getAllValues()).containsExactly("May", "June");
    }

    /** Found 2026-12-08: Priya Sharma, Arjun Reddy and Meena Iyer were imported on 2026-12-07 with join dates in 2021-2024. They
     *  were never paid outside OFPS, so a restart must not give them a made-up payslip history: only the seeder's own people get one. */
    @Test
    void historyBackfill_isOnlyForTheSeedersOwnEmployees_neverForAnImportedOne() {
        wire(null);
        com.ofps.repository.PayrollRunRepository runs = mock(com.ofps.repository.PayrollRunRepository.class);
        when(runs.findAll()).thenReturn(java.util.List.of());
        com.ofps.repository.PayslipRepository slips = mock(com.ofps.repository.PayslipRepository.class);
        ReflectionTestUtils.setField(seeder, "payrollRunRepository", runs);
        ReflectionTestUtils.setField(seeder, "payslipRepository", slips);

        seeder.seedHistoricalPayrollForRealEmployees();

        org.mockito.ArgumentCaptor<String> asked = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(employeeRepository, org.mockito.Mockito.atLeastOnce()).findByEmployeeId(asked.capture());
        org.assertj.core.api.Assertions.assertThat(asked.getAllValues())
                .containsExactlyElementsOf(DataSeeder.SEEDED_EMPLOYEE_IDS)
                .doesNotContain("EMP002", "EMP003", "EMP004");
        org.mockito.Mockito.verify(employeeRepository, never()).findAll();
    }

    private static com.ofps.model.PayrollRun run(String month, int number, com.ofps.model.PayrollRunStatus status) {
        com.ofps.model.PayrollRun run = new com.ofps.model.PayrollRun();
        run.setMonth(month);
        run.setYear(2026);
        run.setStatus(status);
        run.setCycleEnd(java.time.LocalDate.of(2026, number, 20));
        return run;
    }

    // ── the tax regime is HR's after the first seed ──────────────────────────────────────────────────────────
    // An approved switch (or an HR override) is a recorded, timestamped change. The seeder used to write its own regime back on
    // every start, so each deploy turned a switched employee back and left the history, the declaration and the screens
    // saying one regime while payroll used the other ("You are already on the New Regime" for someone shown as Old).

    @Test
    void aRegimeHrSwitchedIsNotResetToTheSeededOneOnReseed() {
        Employee existing = new Employee();
        existing.setEmployeeId("EMP-2024-005");
        existing.setEmail("u.neelakant@oryfolks.com");
        existing.setTaxRegime("OLD_REGIME");              // HR switched him; the seeder's value for him is NEW_REGIME

        upsertEmp2024005(existing);

        assertThat(existing.getTaxRegime()).isEqualTo("OLD_REGIME");
        assertThat(existing.getDepartment()).as("the rest of the profile still resyncs").isEqualTo("Sales");
    }

    @Test
    void aLegacyRegimeTextIsLeftAloneToo() {
        Employee existing = new Employee();
        existing.setEmployeeId("EMP-2024-005");
        existing.setEmail("u.neelakant@oryfolks.com");
        existing.setTaxRegime("Old");                     // typed on the employee form long ago: HR decides what to do with it

        upsertEmp2024005(existing);

        assertThat(existing.getTaxRegime()).isEqualTo("Old");
    }

    @Test
    void anEmployeeWithoutARegimeGetsTheSeededOne_andANewEmployeeToo() {
        for (String none : new String[]{null, "", "   "}) {
            Employee existing = new Employee();
            existing.setEmployeeId("EMP-2024-005");
            existing.setEmail("u.neelakant@oryfolks.com");
            existing.setTaxRegime(none);
            upsertEmp2024005(existing);
            assertThat(existing.getTaxRegime()).as("stored: '" + none + "'").isEqualTo("NEW_REGIME");
        }

        upsertEmp2024005(null);
        org.mockito.ArgumentCaptor<Employee> captor = org.mockito.ArgumentCaptor.forClass(Employee.class);
        org.mockito.Mockito.verify(employeeRepository).save(captor.capture());
        assertThat(captor.getValue().getTaxRegime()).isEqualTo("NEW_REGIME");
    }

    @Test
    void shouldSeedRegime_onlyForANewEmployeeOrOneWithNone() {
        assertThat(DataSeeder.shouldSeedRegime(true, "OLD_REGIME")).isTrue();
        assertThat(DataSeeder.shouldSeedRegime(true, null)).isTrue();
        assertThat(DataSeeder.shouldSeedRegime(false, null)).isTrue();
        assertThat(DataSeeder.shouldSeedRegime(false, " ")).isTrue();
        assertThat(DataSeeder.shouldSeedRegime(false, "OLD_REGIME")).isFalse();
        assertThat(DataSeeder.shouldSeedRegime(false, "NEW_REGIME")).isFalse();
        assertThat(DataSeeder.shouldSeedRegime(false, "Old")).isFalse();
    }

    // ── the reporting manager is HR's after the first seed ───────────────────────────────────────────────────
    // The seeder used to write manager@oryfolks.com back on every start, so a second manager's team (or any reassignment HR
    // made) emptied itself at the next restart or deploy and that manager's Team / Team Payslips screens went blank again.

    @Test
    void aReportingManagerHrAssignedIsNotResetOnReseed() {
        Employee existing = new Employee();
        existing.setEmployeeId("EMP-2024-005");
        existing.setEmail("u.neelakant@oryfolks.com");
        existing.setReportingManager("manager2@oryfolks.com");   // HR moved him; the seeder's value for him is manager@

        upsertEmp2024005(existing);

        assertThat(existing.getReportingManager()).isEqualTo("manager2@oryfolks.com");
        assertThat(existing.getDepartment()).as("the rest of the profile still resyncs").isEqualTo("Sales");
    }

    @Test
    void anEmployeeWithoutAReportingManagerGetsTheSeededOne_andANewEmployeeToo() {
        for (String none : new String[]{null, "", "   "}) {
            Employee existing = new Employee();
            existing.setEmployeeId("EMP-2024-005");
            existing.setEmail("u.neelakant@oryfolks.com");
            existing.setReportingManager(none);
            upsertEmp2024005(existing);
            assertThat(existing.getReportingManager()).as("stored: '" + none + "'").isEqualTo("manager@oryfolks.com");
        }

        upsertEmp2024005(null);
        org.mockito.ArgumentCaptor<Employee> captor = org.mockito.ArgumentCaptor.forClass(Employee.class);
        org.mockito.Mockito.verify(employeeRepository).save(captor.capture());
        assertThat(captor.getValue().getReportingManager()).isEqualTo("manager@oryfolks.com");
    }

    @Test
    void shouldSeedReportingManager_onlyForANewEmployeeOrOneWithNone() {
        assertThat(DataSeeder.shouldSeedReportingManager(true, "manager2@oryfolks.com")).isTrue();
        assertThat(DataSeeder.shouldSeedReportingManager(true, null)).isTrue();
        assertThat(DataSeeder.shouldSeedReportingManager(false, null)).isTrue();
        assertThat(DataSeeder.shouldSeedReportingManager(false, " ")).isTrue();
        assertThat(DataSeeder.shouldSeedReportingManager(false, "manager@oryfolks.com")).isFalse();
        assertThat(DataSeeder.shouldSeedReportingManager(false, "manager2@oryfolks.com")).isFalse();
        assertThat(DataSeeder.shouldSeedReportingManager(false, "Rahul Ravula")).isFalse();
    }

    @Test
    void aFreshSeedGivesManagerTwoItsOwnTwoDemoStaff_andEveryoneElseReportsToManager() {
        assertThat(DataSeeder.seededReportingManager("EMP-DEMO-HR2")).isEqualTo("manager2@oryfolks.com");
        assertThat(DataSeeder.seededReportingManager("EMP-DEMO")).isEqualTo("manager2@oryfolks.com");
        for (String id : new String[]{"EMP-DEMO-LOGIN", "EMP-DEMO-HR", "EMP-DEMO-ADMIN", "EMP-DEMO-MGR", "EMP-DEMO-MGR2",
                "EMP-2024-001", "EMP-2024-005", "EMP-2026-001"}) {
            assertThat(DataSeeder.seededReportingManager(id)).as(id).isEqualTo("manager@oryfolks.com");
        }
    }

    /** A seeder whose every @Autowired collaborator is a do-nothing mock, so a private seeding step can be run on its own. */
    private DataSeeder seederWithEverythingMocked() throws Exception {
        DataSeeder s = new DataSeeder();
        for (java.lang.reflect.Field f : DataSeeder.class.getDeclaredFields()) {
            if (f.isAnnotationPresent(org.springframework.beans.factory.annotation.Autowired.class)) {
                f.setAccessible(true);
                f.set(s, mock(f.getType(), org.mockito.Mockito.RETURNS_MOCKS));
            }
        }
        ReflectionTestUtils.setField(s, "employeeRepository", employeeRepository);
        return s;
    }

    @Test
    void theDemoEmployeesKeepTheRegimeHrSwitchedToo() throws Exception {
        for (String[] demo : new String[][]{{"seedDemoEmployee", "EMP-DEMO", "p.thanusha@oryfolks.com"},
                                            {"seedEmployeeLoginProfile", "EMP-DEMO-LOGIN", "employee@oryfolks.com"}}) {
            Employee existing = new Employee();
            existing.setEmployeeId(demo[1]);
            existing.setEmail(demo[2]);
            existing.setTaxRegime("OLD_REGIME");
            wire(existing);
            DataSeeder s = seederWithEverythingMocked();

            ReflectionTestUtils.invokeMethod(s, demo[0]);

            assertThat(existing.getTaxRegime()).as(demo[0]).isEqualTo("OLD_REGIME");
            assertThat(existing.getName()).as(demo[0] + " still resyncs the rest of the profile").isNotBlank();
        }
    }

    @Test
    void theDemoEmployeesAreSeededOnTheNewRegimeWhenTheyDoNotExist() throws Exception {
        for (String demo : new String[]{"seedDemoEmployee", "seedEmployeeLoginProfile"}) {
            wire(null);
            DataSeeder s = seederWithEverythingMocked();

            ReflectionTestUtils.invokeMethod(s, demo);

            org.mockito.ArgumentCaptor<Employee> captor = org.mockito.ArgumentCaptor.forClass(Employee.class);
            org.mockito.Mockito.verify(employeeRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
            assertThat(captor.getAllValues().get(captor.getAllValues().size() - 1).getTaxRegime()).as(demo).isEqualTo("NEW_REGIME");
        }
    }

    // ── pay is the app's after the first seed ────────────────────────────────────────────────────────────────
    // An approved increment changes salary and annual CTC. The seeder used to write its own figures back on every start (and
    // production seeds on boot), so each deploy undid the raise while salary_revisions still said it had happened.

    @Test
    void anIncrementIsNotResetToTheSeededPayOnReseed() {
        Employee existing = new Employee();
        existing.setEmployeeId("EMP-2024-005");
        existing.setEmail("u.neelakant@oryfolks.com");
        existing.setSalary(new java.math.BigDecimal("90000.00"));          // seeded: 80000 / 960000
        existing.setAnnualCtc(new java.math.BigDecimal("1080000.00"));

        upsertEmp2024005(existing);

        assertThat(existing.getSalary()).isEqualByComparingTo("90000.00");
        assertThat(existing.getAnnualCtc()).isEqualByComparingTo("1080000.00");
        assertThat(existing.getDepartment()).as("the rest of the profile still resyncs").isEqualTo("Sales");
    }

    @Test
    void anEmployeeWithNoPayGetsTheSeededPay_andANewEmployeeToo() {
        for (java.math.BigDecimal none : new java.math.BigDecimal[]{null, java.math.BigDecimal.ZERO}) {
            Employee existing = new Employee();
            existing.setEmployeeId("EMP-2024-005");
            existing.setEmail("u.neelakant@oryfolks.com");
            existing.setSalary(none);
            existing.setAnnualCtc(none);
            upsertEmp2024005(existing);
            assertThat(existing.getSalary()).as("stored: " + none).isEqualByComparingTo("80000.00");
            assertThat(existing.getAnnualCtc()).as("stored: " + none).isEqualByComparingTo("960000.00");
        }

        upsertEmp2024005(null);
        org.mockito.ArgumentCaptor<Employee> captor = org.mockito.ArgumentCaptor.forClass(Employee.class);
        org.mockito.Mockito.verify(employeeRepository).save(captor.capture());
        assertThat(captor.getValue().getSalary()).isEqualByComparingTo("80000.00");
        assertThat(captor.getValue().getAnnualCtc()).isEqualByComparingTo("960000.00");
    }

    @Test
    void seededPay_onlyForANewEmployeeOrOneWithNone() {
        java.math.BigDecimal seeded = new java.math.BigDecimal("80000.00");
        java.math.BigDecimal stored = new java.math.BigDecimal("90000.00");
        assertThat(DataSeeder.seededPay(true, stored, seeded)).isEqualByComparingTo(seeded);
        assertThat(DataSeeder.seededPay(false, null, seeded)).isEqualByComparingTo(seeded);
        assertThat(DataSeeder.seededPay(false, java.math.BigDecimal.ZERO, seeded)).isEqualByComparingTo(seeded);
        assertThat(DataSeeder.seededPay(false, new java.math.BigDecimal("-1"), seeded)).isEqualByComparingTo(seeded);
        assertThat(DataSeeder.seededPay(false, stored, seeded)).isEqualByComparingTo(stored);
    }

    @Test
    void theDemoEmployeesKeepTheirPayToo() throws Exception {
        for (String[] demo : new String[][]{{"seedDemoEmployee", "EMP-DEMO", "p.thanusha@oryfolks.com"},
                                            {"seedEmployeeLoginProfile", "EMP-DEMO-LOGIN", "employee@oryfolks.com"}}) {
            Employee existing = new Employee();
            existing.setEmployeeId(demo[1]);
            existing.setEmail(demo[2]);
            existing.setSalary(new java.math.BigDecimal("111111.00"));
            existing.setAnnualCtc(new java.math.BigDecimal("1333332.00"));
            wire(existing);
            DataSeeder s = seederWithEverythingMocked();

            ReflectionTestUtils.invokeMethod(s, demo[0]);

            assertThat(existing.getSalary()).as(demo[0]).isEqualByComparingTo("111111.00");
            assertThat(existing.getAnnualCtc()).as(demo[0]).isEqualByComparingTo("1333332.00");
            assertThat(existing.getName()).as(demo[0] + " still resyncs the rest of the profile").isNotBlank();
        }
    }

    @Test
    void theDemoEmployeesAreSeededWithPayWhenTheyDoNotExist() throws Exception {
        for (String demo : new String[]{"seedDemoEmployee", "seedEmployeeLoginProfile"}) {
            wire(null);
            DataSeeder s = seederWithEverythingMocked();

            ReflectionTestUtils.invokeMethod(s, demo);

            org.mockito.ArgumentCaptor<Employee> captor = org.mockito.ArgumentCaptor.forClass(Employee.class);
            org.mockito.Mockito.verify(employeeRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
            Employee last = captor.getAllValues().get(captor.getAllValues().size() - 1);
            assertThat(last.getSalary()).as(demo).isPositive();
            assertThat(last.getAnnualCtc()).as(demo).isPositive();
        }
    }

    // ── the reporting line is the app's after the first seed ──────────────────────────────────────────────────
    // The seeder re-applied manager@oryfolks.com to every seeded employee on every start (and production seeds on boot), so each
    // deploy moved people back under the default manager and the manager they really report to lost them.

    @Test
    void aReportingLineIsNotResetToTheDefaultOnReseed() {
        Employee existing = new Employee();
        existing.setEmployeeId("EMP-2024-005");
        existing.setEmail("u.neelakant@oryfolks.com");
        existing.setReportingManager("manager2@oryfolks.com");

        upsertEmp2024005(existing);

        assertThat(existing.getReportingManager()).isEqualTo("manager2@oryfolks.com");
        assertThat(existing.getDepartment()).as("the rest of the profile still resyncs").isEqualTo("Sales");
    }

    @Test
    void anEmployeeWithNoManagerGetsTheDefault_andANewEmployeeToo() {
        for (String none : new String[]{null, "", "   "}) {
            Employee existing = new Employee();
            existing.setEmployeeId("EMP-2024-005");
            existing.setEmail("u.neelakant@oryfolks.com");
            existing.setReportingManager(none);
            upsertEmp2024005(existing);
            assertThat(existing.getReportingManager()).as("stored: '" + none + "'").isEqualTo("manager@oryfolks.com");
        }

        upsertEmp2024005(null);
        org.mockito.ArgumentCaptor<Employee> captor = org.mockito.ArgumentCaptor.forClass(Employee.class);
        org.mockito.Mockito.verify(employeeRepository).save(captor.capture());
        assertThat(captor.getValue().getReportingManager()).isEqualTo("manager@oryfolks.com");
    }

    @Test
    void theDemoEmployeesKeepTheirManagerToo() throws Exception {
        for (String[] demo : new String[][]{{"seedDemoEmployee", "EMP-DEMO", "p.thanusha@oryfolks.com"},
                                            {"seedEmployeeLoginProfile", "EMP-DEMO-LOGIN", "employee@oryfolks.com"}}) {
            Employee existing = new Employee();
            existing.setEmployeeId(demo[1]);
            existing.setEmail(demo[2]);
            existing.setReportingManager("manager2@oryfolks.com");
            wire(existing);
            DataSeeder s = seederWithEverythingMocked();

            ReflectionTestUtils.invokeMethod(s, demo[0]);

            assertThat(existing.getReportingManager()).as(demo[0]).isEqualTo("manager2@oryfolks.com");
            assertThat(existing.getName()).as(demo[0] + " still resyncs the rest of the profile").isNotBlank();
        }
    }

    @Test
    void theDemoEmployeesAreSeededUnderTheirOwnManagerWhenTheyDoNotExist() throws Exception {
        for (String[] demo : new String[][]{{"seedDemoEmployee", "EMP-DEMO", "manager2@oryfolks.com"},
                                            {"seedEmployeeLoginProfile", "EMP-DEMO-LOGIN", DataSeeder.DEFAULT_REPORTING_MANAGER}}) {
            wire(null);
            DataSeeder s = seederWithEverythingMocked();

            ReflectionTestUtils.invokeMethod(s, demo[0]);

            org.mockito.ArgumentCaptor<Employee> captor = org.mockito.ArgumentCaptor.forClass(Employee.class);
            org.mockito.Mockito.verify(employeeRepository, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
            Employee last = captor.getAllValues().get(captor.getAllValues().size() - 1);
            assertThat(last.getReportingManager()).as(demo[0]).isEqualTo(demo[2]);
            assertThat(DataSeeder.seededReportingManager(demo[1])).as("the helper agrees for " + demo[1]).isEqualTo(demo[2]);
        }
    }

    // ── A restart or a deploy never changes a password that exists (owner, 2026-12-14) ─────────

    private User existingLoginAfterBoot(Role role, java.util.function.Consumer<DataSeeder> boot) {
        wire(null);
        User existing = new User();
        existing.setUsername("r.rahul");
        existing.setEmail("r.rahul@oryfolks.com");
        existing.setPassword("changed-by-the-person");
        existing.setRole(role);
        UserRepository users = mock(UserRepository.class);
        when(users.findByUsernameIgnoreCase(anyString())).thenReturn(Optional.of(existing));
        when(users.findByEmailIgnoreCase(anyString())).thenReturn(Optional.of(existing));
        when(users.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
        ReflectionTestUtils.setField(seeder, "userRepository", users);

        boot.accept(seeder);
        return existing;
    }

    @Test
    void anExistingSystemLoginKeepsItsPassword() {
        for (Role role : Role.values()) {
            User after = existingLoginAfterBoot(role, s -> s.enforceSystemAccount("r.rahul", "r.rahul@oryfolks.com", "Rahul@99999", role));
            assertThat(after.getPassword()).as(role.name()).isEqualTo("changed-by-the-person");
        }
    }

    @Test
    void anExistingEmployeeLoginKeepsItsPassword() {
        for (Role role : Role.values()) {
            User after = existingLoginAfterBoot(role, s -> s.ensureEmployeeUser("r.rahul@oryfolks.com", "r.rahul", "Rahul@99999"));
            assertThat(after.getPassword()).as(role.name()).isEqualTo("changed-by-the-person");
        }
    }

    // ── The seeded passwords are the account's name and "@99999" ───────────────────────────────

    @Test
    void anEmployeesSeededPasswordIsTheirFirstNameAndAtNinesFive() {
        assertThat(DataSeeder.seededLoginPassword("Siva Kumar Chundru")).isEqualTo("Siva@99999");
        assertThat(DataSeeder.seededLoginPassword("  Neelakant   Chandrasekhar Ullagaddi ")).isEqualTo("Neelakant@99999");
        assertThat(DataSeeder.seededLoginPassword("Manisha Bathala")).isEqualTo("Manisha@99999");
        assertThat(DataSeeder.seededLoginPassword("Madonna")).isEqualTo("Madonna@99999");
        assertThat(DataSeeder.seededLoginPassword("   ")).isEqualTo("User@99999");
        assertThat(DataSeeder.seededLoginPassword(null)).isEqualTo("User@99999");
    }

    @Test
    void theSixSystemLoginsHaveTheirNewPasswordsAndRoles() {
        Map<String, String> passwords = DataSeeder.SYSTEM_ACCOUNTS.stream()
                .collect(Collectors.toMap(DataSeeder.SystemAccount::email, DataSeeder.SystemAccount::password));
        assertThat(passwords).containsExactlyInAnyOrderEntriesOf(Map.of(
                "admin@oryfolks.com", "Admin@99999", "hr@oryfolks.com", "Hr@99999", "hr2@oryfolks.com", "Hr2@99999",
                "manager@oryfolks.com", "Manager@99999", "manager2@oryfolks.com", "Manager2@99999",
                "employee@oryfolks.com", "Emp@99999"));
        assertThat(DataSeeder.SYSTEM_ACCOUNTS).extracting(DataSeeder.SystemAccount::role)
                .containsExactly(Role.ADMIN, Role.HR, Role.HR, Role.MANAGER, Role.MANAGER, Role.EMPLOYEE);
    }

    @Test
    void everySeededPasswordPassesTheSitesOwnPasswordRules() {
        for (DataSeeder.SystemAccount a : DataSeeder.SYSTEM_ACCOUNTS) {
            AuthService.validatePasswordStrength(a.password());   // throws when a rule is broken
        }
        for (String name : new String[]{"Siva Kumar Chundru", "Rahul Ravula", "Raviteja Chinnipireddy", "Thanusree Challagundla",
                "Neelakant Chandrasekhar Ullagaddi", "Manisha Bathala"}) {
            AuthService.validatePasswordStrength(DataSeeder.seededLoginPassword(name));
        }
    }

    @Test
    void aNewSeededEmployeeGetsALoginWithTheirFirstNameAndAtNinesFive() {
        upsertEmp2024005(null);

        PasswordEncoder encoder = (PasswordEncoder) ReflectionTestUtils.getField(seeder, "passwordEncoder");
        verify(encoder).encode("Neelakant@99999");
        verify(encoder, never()).encode("Welcome@123");
    }

    // ── 2026-12-10: the seeded people get ordinary names, e-mails and IDs; a start must not bring the old ones back ──

    @Test
    void aRenumberedDemoProfileKeepsItsIdEmailAndName() throws Exception {
        for (String[] demo : new String[][]{{"seedDemoEmployee", "p.thanusha@oryfolks.com"},
                                            {"seedEmployeeLoginProfile", "employee@oryfolks.com"}}) {
            Employee existing = new Employee();
            existing.setEmployeeId("EMP-2023-001");
            existing.setEmail(demo[1]);
            existing.setName("Kept Name");
            wire(existing);
            when(employeeRepository.findByEmployeeId(anyString())).thenReturn(Optional.empty());   // the old ID is gone
            when(employeeRepository.count()).thenReturn(20L);
            DataSeeder s = seederWithEverythingMocked();

            ReflectionTestUtils.invokeMethod(s, demo[0]);

            assertThat(existing.getEmployeeId()).as(demo[0]).isEqualTo("EMP-2023-001");
            assertThat(existing.getEmail()).as(demo[0]).isEqualTo(demo[1]);
            assertThat(existing.getName()).as(demo[0]).isEqualTo("Kept Name");
        }
    }

    @Test
    void aSeededPersonNoLongerOnAnInUseDatabaseIsNotReCreated() throws Exception {
        wire(null);
        when(employeeRepository.count()).thenReturn(20L);
        DataSeeder s = seederWithEverythingMocked();

        ReflectionTestUtils.invokeMethod(s, "seedDemoEmployee");
        ReflectionTestUtils.invokeMethod(s, "seedEmployeeLoginProfile");
        s.upsertRealEmployee("EMP-DEMO-HR", "Demo HR", "hr@oryfolks.com",
                "Female", "O+", java.time.LocalDate.of(1990, 8, 15), java.time.LocalDate.of(2021, 6, 1),
                "Human Resources", "HR Manager", 80000.0, 960000.0, "NEW_REGIME", "Single",
                "9800000011", "HRPXX1234H", "980000000011", "AP/NLR/99999/003", "100999999011",
                "ICICI Bank", "123456789011", "ICIC0000123", "Savings",
                "HR Address, Nellore", "HR Contact", "9800000012", "Parent");

        org.mockito.Mockito.verify(employeeRepository, org.mockito.Mockito.never()).save(any(Employee.class));
    }

    @Test
    void anExistingRecordKeepsTheIdAndEmailHrGaveIt() {
        Employee existing = new Employee();
        existing.setEmployeeId("EMP-2023-002");
        existing.setEmail("projects+neelakant@oryfolks.com");

        upsertEmp2024005(existing);

        assertThat(existing.getEmployeeId()).isEqualTo("EMP-2023-002");
        assertThat(existing.getEmail()).isEqualTo("projects+neelakant@oryfolks.com");
    }
}
