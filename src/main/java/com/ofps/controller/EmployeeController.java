package com.ofps.controller;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import java.util.List;
import java.util.Map;
import java.util.Arrays;
import java.util.Optional;
import com.ofps.common.EmployeeExportFormat;
import com.ofps.model.Employee;

@RestController
@RequestMapping("/api/employees")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN','MANAGER')")
public class EmployeeController {

    @Autowired private com.ofps.service.PayCorrectionService payCorrections;

    @Autowired
    private com.ofps.service.EmployeeService employeeService;

    @Autowired
    private com.ofps.repository.EmployeeRepository employeeRepository;

    @Autowired
    private com.ofps.service.ReportingManagerDirectory reportingManagers;

    @Autowired
    private com.ofps.service.AuditLogService auditLogService;

    @Autowired
    private com.ofps.security.AuthorizationService authz;

    @Autowired
    private com.ofps.service.SalaryRevisionService salaryRevisionService;

    /** The choices for the Reporting Manager dropdown. */
    @GetMapping("/reporting-managers")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public List<com.ofps.service.ReportingManagerDirectory.Choice> getReportingManagers() {
        return reportingManagers.choices();
    }

    /** The example on row 5 (skipped by the upload, as EMP001 / Venkata), one value per template column. */
    private static Map<com.ofps.common.EmployeeTemplate.Field, String> exampleRow() {
        java.util.Map<com.ofps.common.EmployeeTemplate.Field, String> ex = new java.util.EnumMap<>(com.ofps.common.EmployeeTemplate.Field.class);
        ex.put(com.ofps.common.EmployeeTemplate.Field.FIRST_NAME, "Venkata");
        ex.put(com.ofps.common.EmployeeTemplate.Field.LAST_NAME, "Ramana");
        ex.put(com.ofps.common.EmployeeTemplate.Field.EMAIL, "venkata.ramana@oryfolks.com");
        ex.put(com.ofps.common.EmployeeTemplate.Field.PHONE, "9876543210");
        ex.put(com.ofps.common.EmployeeTemplate.Field.DATE_OF_BIRTH, "15/03/1990");
        ex.put(com.ofps.common.EmployeeTemplate.Field.GENDER, "Male");
        ex.put(com.ofps.common.EmployeeTemplate.Field.MARITAL_STATUS, "Married");
        ex.put(com.ofps.common.EmployeeTemplate.Field.NATIONALITY, "Indian");
        ex.put(com.ofps.common.EmployeeTemplate.Field.BLOOD_GROUP, "O+");
        ex.put(com.ofps.common.EmployeeTemplate.Field.STREET_ADDRESS, "12, Gandhi Nagar");
        ex.put(com.ofps.common.EmployeeTemplate.Field.CITY, "Chennai");
        ex.put(com.ofps.common.EmployeeTemplate.Field.STATE, "Tamil Nadu");
        ex.put(com.ofps.common.EmployeeTemplate.Field.PINCODE, "600001");
        ex.put(com.ofps.common.EmployeeTemplate.Field.DEPARTMENT, "Engineering");
        ex.put(com.ofps.common.EmployeeTemplate.Field.DESIGNATION, "Software Engineer");
        ex.put(com.ofps.common.EmployeeTemplate.Field.EMPLOYMENT_TYPE, "Full-Time");
        ex.put(com.ofps.common.EmployeeTemplate.Field.DATE_OF_JOINING, "01/04/2023");
        ex.put(com.ofps.common.EmployeeTemplate.Field.PROBATION_PERIOD, "6 months");
        ex.put(com.ofps.common.EmployeeTemplate.Field.STATUS, "Active");
        ex.put(com.ofps.common.EmployeeTemplate.Field.WORK_STATE, "Tamil Nadu");
        ex.put(com.ofps.common.EmployeeTemplate.Field.WORK_LOCATION, "Chennai HQ");
        ex.put(com.ofps.common.EmployeeTemplate.Field.REPORTING_MANAGER, "manager@oryfolks.com");
        ex.put(com.ofps.common.EmployeeTemplate.Field.PF_NUMBER, "PF/TN/12345");
        ex.put(com.ofps.common.EmployeeTemplate.Field.UAN, "101234567890");
        ex.put(com.ofps.common.EmployeeTemplate.Field.MONTHLY_GROSS, "55000");
        ex.put(com.ofps.common.EmployeeTemplate.Field.ANNUAL_CTC,
                com.ofps.common.SalaryStructure.annualCtcFor(new java.math.BigDecimal("55000")).toPlainString());
        ex.put(com.ofps.common.EmployeeTemplate.Field.TAX_REGIME, "New");
        ex.put(com.ofps.common.EmployeeTemplate.Field.AADHAAR, "123456789012");
        ex.put(com.ofps.common.EmployeeTemplate.Field.PAN, "ABCDE1234F");
        ex.put(com.ofps.common.EmployeeTemplate.Field.BANK_NAME, "HDFC Bank");
        ex.put(com.ofps.common.EmployeeTemplate.Field.ACCOUNT_NUMBER, "50100123456789");
        ex.put(com.ofps.common.EmployeeTemplate.Field.IFSC, "HDFC0001234");
        ex.put(com.ofps.common.EmployeeTemplate.Field.ACCOUNT_TYPE, "Savings");
        ex.put(com.ofps.common.EmployeeTemplate.Field.CONTACT_NAME, "Lakshmi Bathala");
        ex.put(com.ofps.common.EmployeeTemplate.Field.CONTACT_PHONE, "9998887776");
        ex.put(com.ofps.common.EmployeeTemplate.Field.RELATIONSHIP, "Spouse");
        return ex;
    }

    // ADMIN only, like the upload itself: the template lists the managers' e-mails, so it is no longer public.
    // The columns are the Add Employee form's fields, in the form's order and under its labels (EmployeeTemplate), so a sheet
    // carries everything the form asks for; BulkUploadController reads the sheet by the same list.
    @GetMapping("/template")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<byte[]> downloadTemplate() {
        try {
            org.apache.poi.xssf.usermodel.XSSFWorkbook workbook = new org.apache.poi.xssf.usermodel.XSSFWorkbook();
            org.apache.poi.xssf.usermodel.XSSFSheet sheet = workbook.createSheet("Employees");

            // ── Column definitions ──────────────────────────────────────
            java.util.List<com.ofps.common.EmployeeTemplate.Column> columns = com.ofps.common.EmployeeTemplate.COLUMNS;
            int lastCol = columns.size() - 1;
            int ctcCol = com.ofps.common.EmployeeTemplate.indexOf(com.ofps.common.EmployeeTemplate.Field.ANNUAL_CTC);
            String grossLetter = com.ofps.common.EmployeeTemplate.letter(
                    com.ofps.common.EmployeeTemplate.indexOf(com.ofps.common.EmployeeTemplate.Field.MONTHLY_GROSS));

            // ── Section colours: one per Add Employee step ─────────────
            java.util.Map<String, int[]> sectionColors = Map.of(
                com.ofps.common.EmployeeTemplate.PERSONAL, new int[]{30, 87, 153},
                com.ofps.common.EmployeeTemplate.PROFESSIONAL, new int[]{15, 107, 107},
                com.ofps.common.EmployeeTemplate.SALARY, new int[]{111, 45, 168},
                com.ofps.common.EmployeeTemplate.BANK, new int[]{30, 126, 52},
                com.ofps.common.EmployeeTemplate.EMERGENCY, new int[]{167, 29, 42});

            // Shared font helpers
            java.util.function.Function<int[], org.apache.poi.xssf.usermodel.XSSFCellStyle> makeSectionStyle = (rgb) -> {
                org.apache.poi.xssf.usermodel.XSSFCellStyle s = workbook.createCellStyle();
                s.setFillForegroundColor(new org.apache.poi.xssf.usermodel.XSSFColor(
                    new byte[]{(byte)rgb[0],(byte)rgb[1],(byte)rgb[2]}, null));
                s.setFillPattern(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
                org.apache.poi.xssf.usermodel.XSSFFont f = workbook.createFont();
                f.setBold(true); f.setColor(new org.apache.poi.xssf.usermodel.XSSFColor(
                    new byte[]{(byte)255,(byte)255,(byte)255}, null));
                f.setFontHeightInPoints((short)10);
                s.setFont(f);
                s.setAlignment(org.apache.poi.ss.usermodel.HorizontalAlignment.CENTER);
                s.setVerticalAlignment(org.apache.poi.ss.usermodel.VerticalAlignment.CENTER);
                return s;
            };

            // ── ROW 0: Title ───────────────────────────────────────────
            org.apache.poi.xssf.usermodel.XSSFRow titleRow = sheet.createRow(0);
            titleRow.setHeight((short)700);
            org.apache.poi.xssf.usermodel.XSSFCell titleCell = titleRow.createCell(0);
            titleCell.setCellValue("OryFolks Payroll — Employee Master Template");
            org.apache.poi.xssf.usermodel.XSSFCellStyle titleStyle = workbook.createCellStyle();
            titleStyle.setFillForegroundColor(new org.apache.poi.xssf.usermodel.XSSFColor(
                new byte[]{(byte)30,(byte)87,(byte)153}, null));
            titleStyle.setFillPattern(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
            titleStyle.setAlignment(org.apache.poi.ss.usermodel.HorizontalAlignment.CENTER);
            titleStyle.setVerticalAlignment(org.apache.poi.ss.usermodel.VerticalAlignment.CENTER);
            org.apache.poi.xssf.usermodel.XSSFFont titleFont = workbook.createFont();
            titleFont.setBold(true); titleFont.setFontHeightInPoints((short)16);
            titleFont.setColor(new org.apache.poi.xssf.usermodel.XSSFColor(
                new byte[]{(byte)255,(byte)255,(byte)255}, null));
            titleStyle.setFont(titleFont);
            titleCell.setCellStyle(titleStyle);
            sheet.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(0, 0, 0, lastCol));

            // ── ROW 1: Subtitle ────────────────────────────────────────
            org.apache.poi.xssf.usermodel.XSSFRow subRow = sheet.createRow(1);
            subRow.setHeight((short)400);
            org.apache.poi.xssf.usermodel.XSSFCell subCell = subRow.createCell(0);
            subCell.setCellValue("Row 5 is an example: replace it with your first employee, or leave it (it is skipped) and start at Row 6. "
                    + "Do NOT modify or delete rows 1–4. The columns are the Add Employee form's fields; * marks the ones the form requires. "
                    + "New joiner: leave Employee ID blank, it is made from the initials and the next serial (OF-IT-XX-000); First Name, "
                    + "Last Name, Email and Reporting Manager must be filled. Give an Employee ID only to update someone already on record. "
                    + "A row missing another * field is imported and the upload message lists what is still missing. Pick the dropdown fields from their lists. "
                    + "Annual CTC fills itself from Monthly Gross Salary, as on the form (you can type over it). Dates: DD/MM/YYYY.");
            org.apache.poi.xssf.usermodel.XSSFCellStyle subStyle = workbook.createCellStyle();
            subStyle.setFillForegroundColor(new org.apache.poi.xssf.usermodel.XSSFColor(
                new byte[]{(byte)200,(byte)219,(byte)242}, null));
            subStyle.setFillPattern(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
            subStyle.setAlignment(org.apache.poi.ss.usermodel.HorizontalAlignment.LEFT);
            subStyle.setVerticalAlignment(org.apache.poi.ss.usermodel.VerticalAlignment.CENTER);
            subCell.setCellStyle(subStyle);
            sheet.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(1, 1, 0, lastCol));

            // ── ROW 2: Section headers ─────────────────────────────────
            org.apache.poi.xssf.usermodel.XSSFRow sectionRow = sheet.createRow(2);
            sectionRow.setHeight((short)500);
            for (int[] span : com.ofps.common.EmployeeTemplate.sectionSpans()) {
                int startCol = span[0];
                int endCol = span[1];
                String section = columns.get(startCol).section();
                org.apache.poi.xssf.usermodel.XSSFCellStyle style = makeSectionStyle.apply(sectionColors.get(section));
                org.apache.poi.xssf.usermodel.XSSFCell sc = sectionRow.createCell(startCol);
                sc.setCellValue(section);
                sc.setCellStyle(style);
                if (endCol > startCol)
                    sheet.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(2, 2, startCol, endCol));
                // fill blank cells in merged range with same style
                for (int c = startCol + 1; c <= endCol; c++) sectionRow.createCell(c).setCellStyle(style);
            }

            // ── ROW 3: Column headers ──────────────────────────────────
            org.apache.poi.xssf.usermodel.XSSFRow headerRow = sheet.createRow(3);
            headerRow.setHeight((short)600);
            org.apache.poi.xssf.usermodel.XSSFCellStyle headerStyle = workbook.createCellStyle();
            headerStyle.setFillForegroundColor(new org.apache.poi.xssf.usermodel.XSSFColor(
                new byte[]{(byte)68,(byte)114,(byte)196}, null));
            headerStyle.setFillPattern(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
            headerStyle.setAlignment(org.apache.poi.ss.usermodel.HorizontalAlignment.CENTER);
            headerStyle.setVerticalAlignment(org.apache.poi.ss.usermodel.VerticalAlignment.CENTER);
            headerStyle.setWrapText(true);
            org.apache.poi.xssf.usermodel.XSSFFont hFont = workbook.createFont();
            hFont.setBold(true); hFont.setFontHeightInPoints((short)9);
            hFont.setColor(new org.apache.poi.xssf.usermodel.XSSFColor(
                new byte[]{(byte)255,(byte)255,(byte)255}, null));
            headerStyle.setFont(hFont);
            org.apache.poi.ss.usermodel.BorderStyle thin = org.apache.poi.ss.usermodel.BorderStyle.THIN;
            headerStyle.setBorderBottom(thin); headerStyle.setBorderTop(thin);
            headerStyle.setBorderLeft(thin); headerStyle.setBorderRight(thin);
            for (int i = 0; i <= lastCol; i++) {
                org.apache.poi.xssf.usermodel.XSSFCell c = headerRow.createCell(i);
                c.setCellValue(columns.get(i).heading());
                c.setCellStyle(headerStyle);
            }

            // ── Text format ("@") for every typed column; Annual CTC is a number the sheet works out ─────────
            // Long digit sequences (Aadhaar: 12 digits, UAN: 12 digits, Bank Account: 9-18 digits, Phone: 10 digits)
            // are converted by Excel into scientific notation (e.g. 1E+13) under the default "General" format.
            // Explicitly setting the DataFormat to "@" (Text) forces Excel to retain plain digits as entered.
            short textFormat = workbook.createDataFormat().getFormat("@");
            org.apache.poi.xssf.usermodel.XSSFCellStyle textStyle = workbook.createCellStyle();
            textStyle.setDataFormat(textFormat);
            org.apache.poi.xssf.usermodel.XSSFCellStyle ctcStyle = workbook.createCellStyle();
            ctcStyle.setDataFormat(workbook.createDataFormat().getFormat("0"));
            ctcStyle.setFillForegroundColor(new org.apache.poi.xssf.usermodel.XSSFColor(
                new byte[]{(byte)242,(byte)242,(byte)242}, null));
            ctcStyle.setFillPattern(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
            for (int i = 0; i <= lastCol; i++) {
                sheet.setDefaultColumnStyle(i, i == ctcCol ? ctcStyle : textStyle);
            }

            // ── ROW 4: Example data row ────────────────────────────────
            org.apache.poi.xssf.usermodel.XSSFRow exRow = sheet.createRow(4);
            org.apache.poi.xssf.usermodel.XSSFCellStyle exStyle = workbook.createCellStyle();
            exStyle.setFillForegroundColor(new org.apache.poi.xssf.usermodel.XSSFColor(
                new byte[]{(byte)235,(byte)241,(byte)250}, null));
            exStyle.setFillPattern(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
            exStyle.setBorderBottom(thin); exStyle.setBorderTop(thin);
            exStyle.setBorderLeft(thin); exStyle.setBorderRight(thin);
            org.apache.poi.xssf.usermodel.XSSFFont exFont = workbook.createFont();
            exFont.setItalic(true); exFont.setColor(new org.apache.poi.xssf.usermodel.XSSFColor(
                new byte[]{(byte)89,(byte)89,(byte)89}, null));
            exStyle.setFont(exFont);
            exStyle.setDataFormat(textFormat);
            Map<com.ofps.common.EmployeeTemplate.Field, String> example = exampleRow();
            for (int i = 0; i <= lastCol; i++) {
                org.apache.poi.xssf.usermodel.XSSFCell c = exRow.createCell(i);
                c.setCellValue(example.getOrDefault(columns.get(i).field(), ""));
                c.setCellStyle(exStyle);
            }

            // Pre-create user data rows (rows 5 to 250) formatted explicitly as Text ("@"); Annual CTC holds the form's own
            // rule as a formula on the row's Monthly Gross (SalaryStructure), so it shows the CTC as soon as a gross is typed.
            for (int r = 5; r <= 250; r++) {
                org.apache.poi.xssf.usermodel.XSSFRow row = sheet.createRow(r);
                for (int c = 0; c <= lastCol; c++) {
                    org.apache.poi.xssf.usermodel.XSSFCell cell = row.createCell(c);
                    if (c == ctcCol) {
                        cell.setCellStyle(ctcStyle);
                        cell.setCellFormula(com.ofps.common.SalaryStructure.annualCtcFormula(grossLetter + (r + 1)));
                    } else {
                        cell.setCellStyle(textStyle);
                    }
                }
            }
            workbook.setForceFormulaRecalculation(true);

            // ── Column widths ──────────────────────────────────────────
            for (int i = 0; i <= lastCol; i++) sheet.setColumnWidth(i, columns.get(i).width());

            // ── Freeze the headings and the ID and names (data starts at row 5) ─────────
            sheet.createFreezePane(3, 4);

            // ── Dropdowns: the form's choices, and the Reporting Manager list ─────────
            // The choices sit on a hidden second sheet (the upload reads only the first): a typed list is capped at
            // 255 characters. One column of that sheet per dropdown.
            org.apache.poi.xssf.usermodel.XSSFSheet lists = workbook.createSheet("Lists");
            org.apache.poi.ss.usermodel.DataValidationHelper helper = sheet.getDataValidationHelper();
            java.util.List<String> managers = reportingManagers.choices().stream()
                    .map(com.ofps.service.ReportingManagerDirectory.Choice::email).toList();
            int listCol = 0;
            for (int i = 0; i <= lastCol; i++) {
                com.ofps.common.EmployeeTemplate.Column column = columns.get(i);
                java.util.List<String> choices = column.field() == com.ofps.common.EmployeeTemplate.Field.REPORTING_MANAGER
                        ? managers : column.choices();
                if (choices == null || choices.isEmpty()) continue;
                for (int k = 0; k < choices.size(); k++) {
                    org.apache.poi.xssf.usermodel.XSSFRow listRow = lists.getRow(k) != null ? lists.getRow(k) : lists.createRow(k);
                    listRow.createCell(listCol).setCellValue(choices.get(k));
                }
                String letter = com.ofps.common.EmployeeTemplate.letter(listCol);
                org.apache.poi.ss.usermodel.DataValidation dropdown = helper.createValidation(
                        helper.createFormulaListConstraint("Lists!$" + letter + "$1:$" + letter + "$" + choices.size()),
                        new org.apache.poi.ss.util.CellRangeAddressList(4, 1000, i, i));
                dropdown.createErrorBox(column.label(), "Pick a value from the list.");
                dropdown.setShowErrorBox(true);
                sheet.addValidationData(dropdown);
                listCol++;
            }
            workbook.setSheetHidden(workbook.getSheetIndex(lists), true);

            // ── Write to bytes ─────────────────────────────────────────
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            workbook.write(out);
            workbook.close();

            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"Employee_Master_Template.xlsx\"")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(out.toByteArray());

        } catch (Exception e) {
            e.printStackTrace();
            return ResponseEntity.internalServerError().build();
        }
    }

    /** The ID a new employee with this name would be given now, for the Add Employee form; fixed when they are saved. */
    @GetMapping("/next-id")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public Map<String, String> nextEmployeeId(@RequestParam(name = "firstName", required = false) String firstName,
                                              @RequestParam(name = "lastName", required = false) String lastName) {
        return Map.of("employeeId", employeeService.nextEmployeeId(firstName, lastName));
    }

    @GetMapping
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public List<com.ofps.dto.EmployeeDTO> getAllEmployees() {
        return employeeService.getAllEmployees();
    }

    // Fix: Get specific employee for My Profile page
    @GetMapping("/profile/{employeeId}")
    @PreAuthorize("@authz.isSelf(authentication, #employeeId) or @authz.hasAnyRole(authentication,'HR','ADMIN')")
    public com.ofps.dto.EmployeeDTO getEmployeeProfile(@PathVariable String employeeId) {
        return employeeService.getEmployeeByProfileId(employeeId);
    }

    @GetMapping("/{id}")
    @PreAuthorize("@authz.isSelfById(authentication, #id) or @authz.hasAnyRole(authentication,'HR','ADMIN')")
    public com.ofps.dto.EmployeeDTO getEmployeeById(@PathVariable("id") Long id) {
        return employeeService.getEmployeeById(id);
    }

    // Employee Management is ADMIN-only for writes — HR has read access via the
    // class-level HR/ADMIN gate (list, by-id, draft box, salary history, export)
    // but cannot add, edit, delete, restore, or reset credentials.
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    @PostMapping
    public com.ofps.dto.EmployeeDTO createEmployee(
            @jakarta.validation.Valid @RequestBody com.ofps.dto.EmployeeDTO employee) {
        return employeeService.createEmployee(employee);
    }


    // Found 2026-08-21: no method-level override meant this inherited the class-level
    // HR/ADMIN-only gate, so a real MANAGER (one with a linked Employee record) got a
    // confusing generic "Update failed" toast trying to save their own Profile page —
    // every other employee-CRUD action HR has is HR+ADMIN, but this one silently had no
    // MANAGER path at all, self or otherwise. Deliberately NOT opened to MANAGER
    // unrestricted (this PUT accepts an arbitrary Long id — that would let any manager
    // edit ANY employee's record, a worse hole than the 403 it replaces); scoped to
    // self-only via isSelfById, matching the isSelf pattern already used on
    // GET /profile/{employeeId} just above. EMPLOYEE remains blocked entirely — self-
    // service profile edits stay on the profile-update-request approval queue.
    // 'HR' removed from the ADMIN clause — Employee Management edits are ADMIN-only now
    // (HR is read-only there); the MANAGER self-only clause is unrelated and untouched.
    // Found 2026-11-18: that self-only clause used to apply the WHOLE body, so a manager could
    // raise their own CTC, change their bank account, or move themselves into HR (the sign-in role
    // follows department and designation). A non-Admin caller now goes through updateOwnProfile,
    // which saves the personal details on the My Profile page and ignores every other field.
    // Bank details change through a profile-update request that an Admin approves.
    @PreAuthorize("(@authz.hasAnyRole(authentication,'MANAGER') and @authz.isSelfById(authentication, #id)) "
            + "or @authz.hasAnyRole(authentication,'ADMIN')")
    @PutMapping("/{id}")
    public com.ofps.dto.EmployeeDTO updateEmployee(@PathVariable("id") Long id,
            @jakarta.validation.Valid @RequestBody com.ofps.dto.EmployeeDTO employee,
            java.security.Principal principal,
            org.springframework.security.core.Authentication authentication) {
        String actor = (principal != null) ? principal.getName() : "system";
        if (!authz.hasAnyRole(authentication, "ADMIN")) {
            // Only a manager saving their own My Profile page gets here (guard above). The tax regime
            // override is Admin-only (CLAUDE.md §5) like every field outside updateOwnProfile's list;
            // the client is never the authority, so this is enforced here rather than on the form.
            com.ofps.dto.EmployeeDTO own = employeeService.updateOwnProfile(id, employee);
            auditLogService.log(actor, "EMPLOYEE_SELF_UPDATED", "EMPLOYEE",
                    "Updated own profile " + own.getEmployeeId() + " (" + own.getName() + ")");
            return own;
        }
        String salaryChangeReason = employee.getSalaryChangeReason() != null && !employee.getSalaryChangeReason().isBlank()
                ? employee.getSalaryChangeReason() : "Updated via Employee Edit";
        com.ofps.dto.EmployeeDTO updated = employeeService.updateEmployee(id, employee, actor, salaryChangeReason);
        // General audit trail (history requirement: HR salary/profile edits) → live audit_log
        auditLogService.log(actor, "EMPLOYEE_UPDATED", "EMPLOYEE",
                "Updated employee " + updated.getEmployeeId()
                        + " (" + updated.getName() + "); salary=" + updated.getSalary());
        return updated;
    }

    @GetMapping("/deleted")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public List<com.ofps.dto.EmployeeDTO> getDeletedEmployees() {
        return employeeService.getDeletedEmployees();
    }

    // ── GET /api/employees/{id}/salary-revisions — HR/Admin read (class-level gate) ──
    @GetMapping("/{id}/salary-revisions")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public List<com.ofps.model.SalaryRevision> getSalaryRevisions(@PathVariable("id") Long id) {
        com.ofps.dto.EmployeeDTO emp = employeeService.getEmployeeById(id);
        return salaryRevisionService.listForEmployee(emp.getEmployeeId());
    }

    // ── GET /api/employees/{id}/pay-correction — may the Admin still type over this person's pay? ──
    @GetMapping("/{id}/pay-correction")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public java.util.Map<String, Object> payCorrection(@PathVariable Long id) {
        return payCorrections.status(id);
    }

    // ── POST /api/employees/{id}/reset-credentials ────────────────────────────
    // Re-issues a temporary password and re-mails the welcome credentials. The old
    // temp password only exists as a hash and the welcome mail is never persisted,
    // so "resend" is necessarily a reset. ADMIN-only — Employee Management writes
    // (this included) are restricted to ADMIN; HR keeps read-only access.
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    @PostMapping("/{id}/reset-credentials")
    public java.util.Map<String, Object> resetCredentials(@PathVariable Long id) {
        return employeeService.resetAndResendCredentials(id);
    }

    // ADMIN-only — moving an employee to the Draft Box is a write; HR is read-only here.
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    @DeleteMapping("/{id}")
    public java.util.Map<String, String> deleteEmployee(@PathVariable Long id, java.security.Principal principal,
                                                        @RequestParam(defaultValue = "false") boolean confirmUnpaid) {
        String admin = (principal != null) ? principal.getName() : "system";
        // 409 when someone who has left has not been paid for their last cycle; the screen then offers "move anyway"
        employeeService.softDeleteEmployee(id, admin, confirmUnpaid);
        return java.util.Map.of("message", "Employee moved to Draft Box", "status", "success");
    }

    // ADMIN-only — restoring from the Draft Box is a write; HR is read-only here.
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    @PutMapping("/{id}/restore")
    public com.ofps.dto.EmployeeDTO restoreEmployee(@PathVariable Long id) {
        return employeeService.restoreEmployee(id);
    }

    @org.springframework.security.access.prepost.PreAuthorize("hasRole('ADMIN')")
    @DeleteMapping("/{id}/permanent")
    public java.util.Map<String, String> permanentDeleteEmployee(@PathVariable Long id) {
        employeeService.permanentDeleteEmployee(id);
        return java.util.Map.of("message", "Employee permanently deleted", "status", "success");
    }

    @PostMapping("/update-all-reporting-managers")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public java.util.Map<String, Object> updateAllReportingManagers(
            @RequestBody java.util.Map<String, String> request) {
        String reportingManager = request.get("reportingManager");
        int updatedCount = employeeService.updateAllReportingManagers(reportingManager);
        return java.util.Map.of(
                "success", true,
                "message", "Updated reporting manager for all employees",
                "updatedCount", updatedCount,
                "reportingManager", reportingManager);
    }

    // ═══════════════════════════════════════════════════════════════════
    //  EXPORT EXCEL — Full styled report with POI
    // ═══════════════════════════════════════════════════════════════════
    @GetMapping("/export")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<byte[]> exportEmployees() {
        try {
            java.util.List<com.ofps.dto.EmployeeDTO> employees = employeeService.getAllEmployees();
            org.apache.poi.xssf.usermodel.XSSFWorkbook wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook();
            org.apache.poi.xssf.usermodel.XSSFSheet ws = wb.createSheet("Employees");

            // ── Helpers ──────────────────────────────────────────────────
            java.util.function.BiFunction<String, Boolean, byte[]> hex = (h, b) -> {
                int v = Integer.parseInt(h, 16);
                return new byte[]{(byte)((v>>16)&0xFF),(byte)((v>>8)&0xFF),(byte)(v&0xFF)};
            };
            java.util.function.Function<byte[], org.apache.poi.xssf.usermodel.XSSFColor> xc =
                bytes -> new org.apache.poi.xssf.usermodel.XSSFColor(bytes, null);

            java.util.function.Function<String, org.apache.poi.xssf.usermodel.XSSFColor> color =
                h -> xc.apply(hex.apply(h.replace("#",""), false));

            // Style builder lambda
            // args: bgHex, fontHex, bold, sz, halign, wrap, border
            java.util.function.Function<Object[], org.apache.poi.xssf.usermodel.XSSFCellStyle> mkStyle = (args) -> {
                org.apache.poi.xssf.usermodel.XSSFCellStyle st = wb.createCellStyle();
                String bg = (String)args[0], fg = (String)args[1];
                boolean bold=(Boolean)args[2]; short sz=(short)(int)(Integer)args[3];
                org.apache.poi.ss.usermodel.HorizontalAlignment ha = (org.apache.poi.ss.usermodel.HorizontalAlignment)args[4];
                boolean wrap=(Boolean)args[5], border=(Boolean)args[6];
                if (bg != null) {
                    st.setFillForegroundColor(color.apply(bg));
                    st.setFillPattern(org.apache.poi.ss.usermodel.FillPatternType.SOLID_FOREGROUND);
                }
                org.apache.poi.xssf.usermodel.XSSFFont f = wb.createFont();
                f.setBold(bold); f.setFontHeightInPoints(sz);
                f.setColor(color.apply(fg));
                st.setFont(f);
                st.setAlignment(ha);
                st.setVerticalAlignment(org.apache.poi.ss.usermodel.VerticalAlignment.CENTER);
                st.setWrapText(wrap);
                if (border) {
                    org.apache.poi.ss.usermodel.BorderStyle thin = org.apache.poi.ss.usermodel.BorderStyle.THIN;
                    byte[] grey = new byte[]{(byte)204,(byte)204,(byte)204};
                    org.apache.poi.xssf.usermodel.XSSFColor gc = xc.apply(grey);
                    st.setBorderTop(thin); st.setTopBorderColor(gc);
                    st.setBorderBottom(thin); st.setBottomBorderColor(gc);
                    st.setBorderLeft(thin); st.setLeftBorderColor(gc);
                    st.setBorderRight(thin); st.setRightBorderColor(gc);
                }
                return st;
            };

            org.apache.poi.ss.usermodel.HorizontalAlignment CTR = org.apache.poi.ss.usermodel.HorizontalAlignment.CENTER;
            org.apache.poi.ss.usermodel.HorizontalAlignment LFT = org.apache.poi.ss.usermodel.HorizontalAlignment.LEFT;
            // ── Column meta ───────────────────────────────────────────────
            String[] cols = {
                "Employee ID","First Name","Last Name","Email","Phone",
                "Date of Birth","Gender","Nationality","Blood Group","Address",
                "Department","Designation","Employment Type","Join Date","Status","Salary (₹)","Annual CTC (₹)","Tax Regime",
                "Reporting Manager","Work State","Work Location",
                "Aadhar Number","PAN Number","PF Number","UAN Number",
                "Bank Name","Account Number","IFSC Code","Account Type",
                "Emergency Contact","Relationship"
            };
            int NCOLS = cols.length; // 31

            // Section meta: [label, startCol, endCol, headerHex, evenHex, oddHex]
            Object[][] sections = {
                {"BASIC INFO",       0,  4,  "1E3A5F", "FFFFFF", "F0F4F8"},
                {"PERSONAL DETAILS", 5,  9,  "1A4F8B", "EBF5FB", "DBEAFE"},
                {"WORK DETAILS",     10, 20, "0F6B6B", "E6FFFA", "CCFBF1"},
                {"GOVERNMENT IDs",   21, 24, "6F2DA8", "F5F3FF", "EDE9FE"},
                {"BANK DETAILS",     25, 28, "1E7E34", "F0FFF4", "DCFCE7"},
                {"EMERGENCY",        29, 30, "A71D2A", "FFF5F5", "FEE2E2"},
            };

            // Map each col index to its section
            String[] colBg0 = new String[NCOLS], colBg1 = new String[NCOLS], colHdr = new String[NCOLS];
            for (Object[] sec : sections) {
                int s=(int)sec[1], e=(int)sec[2];
                for (int c=s;c<=e;c++) {
                    colHdr[c]=(String)sec[3];
                    colBg0[c]=(String)sec[4]; // even row bg
                    colBg1[c]=(String)sec[5]; // odd row bg
                }
            }

            // Pre-build data cell styles [colIdx][0=even,1=odd]
            org.apache.poi.xssf.usermodel.XSSFCellStyle[][] dataSt = new org.apache.poi.xssf.usermodel.XSSFCellStyle[NCOLS][2];
            for (int c=0;c<NCOLS;c++) {
                dataSt[c][0] = mkStyle.apply(new Object[]{colBg0[c],"111827",false,(int)9,LFT,false,true});
                dataSt[c][1] = mkStyle.apply(new Object[]{colBg1[c],"111827",false,(int)9,LFT,false,true});
            }
            // BUG-006: long digit strings (Aadhaar, UAN, phone, account, emergency contact) were
            // shown by Excel as 7.62346E+11 as soon as the cell was touched. Text format ("@")
            // keeps the exact value that was submitted, with no scientific notation.
            short textFmt = wb.createDataFormat().getFormat("@");
            for (int c : new int[]{4, 21, 23, 24, 26, 29}) {
                dataSt[c][0].setDataFormat(textFmt);
                dataSt[c][1].setDataFormat(textFmt);
            }

            // ── Column widths ─────────────────────────────────────────────
            int[] cw = {3500,4500,4500,7500,4000,4500,3000,3500,3500,8500,4500,5500,4500,4500,3500,4500,4500,3500,7000,5000,4000,5500,4500,4500,4500,5000,5500,4500,4000,7500,4000};
            for (int i=0;i<cw.length;i++) ws.setColumnWidth(i,cw[i]);

            // ── ROW 0: Title ──────────────────────────────────────────────
            org.apache.poi.xssf.usermodel.XSSFRow r0 = ws.createRow(0); r0.setHeight((short)700);
            org.apache.poi.xssf.usermodel.XSSFCellStyle titleSt = mkStyle.apply(new Object[]{"1E3A5F","FFFFFF",true,(int)13,CTR,false,false});
            r0.createCell(0).setCellStyle(titleSt);
            r0.getCell(0).setCellValue("ORYFOLKS PAYROLL SYSTEM — EMPLOYEE EXPORT REPORT");
            ws.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(0,0,0,NCOLS-1));
            for (int c=1;c<NCOLS;c++){org.apache.poi.xssf.usermodel.XSSFCell bl=r0.createCell(c);bl.setCellStyle(titleSt);}

            // ── ROW 1: Info ───────────────────────────────────────────────
            org.apache.poi.xssf.usermodel.XSSFRow r1 = ws.createRow(1); r1.setHeight((short)420);
            org.apache.poi.xssf.usermodel.XSSFCellStyle infoSt = mkStyle.apply(new Object[]{"EBF5FB","1E3A5F",false,(int)10,CTR,false,false});
            String today = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"));
            long activeCount = employees.stream().filter(e->!"Deleted".equals(e.getStatus())).count();
            r1.createCell(0).setCellStyle(infoSt);
            r1.getCell(0).setCellValue("Exported on: " + today + "   |   Total Employees: " + employees.size() + "   |   Status: Active");
            ws.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(1,1,0,NCOLS-1));
            for (int c=1;c<NCOLS;c++){org.apache.poi.xssf.usermodel.XSSFCell bl=r1.createCell(c);bl.setCellStyle(infoSt);}

            // ── ROW 2: Section headers ────────────────────────────────────
            org.apache.poi.xssf.usermodel.XSSFRow r2 = ws.createRow(2); r2.setHeight((short)500);
            for (Object[] sec : sections) {
                int s=(int)sec[1], e=(int)sec[2]; String sh=(String)sec[3];
                org.apache.poi.xssf.usermodel.XSSFCellStyle secSt = mkStyle.apply(new Object[]{sh,"FFFFFF",true,(int)10,CTR,false,false});
                r2.createCell(s).setCellStyle(secSt);
                r2.getCell(s).setCellValue((String)sec[0]);
                for (int c=s+1;c<=e;c++){org.apache.poi.xssf.usermodel.XSSFCell bl=r2.createCell(c);bl.setCellStyle(secSt);}
                if (e>s) ws.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(2,2,s,e));
            }

            // ── ROW 3: Column headers ─────────────────────────────────────
            org.apache.poi.xssf.usermodel.XSSFRow r3 = ws.createRow(3); r3.setHeight((short)620);
            for (int c=0;c<NCOLS;c++) {
                org.apache.poi.xssf.usermodel.XSSFCellStyle hst = mkStyle.apply(new Object[]{colHdr[c],"FFFFFF",true,(int)9,CTR,true,true});
                org.apache.poi.xssf.usermodel.XSSFCell cell = r3.createCell(c);
                cell.setCellValue(cols[c]);
                cell.setCellStyle(hst);
            }

            // ── Freeze pane below header rows ─────────────────────────────
            ws.createFreezePane(0, 4);

            // ── Date formatter ────────────────────────────────────────────
            java.time.format.DateTimeFormatter dtf = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy");
            java.util.function.Function<java.time.LocalDate, String> fmtDate =
                d -> d != null ? d.format(dtf) : "-";
            // BUG-006: whole rupees print without decimals, a salary with paise prints them, so the report never shows a
            // different amount from the one stored (46296.25 used to read ₹46,296).
            java.util.function.Function<Double, String> fmtSalary =
                sal -> sal != null ? "₹" + String.format(sal == Math.rint(sal) ? "%,.0f" : "%,.2f", sal) : "-";
            java.util.function.Function<String, String> safe =
                v -> (v == null || v.isBlank()) ? "-" : v;

            // ── DATA ROWS ─────────────────────────────────────────────────
            double totalSalary = 0;
            for (int i=0; i<employees.size(); i++) {
                com.ofps.dto.EmployeeDTO emp = employees.get(i);
                org.apache.poi.xssf.usermodel.XSSFRow dr = ws.createRow(4 + i);
                dr.setHeight((short)400);
                int parity = i % 2; // 0=even, 1=odd

                String[] vals = {
                    safe.apply(emp.getEmployeeId()),
                    safe.apply(emp.getFirstName()),
                    safe.apply(emp.getLastName()),
                    safe.apply(emp.getEmail()),
                    safe.apply(emp.getPhone()),
                    fmtDate.apply(emp.getDateOfBirth()),
                    safe.apply(emp.getGender()),
                    safe.apply(emp.getNationality()),
                    safe.apply(emp.getBloodGroup()),
                    safe.apply(emp.getAddress()),
                    safe.apply(emp.getDepartment()),
                    safe.apply(emp.getDesignation() != null ? emp.getDesignation() : emp.getRole()),
                    safe.apply(emp.getEmploymentType()),
                    fmtDate.apply(emp.getJoinDate()),
                    safe.apply(emp.getStatus()),
                    fmtSalary.apply(emp.getSalary()),
                    fmtSalary.apply(emp.getAnnualCtc()),
                    safe.apply(emp.getTaxRegime() == null ? null : emp.getTaxRegime().startsWith("OLD") ? "Old" : "New"),
                    safe.apply(emp.getReportingManager()),
                    safe.apply(emp.getWorkState()),
                    safe.apply(emp.getWorkLocation()),
                    // BuG-002 / BUG-006: each of these prints exactly what is stored when it has its own column's shape
                    // and a dash otherwise (see EmployeeExportFormat), so no value lands under the wrong heading and
                    // none is masked or rewritten.
                    EmployeeExportFormat.aadhaar(emp.getAadhaarNumber()),
                    EmployeeExportFormat.pan(emp.getPanNumber()),
                    EmployeeExportFormat.pfNumber(emp.getPfNumber()),
                    EmployeeExportFormat.uan(emp.getUan()),
                    EmployeeExportFormat.bankName(emp.getBankName()),
                    EmployeeExportFormat.account(emp.getBankAccountNumber()),
                    EmployeeExportFormat.ifsc(emp.getIfscCode()),
                    EmployeeExportFormat.accountType(emp.getAccountType()),
                    EmployeeExportFormat.emergencyContact(emp.getEmergencyContactName(),
                        emp.getEmergencyContactPhone(), emp.getEmergencyContact()),
                    safe.apply(emp.getRelationship())
                };

                for (int c=0; c<NCOLS; c++) {
                    org.apache.poi.xssf.usermodel.XSSFCell dc = dr.createCell(c);
                    dc.setCellValue(vals[c]);
                    dc.setCellStyle(dataSt[c][parity]);
                }

                if (emp.getSalary() != null) totalSalary += emp.getSalary();
            }

            // ── TOTALS ROW ────────────────────────────────────────────────
            int totalRowIdx = 4 + employees.size();
            org.apache.poi.xssf.usermodel.XSSFRow totRow = ws.createRow(totalRowIdx);
            totRow.setHeight((short)560);
            org.apache.poi.xssf.usermodel.XSSFCellStyle totLabelSt = mkStyle.apply(new Object[]{"1E3A5F","FFFFFF",true,(int)10,LFT,false,false});
            org.apache.poi.xssf.usermodel.XSSFCellStyle totValSt   = mkStyle.apply(new Object[]{"1E3A5F","FFFFFF",true,(int)10,CTR,false,false});

            // BuG-002: the salary total sits under the "Salary (₹)" heading. It was written to a fixed column 12 that
            // stopped being Salary when "Employment Type" was added to this sheet, so the total showed under Status.
            int salCol = Arrays.asList(cols).indexOf("Salary (₹)");

            // Label spans every column before Salary
            org.apache.poi.xssf.usermodel.XSSFCell totLabel = totRow.createCell(0);
            totLabel.setCellValue("TOTAL: " + employees.size() + " Active Employees");
            totLabel.setCellStyle(totLabelSt);
            ws.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(totalRowIdx,totalRowIdx,0,salCol-1));
            for (int c=1;c<salCol;c++){org.apache.poi.xssf.usermodel.XSSFCell bl=totRow.createCell(c);bl.setCellStyle(totLabelSt);}

            // Salary total in the Salary column
            org.apache.poi.xssf.usermodel.XSSFCell totSal = totRow.createCell(salCol);
            totSal.setCellValue("₹" + String.format(Math.abs(totalSalary - Math.rint(totalSalary)) < 0.005 ? "%,.0f" : "%,.2f", totalSalary));
            totSal.setCellStyle(totValSt);

            // Remaining cols
            for (int c=salCol+1;c<NCOLS;c++){org.apache.poi.xssf.usermodel.XSSFCell bl=totRow.createCell(c);bl.setCellStyle(totLabelSt);}

            // ── Write bytes ───────────────────────────────────────────────
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            wb.write(out); wb.close();

            String dateStr = java.time.LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy"));
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                    "attachment; filename=\"Employee_Export_" + dateStr + ".xlsx\"")
                .contentType(MediaType.parseMediaType(
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(out.toByteArray());

        } catch (Exception e) {
            e.printStackTrace();
            return ResponseEntity.internalServerError().build();
        }
    }
}

