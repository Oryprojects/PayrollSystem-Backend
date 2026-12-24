package com.ofps.controller;

import com.ofps.common.Money;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayrollRun;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.PayrollRunRepository;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;

import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@RestController
@RequestMapping("/api/admin/payroll")
@CrossOrigin(origins = { "http://localhost:5173", "http://localhost:5174" })
public class PayrollImportController {

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private PayslipRepository payslipRepository;

    @Autowired
    private PayrollRunRepository payrollRunRepository;

    @Autowired
    private com.ofps.service.PayPeriodCalculator payPeriodCalculator;

    @Autowired
    private com.ofps.util.FileValidationUtil fileValidationUtil;

    // ─────────────────────────────────────────────────────────────────────────
    // POST /api/admin/payroll/import-excel
    // ─────────────────────────────────────────────────────────────────────────
    @PostMapping("/import-excel")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> importPayrollExcel(
            @RequestParam("file") MultipartFile file,
            Authentication authentication) {

        if (file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("error", "No file uploaded"));
        }
        try {
            fileValidationUtil.validateExcel(file);
        } catch (IllegalArgumentException | java.io.IOException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }

        int totalRows = 0, imported = 0, updated = 0;
        double totalGross = 0, totalDeds = 0, totalNet = 0;
        List<Map<String, Object>> errors = new ArrayList<>();

        String importMonth = null;
        Integer importYear = null;

        try (InputStream is = file.getInputStream();
             Workbook workbook = new XSSFWorkbook(is)) {

            Sheet sheet = workbook.getSheetAt(0);

            // Your template: rows 1-5 are header/title rows, data starts at row index 5 (row 6 in Excel)
            // Row index 0 = row 1, index 4 = row 5 (example/header end), index 5 = first real data row
            int firstDataRowIndex = 5; // 0-based

            // GUARD — checked BEFORE any row is written, off the first data row's
            // Month/Year, so a mistaken import can never touch the live FSM-driven
            // cycle: this endpoint exists for backfilling closed history (its own
            // payslips go straight to "Locked" and the run to terminal PAID,
            // bypassing DRAFT→...→PAID entirely), not for the month currently being
            // worked through the wizard. Both guards below reject before the loop —
            // partial writes on a rejected import were the pre-existing behavior for
            // the run-status check; peeking upfront fixes that for both checks.
            Row peekRow = sheet.getRow(firstDataRowIndex);
            if (peekRow != null) {
                String peekMonth = canonicalOrRaw(getCellString(peekRow, 1));
                Integer peekYear = getCellInt(peekRow, 2);
                if (peekMonth != null && peekYear != null) {
                    try {
                        int monthNum = payPeriodCalculator.getMonthNumber(peekMonth);
                        LocalDate payDate = payPeriodCalculator.getSalaryDay(monthNum, peekYear);
                        if (!LocalDate.now().isAfter(payDate)) {
                            return ResponseEntity.badRequest().body(Map.of("error",
                                    peekMonth + " " + peekYear + " is not a closed period yet (pay date "
                                            + payDate + " hasn't passed) — historical import is for months "
                                            + "already paid out; use the normal payroll run for the current cycle."));
                        }
                    } catch (Exception ignored) {
                        // Unparseable month name — let the per-row loop below surface it
                        // as a normal row error instead of failing the whole guard.
                    }
                }
                Optional<PayrollRun> peekRun = (peekMonth != null && peekYear != null)
                        ? payrollRunRepository.findFirstByMonthAndYearOrderByCreatedAtDesc(peekMonth, peekYear)
                        : Optional.empty();
                if (peekRun.isPresent() && peekRun.get().getStatus().ordinal()
                        >= com.ofps.model.PayrollRunStatus.MANAGER_REVIEW.ordinal()) {
                    return ResponseEntity.status(org.springframework.http.HttpStatus.CONFLICT).body(Map.of(
                            "error", "A payroll run for " + peekMonth + " " + peekYear + " is already "
                                    + peekRun.get().getStatus()
                                    + " — a finalized or in-approval run cannot be overwritten by import."));
                }
            }

            // Column indices (0-based) from the template:
            // S.No=0, Month=1, Year=2, Pay Date=3, Emp Code=4, Employee Name=5, Department=6,
            // Total Days=7, Present Days=8, LOP Days=9,
            // Basic Salary=10, HRA=11, DA=12, Conveyance=13, Medical=14, Special=15, Performance=16,
            // Arrears=17, Bonus=18, GROSS SALARY=19,
            // PF=20, Prof Tax=21, TDS=22, ESI=23, Health Ins=24, LOP Amount=25, TOTAL DEDUCTIONS=26,
            // NET PAY=27, Bank Name=28, Account Number=29, IFSC Code=30

            for (int i = firstDataRowIndex; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) continue;

                // Stop if Emp Code column is empty
                String empCode = getCellString(row, 4);
                if (empCode == null || empCode.trim().isEmpty()) break;

                totalRows++;
                int excelRowNum = i + 1; // 1-based for error reporting

                // Parse basic fields
                // Store the canonical name ("January") whatever the sheet says ("JAN", "january", "1"):
                // everything downstream matches payslips by the exact string (BUG-004).
                String month = canonicalOrRaw(getCellString(row, 1));
                Integer year = getCellInt(row, 2);
                String payDateStr = getCellString(row, 3);

                if (importMonth == null && month != null) importMonth = month;
                if (importYear == null && year != null) importYear = year;

                // Resolve employee from DB by emp code
                Optional<Employee> empOpt = employeeRepository.findByEmployeeId(empCode.trim());
                if (empOpt.isEmpty()) {
                    errors.add(Map.of(
                            "row", excelRowNum,
                            "empCode", empCode,
                            "employeeName", getCellString(row, 5) != null ? getCellString(row, 5) : "",
                            "error", "Employee not found in system"
                    ));
                    continue;
                }
                Employee emp = empOpt.get();

                // Parse all numeric columns
                Double basicSalary   = getCellDouble(row, 10);
                Double hra           = getCellDouble(row, 11);
                Double da            = getCellDouble(row, 12);
                Double conveyance    = getCellDouble(row, 13);
                Double medical       = getCellDouble(row, 14);
                Double special       = getCellDouble(row, 15);
                Double performance   = getCellDouble(row, 16);
                Double arrears       = getCellDouble(row, 17);
                Double bonus         = getCellDouble(row, 18);
                Double grossSalary   = getCellDouble(row, 19);
                Double pf            = getCellDouble(row, 20);
                Double profTax       = getCellDouble(row, 21);
                Double tds           = getCellDouble(row, 22);
                Double esi           = getCellDouble(row, 23);
                Double lopAmount     = getCellDouble(row, 25);
                Double totalDed      = getCellDouble(row, 26);
                Double netPay        = getCellDouble(row, 27);

                Integer totalDays   = getCellInt(row, 7);
                Integer presentDays = getCellInt(row, 8);
                // Fractional — a half-day LOP is exactly 0.5, never rounded to a whole day.
                Double lopDays      = getCellDouble(row, 9);

                // Validate before writing anything — imported payslips become
                // employee-visible ("Locked") and feed a PAID run, so a negative
                // LOP/amount or a 40-day month must reject the row, not save it.
                String rowError = validateRow(totalDays, presentDays, lopDays,
                        new Double[] { basicSalary, hra, da, conveyance, medical, special,
                                       performance, arrears, bonus, grossSalary, pf, profTax,
                                       tds, esi, lopAmount, totalDed, netPay },
                        maxDaysOf(month, year));
                if (rowError != null) {
                    errors.add(Map.of(
                            "row", excelRowNum,
                            "empCode", empCode,
                            "employeeName", getCellString(row, 5) != null ? getCellString(row, 5) : "",
                            "error", rowError
                    ));
                    continue;
                }

                // Parse pay date
                LocalDate payDate = null;
                try {
                    if (payDateStr != null && !payDateStr.isBlank()) {
                        payDate = LocalDate.parse(payDateStr.trim(),
                                DateTimeFormatter.ofPattern("dd-MM-yyyy"));
                    }
                } catch (Exception ignore) {
                    try {
                        if (payDateStr != null)
                            payDate = LocalDate.parse(payDateStr.trim());
                    } catch (Exception ignore2) {}
                }

                // Check for existing payslip (upsert)
                Optional<Payslip> existingOpt = (month != null && year != null)
                        ? payslipRepository.findByEmployeeIdAndMonthAndYear(emp.getEmployeeId(), month, year)
                        : Optional.empty();

                Payslip payslip = existingOpt.orElseGet(Payslip::new);
                boolean isUpdate = payslip.getId() != null;

                payslip.setEmployeeId(emp.getEmployeeId());
                payslip.setEmployeeName(emp.getName());
                payslip.setMonth(month);
                payslip.setYear(year);
                payslip.setPayDate(payDate);
                payslip.setWorkingDays(totalDays);
                payslip.setLopDays(lopDays);
                payslip.setBasicSalary(basicSalary != null ? Money.of(BigDecimal.valueOf(basicSalary)) : null);
                payslip.setHra(hra != null ? Money.of(BigDecimal.valueOf(hra)) : null);
                payslip.setDa(da != null ? Money.of(BigDecimal.valueOf(da)) : null);
                payslip.setConvenienceAllowance(conveyance != null ? Money.of(BigDecimal.valueOf(conveyance)) : null);
                payslip.setMedicalAllowance(medical != null ? Money.of(BigDecimal.valueOf(medical)) : null);
                payslip.setSpecialAllowance(special != null ? Money.of(BigDecimal.valueOf(special)) : null);
                payslip.setPerformanceAllowance(performance != null ? Money.of(BigDecimal.valueOf(performance)) : Money.zero());
                payslip.setArrears(arrears != null ? Money.of(BigDecimal.valueOf(arrears)) : Money.zero());
                payslip.setBonus(bonus != null ? Money.of(BigDecimal.valueOf(bonus)) : Money.zero());
                payslip.setGrossSalary(grossSalary != null ? Money.of(BigDecimal.valueOf(grossSalary)) : null);
                payslip.setPf(pf != null ? Money.of(BigDecimal.valueOf(pf)) : null);
                payslip.setProfessionalTax(profTax != null ? Money.of(BigDecimal.valueOf(profTax)) : null);
                payslip.setTds(tds != null ? Money.of(BigDecimal.valueOf(tds)) : null);
                payslip.setEsi(esi != null ? Money.of(BigDecimal.valueOf(esi)) : Money.zero());
                payslip.setLop(lopAmount != null ? Money.of(BigDecimal.valueOf(lopAmount)) : Money.zero());
                payslip.setTotalDeductions(totalDed != null ? Money.of(BigDecimal.valueOf(totalDed)) : null);
                payslip.setNetSalary(netPay != null ? Money.of(BigDecimal.valueOf(netPay)) : null);
                // Historical import = an already-paid month. "Locked" (not a bespoke
                // "Imported" status) so employee self-service — which serves ONLY
                // Locked payslips — actually shows the imported history.
                payslip.setStatus("Locked");

                payslipRepository.save(payslip);

                totalGross += (grossSalary != null ? grossSalary : 0);
                totalDeds  += (totalDed   != null ? totalDed   : 0);
                totalNet   += (netPay     != null ? netPay     : 0);

                if (isUpdate) updated++;
                else          imported++;
            }

        } catch (Exception e) {
            e.printStackTrace();
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", "Failed to parse Excel file: " + e.getMessage()));
        }

        // Create / update the period's PayrollRun record.
        // GUARD: a workflow run that is in approval or finalized (MANAGER_REVIEW and
        // beyond) must NEVER be overwritten by an Excel import — the previous code
        // force-set COMPUTED with no FSM check, silently downgrading even a PAID
        // (terminal) run. Historical imports may only create a run or refresh one
        // that hasn't entered the approval pipeline.
        if (importMonth != null && importYear != null) {
            String finalMonth = importMonth;
            Integer finalYear = importYear;
            Optional<PayrollRun> existingRun = payrollRunRepository.findFirstByMonthAndYearOrderByCreatedAtDesc(finalMonth, finalYear);

            if (existingRun.isPresent() && existingRun.get().getStatus().ordinal()
                    >= com.ofps.model.PayrollRunStatus.MANAGER_REVIEW.ordinal()) {
                return ResponseEntity.status(org.springframework.http.HttpStatus.CONFLICT).body(Map.of(
                        "error", "A payroll run for " + finalMonth + " " + finalYear + " is already "
                                + existingRun.get().getStatus()
                                + " — a finalized or in-approval run cannot be overwritten by import.",
                        "imported", imported, "updated", updated));
            }

            PayrollRun run = existingRun.orElseGet(PayrollRun::new);
            run.setMonth(importMonth);
            run.setYear(importYear);
            // Without this, an imported run's periodLabel stays null — it shows up
            // blank in the period dropdown, and Map.of()-based responses elsewhere
            // (e.g. delete-run) throw on the null value.
            run.setPeriodLabel(importMonth.substring(0, Math.min(3, importMonth.length())).toUpperCase()
                    + " " + importYear);
            run.setTotalEmployees(imported + updated);
            run.setTotalGrossPay(Money.of(BigDecimal.valueOf(totalGross)));
            run.setTotalDeductions(Money.of(BigDecimal.valueOf(totalDeds)));
            run.setTotalNetPay(Money.of(BigDecimal.valueOf(totalNet)));
            // Imported history reflects an already-paid month — terminal PAID keeps
            // the FSM invariant honest (payslips above are Locked to match).
            run.setStatus(com.ofps.model.PayrollRunStatus.PAID);
            run.setProcessedBy(authentication != null ? authentication.getName() : "admin");
            run.setProcessedAt(LocalDateTime.now());
            payrollRunRepository.save(run);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalRows", totalRows);
        result.put("imported", imported);
        result.put("updated", updated);
        result.put("failed", errors.size());
        result.put("totalGrossPay", Math.round(totalGross));
        result.put("totalDeductions", Math.round(totalDeds));
        result.put("totalNetPay", Math.round(totalNet));
        result.put("errors", errors);

        return ResponseEntity.ok(result);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // GET /api/admin/payroll/import-template
    // ─────────────────────────────────────────────────────────────────────────
    @GetMapping("/import-template")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<?> downloadTemplate() {
        try {
            InputStream is = getClass().getClassLoader()
                    .getResourceAsStream("static/templates/payroll_import_template.xlsx");
            if (is != null) {
                byte[] bytes = is.readAllBytes();
                return ResponseEntity.ok()
                        .header(HttpHeaders.CONTENT_DISPOSITION,
                                "attachment; filename=\"payroll_import_template.xlsx\"")
                        .contentType(MediaType.parseMediaType(
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                        .body(bytes);
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        // Fallback: generate a basic template on-the-fly
        return generateFallbackTemplate();
    }

    private ResponseEntity<?> generateFallbackTemplate() {
        try (Workbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Payroll Statement");

            // Header rows 1-4 (skip rows)
            Row titleRow = sheet.createRow(0);
            titleRow.createCell(0).setCellValue("Payroll Statement - OFPS");

            Row subtitleRow = sheet.createRow(1);
            subtitleRow.createCell(0).setCellValue("Company Monthly Payroll");

            sheet.createRow(2).createCell(0).setCellValue("Sections");
            sheet.createRow(3).createCell(0).setCellValue("Headers");
            sheet.createRow(4).createCell(0).setCellValue("Example Row - DELETE THIS");

            // Row 5 (index 4) = column headers
            String[] headers = {
                "S.No", "Month", "Year", "Pay Date", "Emp Code", "Employee Name", "Department",
                "Total Days", "Present Days", "LOP Days",
                "Basic Salary", "HRA", "Dearness Allowance", "Conveyance Allowance",
                "Medical Allowance", "Special Allowance", "Performance Allowance",
                "Arrears", "Bonus", "GROSS SALARY",
                "PF", "Prof Tax", "TDS", "ESI", "Health Insurance",
                "LOP Amount", "TOTAL DEDUCTIONS",
                "NET PAY", "Bank Name", "Account Number", "IFSC Code"
            };
            // headers go on row index 4 to show them, but are treated as skip
            // Real section header row:
            Row headerRow = sheet.createRow(4);
            for (int i = 0; i < headers.length; i++) {
                headerRow.createCell(i).setCellValue(headers[i]);
            }

            // Sample data row (row index 5 = first real data)
            Row sampleRow = sheet.createRow(5);
            Object[] sample = {
                1, "March", 2026, "31-03-2026", "EMP001", "Sample Employee", "Engineering",
                26, 25, 1,
                30000.0, 12000.0, 5000.0, 1600.0, 1250.0, 3500.0, 0.0,
                0.0, 0.0, 53350.0,
                3600.0, 200.0, 2500.0, 0.0, 0.0,
                1154.0, 7454.0,
                45896.0, "HDFC Bank", "12345678901234", "HDFC0001234"
            };
            for (int i = 0; i < sample.length; i++) {
                Cell cell = sampleRow.createCell(i);
                if (sample[i] instanceof Double d) cell.setCellValue(d);
                else if (sample[i] instanceof Integer n) cell.setCellValue(n);
                else cell.setCellValue(sample[i].toString());
            }

            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            wb.write(baos);
            byte[] bytes = baos.toByteArray();

            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"payroll_import_template.xlsx\"")
                    .contentType(MediaType.parseMediaType(
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(bytes);
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", "Could not generate template: " + e.getMessage()));
        }
    }

    // ─── Row validation ───────────────────────────────────────────────────────

    /** The most days a row of that pay month can carry: its pay cycle, which after a change of cycle can pass 31. */
    static int maxDaysOf(String month, Integer year) {
        String name = com.ofps.service.PayPeriodCalculator.canonicalMonthName(month);
        if (name == null || year == null || year < 1 || year > 9999) return 31;
        int number = java.time.Month.valueOf(name.toUpperCase(java.util.Locale.ENGLISH)).getValue();
        return Math.max(31, com.ofps.service.PayPeriodCalculator.cycleSpanDays(number, year));
    }

    /** Returns an error message if any day count or amount is out of range, else null.
     *  Package-private so the hardening test can pin it directly. */
    String validateRow(Integer totalDays, Integer presentDays, Double lopDays,
                       Double[] amounts) {
        return validateRow(totalDays, presentDays, lopDays, amounts, 31);
    }

    String validateRow(Integer totalDays, Integer presentDays, Double lopDays,
                       Double[] amounts, int maxDays) {
        if (lopDays != null && lopDays < 0)         return "LOP days cannot be negative";
        if (presentDays != null && presentDays < 0) return "Present days cannot be negative";
        if (totalDays != null && totalDays < 0)     return "Total days cannot be negative";
        if (totalDays != null && totalDays > maxDays)     return "Total days cannot exceed " + maxDays;
        if (lopDays != null && lopDays > maxDays)         return "LOP days cannot exceed " + maxDays;
        if (presentDays != null && presentDays > maxDays) return "Present days cannot exceed " + maxDays;
        for (Double a : amounts) {
            if (a != null && a < 0) return "Amounts cannot be negative";
        }
        return null;
    }

    // ─── Cell value helpers ───────────────────────────────────────────────────

    /** Canonical month name when the cell is a recognisable month, else the raw value (so the
     *  existing "unparseable month" row error still fires). */
    private static String canonicalOrRaw(String raw) {
        String c = com.ofps.service.PayPeriodCalculator.canonicalMonthName(raw);
        return c != null ? c : raw;
    }

    private String getCellString(Row row, int col) {
        Cell cell = row.getCell(col);
        if (cell == null) return null;
        switch (cell.getCellType()) {
            case STRING:  return cell.getStringCellValue().trim();
            case NUMERIC: return DateUtil.isCellDateFormatted(cell)
                    ? cell.getLocalDateTimeCellValue().toLocalDate().toString()
                    : String.valueOf((long) cell.getNumericCellValue());
            case BOOLEAN: return String.valueOf(cell.getBooleanCellValue());
            case FORMULA: try { return String.valueOf(cell.getStringCellValue()); }
                          catch (Exception e) { return String.valueOf(cell.getNumericCellValue()); }
            default: return null;
        }
    }

    private Double getCellDouble(Row row, int col) {
        Cell cell = row.getCell(col);
        if (cell == null) return 0.0;
        try {
            if (cell.getCellType() == CellType.NUMERIC) return cell.getNumericCellValue();
            if (cell.getCellType() == CellType.STRING) {
                String s = cell.getStringCellValue().replaceAll("[^0-9.]", "").trim();
                return s.isEmpty() ? 0.0 : Double.parseDouble(s);
            }
            if (cell.getCellType() == CellType.FORMULA) return cell.getNumericCellValue();
        } catch (Exception e) { /* ignore */ }
        return 0.0;
    }

    private Integer getCellInt(Row row, int col) {
        Double d = getCellDouble(row, col);
        return d != null ? d.intValue() : 0;
    }
}
