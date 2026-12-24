package com.ofps.controller;

import com.ofps.common.EmployeeTemplate;
import com.ofps.common.EmployeeTemplate.Field;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import com.ofps.service.EmployeeService;
import com.ofps.service.TaxRegimeService;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA bug BUG-EMP-01 (found 2026-08-21): bulkUploadEmployees() read Excel cells by a
 * hardcoded index order that had drifted out of sync with EmployeeController.downloadTemplate()'s
 * actual column layout — every field from "Blood Group" (template column 6) onward landed
 * in the wrong Employee field (e.g. a real bank account number was written into Blood Group,
 * a PAN into Account Number). This test builds a workbook using the EXACT template column
 * order and asserts every field lands where it belongs, so a future drift between the two
 * files fails a test instead of silently corrupting production data on the next real upload.
 */
class BulkUploadControllerTest {

    /** The last upload's salary revision log and regime history (mocks). */
    private com.ofps.service.SalaryRevisionService revisions;
    private TaxRegimeService regimes;
    /** The last upload's login maker (a mock: a new person with an email gets a login and the welcome email) and answer. */
    private EmployeeService staff;
    private com.ofps.service.BankDetailsNotice bankNotice;
    private java.util.Map<?, ?> answer;
    /** Set before an upload: the email already belongs to this other employee / nobody on file has a login / the welcome email fails. */
    private Employee emailOwner;
    private boolean nobodyHasALogin;
    private boolean mailFails;

    // A sheet with no header row is read in the template's own order (EmployeeTemplate), data from row 6.
    private MockMultipartFile buildUploadFile(String... rowValues) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Employees");
            // bulkUploadEmployees() starts reading from row index 5 (row 6), treating 0-4 as headers.
            for (int i = 0; i < 5; i++) sheet.createRow(i);
            Row dataRow = sheet.createRow(5);
            for (int c = 0; c < rowValues.length; c++) {
                if (rowValues[c] != null) dataRow.createCell(c).setCellValue(rowValues[c]);
            }
            try (ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                wb.write(bos);
                return new MockMultipartFile("file", "employees.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        bos.toByteArray());
            }
        }
    }

    /** One value per template column, in the template's order. */
    private static String[] inTemplateOrder(java.util.Map<Field, String> values) {
        String[] row = new String[EmployeeTemplate.COLUMNS.size()];
        values.forEach((f, v) -> row[EmployeeTemplate.indexOf(f)] = v);
        return row;
    }

    /** The notes that are about a value, not the "still missing" summary every partial row gets. */
    private static List<String> problems(List<String> errors) {
        return errors.stream().filter(e -> !e.contains("still missing what Add Employee requires")).toList();
    }

    private static java.util.Map<Field, String> fullRow() {
        java.util.Map<Field, String> v = new java.util.EnumMap<>(Field.class);
        v.put(Field.EMPLOYEE_ID, "EMP-BULK-001");
        v.put(Field.FIRST_NAME, "Bulk Test");
        v.put(Field.LAST_NAME, "Employee");
        v.put(Field.EMAIL, "bulk.test@oryfolks.com");
        v.put(Field.PHONE, "9876500000");
        v.put(Field.DATE_OF_BIRTH, "15/03/1995");
        v.put(Field.GENDER, "Male");
        v.put(Field.MARITAL_STATUS, "Single");
        v.put(Field.NATIONALITY, "NRI");
        v.put(Field.BLOOD_GROUP, "O+");
        v.put(Field.STREET_ADDRESS, "12 MG Road");
        v.put(Field.CITY, "Nellore");
        v.put(Field.STATE, "Andhra Pradesh");
        v.put(Field.PINCODE, "524001");
        v.put(Field.DEPARTMENT, "Engineering");
        v.put(Field.DESIGNATION, "Software Engineer");
        v.put(Field.EMPLOYMENT_TYPE, "Contract");
        v.put(Field.DATE_OF_JOINING, "01/06/2024");
        v.put(Field.PROBATION_PERIOD, "3 months");
        v.put(Field.STATUS, "Active");
        v.put(Field.WORK_STATE, "Andhra Pradesh");
        v.put(Field.WORK_LOCATION, "Nellore");
        v.put(Field.REPORTING_MANAGER, "manager@oryfolks.com");
        v.put(Field.PF_NUMBER, "AP/NLR/00099/001");
        v.put(Field.UAN, "100999999998");
        v.put(Field.MONTHLY_GROSS, "42000");
        v.put(Field.ANNUAL_CTC, "537600");                 // goes with 42,000: (42,000 + 1,800 PF + 1,000) x 12
        v.put(Field.TAX_REGIME, "Old");
        v.put(Field.VARIABLE_PAY, "10");
        v.put(Field.AADHAAR, "123456789012");
        v.put(Field.PAN, "ABCDE1234F");
        v.put(Field.BANK_NAME, "HDFC Bank");
        v.put(Field.ACCOUNT_NUMBER, "50100999999998");
        v.put(Field.IFSC, "HDFC0001234");
        v.put(Field.ACCOUNT_TYPE, "Current");
        v.put(Field.ESI_NUMBER, "1234567890");
        v.put(Field.CONTACT_NAME, "Lakshmi Bathala");
        v.put(Field.CONTACT_PHONE, "9876500001");
        v.put(Field.RELATIONSHIP, "Parent");
        return v;
    }

    @Test
    void everyTemplateColumn_landsInTheCorrectEmployeeField() throws Exception {
        java.util.Map<Field, String> values = fullRow();
        assertThat(values.keySet()).as("every column but the intern-only one is filled")
                .hasSize(EmployeeTemplate.COLUMNS.size() - 1);

        List<String> errors = new ArrayList<>();
        List<Employee> saved = runUpload(buildUploadFile(inTemplateOrder(values)), null, errors);

        assertThat(errors).isEmpty();
        assertThat(saved).hasSize(1);
        Employee e = saved.get(0);
        assertThat(e.getEmployeeId()).isEqualTo("EMP-BULK-001");
        assertThat(e.getName()).isEqualTo("Bulk Test Employee");
        assertThat(e.getEmail()).isEqualTo("bulk.test@oryfolks.com");
        assertThat(e.getPhone()).isEqualTo("9876500000");
        assertThat(e.getDateOfBirth()).isEqualTo(LocalDate.of(1995, 3, 15));
        assertThat(e.getGender()).isEqualTo("Male");
        assertThat(e.getMaritalStatus()).isEqualTo("Single");
        assertThat(e.getNationality()).isEqualTo("NRI");
        assertThat(e.getBloodGroup()).isEqualTo("O+");
        assertThat(e.getAddress()).as("the form's four address boxes, joined as the form joins them")
                .isEqualTo("12 MG Road, Nellore, Andhra Pradesh, 524001");
        assertThat(e.getDepartment()).isEqualTo("Engineering");
        assertThat(e.getDesignation()).isEqualTo("Software Engineer");
        assertThat(e.getEmploymentType()).isEqualTo("Contract");
        assertThat(e.getJoinDate()).isEqualTo(LocalDate.of(2024, 6, 1));
        assertThat(e.getProbationEndDate()).isEqualTo(LocalDate.of(2024, 9, 1));
        assertThat(e.getStatus()).isEqualTo("Active");
        assertThat(e.getWorkState()).isEqualTo("Andhra Pradesh");
        assertThat(e.getWorkLocation()).isEqualTo("Nellore");
        assertThat(e.getReportingManager()).isEqualTo("manager@oryfolks.com");
        assertThat(e.getPfNumber()).isEqualTo("AP/NLR/00099/001");
        assertThat(e.getUan()).isEqualTo("100999999998");
        assertThat(e.getSalary()).isEqualByComparingTo(new BigDecimal("42000"));
        assertThat(e.getAnnualCtc()).isEqualByComparingTo(new BigDecimal("537600"));
        assertThat(e.getTaxRegime()).isEqualTo(TaxRegimeService.OLD_REGIME);
        assertThat(e.getVariablePayPct()).isEqualTo(10.0);
        assertThat(e.getAadhaarNumber()).isEqualTo("123456789012");
        assertThat(e.getPanNumber()).isEqualTo("ABCDE1234F");
        assertThat(e.getBankName()).isEqualTo("HDFC Bank");
        assertThat(e.getBankAccountNumber()).isEqualTo("50100999999998");
        assertThat(e.getIfscCode()).isEqualTo("HDFC0001234");
        assertThat(e.getAccountType()).isEqualTo("Current");
        assertThat(e.getEsiNumber()).isEqualTo("1234567890");
        assertThat(e.getEmergencyContactName()).isEqualTo("Lakshmi Bathala");
        assertThat(e.getEmergencyContactPhone()).isEqualTo("9876500001");
        assertThat(e.getEmergencyContact()).isEqualTo("9876500001");
        assertThat(e.getRelationship()).isEqualTo("Parent");
    }

    // ── Manisha Bathala: her row landed with status "01/08/2026" and no join date ───────────────────────

    private List<Employee> upload(String[] headers, String[] row, List<String> errorsOut) throws Exception {
        return upload(0, null, headers, row, errorsOut);
    }

    /** headerRowIdx: where the header row sits (the Employee Export has three banner rows above it). */
    private List<Employee> upload(int headerRowIdx, Employee existing, String[] headers, String[] row,
                                  List<String> errorsOut) throws Exception {
        MockMultipartFile file;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Employees");
            for (int i = 0; i < headerRowIdx; i++) sheet.createRow(i).createCell(0).setCellValue("banner " + i);
            Row h = sheet.createRow(headerRowIdx);
            for (int c = 0; c < headers.length; c++) h.createCell(c).setCellValue(headers[c]);
            Row d = sheet.createRow(headerRowIdx + 1);
            for (int c = 0; c < row.length; c++) d.createCell(c).setCellValue(row[c]);
            try (ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                wb.write(bos);
                file = new MockMultipartFile("file", "employees.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bos.toByteArray());
            }
        }
        return runUpload(file, existing, errorsOut);
    }

    /** A new person with an email gets a login and the welcome email; everyone already on file has a login. */
    private static EmployeeService loginMaker() {
        EmployeeService s = mock(EmployeeService.class);
        when(s.createLoginForImported(any(Employee.class))).thenAnswer(i -> {
            Employee e = i.getArgument(0);
            return e.getEmail() == null || e.getEmail().isBlank()
                    ? new EmployeeService.ImportedLogin(EmployeeService.ProvisionStatus.NO_EMAIL, null, false, "no email")
                    : new EmployeeService.ImportedLogin(EmployeeService.ProvisionStatus.CREATED, e.getEmail().split("@")[0], true, null);
        });
        when(s.hasLogin(anyString())).thenReturn(true);
        when(s.nextEmployeeId(anyString(), anyString())).thenAnswer(i -> "OF-IT-"
                + com.ofps.common.PersonName.initial(i.getArgument(1)) + com.ofps.common.PersonName.initial(i.getArgument(0)) + "-021");
        return s;
    }

    private List<Employee> runUpload(MockMultipartFile file, Employee existing, List<String> errorsOut) throws Exception {
        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findByEmployeeId(anyString())).thenReturn(Optional.ofNullable(existing));
        when(repo.findByEmail(anyString())).thenReturn(Optional.ofNullable(emailOwner));
        List<Employee> saved = new ArrayList<>();
        when(repo.save(any(Employee.class))).thenAnswer(i -> { saved.add(i.getArgument(0)); return i.getArgument(0); });
        BulkUploadController ctrl = new BulkUploadController();
        ReflectionTestUtils.setField(ctrl, "employeeRepository", repo);
        ReflectionTestUtils.setField(ctrl, "fileValidationUtil", new com.ofps.util.FileValidationUtil());
        ReflectionTestUtils.setField(ctrl, "auditLogService", mock(com.ofps.service.AuditLogService.class));
        ReflectionTestUtils.setField(ctrl, "reportingManagers", com.ofps.service.ReportingManagerFixture.directory());
        revisions = mock(com.ofps.service.SalaryRevisionService.class);
        regimes = mock(TaxRegimeService.class);
        ReflectionTestUtils.setField(ctrl, "salaryRevisionService", revisions);
        ReflectionTestUtils.setField(ctrl, "taxRegimeService", regimes);
        staff = loginMaker();
        if (nobodyHasALogin) when(staff.hasLogin(anyString())).thenReturn(false);
        if (mailFails) when(staff.createLoginForImported(any(Employee.class))).thenAnswer(i -> new EmployeeService.ImportedLogin(
                EmployeeService.ProvisionStatus.CREATED, "new.person", false, "The credentials email could not be delivered: SMTP down"));
        ReflectionTestUtils.setField(ctrl, "employeeService", staff);
        bankNotice = mock(com.ofps.service.BankDetailsNotice.class);
        ReflectionTestUtils.setField(ctrl, "bankDetailsNotice", bankNotice);
        Object body = ctrl.bulkUploadEmployees(file, () -> "hr@oryfolks.com").getBody();
        answer = body instanceof java.util.Map<?, ?> m ? m : null;
        if (body instanceof java.util.Map<?, ?> m && m.get("errors") instanceof List<?> errs) {
            for (Object e : errs) errorsOut.add(String.valueOf(e));
        }
        return saved;
    }

    @Test
    void columnsInADifferentOrderAreReadByTheirHeaderNotTheirPosition() throws Exception {
        // Join Date sits where the template has Status: a fixed-position reader took the date as the status.
        String[] headers = {"Employee ID", "Full Name", "Email", "Department", "Designation", "Status", "Join Date (DD/MM/YYYY)", "Salary", "Reporting Manager"};
        String[] row = {"EMP-2026-001", "Manisha Bathala", "b.manisha@oryfolks.com", "Engineering", "Intern", "Active", "01/08/2026", "15000", "manager@oryfolks.com"};

        List<String> errors = new ArrayList<>();
        Employee e = upload(headers, row, errors).get(0);

        assertThat(e.getStatus()).isEqualTo("Active");
        assertThat(e.getJoinDate()).isEqualTo(LocalDate.of(2026, 8, 1));
        assertThat(e.getDepartment()).isEqualTo("Engineering");
        assertThat(e.getSalary()).isEqualByComparingTo("15000.00");
    }

    @Test
    void aDateInTheStatusColumnIsNotStoredAsTheStatus() throws Exception {
        String[] headers = {"Employee ID", "Full Name", "Email", "Status", "Reporting Manager"};
        String[] row = {"EMP-2026-001", "Manisha Bathala", "b.manisha@oryfolks.com", "01/08/2026", "manager@oryfolks.com"};

        List<String> errors = new ArrayList<>();
        Employee e = upload(headers, row, errors).get(0);

        assertThat(e.getStatus()).isEqualTo("Active");
        assertThat(errors).anyMatch(m -> m.contains("unrecognised status '01/08/2026'"));
    }

    @Test
    void internInTheStatusColumnBecomesActiveWithAnInternEmploymentType() throws Exception {
        String[] headers = {"Employee ID", "Full Name", "Email", "Status", "Reporting Manager"};
        String[] row = {"EMP-2026-002", "Some Intern", "some.intern@oryfolks.com", "Intern", "manager@oryfolks.com"};

        List<String> errors = new ArrayList<>();
        Employee e = upload(headers, row, errors).get(0);

        assertThat(e.getStatus()).isEqualTo("Active");
        assertThat(e.getEmploymentType()).isEqualTo("Intern");
        assertThat(errors).noneMatch(m -> m.contains("status"));
    }

    @Test
    void upload_stripsSpacesFromAadhaarAndAccount_andRestrictsEmergencyContactAlphabets() throws Exception {
        String[] headers = {"Employee ID", "Full Name", "Email", "Aadhaar Number", "Account Number", "Emergency Contact", "Reporting Manager"};
        String[] row = {"EMP-2026-999", "Space Test", "space.test@oryfolks.com", "1234 5678 9012", "5010 0999 9999 98", "9876500001", "manager@oryfolks.com"};

        List<String> errors = new ArrayList<>();
        Employee e = upload(headers, row, errors).get(0);

        assertThat(e.getAadhaarNumber()).isEqualTo("123456789012");
        assertThat(e.getBankAccountNumber()).isEqualTo("50100999999998");
        assertThat(e.getEmergencyContact()).isEqualTo("9876500001");
        assertThat(e.getEmergencyContactPhone()).isEqualTo("9876500001");
    }

    @Test
    void upload_alphabetsInEmergencyContact_areIgnoredNotStoredAsPhone() throws Exception {
        String[] headers = {"Employee ID", "Full Name", "Email", "IFSC Code", "Emergency Contact", "Reporting Manager"};
        String[] row = {"EMP-2026-998", "IFSC Test", "ifsc.test@oryfolks.com", "HDFC0001234", "HDFC0001234", "manager@oryfolks.com"};

        List<String> errors = new ArrayList<>();
        Employee e = upload(headers, row, errors).get(0);

        assertThat(e.getEmergencyContact()).isNull();
        assertThat(e.getEmergencyContactPhone()).isNull();
    }

    // ── BuG-002: the Employee Export's own layout, read back ──────────────────────────────────────────

    // The Employee Export: three banner rows, then these headings. "Work State" stands where the template says "Work
    // Location", and Employment Type / Account Type have no template column at all.
    private static final String[] EXPORT_HEADERS = {
        "Employee ID", "Full Name", "Email", "Phone", "Date of Birth", "Gender", "Blood Group", "Address",
        "Department", "Designation", "Employment Type", "Join Date", "Status", "Salary (₹)", "Reporting Manager",
        "Work State", "Aadhar Number", "PAN Number", "PF Number", "UAN Number",
        "Bank Name", "Account Number", "IFSC Code", "Account Type", "Emergency Contact"
    };

    private static String[] exportedRow() {
        return new String[] {
            "EMP-EXP-001", "Export Roundtrip", "export.roundtrip@oryfolks.com", "9876500000", "15/03/1995", "Female", "O+",
            "12 MG Road, Nellore", "Engineering", "Software Engineer", "Full-Time", "01/06/2024", "Active", "₹55,000",
            "manager@oryfolks.com", "Andhra Pradesh", "786789012346", "GHRPB7890G", "AP/NLR/0011228/006", "100200300406",
            "HDFC Bank", "50100234567806", "HDFC0001234", "Savings", "Lakshmi Bathala (9701099006)"
        };
    }

    @Test
    void anExportedSheetIsReadByItsHeadingsSoNothingShiftsIntoTheWrongField() throws Exception {
        List<String> errors = new ArrayList<>();
        Employee e = upload(3, null, EXPORT_HEADERS, exportedRow(), errors).get(0);

        // the Reporting Manager's e-mail used to land in Work Location (template position 14) and become "Nellore"
        assertThat(e.getReportingManager()).isEqualTo("manager@oryfolks.com");
        assertThat(e.getWorkLocation()).isNull();
        assertThat(e.getWorkState()).isEqualTo("Andhra Pradesh");
        // and the columns around it kept their own values
        assertThat(e.getStatus()).isEqualTo("Active");
        assertThat(e.getSalary()).isEqualByComparingTo(new BigDecimal("55000"));
        assertThat(e.getJoinDate()).isEqualTo(LocalDate.of(2024, 6, 1));
        assertThat(e.getAadhaarNumber()).isEqualTo("786789012346");
        assertThat(e.getPanNumber()).isEqualTo("GHRPB7890G");
        assertThat(e.getPfNumber()).isEqualTo("AP/NLR/0011228/006");
        assertThat(e.getUan()).isEqualTo("100200300406");
        assertThat(e.getBankName()).isEqualTo("HDFC Bank");
        assertThat(e.getBankAccountNumber()).isEqualTo("50100234567806");
        assertThat(e.getIfscCode()).isEqualTo("HDFC0001234");
    }

    @Test
    void aSheetWithNoLocationColumnLeavesTheExistingWorkLocationAlone() throws Exception {
        Employee existing = new Employee();
        existing.setId(7L);
        existing.setEmployeeId("EMP-EXP-001");
        existing.setWorkLocation("Nellore City Office");

        Employee e = upload(3, existing, EXPORT_HEADERS, exportedRow(), new ArrayList<>()).get(0);

        assertThat(e.getWorkLocation()).isEqualTo("Nellore City Office");
        assertThat(e.getWorkState()).isEqualTo("Andhra Pradesh");
    }

    @Test
    void anEmptyStateCellFromTheExportDoesNotOverwriteAStoredState() throws Exception {
        String[] row = exportedRow();
        row[15] = "-";   // the export prints "-" for an empty cell
        Employee existing = new Employee();
        existing.setId(7L);
        existing.setEmployeeId("EMP-EXP-001");
        existing.setWorkState("Telangana");

        Employee e = upload(3, existing, EXPORT_HEADERS, row, new ArrayList<>()).get(0);

        assertThat(e.getWorkState()).isEqualTo("Telangana");
    }

    @Test
    void upload_numericAadhaarUanAccount_areExtractedWithoutScientificNotation() throws Exception {
        MockMultipartFile file;
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Employees");
            Row h = sheet.createRow(3);
            h.createCell(0).setCellValue("Employee ID");
            h.createCell(1).setCellValue("Full Name");
            h.createCell(2).setCellValue("Email");
            h.createCell(3).setCellValue("Phone");
            h.createCell(12).setCellValue("Salary");
            h.createCell(13).setCellValue("Reporting Manager");
            h.createCell(15).setCellValue("Aadhaar Number");
            h.createCell(18).setCellValue("UAN Number");
            h.createCell(20).setCellValue("Account Number");

            Row d = sheet.createRow(4);
            d.createCell(0).setCellValue("EMP-NUM-001");
            d.createCell(1).setCellValue("Numeric User");
            d.createCell(2).setCellValue("numeric@oryfolks.com");
            // Set as NUMERIC cells (what Excel does when typing into unformatted/General cells)
            d.createCell(3).setCellValue(9876543210.0);
            d.createCell(12).setCellValue(55000);
            d.createCell(13).setCellValue("manager@oryfolks.com");
            d.createCell(15).setCellValue(999999999999.0);
            d.createCell(18).setCellValue(101234567890.0);
            d.createCell(20).setCellValue(50100123456789.0);

            // Add several blank pre-formatted rows to test skipping
            for (int r = 5; r <= 20; r++) {
                Row blank = sheet.createRow(r);
                for (int c = 0; c <= 20; c++) blank.createCell(c);
            }

            try (ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                wb.write(bos);
                file = new MockMultipartFile("file", "employees.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bos.toByteArray());
            }
        }

        EmployeeRepository repo = mock(EmployeeRepository.class);
        when(repo.findByEmployeeId(anyString())).thenReturn(Optional.empty());
        when(repo.findByEmail(anyString())).thenReturn(Optional.empty());
        List<Employee> saved = new ArrayList<>();
        when(repo.save(any(Employee.class))).thenAnswer(i -> {
            saved.add(i.getArgument(0));
            return i.getArgument(0);
        });

        BulkUploadController ctrl = new BulkUploadController();
        ReflectionTestUtils.setField(ctrl, "employeeRepository", repo);
        ReflectionTestUtils.setField(ctrl, "fileValidationUtil", new com.ofps.util.FileValidationUtil());
        ReflectionTestUtils.setField(ctrl, "auditLogService", mock(com.ofps.service.AuditLogService.class));
        ReflectionTestUtils.setField(ctrl, "reportingManagers", com.ofps.service.ReportingManagerFixture.directory());
        ReflectionTestUtils.setField(ctrl, "employeeService", loginMaker());

        List<String> errors = new ArrayList<>();
        Object body = ctrl.bulkUploadEmployees(file, () -> "hr@oryfolks.com").getBody();
        if (body instanceof java.util.Map<?, ?> m && m.get("errors") instanceof List<?> errs) {
            for (Object err : errs) errors.add(String.valueOf(err));
        }

        assertThat(problems(errors)).isEmpty();
        assertThat(saved).hasSize(1);
        Employee e = saved.get(0);
        assertThat(e.getPhone()).isEqualTo("9876543210");
        assertThat(e.getAadhaarNumber()).isEqualTo("999999999999");
        assertThat(e.getUan()).isEqualTo("101234567890");
        assertThat(e.getBankAccountNumber()).isEqualTo("50100123456789");
    }

    @Test
    void upload_limitsAadhaarPhoneUanIfscAndEmergencyContact() throws Exception {
        String[] headers = {
            "Employee ID", "Full Name", "Email", "Phone", "Aadhaar Number",
            "UAN Number", "IFSC Code", "Emergency Contact Phone", "Emergency Contact Person Name", "Reporting Manager"
        };
        // Test values with extra digits / formatting:
        // Phone: 919876543210 (12 digits with 91 prefix) -> 9876543210
        // Aadhaar: 12345678901234 (14 digits) -> 123456789012 (12 digits)
        // UAN: 10123456789012 (14 digits) -> 101234567890 (12 digits)
        // IFSC: HDFC000123456 -> HDFC0001234 (11 chars)
        // Emergency Phone: 999888777643 (12 digits as seen in user screenshot) -> 9998887776 (10 digits)
        String[] row = {
            "EMP-2026-LIMIT", "Limit Test", "limit.test@oryfolks.com", "919876543210",
            "12345678901234", "10123456789012", "HDFC000123456",
            "999888777643", "Lakshmi Bathala", "manager@oryfolks.com"
        };

        List<String> errors = new ArrayList<>();
        Employee e = upload(headers, row, errors).get(0);

        assertThat(e.getPhone()).isEqualTo("9876543210");
        assertThat(e.getAadhaarNumber()).isEqualTo("123456789012");
        assertThat(e.getUan()).isEqualTo("101234567890");
        assertThat(e.getIfscCode()).isEqualTo("HDFC0001234");
        assertThat(e.getEmergencyContactName()).isEqualTo("Lakshmi Bathala");
        assertThat(e.getEmergencyContactPhone()).isEqualTo("9998887776");
        assertThat(e.getEmergencyContact()).isEqualTo("9998887776");
    }

    @Test
    void upload_validatesPanFormatAndAccountDigits() throws Exception {
        String[] headers = {
            "Employee ID", "Full Name", "Email", "Salary", "PAN", "Account Number", "Reporting Manager"
        };
        // Valid row
        String[] validRow = {
            "EMP-VAL-001", "Valid Person", "val@oryfolks.com", "50000", "ABCDE1234F", "5010012345678923", "manager@oryfolks.com"
        };
        List<String> errors = new ArrayList<>();
        Employee e = upload(headers, validRow, errors).get(0);
        assertThat(problems(errors)).isEmpty();
        assertThat(e.getPanNumber()).isEqualTo("ABCDE1234F");
        assertThat(e.getBankAccountNumber()).isEqualTo("5010012345678923");

        // Invalid PAN format and short account number
        String[] invalidRow = {
            "EMP-VAL-002", "Invalid Person", "inval@oryfolks.com", "50000", "ABCDE12345", "12345", "manager@oryfolks.com"
        };
        errors.clear();
        upload(headers, invalidRow, errors);
        assertThat(errors).anyMatch(err -> err.contains("invalid PAN"));
        assertThat(errors).anyMatch(err -> err.contains("invalid bank account number"));
    }

    // ── The template is the Add Employee form's fields (2026-12-08) ─────────────────────────────────────

    /** The downloaded template, one row filled in under the given headings, uploaded. */
    private List<Employee> uploadTemplate(java.util.Map<Field, String> values, Employee existing, List<String> errors) throws Exception {
        EmployeeController templates = new EmployeeController();
        ReflectionTestUtils.setField(templates, "reportingManagers", com.ofps.service.ReportingManagerFixture.directory());
        MockMultipartFile file;
        try (XSSFWorkbook wb = new XSSFWorkbook(new java.io.ByteArrayInputStream(templates.downloadTemplate().getBody()))) {
            Row d = wb.getSheetAt(0).getRow(5);   // the first row after the example
            values.forEach((f, v) -> d.getCell(EmployeeTemplate.indexOf(f)).setCellValue(v));
            try (ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                wb.write(bos);
                file = new MockMultipartFile("file", "Employee_Master_Template.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", bos.toByteArray());
            }
        }
        return runUpload(file, existing, errors);
    }

    @Test
    void theExportsTotalLineIsNotTakenForAPerson() throws Exception {
        List<String> errors = new ArrayList<>();

        List<Employee> saved = upload(new String[] {"Employee ID", "First Name", "Email"},
                new String[] {"TOTAL: 20 Active Employees", "", ""}, errors);

        assertThat(saved).isEmpty();
        assertThat(errors).isEmpty();
    }

    @Test
    void theDownloadedTemplateFilledInLandsEveryValueInItsOwnField() throws Exception {
        java.util.Map<Field, String> values = fullRow();
        values.remove(Field.ANNUAL_CTC);   // left to the template's own formula, as a person filling it in would
        List<String> errors = new ArrayList<>();

        List<Employee> saved = uploadTemplate(values, null, errors);

        assertThat(errors).isEmpty();
        assertThat(saved).hasSize(1);   // the example row (EMP001, Venkata Ramana) is skipped
        Employee e = saved.get(0);
        assertThat(e.getEmployeeId()).isEqualTo("EMP-BULK-001");
        assertThat(e.getReportingManager()).isEqualTo("manager@oryfolks.com");
        assertThat(e.getWorkState()).isEqualTo("Andhra Pradesh");
        assertThat(e.getSalary()).isEqualByComparingTo("42000");
        assertThat(e.getAnnualCtc()).as("the template's formula, the same figure the Add Employee form fills in")
                .isEqualByComparingTo("537600");
        assertThat(e.getTaxRegime()).isEqualTo(TaxRegimeService.OLD_REGIME);
        assertThat(e.getEmergencyContactName()).isEqualTo("Lakshmi Bathala");
        assertThat(e.getRelationship()).isEqualTo("Parent");
    }

    private static final String[] BASIC = {"Employee ID", "Full Name", "Email", "Reporting Manager"};

    /** BASIC plus the given extra headings and values, one row. */
    private List<Employee> uploadWith(Employee existing, List<String> errors, String... headingValuePairs) throws Exception {
        String[] headers = new String[BASIC.length + headingValuePairs.length / 2];
        String[] row = new String[headers.length];
        System.arraycopy(BASIC, 0, headers, 0, BASIC.length);
        String[] basics = {"EMP-NEW-001", "New Person", "new.person@oryfolks.com", "manager@oryfolks.com"};
        System.arraycopy(basics, 0, row, 0, BASIC.length);
        for (int i = 0; i < headingValuePairs.length / 2; i++) {
            headers[BASIC.length + i] = headingValuePairs[2 * i];
            row[BASIC.length + i] = headingValuePairs[2 * i + 1];
        }
        return upload(0, existing, headers, row, errors);
    }

    private static Employee existing() {
        Employee e = new Employee();
        e.setId(7L);
        e.setEmployeeId("EMP-NEW-001");
        e.setPhone("9876511111");
        e.setGender("Female");
        e.setWorkState("Telangana");
        e.setSalary(new BigDecimal("30000.00"));
        e.setAnnualCtc(new BigDecimal("400000.00"));
        e.setTaxRegime(TaxRegimeService.NEW_REGIME);
        e.setStatus("Notice Period");
        return e;
    }

    @Test
    void annualCtcLeftBlankIsTheFormsOwnFigureForTheMonthlyGross() throws Exception {
        List<String> errors = new ArrayList<>();

        Employee e = uploadWith(null, errors, "Monthly Gross Salary *", "42000").get(0);

        assertThat(e.getSalary()).isEqualByComparingTo("42000");
        assertThat(e.getAnnualCtc()).isEqualByComparingTo("537600");   // (42,000 + 1,800 PF + 1,000) x 12
        assertThat(problems(errors)).isEmpty();
    }

    @Test
    void theOldSalaryHeadingStillReadsAsTheMonthlyGross() throws Exception {
        Employee e = uploadWith(null, new ArrayList<>(), "Salary", "55000").get(0);

        assertThat(e.getSalary()).isEqualByComparingTo("55000");
        assertThat(e.getAnnualCtc()).isEqualByComparingTo("693600");   // (55,000 + 1,800 PF + 1,000) x 12
    }

    @Test
    void aCtcThatDoesNotGoWithTheGrossIsReportedAndNotSaved() throws Exception {
        List<String> errors = new ArrayList<>();

        Employee e = uploadWith(null, errors, "Monthly Gross Salary", "42000", "Annual CTC", "450000").get(0);

        assertThat(e.getAnnualCtc()).isNull();
        assertThat(problems(errors)).containsExactly(
                "Row 2 (EMP-NEW-001): Annual CTC ₹4,50,000 and Monthly Gross ₹42,000 do not go together. The company's rule is CTC = "
                        + "(Monthly Gross + employer PF + ₹1,000 health insurance) x 12, so a Monthly Gross of ₹42,000 is a CTC of ₹5,37,600, "
                        + "and a CTC of ₹4,50,000 is a Monthly Gross of ₹34,828. Correct one of them, or leave Annual CTC blank to have it "
                        + "worked out - not saved.");
        assertThat(errors).anyMatch(m -> m.contains("still missing") && m.contains("Annual CTC"));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("a row that repeats an existing employee's unchanged gross and CTC is not refused, though the two predate the CTC rule")
    void anExistingEmployeesUnchangedFiguresAreNotRechecked() throws Exception {
        List<String> errors = new ArrayList<>();
        Employee e = uploadWith(existing(), errors, "Monthly Gross Salary", "30000", "Annual CTC", "400000").get(0);

        assertThat(e.getAnnualCtc()).isEqualByComparingTo("400000");
        assertThat(problems(errors)).isEmpty();
    }

    @Test
    void anExistingEmployeesUnchangedGrossKeepsTheirCtc() throws Exception {
        Employee e = uploadWith(existing(), new ArrayList<>(), "Monthly Gross Salary", "30000").get(0);

        assertThat(e.getAnnualCtc()).isEqualByComparingTo("400000");
        org.mockito.Mockito.verify(revisions).record(eq("EMP-NEW-001"), any(), any(), any(), any(), eq("hr@oryfolks.com"), eq("Bulk upload"));
    }

    @Test
    void pastTheFirstEntryAnUploadDoesNotChangePay() throws Exception {
        List<String> errors = new ArrayList<>();
        Employee e = uploadWith(existing(), errors, "Monthly Gross Salary", "42000", "Annual CTC", "537600").get(0);

        assertThat(e.getSalary()).isEqualByComparingTo("30000");
        assertThat(e.getAnnualCtc()).isEqualByComparingTo("400000");
        assertThat(errors).anyMatch(m -> m.contains("Monthly Gross not changed"))
                .anyMatch(m -> m.contains("Annual CTC not changed"));
    }

    @Test
    void anAccountChangedByUploadIsAnnouncedToThePerson() throws Exception {
        Employee on = existing();
        on.setBankAccountNumber("111122223333");
        uploadWith(on, new ArrayList<>(), "Bank Account Number", "999988887777");

        org.mockito.Mockito.verify(bankNotice).changed(
                org.mockito.ArgumentMatchers.argThat(before -> before != null && before.account().equals("111122223333")),
                org.mockito.ArgumentMatchers.argThat(saved -> "999988887777".equals(saved.getBankAccountNumber())),
                org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void theFirstPayEntryGetsTheFormsCtcAndIsLoggedAsASalaryRevision() throws Exception {
        Employee unpaid = existing();
        unpaid.setSalary(null);
        unpaid.setAnnualCtc(null);
        Employee e = uploadWith(unpaid, new ArrayList<>(), "Monthly Gross Salary", "42000").get(0);

        assertThat(e.getSalary()).isEqualByComparingTo("42000");
        assertThat(e.getAnnualCtc()).isEqualByComparingTo("537600");   // (42,000 + 1,800 PF + 1,000) x 12
        org.mockito.Mockito.verify(revisions).record("EMP-NEW-001",
                null, e.getSalary(), null, e.getAnnualCtc(), "hr@oryfolks.com", "Bulk upload");
    }

    @Test
    void aNewEmployeeGetsTheFormsDefaults() throws Exception {
        LocalDate join = LocalDate.now().minusMonths(1);
        String joinText = join.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"));

        Employee e = uploadWith(null, new ArrayList<>(), "Date of Joining", joinText).get(0);

        assertThat(e.getEmploymentType()).isEqualTo("Full-Time");
        assertThat(e.getTaxRegime()).isEqualTo(TaxRegimeService.NEW_REGIME);
        assertThat(e.getNationality()).isEqualTo("Indian");
        assertThat(e.getAccountType()).isEqualTo("Savings");
        assertThat(e.getProbationEndDate()).as("6 months, the form's default").isEqualTo(join.plusMonths(6));
        assertThat(e.getStatus()).isEqualTo("Probation");
    }

    @Test
    void probationNotApplicableIsActiveFromDayOne() throws Exception {
        String joinText = LocalDate.now().minusMonths(1).format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"));

        Employee e = uploadWith(null, new ArrayList<>(), "Date of Joining", joinText, "Probation Period", "Not applicable").get(0);

        assertThat(e.getProbationEndDate()).isNull();
        assertThat(e.getStatus()).isEqualTo("Active");
    }

    @Test
    void anInternGetsAnInternshipAndAProbationFromJoining() throws Exception {
        Employee e = uploadWith(null, new ArrayList<>(), "Employment Type", "Intern", "Date of Joining", "01/12/2026",
                "Internship Duration", "6 months").get(0);

        assertThat(e.getInternshipMonths()).isEqualTo(6);
        assertThat(e.getInternshipEndDate()).isEqualTo(LocalDate.of(2027, 6, 1));
        assertThat(e.getProbationEndDate()).isEqualTo(LocalDate.of(2027, 6, 1));
        assertThat(e.getStatus()).isEqualTo(LocalDate.of(2027, 6, 1).isBefore(LocalDate.now()) ? "Active" : "Probation");
    }

    @Test
    void aChoiceTypedInAnotherCaseIsSavedInTheListsOwnSpelling() throws Exception {
        List<String> errors = new ArrayList<>();

        Employee e = uploadWith(null, errors, "Work State", "  tamil   NADU ", "Gender", "female", "Tax Regime", "old",
                "Relationship", "SPOUSE").get(0);

        assertThat(e.getWorkState()).isEqualTo("Tamil Nadu");
        assertThat(e.getGender()).isEqualTo("Female");
        assertThat(e.getTaxRegime()).isEqualTo(TaxRegimeService.OLD_REGIME);
        assertThat(e.getRelationship()).isEqualTo("Spouse");
        assertThat(problems(errors)).isEmpty();
    }

    @Test
    void aValueNotOnTheFormsListIsReportedAndTheStoredValueKept() throws Exception {
        List<String> errors = new ArrayList<>();

        Employee e = uploadWith(existing(), errors, "Work State", "Tamilnadu", "Gender", "F").get(0);

        assertThat(e.getWorkState()).isEqualTo("Telangana");
        assertThat(e.getGender()).isEqualTo("Female");
        assertThat(problems(errors)).containsExactly(
                "Row 2 (EMP-NEW-001): unrecognised Gender 'F' - not saved. Pick it from the dropdown in that column.",
                "Row 2 (EMP-NEW-001): unrecognised Work State 'Tamilnadu' - not saved. Pick it from the dropdown in that column.");
    }

    @Test
    void blankCellsNeverEraseWhatIsStored() throws Exception {
        Employee e = uploadWith(existing(), new ArrayList<>(), "Phone", "", "Gender", "-", "Work State", "",
                "Monthly Gross Salary", "", "Status", "").get(0);

        assertThat(e.getPhone()).isEqualTo("9876511111");
        assertThat(e.getGender()).isEqualTo("Female");
        assertThat(e.getWorkState()).isEqualTo("Telangana");
        assertThat(e.getSalary()).isEqualByComparingTo("30000");
        assertThat(e.getStatus()).isEqualTo("Notice Period");
    }

    @Test
    void aRowThatLacksWhatTheFormRequiresIsImportedAndTheGapsListed() throws Exception {
        List<String> errors = new ArrayList<>();

        List<Employee> saved = uploadWith(null, errors, "Work State", "");

        assertThat(saved).hasSize(1);
        assertThat(errors).containsExactly("Row 2 (EMP-NEW-001): saved, but still missing what Add Employee requires: "
                + "Phone, Date of Birth, Gender, Street Address, Department, Designation, Date of Joining, Work State, Work Location, Monthly Gross Salary, "
                + "Annual CTC, Aadhaar Number, PAN Number, Bank Name, Bank Account Number, IFSC Code, Contact Name, Contact Phone, Relationship.");
    }

    @Test
    void anExistingEmployeesRegimeChangeGoesThroughTheRegimeHistory() throws Exception {
        uploadWith(existing(), new ArrayList<>(), "Tax Regime", "Old");

        org.mockito.Mockito.verify(regimes).switchRegime(eq("EMP-NEW-001"), eq(TaxRegimeService.OLD_REGIME), eq("hr@oryfolks.com"),
                eq(com.ofps.model.TaxRegimeHistory.SOURCE_HR_OVERRIDE), eq("Changed in bulk upload"), any(), any(), any());
    }

    @Test
    void theAddressIsWrittenFromItsPartsAsTheFormDoes() throws Exception {
        List<String> errors = new ArrayList<>();

        Employee e = uploadWith(null, errors, "Street Address", "Flat 4, Lake View", "City", "Hyderabad",
                "State", "telangana", "Pincode", "50003").get(0);

        assertThat(e.getAddress()).isEqualTo("Flat 4, Lake View, Hyderabad, Telangana");
        assertThat(problems(errors)).containsExactly("Row 2 (EMP-NEW-001): Pincode '50003' is not 6 digits - left out of the address.");
    }

    @Test
    void aDateThatIsNotADateIsReportedNotDropped() throws Exception {
        List<String> errors = new ArrayList<>();

        Employee e = uploadWith(null, errors, "Date of Joining", "31/31/2026").get(0);

        assertThat(e.getJoinDate()).isNull();
        assertThat(problems(errors)).containsExactly(
                "Row 2 (EMP-NEW-001): Date of Joining '31/31/2026' is not a date (DD/MM/YYYY) - not saved.");
    }

    // ── Reporting Manager is mandatory on every row ──────────────────────────────────────────────────

    private static final String[] MANAGER_HEADERS = {"Employee ID", "Full Name", "Email", "Reporting Manager"};

    private List<Employee> uploadWithManager(String manager, List<String> errors) throws Exception {
        return upload(MANAGER_HEADERS, new String[] {"EMP-RM-001", "New Joiner", "new.joiner@oryfolks.com", manager}, errors);
    }

    @Test
    void aRowWithoutAReportingManagerIsNotImported() throws Exception {
        for (String blank : new String[] {"", "-"}) {
            List<String> errors = new ArrayList<>();

            assertThat(uploadWithManager(blank, errors)).isEmpty();
            assertThat(errors).containsExactly("Row 2 (EMP-RM-001): Reporting Manager is required. Row not imported.");
        }
    }

    @Test
    void aRowNamingSomeoneWhoIsNotAManagerIsNotImported() throws Exception {
        List<String> errors = new ArrayList<>();

        assertThat(uploadWithManager("someone@else.com", errors)).isEmpty();
        assertThat(errors).singleElement().asString().contains("EMP-RM-001", "'someone@else.com' is not a manager", "not imported");
    }

    @Test
    void aManagerNamedAnotherWayIsStoredAsTheirEmail() throws Exception {
        List<String> errors = new ArrayList<>();

        assertThat(uploadWithManager("Demo Manager Two", errors).get(0).getReportingManager()).isEqualTo("manager2@oryfolks.com");
        assertThat(errors).noneMatch(e -> e.contains("Reporting Manager"));
    }

    @Test
    void aSheetWithoutTheColumnImportsNothing() throws Exception {
        List<String> errors = new ArrayList<>();

        List<Employee> saved = upload(new String[] {"Employee ID", "Full Name", "Email"},
                new String[] {"EMP-RM-002", "No Column", "no.column@oryfolks.com"}, errors);

        assertThat(saved).isEmpty();
        assertThat(errors).anyMatch(e -> e.contains("Reporting Manager is required"));
    }

    // ── Logins: a new person gets Add Employee's login and welcome email ─────────────────────────────

    @Test
    void aNewEmployeeGetsALoginAndTheWelcomeEmailLikeAddEmployee() throws Exception {
        List<String> errors = new ArrayList<>();
        Employee e = uploadWith(null, errors).get(0);

        verify(staff).createLoginForImported(e);
        assertThat(answer.get("loginsCreated")).isEqualTo(1);
        assertThat(answer.get("welcomeEmailsSent")).isEqualTo(1);
        assertThat(problems(errors)).isEmpty();
    }

    @Test
    void anExistingEmployeeIsNeverEmailedByAnUpload() throws Exception {
        List<String> errors = new ArrayList<>();
        uploadWith(existing(), errors, "Phone", "9876522222");

        verify(staff, never()).createLoginForImported(any());
        assertThat(answer.get("loginsCreated")).isEqualTo(0);
        assertThat(problems(errors)).isEmpty();
    }

    @Test
    void anExistingEmployeeWithoutALoginIsListedNotEmailed() throws Exception {
        nobodyHasALogin = true;
        List<String> errors = new ArrayList<>();
        uploadWith(existing(), errors, "Phone", "9876522222");

        verify(staff, never()).createLoginForImported(any());
        assertThat(errors).anyMatch(e -> e.contains("has no login yet") && e.contains("Resend Credentials"));
    }

    @Test
    void aFailedWelcomeEmailIsListedAndNoPasswordIsShown() throws Exception {
        mailFails = true;
        List<String> errors = new ArrayList<>();
        uploadWith(null, errors);

        assertThat(answer.get("loginsCreated")).isEqualTo(1);
        assertThat(answer.get("welcomeEmailsSent")).isEqualTo(0);
        assertThat(errors).anyMatch(e -> e.contains("login new.person created, but the welcome email was not sent")
                && e.contains("Resend Credentials"));
        assertThat(answer.containsKey("tempPassword")).isFalse();
    }

    @Test
    void someoneWhoHasLeftGetsNoLogin() throws Exception {
        List<String> errors = new ArrayList<>();
        uploadWith(null, errors, "Status", "Terminated");

        verify(staff, never()).createLoginForImported(any());
        assertThat(errors).anyMatch(e -> e.contains("no login created: their status is Terminated"));
    }

    @Test
    void aRowWithoutAnEmailGetsNoLogin() throws Exception {
        List<String> errors = new ArrayList<>();
        upload(BASIC, new String[]{"EMP-NEW-002", "No Mail", "", "manager@oryfolks.com"}, errors);

        assertThat(answer.get("loginsCreated")).isEqualTo(0);
        assertThat(errors).anyMatch(e -> e.contains("no email, so no login was created"));
    }

    @Test
    void anEmailOffTheCompanyDomainIsNotSavedAndGetsNoLogin() throws Exception {
        List<String> errors = new ArrayList<>();
        Employee e = upload(BASIC, new String[]{"EMP-NEW-002", "Gmail Person", "gmail.person@gmail.com", "manager@oryfolks.com"}, errors).get(0);

        assertThat(e.getEmail()).isNull();
        verify(staff, never()).createLoginForImported(any());
        assertThat(errors).anyMatch(x -> x.contains("'gmail.person@gmail.com' is not a valid @oryfolks.com address"));
        assertThat(errors).noneMatch(x -> x.contains("no email, so no login"));
    }

    @Test
    void anEmailInCapitalsIsSavedInSmallLetters() throws Exception {
        List<String> errors = new ArrayList<>();
        Employee e = upload(BASIC, new String[]{"EMP-NEW-002", "Caps Person", "Caps.Person@OryFolks.com", "manager@oryfolks.com"}, errors).get(0);

        assertThat(e.getEmail()).isEqualTo("caps.person@oryfolks.com");
        assertThat(problems(errors)).isEmpty();
    }

    @Test
    void anUploadNeverChangesTheEmailSomeoneSignsInWith() throws Exception {
        Employee onFile = existing();
        onFile.setEmail("old.address@oryfolks.com");
        List<String> errors = new ArrayList<>();
        Employee e = uploadWith(onFile, errors).get(0);   // the row says new.person@oryfolks.com

        assertThat(e.getEmail()).isEqualTo("old.address@oryfolks.com");
        assertThat(errors).anyMatch(x -> x.contains("Email cannot be changed by an upload") && x.contains("kept old.address@oryfolks.com"));
    }

    @Test
    void aRowWithSomeoneElsesEmailIsNotImportedAndTheirEmployeeIdIsNotRewritten() throws Exception {
        Employee other = new Employee();
        other.setId(3L);
        other.setEmployeeId("EMP-2024-003");
        other.setName("Someone Else");
        other.setEmail("new.person@oryfolks.com");
        emailOwner = other;
        List<String> errors = new ArrayList<>();
        List<Employee> saved = uploadWith(null, errors);   // EMP-NEW-001 with new.person@oryfolks.com

        assertThat(saved).isEmpty();
        assertThat(other.getEmployeeId()).isEqualTo("EMP-2024-003");
        assertThat(errors).anyMatch(x -> x.contains("already belongs to EMP-2024-003 (Someone Else)") && x.contains("Row not imported"));
        verify(staff, never()).createLoginForImported(any());
    }

    // ── Bug-012: the IFSC follows the bank ─────────────────────────────────────────────────────────────

    @Test
    void aBadIfscIsReportedWithTheRowsOwnBanksCode() throws Exception {
        java.util.Map<Field, String> values = fullRow();
        values.put(Field.BANK_NAME, "Axis Bank");
        values.put(Field.IFSC, "AXI00012345");
        List<String> errors = new ArrayList<>();
        Employee saved = runUpload(buildUploadFile(inTemplateOrder(values)), null, errors).get(0);

        assertThat(problems(errors)).singleElement().asString()
                .contains("IFSC Code 'AXI00012345' must look like UTIB0001234 - not saved.");
        assertThat(saved.getIfscCode()).isNull();
        assertThat(saved.getBankName()).isEqualTo("Axis Bank");   // nothing on record to mix it with
        assertThat(saved.getBankAccountNumber()).isEqualTo("50100999999998");
    }

    @Test
    void anIfscOfAnotherBankIsNotSaved() throws Exception {
        java.util.Map<Field, String> values = fullRow();
        values.put(Field.BANK_NAME, "ICICI Bank");                // the row's IFSC is still HDFC0001234
        List<String> errors = new ArrayList<>();
        Employee saved = runUpload(buildUploadFile(inTemplateOrder(values)), null, errors).get(0);

        assertThat(problems(errors)).singleElement().asString()
                .contains("IFSC Code 'HDFC0001234' does not belong to ICICI Bank, whose codes start with ICIC")
                .contains("ICIC0001234");
        assertThat(saved.getIfscCode()).isNull();
    }

    @Test
    void aRefusedIfscLeavesTheBankAndAccountOnRecordAsTheyWere() throws Exception {
        Employee on = existing();
        on.setBankName("HDFC Bank");
        on.setBankAccountNumber("111122223333");
        on.setIfscCode("HDFC0000123");
        for (String ifsc : new String[] {"AXI00012345", "HDFC0000123", ""}) {   // malformed, another bank's, left out
            List<String> errors = new ArrayList<>();
            uploadWith(on, errors, "Bank Name", "Axis Bank", "Bank Account Number", "999988887777", "IFSC Code", ifsc);

            assertThat(errors).as(ifsc).anyMatch(m -> m.contains("The bank name and account number were left as they were."));
            assertThat(on.getBankName()).isEqualTo("HDFC Bank");
            assertThat(on.getBankAccountNumber()).isEqualTo("111122223333");
            assertThat(on.getIfscCode()).isEqualTo("HDFC0000123");
        }
    }

    @Test
    void anOldMismatchSentBackUnchangedIsNotRaisedAgain() throws Exception {
        Employee on = existing();
        on.setBankName("ICICI Bank");
        on.setIfscCode("HDFC0000123");
        List<String> errors = new ArrayList<>();
        uploadWith(on, errors, "Bank Name", "ICICI Bank", "IFSC Code", "HDFC0000123");

        assertThat(errors).noneMatch(m -> m.contains("IFSC Code '"));
        assertThat(on.getIfscCode()).isEqualTo("HDFC0000123");
    }
    // ── New joiners: the ID is made from the initials, so the sheet leaves it blank ─────────────────

    private static final String[] NEW_JOINER = {"Employee ID", "First Name", "Last Name", "Email", "Reporting Manager"};

    @Test
    void aNewJoinerWithNoEmployeeIdIsGivenOneFromTheirInitials() throws Exception {
        List<String> errors = new ArrayList<>();
        Employee e = upload(NEW_JOINER, new String[] {"", "Thanusree", "Challagundla", "c.thanusree@oryfolks.com",
                "manager@oryfolks.com"}, errors).get(0);

        assertThat(e.getEmployeeId()).isEqualTo("OF-IT-CT-021");
        assertThat(e.getFirstName()).isEqualTo("Thanusree");
        assertThat(e.getLastName()).isEqualTo("Challagundla");
        assertThat(e.getName()).isEqualTo("Thanusree Challagundla");
        assertThat(problems(errors)).isEmpty();
    }

    @Test
    void aNewJoinerWithoutALastNameIsNotImported() throws Exception {
        List<String> errors = new ArrayList<>();
        List<Employee> saved = upload(NEW_JOINER, new String[] {"", "Thanusree", "", "c.thanusree@oryfolks.com",
                "manager@oryfolks.com"}, errors);

        assertThat(saved).isEmpty();
        assertThat(errors).singleElement().asString().contains("First Name and Last Name are both needed");
    }

    @Test
    void aNewJoinerWithNoIdAndNoEmailIsNotImportedSoASecondUploadCannotAddThemTwice() throws Exception {
        List<String> errors = new ArrayList<>();
        List<Employee> saved = upload(NEW_JOINER, new String[] {"", "Thanusree", "Challagundla", "",
                "manager@oryfolks.com"}, errors);

        assertThat(saved).isEmpty();
        assertThat(errors).singleElement().asString().contains("needs a valid @oryfolks.com email");
    }

    @Test
    void anOlderSheetsOneNameColumnIsSplitForANewEmployee() throws Exception {
        String[] headers = {"Employee ID", "Full Name", "Email", "Reporting Manager"};
        Employee e = upload(headers, new String[] {"", "Siva Kumar Chundru", "c.siva@oryfolks.com",
                "manager@oryfolks.com"}, new ArrayList<>()).get(0);

        assertThat(e.getFirstName()).isEqualTo("Siva Kumar");
        assertThat(e.getLastName()).isEqualTo("Chundru");
        assertThat(e.getEmployeeId()).isEqualTo("OF-IT-CS-021");
    }

    @Test
    void aBlankLastNameCellKeepsTheOneOnRecord() throws Exception {
        Employee onRecord = existing();
        onRecord.setFirstName("Old");
        onRecord.setLastName("Bathala");
        onRecord.setName("Old Bathala");
        Employee e = upload(0, onRecord, NEW_JOINER, new String[] {onRecord.getEmployeeId(), "Manisha", "", "",
                "manager@oryfolks.com"}, new ArrayList<>()).get(0);

        assertThat(e.getName()).isEqualTo("Manisha Bathala");
    }
}
