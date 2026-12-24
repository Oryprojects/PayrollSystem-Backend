package com.ofps.controller;

import com.ofps.common.Money;
import com.ofps.model.AttendanceRecord;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayslipRepository;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/admin/reports")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
public class ReportsController {

    @Autowired private PayslipRepository payslipRepository;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private AttendanceRecordRepository attendanceRecordRepository;
    @Autowired private com.ofps.repository.CompanySettingsRepository companySettingsRepository;
    @Autowired private com.ofps.repository.PayrollRunRepository payrollRunRepository;
    @Autowired private com.ofps.repository.PayrollRecordRepository payrollRecordRepository;
    @Autowired private PayrollAttendanceRecordRepository payrollAttendanceRecordRepository;
    @Autowired private com.ofps.service.PayrollService payrollService;

    // ─── Helper: company letterhead rows at the top of a report sheet ───────────
    // Row 0: company name from Settings → General (QA bug SET-001 — reports must
    // carry the configured name); row 1: report label. Returns the next row index.
    private int addCompanyTitle(Workbook wb, Sheet sheet, String reportLabel, int numCols) {
        String companyName = companySettingsRepository.findFirstByOrderByIdDesc()
                .map(s -> s.getCompanyName() != null && !s.getCompanyName().isBlank()
                        ? s.getCompanyName() : "OryFolks Pvt. Ltd.")
                .orElse("OryFolks Pvt. Ltd.");

        CellStyle titleStyle = wb.createCellStyle();
        Font titleFont = wb.createFont();
        titleFont.setBold(true);
        titleFont.setFontHeightInPoints((short) 14);
        titleStyle.setFont(titleFont);

        Row titleRow = sheet.createRow(0);
        Cell title = titleRow.createCell(0);
        title.setCellValue(companyName);
        title.setCellStyle(titleStyle);

        Row labelRow = sheet.createRow(1);
        labelRow.createCell(0).setCellValue(reportLabel);

        if (numCols > 1) {
            sheet.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(0, 0, 0, numCols - 1));
            sheet.addMergedRegion(new org.apache.poi.ss.util.CellRangeAddress(1, 1, 0, numCols - 1));
        }
        return 2;
    }

    // ─── Helper: create header cell style (dark blue bg, white bold text) ───────
    private CellStyle createHeaderStyle(Workbook wb) {
        CellStyle style = wb.createCellStyle();
        style.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        Font font = wb.createFont();
        font.setBold(true);
        font.setColor(IndexedColors.WHITE.getIndex());
        font.setFontHeightInPoints((short) 11);
        style.setFont(font);
        style.setBorderBottom(BorderStyle.THIN);
        style.setAlignment(HorizontalAlignment.CENTER);
        return style;
    }

    // ─── Helper: create total row style (bold, light grey bg) ────────────────────
    private CellStyle createTotalStyle(Workbook wb) {
        CellStyle style = wb.createCellStyle();
        style.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        Font font = wb.createFont();
        font.setBold(true);
        style.setFont(font);
        return style;
    }

    // ─── Helper: currency cell style ─────────────────────────────────────────────
    private CellStyle createCurrencyStyle(Workbook wb) {
        CellStyle style = wb.createCellStyle();
        DataFormat fmt = wb.createDataFormat();
        style.setDataFormat(fmt.getFormat("#,##0.00"));
        return style;
    }

    // ─── Helper: coloured row style ──────────────────────────────────────────────
    private CellStyle createColorStyle(Workbook wb, IndexedColors color) {
        CellStyle style = wb.createCellStyle();
        style.setFillForegroundColor(color.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        return style;
    }

    private void setHeaderRow(Row row, CellStyle hStyle, String... cols) {
        for (int i = 0; i < cols.length; i++) {
            Cell c = row.createCell(i);
            c.setCellValue(cols[i]);
            c.setCellStyle(hStyle);
        }
    }

    private byte[] workbookBytes(Workbook wb) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        wb.write(out);
        wb.close();
        return out.toByteArray();
    }

    private ResponseEntity<byte[]> excelResponse(byte[] data, String filename) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
        headers.setContentDispositionFormData("attachment", filename);
        return ResponseEntity.ok().headers(headers).body(data);
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  1. PAYROLL SUMMARY
    // ══════════════════════════════════════════════════════════════════════════
    @GetMapping("/payroll-summary")
    public ResponseEntity<?> payrollSummary(@RequestParam String month, @RequestParam int year) {
        try {
            StatResult result = statutoryRows(month, year);
            List<StatRow> rows = result.rows();
            // A 200 with a JSON body here used to be SAVED BY THE BROWSER as a
            // corrupt .xlsx — must be a 404 so the UI shows the message instead.
            if (rows.isEmpty()) return noDataResponse(month, year);

            // QA bug RPT-003: Gross/Net Pay totals used to be re-summed here by converting
            // every row's BigDecimal to double first, then accumulating in a double[] — which
            // can drift by paise from the exact BigDecimal SQL SUM the app's own KPI reads
            // (PayrollRun.totalGrossPay/totalNetPay, set by PayrollComputationService).
            // Source the totals row for those two columns from the SAME run the rows came
            // from (not a second independent lookup — a record-less newest run could resolve
            // differently from the record-bearing run the rows were actually built from,
            // which is exactly what made the Excel total disagree with the app's own KPI).
            PayrollRun run = result.run();

            Workbook wb = new XSSFWorkbook();
            Sheet sheet = wb.createSheet("Payroll Summary");
            CellStyle hStyle = createHeaderStyle(wb);
            CellStyle curStyle = createCurrencyStyle(wb);
            CellStyle totalStyle = createTotalStyle(wb);

            // Letterhead (company name from Settings → General) + column header
            // The three payment columns sit beside the fixed components so that, for every row, the earnings columns add up to
            // Gross (a bonus, a performance allowance or arrears from Compensation is part of Gross: leaving them out made the
            // row not reconcile and hid what a person was paid).
            int startRow = addCompanyTitle(wb, sheet, "Payroll Summary — " + month + " " + year, 18);
            Row header = sheet.createRow(startRow);
            setHeaderRow(header, hStyle,
                "Emp ID", "Name", "Department", "Basic", "HRA", "Medical",
                "Conveyance", "Special", "Perf. Allowance", "Arrears", "Bonus", "Gross", "PF", "ESI", "PT", "TDS", "LOP", "Net Pay");

            // Build employee department lookup
            Map<String, String> deptMap = employeeRepository.findAll().stream()
                .collect(Collectors.toMap(Employee::getEmployeeId,
                    e -> e.getDepartment() != null ? e.getDepartment() : "", (a, b) -> a));

            // Data rows. QA bug found 2026-08-21 (Final Phase code review): totals used
            // to accumulate in a double[] — the same class of drift RPT-003 already fixed
            // for just the Gross/Net columns; now every column sums in BigDecimal.
            java.math.BigDecimal[] totals = new java.math.BigDecimal[15]; // basic,hra,med,conv,special,perf,arrears,bonus,gross,pf,esi,pt,tds,lop,net
            java.util.Arrays.fill(totals, Money.zero());
            int rowNum = startRow + 1;
            for (StatRow p : rows) {
                Row row = sheet.createRow(rowNum++);
                row.createCell(0).setCellValue(p.empId());
                row.createCell(1).setCellValue(s(p.name()));
                row.createCell(2).setCellValue(deptMap.getOrDefault(p.empId(), ""));
                setCur(row, 3,  p.basic(),      curStyle);
                setCur(row, 4,  p.hra(),        curStyle);
                setCur(row, 5,  p.medical(),    curStyle);
                setCur(row, 6,  p.conveyance(), curStyle);
                setCur(row, 7,  p.special(),    curStyle);
                setCur(row, 8,  p.performanceAllowance(), curStyle);
                setCur(row, 9,  p.arrears(),    curStyle);
                setCur(row, 10, p.bonus(),      curStyle);
                setCur(row, 11, p.gross(),      curStyle);
                setCur(row, 12, p.pf(),         curStyle);
                setCur(row, 13, p.esi(),        curStyle);
                setCur(row, 14, p.pt(),         curStyle);
                setCur(row, 15, p.tds(),        curStyle);
                setCur(row, 16, p.lop(),        curStyle);
                setCur(row, 17, p.net(),        curStyle);

                totals[0]=Money.add(totals[0],p.basic());      totals[1]=Money.add(totals[1],p.hra());
                totals[2]=Money.add(totals[2],p.medical());    totals[3]=Money.add(totals[3],p.conveyance());
                totals[4]=Money.add(totals[4],p.special());    totals[5]=Money.add(totals[5],p.performanceAllowance());
                totals[6]=Money.add(totals[6],p.arrears());    totals[7]=Money.add(totals[7],p.bonus());
                totals[8]=Money.add(totals[8],p.gross());      totals[9]=Money.add(totals[9],p.pf());
                totals[10]=Money.add(totals[10],p.esi());      totals[11]=Money.add(totals[11],p.pt());
                totals[12]=Money.add(totals[12],p.tds());      totals[13]=Money.add(totals[13],p.lop());
                totals[14]=Money.add(totals[14],p.net());
            }
            // Gross/Net Pay: prefer the run's exact BigDecimal totals over the re-sum.
            if (run != null) {
                totals[8]  = Money.nz(run.getTotalGrossPay());
                totals[14] = Money.nz(run.getTotalNetPay());
            }

            // Totals row
            Row tRow = sheet.createRow(rowNum);
            Cell tLabel = tRow.createCell(0);
            tLabel.setCellValue("TOTALS");
            tLabel.setCellStyle(totalStyle);
            tRow.createCell(1).setCellStyle(totalStyle);
            tRow.createCell(2).setCellStyle(totalStyle);
            int[] totColMap = {3,4,5,6,7,8,9,10,11,12,13,14,15,16,17};
            for (int i = 0; i < totColMap.length; i++) {
                CellStyle ts = wb.createCellStyle();
                ts.cloneStyleFrom(totalStyle);
                DataFormat fmt = wb.createDataFormat();
                ts.setDataFormat(fmt.getFormat("#,##0.00"));
                Cell tc = tRow.createCell(totColMap[i]);
                tc.setCellValue(Money.dbl(totals[i]));
                tc.setCellStyle(ts);
            }
            for (int i = 0; i < 18; i++) sheet.autoSizeColumn(i);

            return excelResponse(workbookBytes(wb), "Payroll_Summary_" + month + "_" + year + ".xlsx");
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  2. EMPLOYEE REPORT
    // ══════════════════════════════════════════════════════════════════════════
    // month/year are optional — when supplied, the roster is reconstructed "as of"
    // the END of that period (joined on/before it, and not yet deleted/inactive
    // before it), instead of just dumping who happens to be active right now.
    @GetMapping("/employees")
    public ResponseEntity<?> employeeReport(
            @RequestParam(required = false) Integer month,
            @RequestParam(required = false) Integer year) {
        try {
            List<Employee> employees;
            if (month != null && year != null) {
                // the pay month's own end (the 20th): a joiner after it belongs to the next month
                LocalDate periodEnd = com.ofps.service.PayPeriodCalculator.cycleEndOf(month, year);
                employees = employeeRepository.findAll().stream()
                        .filter(e -> e.getJoinDate() != null && !e.getJoinDate().isAfter(periodEnd))
                        .filter(e -> e.getDeletedAt() == null || e.getDeletedAt().toLocalDate().isAfter(periodEnd))
                        .toList();
            } else {
                // "Inactive" is never a real Employee.status value (7 real values exist —
                // see com.ofps.common.EmployeeStatuses), so this filter previously excluded
                // no one by status and never checked isDeleted — a soft-deleted or
                // Terminated employee still appeared in this export.
                employees = employeeRepository.findAll().stream()
                    .filter(e -> com.ofps.common.EmployeeStatuses.CURRENTLY_EMPLOYED.contains(e.getStatus())
                            && !Boolean.TRUE.equals(e.getIsDeleted()))
                    .toList();
            }

            Workbook wb = new XSSFWorkbook();
            Sheet sheet = wb.createSheet("Employees");
            CellStyle hStyle = createHeaderStyle(wb);
            CellStyle curStyle = createCurrencyStyle(wb);

            Row header = sheet.createRow(0);
            setHeaderRow(header, hStyle,
                "Emp ID", "Name", "Email", "Phone", "Department",
                "Designation", "Gender", "Join Date", "Salary", "Status");

            int rowNum = 1;
            for (Employee emp : employees) {
                Row row = sheet.createRow(rowNum++);
                row.createCell(0).setCellValue(s(emp.getEmployeeId()));
                row.createCell(1).setCellValue(s(emp.getName()));
                row.createCell(2).setCellValue(s(emp.getEmail()));
                row.createCell(3).setCellValue(s(emp.getPhone()));
                row.createCell(4).setCellValue(s(emp.getDepartment()));
                row.createCell(5).setCellValue(s(emp.getRole()));
                row.createCell(6).setCellValue(s(emp.getGender()));
                row.createCell(7).setCellValue(emp.getJoinDate() != null ? emp.getJoinDate().toString() : "");
                setCur(row, 8, Money.dbl(emp.getSalary()), curStyle);
                row.createCell(9).setCellValue(s(emp.getStatus()));
            }

            for (int i = 0; i < 10; i++) sheet.autoSizeColumn(i);
            String filename = (month != null && year != null)
                    ? "Employee_Report_" + Month.of(month).getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + "_" + year + ".xlsx"
                    : "Employee_Report.xlsx";
            return excelResponse(workbookBytes(wb), filename);
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  3. ATTENDANCE REPORT
    // ══════════════════════════════════════════════════════════════════════════
    @GetMapping("/attendance")
    public ResponseEntity<?> attendanceReport(@RequestParam int month, @RequestParam int year) {
        try {
            // QA bug RPT-006: this used to read the legacy DAILY attendance_records table
            // (one row per employee PER DAY, filtered by calendar month), which produced a
            // malformed report — wrong grain, and a window that never lined up with the
            // locked wizard attendance data. PayrollAttendanceRecord is the correct source:
            // one row per employee per RUN, holding exactly present/absent/lop/half/week-off/
            // holiday days, matching what the Run Payroll wizard's attendance step locked in.
            String monthName = Month.of(month).getDisplayName(TextStyle.FULL, Locale.ENGLISH);
            Map<String, Employee> empMap = employeeRepository.findAll().stream()
                .collect(Collectors.toMap(Employee::getEmployeeId, e -> e, (a, b) -> a));
            List<PayrollAttendanceRecord> records = payrollRunRepository
                .findFirstByMonthAndYearOrderByCreatedAtDesc(monthName, year)
                .map(run -> payrollAttendanceRecordRepository.findByRunIdAndDeletedFalse(run.getId()))
                .orElse(List.of());

            Workbook wb = new XSSFWorkbook();
            Sheet sheet = wb.createSheet("Attendance");
            CellStyle hStyle = createHeaderStyle(wb);

            // Colour styles: anomaly (present+LOP exceeds working days) is the one condition
            // that needs a human's attention; plain LOP is expected and merely flagged; a
            // clean row (no LOP, no anomaly) is green.
            CellStyle green  = createColorStyle(wb, IndexedColors.LIGHT_GREEN);
            CellStyle red    = createColorStyle(wb, IndexedColors.ROSE);
            CellStyle yellow = createColorStyle(wb, IndexedColors.LIGHT_YELLOW);

            Row header = sheet.createRow(0);
            setHeaderRow(header, hStyle,
                "Emp ID", "Name", "Department", "Present Days", "Absent Days", "LOP Days",
                "Half Days", "Week Off Days", "Public Holiday Days");
            // "Absent" pairs naturally with "Present", but here it is approved paid leave (HRMS code A), NOT LOP -
            // a note on the header keeps the pair and removes the "Absent 0 but LOP 2" confusion (BUG-008).
            addHeaderNote(sheet, header.getCell(4),
                "Absent Days = approved paid leave (HRMS code A). It is paid and is NOT loss of pay - "
                + "LOP Days are the unpaid days.");

            int rowNum = 1;
            for (PayrollAttendanceRecord rec : records) {
                Row row = sheet.createRow(rowNum++);
                Employee emp = empMap.get(rec.getEmployeeId());

                CellStyle rowStyle = wb.createCellStyle();
                Double lopDays = rec.getLopDays();
                if (rec.isAnomaly())               rowStyle.cloneStyleFrom(red);
                else if (lopDays != null && lopDays > 0) rowStyle.cloneStyleFrom(yellow);
                else                                rowStyle.cloneStyleFrom(green);

                String name = rec.getEmployeeName() != null ? rec.getEmployeeName()
                    : (emp != null ? emp.getName() : null);
                String dept = rec.getDepartment() != null ? rec.getDepartment()
                    : (emp != null ? emp.getDepartment() : null);

                setStyledCell(row, 0, s(rec.getEmployeeId()), rowStyle, wb);
                setStyledCell(row, 1, s(name), rowStyle, wb);
                setStyledCell(row, 2, s(dept), rowStyle, wb);
                setStyledCell(row, 3, s(rec.getPresentDays()), rowStyle, wb);
                setStyledCell(row, 4, s(rec.getAbsentDays()), rowStyle, wb);
                setStyledCell(row, 5, s(rec.getLopDays()), rowStyle, wb);
                setStyledCell(row, 6, s(rec.getHalfDays()), rowStyle, wb);
                setStyledCell(row, 7, s(rec.getWeekOffDays()), rowStyle, wb);
                setStyledCell(row, 8, s(rec.getPublicHolidayDays()), rowStyle, wb);
            }

            for (int i = 0; i < 9; i++) sheet.autoSizeColumn(i);
            return excelResponse(workbookBytes(wb), "Attendance_Report_" + monthName + "_" + year + ".xlsx");
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    /** Attach a hover note (Excel cell comment) to a header cell; the sheet's rows and columns are untouched. */
    private static void addHeaderNote(Sheet sheet, Cell cell, String text) {
        if (cell == null) return;
        Workbook wb = sheet.getWorkbook();
        CreationHelper helper = wb.getCreationHelper();
        Drawing<?> drawing = sheet.createDrawingPatriarch();
        ClientAnchor anchor = helper.createClientAnchor();
        anchor.setCol1(cell.getColumnIndex() + 1);
        anchor.setCol2(cell.getColumnIndex() + 4);
        anchor.setRow1(cell.getRowIndex());
        anchor.setRow2(cell.getRowIndex() + 4);
        Comment comment = drawing.createCellComment(anchor);
        comment.setString(helper.createRichTextString(text));
        cell.setCellComment(comment);
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  4. PF REPORT
    // ══════════════════════════════════════════════════════════════════════════
    /** One PF row for the report — sourced from either the run register or a payslip. */
    // QA bug found 2026-08-21 (Final Phase code review): every field here used to be
    // `double`, converted from the source BigDecimal via Money.dbl() at construction —
    // then summed hundreds of rows deep in plain double arithmetic for the report
    // totals, on the exact class of document (PF/PT/TDS statutory filings) where
    // CLAUDE.md §6.4/§15's "BigDecimal only" rule matters most. Now BigDecimal
    // end-to-end; the only remaining double conversion is at the very last step —
    // handing a value to Apache POI's Cell.setCellValue(double), which has no
    // BigDecimal overload — never for accumulation or per-row derived math.
    private record PfRow(String empId, String name, java.math.BigDecimal basic, java.math.BigDecimal employeePf) {}

    /** One statutory-report row (payroll-summary / PT / TDS share this shape). */
    private record StatRow(String empId, String name, java.math.BigDecimal basic, java.math.BigDecimal hra,
                           java.math.BigDecimal medical, java.math.BigDecimal conveyance, java.math.BigDecimal special,
                           java.math.BigDecimal performanceAllowance, java.math.BigDecimal arrears, java.math.BigDecimal bonus,
                           java.math.BigDecimal gross, java.math.BigDecimal pf, java.math.BigDecimal esi,
                           java.math.BigDecimal pt, java.math.BigDecimal tds, java.math.BigDecimal lop,
                           java.math.BigDecimal net,
                           /** The gross of the month before it was prorated for a joiner or leaver; null from a payslip or an older record. */
                           java.math.BigDecimal fullMonthGross) {}

    /** Rows plus the exact run they were built from — null when sourced from legacy payslips. */
    private record StatResult(PayrollRun run, List<StatRow> rows) {}

    /**
     * Newest run for (month, year) that actually has payroll_records, newest first.
     * Picking only the SINGLE newest run row (by createdAt) can land on a record-less
     * one — a legacy processPayroll() path can create/reuse a run for the same period
     * with status COMPUTED but never write payroll_records. If that legacy run is
     * newer, the report reads emptied out despite real, PAID data existing for the
     * period (QA bug RPT-001, same fix already applied to pfReport()).
     */
    private PayrollRun resolveRunWithRecords(String month, int year) {
        for (PayrollRun candidate : payrollRunRepository.findByMonthAndYearOrderByCreatedAtDesc(month, year)) {
            if (!payrollRecordRepository.findByRunId(candidate.getId()).isEmpty()) return candidate;
        }
        return null;
    }

    /**
     * Register-first data source for the monthly statutory reports. The payroll
     * run's computed register exists for every processed run; the legacy payslips
     * table (fallback) is only filled when "generate payslips" is clicked — reading
     * it alone produced EMPTY reports for computed months (QA bug RPT-001).
     *
     * QA bug RPT-003: this used to resolve "the run" via a second, independent
     * findFirstByMonthAndYearOrderByCreatedAtDesc() call with no records check — it
     * could pick a DIFFERENT (record-less) run than the one whose rows actually got
     * built below, so the Excel totals row and the app's live KPI silently diverged.
     * Now it shares resolveRunWithRecords() with pfReport() and returns the resolved
     * run alongside the rows so callers can't re-derive a mismatched one.
     */
    private StatResult statutoryRows(String month, int year) {
        return statutoryRows(month, year, null);
    }

    /** As above, but for exactly {@code runId} when it is given (the wizard knows which run it is closing). */
    private StatResult statutoryRows(String month, int year, UUID runId) {
        Map<String, Employee> empMap = employeeRepository.findAll().stream()
            .collect(Collectors.toMap(Employee::getEmployeeId, e -> e, (a, b) -> a));
        List<StatRow> rows = new java.util.ArrayList<>();
        PayrollRun run = runId != null ? payrollRunRepository.findById(runId).orElse(null) : resolveRunWithRecords(month, year);
        if (run != null) {
            for (var r : payrollRecordRepository.findByRunId(run.getId())) {
                Employee emp = empMap.get(r.getEmployeeId());
                rows.add(new StatRow(r.getEmployeeId(),
                    emp != null ? emp.getName() : r.getEmployeeId(),
                    r.getBasic(), r.getHra(), r.getMedical(),
                    r.getConveyance(), r.getSpecialAllowance(),
                    Money.nz(r.getPerformanceAllowance()), Money.nz(r.getArrears()), Money.nz(r.getBonus()),
                    r.getGrossEarnings(), r.getPf(), r.getEsi(),
                    r.getProfessionalTax(), r.getTds(),
                    r.getLopAmount(), r.getNetPay(), r.getFullMonthGross()));
            }
        }
        if (rows.isEmpty()) {
            run = null; // legacy source — no run to reconcile totals against
            for (Payslip p : payslipRepository.findByMonthAndYear(month, year)) {
                rows.add(new StatRow(p.getEmployeeId(), p.getEmployeeName(),
                    p.getBasicSalary(), p.getHra(), p.getMedicalAllowance(),
                    p.getConvenienceAllowance(), p.getSpecialAllowance(),
                    Money.nz(p.getPerformanceAllowance()), Money.nz(p.getArrears()), Money.nz(p.getBonus()),
                    p.getGrossSalary(), p.getPf(), p.getEsi(),
                    p.getProfessionalTax(), p.getTds(),
                    p.getLop(), p.getNetSalary(), null));
            }
        }
        return new StatResult(run, rows);
    }

    /** 404 body when a monthly report has no data — never a silent blank sheet. */
    private ResponseEntity<?> noDataResponse(String month, int year) {
        return ResponseEntity.status(404).body(Map.of("error",
            "No payroll data found for " + month + " " + year
            + ". Run payroll for this month first (the report reads the computed register)."));
    }

    public ResponseEntity<?> pfReport(String month, int year) {
        return pfReport(month, year, null);
    }

    @GetMapping("/pf-report")
    public ResponseEntity<?> pfReport(@RequestParam String month, @RequestParam int year,
                                      @RequestParam(required = false) UUID runId) {
        try {
            Map<String, Employee> empMap = employeeRepository.findAll().stream()
                .collect(Collectors.toMap(Employee::getEmployeeId, e -> e, (a, b) -> a));

            // PRIMARY SOURCE: the payroll run's computed register — it exists for
            // every processed run. The legacy payslips table is only populated when
            // "generate payslips" is clicked, so reading it alone produced EMPTY
            // reports for fully computed months (QA bug RPT-001).
            //
            // Residual RPT-001 gap: picking only the SINGLE newest run for this
            // (month,year) can land on a record-less one — the legacy
            // AdminPayrollController.processPayroll() path can create/reuse a run for
            // the same period with status COMPUTED but never writes payroll_records.
            // If that legacy run is newer than the real wizard-computed run, the report
            // came back empty despite real, PAID data existing for the period. Scan
            // every run for this (month,year), newest first, and use the first one that
            // actually has records.
            List<PfRow> rows = new java.util.ArrayList<>();
            List<PayrollRecord> resolvedRecords = List.of();
            if (runId != null) {
                // exactly the run the wizard is closing, not whichever run shares the month
                resolvedRecords = payrollRecordRepository.findByRunId(runId);
            } else {
                for (PayrollRun candidate : payrollRunRepository.findByMonthAndYearOrderByCreatedAtDesc(month, year)) {
                    List<PayrollRecord> candidateRecords = payrollRecordRepository.findByRunId(candidate.getId());
                    if (!candidateRecords.isEmpty()) { resolvedRecords = candidateRecords; break; }
                }
            }
            int monthNumber;
            try {
                monthNumber = Month.valueOf(month.toUpperCase()).getValue();
            } catch (Exception e) {
                monthNumber = 1;
            }
            for (PayrollRecord rec : resolvedRecords) {
                Employee emp = empMap.get(rec.getEmployeeId());
                // Not PF-enrolled this month (e.g. an intern, or a probationer on a PF-exempt policy): no EPFO filing row.
                if (emp != null && payrollService != null && !payrollService.isPfDeductible(emp, monthNumber, year)) continue;
                if (Money.nz(rec.getPf()).signum() == 0) continue;
                rows.add(new PfRow(rec.getEmployeeId(),
                    emp != null ? emp.getName() : rec.getEmployeeId(),
                    rec.getBasic(), rec.getPf()));
            }
            // FALLBACK: legacy payslips (covers historical months with no run register).
            if (rows.isEmpty()) {
                for (Payslip p : payslipRepository.findByMonthAndYear(month, year)) {
                    Employee emp = empMap.get(p.getEmployeeId());
                    if (emp != null && payrollService != null && !payrollService.isPfDeductible(emp, monthNumber, year)) continue;
                    if (Money.nz(p.getPf()).signum() == 0) continue;
                    rows.add(new PfRow(p.getEmployeeId(), p.getEmployeeName(),
                        p.getBasicSalary(), p.getPf()));
                }
            }
            // Never ship a silently blank sheet — say WHY there is no data.
            if (rows.isEmpty()) {
                return ResponseEntity.status(404).body(Map.of("error",
                    "No payroll data found for " + month + " " + year
                    + ". Run payroll for this month first (the report reads the computed register)."));
            }

            Workbook wb = new XSSFWorkbook();
            Sheet sheet = wb.createSheet("PF Report");
            CellStyle hStyle = createHeaderStyle(wb);
            CellStyle curStyle = createCurrencyStyle(wb);
            CellStyle totalStyle = createTotalStyle(wb);

            // EPFO split: employer 12% of PF wage (capped ₹15,000) = EPS 8.33% + EPF 3.67%.
            Row header = sheet.createRow(0);
            setHeaderRow(header, hStyle,
                "Emp ID", "Name", "UAN Number", "Basic Salary", "PF Wage (cap ₹15,000)",
                "Employee PF (12%)", "Employer EPS (8.33%)", "Employer EPF (3.67%)",
                "Employer Total (12%)", "Total PF");

            // QA bug found 2026-08-21 (Final Phase code review): the EPS/EPF split — the
            // exact figure EPFO's ECR filing needs — used to be computed in double
            // (Math.round(pfWage * 0.0833 * 100.0) / 100.0) and summed the same way. Now
            // BigDecimal throughout, via the same Money.pct helper the payroll engine itself
            // uses for percentage-of-money math.
            java.math.BigDecimal PF_WAGE_CAP = Money.of(15000L);
            java.math.BigDecimal EPS_PCT = Money.of("8.33");
            java.math.BigDecimal totBasic = Money.zero(), totWage = Money.zero(), totEmpPF = Money.zero(),
                    totEps = Money.zero(), totErEpf = Money.zero(), totErTotal = Money.zero(), totTotal = Money.zero();
            int rowNum = 1;
            for (PfRow r : rows) {
                Employee emp = empMap.get(r.empId());
                java.math.BigDecimal basic   = Money.nz(r.basic());
                java.math.BigDecimal empPF   = Money.nz(r.employeePf());
                java.math.BigDecimal pfWage;
                java.math.BigDecimal erTotal;
                java.math.BigDecimal eps;
                java.math.BigDecimal erEpf;
                java.math.BigDecimal total;

                if (empPF.signum() <= 0) {
                    pfWage  = Money.zero();
                    erTotal = Money.zero();
                    eps     = Money.zero();
                    erEpf   = Money.zero();
                    total   = Money.zero();
                } else {
                    pfWage  = basic.min(PF_WAGE_CAP);
                    erTotal = empPF;                          // employer matches 12% on the same wage
                    // EPFO rounds half a rupee up: 8.33% of ₹15,000 is the familiar ₹1,250.
                    eps     = Money.of(Money.pct(pfWage, EPS_PCT).setScale(0, java.math.RoundingMode.HALF_UP));
                    erEpf   = Money.nearestRupee(Money.sub(erTotal, eps));
                    total   = Money.add(empPF, erTotal);
                }

                Row row = sheet.createRow(rowNum++);
                row.createCell(0).setCellValue(s(r.empId()));
                row.createCell(1).setCellValue(s(r.name()));
                row.createCell(2).setCellValue(emp != null ? s(emp.getUan()) : "");
                setCur(row, 3, basic,   curStyle);
                setCur(row, 4, pfWage,  curStyle);
                setCur(row, 5, empPF,   curStyle);
                setCur(row, 6, eps,     curStyle);
                setCur(row, 7, erEpf,   curStyle);
                setCur(row, 8, erTotal, curStyle);
                setCur(row, 9, total,   curStyle);

                totBasic = Money.add(totBasic, basic);       totWage = Money.add(totWage, pfWage);
                totEmpPF = Money.add(totEmpPF, empPF);       totEps = Money.add(totEps, eps);
                totErEpf = Money.add(totErEpf, erEpf);       totErTotal = Money.add(totErTotal, erTotal);
                totTotal = Money.add(totTotal, total);
            }

            // Totals
            Row tRow = sheet.createRow(rowNum);
            tRow.createCell(0).setCellStyle(totalStyle);
            tRow.createCell(1).setCellStyle(totalStyle);
            Cell lbl = tRow.createCell(2); lbl.setCellValue("TOTAL"); lbl.setCellStyle(totalStyle);
            addTotalCur(wb, tRow, 3, totBasic,   totalStyle);
            addTotalCur(wb, tRow, 4, totWage,    totalStyle);
            addTotalCur(wb, tRow, 5, totEmpPF,   totalStyle);
            addTotalCur(wb, tRow, 6, totEps,     totalStyle);
            addTotalCur(wb, tRow, 7, totErEpf,   totalStyle);
            addTotalCur(wb, tRow, 8, totErTotal, totalStyle);
            addTotalCur(wb, tRow, 9, totTotal,   totalStyle);

            for (int i = 0; i < 10; i++) sheet.autoSizeColumn(i);
            return excelResponse(workbookBytes(wb), "PF_Report_" + month + "_" + year + ".xlsx");
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  5. PT REPORT
    // ══════════════════════════════════════════════════════════════════════════
    public ResponseEntity<?> ptReport(String month, int year) {
        return ptReport(month, year, null);
    }

    @GetMapping("/pt-report")
    public ResponseEntity<?> ptReport(@RequestParam String month, @RequestParam int year,
                                      @RequestParam(required = false) UUID runId) {
        try {
            List<StatRow> rows = statutoryRows(month, year, runId).rows();
            if (rows.isEmpty()) return noDataResponse(month, year);
            Map<String, String> deptMap = employeeRepository.findAll().stream()
                .collect(Collectors.toMap(Employee::getEmployeeId,
                    e -> e.getDepartment() != null ? e.getDepartment() : "", (a, b) -> a));

            Workbook wb = new XSSFWorkbook();
            Sheet sheet = wb.createSheet("PT Report");
            CellStyle hStyle = createHeaderStyle(wb);
            CellStyle curStyle = createCurrencyStyle(wb);
            CellStyle totalStyle = createTotalStyle(wb);

            Row header = sheet.createRow(0);
            setHeaderRow(header, hStyle, "Emp ID", "Name", "Department", "Gross Salary", "PT Amount");

            java.math.BigDecimal totGross = Money.zero(), totPT = Money.zero();
            int rowNum = 1;
            for (StatRow p : rows) {
                Row row = sheet.createRow(rowNum++);
                row.createCell(0).setCellValue(s(p.empId()));
                row.createCell(1).setCellValue(s(p.name()));
                row.createCell(2).setCellValue(deptMap.getOrDefault(p.empId(), ""));
                setCur(row, 3, p.gross(), curStyle);
                setCur(row, 4, p.pt(),    curStyle);
                totGross = Money.add(totGross, p.gross()); totPT = Money.add(totPT, p.pt());
            }

            Row tRow = sheet.createRow(rowNum);
            Cell lbl = tRow.createCell(0); lbl.setCellValue("TOTAL"); lbl.setCellStyle(totalStyle);
            tRow.createCell(1).setCellStyle(totalStyle);
            tRow.createCell(2).setCellStyle(totalStyle);
            addTotalCur(wb, tRow, 3, totGross, totalStyle);
            addTotalCur(wb, tRow, 4, totPT,    totalStyle);

            for (int i = 0; i < 5; i++) sheet.autoSizeColumn(i);
            return excelResponse(workbookBytes(wb), "PT_Report_" + month + "_" + year + ".xlsx");
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  6. TDS REPORT
    // ══════════════════════════════════════════════════════════════════════════
    public ResponseEntity<?> tdsReport(String month, int year) {
        return tdsReport(month, year, null);
    }

    @GetMapping("/tds-report")
    public ResponseEntity<?> tdsReport(@RequestParam String month, @RequestParam int year,
                                       @RequestParam(required = false) UUID runId) {
        try {
            List<StatRow> rows = statutoryRows(month, year, runId).rows();
            if (rows.isEmpty()) return noDataResponse(month, year);
            Map<String, Employee> empMap = employeeRepository.findAll().stream()
                .collect(Collectors.toMap(Employee::getEmployeeId, e -> e, (a, b) -> a));

            Workbook wb = new XSSFWorkbook();
            Sheet sheet = wb.createSheet("TDS Report");
            CellStyle hStyle = createHeaderStyle(wb);
            CellStyle curStyle = createCurrencyStyle(wb);
            CellStyle totalStyle = createTotalStyle(wb);

            Row header = sheet.createRow(0);
            setHeaderRow(header, hStyle,
                "Emp ID", "Name", "PAN Number", "Gross Salary (Monthly)",
                "Annual Salary (full-month gross x 12)", "TDS Monthly", "TDS Annual (monthly x 12)");

            java.math.BigDecimal TWELVE = Money.of(12L);
            java.math.BigDecimal totGross = Money.zero(), totAnnual = Money.zero(), totTds = Money.zero(), totTdsAnn = Money.zero();
            int rowNum = 1;
            for (StatRow p : rows) {
                Employee emp = empMap.get(p.empId());
                // A joiner or leaver is paid part of a month, so the annual salary is the full month the person is on, not what
                // that month paid: 9,677 paid for 20 of 31 days is a 15,000 salary, not 1,16,124 a year.
                java.math.BigDecimal full = p.fullMonthGross() != null && p.fullMonthGross().signum() > 0 ? p.fullMonthGross() : p.gross();
                java.math.BigDecimal annual = Money.mul(full, TWELVE);
                java.math.BigDecimal tdsAnn = Money.mul(p.tds(), TWELVE);

                Row row = sheet.createRow(rowNum++);
                row.createCell(0).setCellValue(s(p.empId()));
                row.createCell(1).setCellValue(s(p.name()));
                row.createCell(2).setCellValue(emp != null ? s(emp.getPanNumber()) : "");
                setCur(row, 3, p.gross(), curStyle);
                setCur(row, 4, annual,    curStyle);
                setCur(row, 5, p.tds(),   curStyle);
                setCur(row, 6, tdsAnn,    curStyle);
                totGross = Money.add(totGross, Money.nz(p.gross())); totAnnual = Money.add(totAnnual, annual);
                totTds = Money.add(totTds, Money.nz(p.tds()));       totTdsAnn = Money.add(totTdsAnn, tdsAnn);
            }

            // Totals, as the PF, PT and bank-file sheets have
            Row tRow = sheet.createRow(rowNum);
            tRow.createCell(0).setCellStyle(totalStyle);
            tRow.createCell(1).setCellStyle(totalStyle);
            Cell lbl = tRow.createCell(2); lbl.setCellValue("TOTAL"); lbl.setCellStyle(totalStyle);
            addTotalCur(wb, tRow, 3, totGross,  totalStyle);
            addTotalCur(wb, tRow, 4, totAnnual, totalStyle);
            addTotalCur(wb, tRow, 5, totTds,    totalStyle);
            addTotalCur(wb, tRow, 6, totTdsAnn, totalStyle);

            for (int i = 0; i < 7; i++) sheet.autoSizeColumn(i);
            return excelResponse(workbookBytes(wb), "TDS_Report_" + month + "_" + year + ".xlsx");
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
        }
    }

    // ─── Utility helpers ─────────────────────────────────────────────────────
    private String s(String v) { return v != null ? v : ""; }

    private String s(Integer v) { return v != null ? String.valueOf(v) : ""; }

    // Whole-number Doubles print without a trailing ".0" (e.g. "20", not "20.0"),
    // but a genuine half-day LOP still prints as "20.5" — never rounded away.
    private String s(Double v) {
        if (v == null) return "";
        return (v == Math.floor(v) && !Double.isInfinite(v)) ? String.valueOf(v.longValue()) : String.valueOf(v);
    }

    private void setCur(Row row, int col, double val, CellStyle style) {
        Cell c = row.createCell(col);
        c.setCellValue(val);
        c.setCellStyle(style);
    }

    /** Apache POI's Cell API has no BigDecimal overload — this is the one place a
     *  statutory-report value is allowed to touch double, at the final write-to-cell
     *  step, never for accumulation or per-row derived math (see the StatRow/PfRow
     *  comment above). */
    private void setCur(Row row, int col, java.math.BigDecimal val, CellStyle style) {
        setCur(row, col, Money.dbl(val), style);
    }

    private void addTotalCur(Workbook wb, Row row, int col, java.math.BigDecimal val, CellStyle base) {
        addTotalCur(wb, row, col, Money.dbl(val), base);
    }

    private void addTotalCur(Workbook wb, Row row, int col, double val, CellStyle base) {
        CellStyle ts = wb.createCellStyle();
        ts.cloneStyleFrom(base);
        DataFormat fmt = wb.createDataFormat();
        ts.setDataFormat(fmt.getFormat("#,##0.00"));
        Cell c = row.createCell(col);
        c.setCellValue(val);
        c.setCellStyle(ts);
    }

    private void setStyledCell(Row row, int col, String val, CellStyle style, Workbook wb) {
        Cell c = row.createCell(col);
        c.setCellValue(val);
        if (style != null) c.setCellStyle(style);
    }
}
