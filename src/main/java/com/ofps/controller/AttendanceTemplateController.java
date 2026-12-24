package com.ofps.controller;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.*;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.io.ByteArrayOutputStream;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

@RestController
@RequestMapping("/api/payroll")
@PreAuthorize("hasRole('ADMIN') or hasRole('HR')")
public class AttendanceTemplateController {

    @org.springframework.beans.factory.annotation.Autowired
    private com.ofps.repository.PayrollRunRepository payrollRunRepository;
    @org.springframework.beans.factory.annotation.Autowired
    private com.ofps.repository.EmployeeRepository employeeRepository;
    /** Company holiday calendar: weekday holidays are pre-filled as PH so they are never counted as working days. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ofps.service.PayPeriodCalculator payPeriodCalculator;

    /**
     * GET /api/payroll/attendance-template[?cycleStart=&cycleEnd=]
     * Generates and streams the attendance upload template Excel file.
     *
     * Cycle resolution: explicit params win; otherwise the ACTIVE (non-PAID)
     * run's cycle; otherwise today's 21st→20th window. (The old hardcoded
     * "2026-05-21" default served everyone a stale May–June template forever.)
     *
     * The sheet is a SNAPSHOT of the roster at download time: exactly one row per
     * currently-active employee, no blank filler. The 200 padded rows this used to
     * emit made "how many employees are in this file?" unanswerable by looking at
     * it, and gave a stray hand-typed code somewhere to hide.
     *
     * @param rows retired — the row count is the active headcount. Still accepted so
     *             older frontends that send rows=200 keep working.
     */
    @GetMapping("/attendance-template")
    @PreAuthorize("hasRole('ADMIN') or hasRole('HR')")
    public ResponseEntity<byte[]> downloadTemplate(
            @RequestParam(required = false) String cycleStart,
            @RequestParam(required = false) String cycleEnd,
            @RequestParam(required = false) Integer rows
    ) throws Exception {

        LocalDate start, end;
        if (cycleStart != null && !cycleStart.isBlank() && cycleEnd != null && !cycleEnd.isBlank()) {
            start = LocalDate.parse(cycleStart);
            end   = LocalDate.parse(cycleEnd);
        } else {
            var activeRun = payrollRunRepository.findAll().stream()
                    .filter(r -> r.getStatus() != com.ofps.model.PayrollRunStatus.PAID)
                    .filter(r -> r.getCycleStart() != null && r.getCycleEnd() != null)
                    .max(Comparator.comparing(com.ofps.model.PayrollRun::getCycleStart));
            if (activeRun.isPresent()) {
                start = activeRun.get().getCycleStart();
                end   = activeRun.get().getCycleEnd();
            } else {
                LocalDate today = LocalDate.now();
                java.time.YearMonth payMonth = com.ofps.service.PayPeriodCalculator.payMonthContaining(today);
                start = com.ofps.service.PayPeriodCalculator.cycleStartOf(payMonth.getMonthValue(), payMonth.getYear());
                end   = com.ofps.service.PayPeriodCalculator.cycleEndOf(payMonth.getMonthValue(), payMonth.getYear());
            }
        }
        List<LocalDate> days = new ArrayList<>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) days.add(d);

        // Pre-fill every currently-employed employee. ActiveRoster is the SAME definition
        // the upload's completeness guard enforces — if the two ever diverge again, the
        // template omits someone the guard demands and no upload can succeed.
        List<com.ofps.model.Employee> actives =
                com.ofps.common.ActiveRoster.list(employeeRepository, start, end);

        byte[] bytes = buildTemplate(start, end, days, actives.size(), actives);

        // Say who is NOT in this file and why: "Manisha is missing" is almost always the cycle window
        // (she joins after this cycle closes, so her first pay run is the next one) or a non-active status,
        // and HR has no way to tell those apart from a bug by looking at the sheet.
        String excluded = excludedReasons(actives, start, end);

        String filename = String.format("Attendance_Template_%s.xlsx",
                end.format(DateTimeFormatter.ofPattern("MMM_yyyy", java.util.Locale.ENGLISH)).toUpperCase());

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename + "\"")
                // Surfaced to the frontend so the UI can say "N employees in this file"
                // without parsing the workbook. CORS-exposed in SecurityConfig.
                .header("X-Roster-Count", String.valueOf(actives.size()))
                .header("X-Roster-Generated", LocalDate.now().toString())
                .header("X-Roster-Excluded", java.net.URLEncoder.encode(excluded, java.nio.charset.StandardCharsets.UTF_8))
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(bytes);
    }

    /** "CODE Name: reason; ..." for every non-deleted employee left out of this cycle's template (empty if none). */
    private String excludedReasons(List<com.ofps.model.Employee> included, LocalDate start, LocalDate end) {
        java.util.Set<String> in = new java.util.HashSet<>();
        for (com.ofps.model.Employee e : included) in.add(e.getEmployeeId());
        java.util.List<String> parts = new java.util.ArrayList<>();
        employeeRepository.findAll().stream()
                .filter(e -> e.getEmployeeId() != null && !in.contains(e.getEmployeeId()))
                .filter(e -> e.getDeletedAt() == null && !Boolean.TRUE.equals(e.getIsDeleted()))
                .sorted(java.util.Comparator.comparing(com.ofps.model.Employee::getEmployeeId))
                .forEach(e -> {
                    String why;
                    if (e.getJoinDate() != null && e.getJoinDate().isAfter(end)) {
                        why = "joins " + e.getJoinDate() + ", after this cycle ends (" + end + ") - paid from the next cycle";
                    } else if (com.ofps.common.ActiveRoster.exitDate(e) != null
                            && com.ofps.common.ActiveRoster.exitDate(e).isBefore(start)) {
                        why = "left on " + com.ofps.common.ActiveRoster.exitDate(e) + ", before this cycle starts (" + start + ")";
                    } else if (com.ofps.common.EmployeeStatuses.isExited(e.getStatus())) {
                        // a leaver with a last working day inside the cycle is on the roster, so this one has none recorded
                        why = "status is \"" + e.getStatus() + "\" but no last working day is recorded, so no cycle can be "
                                + "paid for them - add it on their profile";
                    } else if (!com.ofps.common.EmployeeStatuses.CURRENTLY_EMPLOYED.contains(e.getStatus())) {
                        why = "status is \"" + e.getStatus() + "\", not Active/Probation/Notice Period/On Leave";
                    } else {
                        why = "not employed during this cycle";
                    }
                    parts.add(e.getEmployeeId() + " " + e.getName() + ": " + why);
                });
        return String.join("; ", parts.size() > 10 ? parts.subList(0, 10) : parts);
    }

    // --- workbook builder ---------------------------------------------------
    private byte[] buildTemplate(LocalDate start, LocalDate end,
                                  List<LocalDate> days, int rows,
                                  List<com.ofps.model.Employee> actives) throws Exception {

        try (XSSFWorkbook wb = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {

            XSSFSheet ws = wb.createSheet("Attendance Import");

            // column layout
            int INFO_END   = 5;   // 0-based last info col (A=0..F=5)
            int DAY_START  = 6;   // G
            int DAY_END    = DAY_START + days.size() - 1;
            int SUMM_START = DAY_END + 1;
            // TOTAL_DAYS is the actual cycle span (e.g. 30 for Jun21-Jul20) — the real
            // width of the day grid, so Working Days/Att% (which COUNTIF over that grid)
            // must keep using it.
            //
            // 2026-09-11 (user decision, reversing the same day's earlier attempt): "Month
            // Days" shows TOTAL_DAYS (the cycle span the uploaded file actually covers), not
            // the pay month's calendar length (YearMonth.lengthOfMonth(), e.g. July = 31).
            // PayrollAttendanceSyncService's three attendance-ingestion paths were changed to
            // match — totalMonthDays now stores the cycle span everywhere (dayCols.size() /
            // periodDays / cycleDayCount, per path), so this template and the app agree
            // again. This is UNRELATED to the real LOP-amount divisor, which stays exactly
            // YearMonth.lengthOfMonth() of the pay month via LopCalculator (CLAUDE.md §6.2)
            // regardless of what this display-only field shows. totalMonthDays is
            // informational only, never read by the real compute path, so there is no
            // money-correctness reason to prefer either value here — only "what should HR
            // see," which the user has now settled on the cycle span. Don't silently "fix"
            // this back to the calendar-month length.
            int TOTAL_DAYS = days.size();

            // Summary columns, named by 0-based offset from SUMM_START — added
            // 2026-09-10: Month Days + Working Days, matching the user-requested
            // column set (month days, working days, present, paid leave, week offs,
            // holidays, lop, att%). Every summary-column reference below goes through
            // these constants or summCol(offset) rather than a raw "SUMM_START+N"
            // literal — this exact area has twice previously shipped an off-by-one
            // (colLetter() takes a 1-based column number; SUMM_START+N is 0-based, so
            // any raw literal here needs its own +1/-1 reasoning done by hand every
            // time, which is exactly what went wrong before).
            int SUMM_MONTHDAYS = 0, SUMM_WORKDAYS = 1, SUMM_PRESENT = 2, SUMM_PAIDLEAVE = 3,
                SUMM_HOLIDAYS = 4, SUMM_WEEKOFFS = 5, SUMM_LOP = 6, SUMM_ATTPCT = 7;
            int SUMM_COUNT = 8;
            int SUMM_END   = SUMM_START + SUMM_COUNT - 1;

            // --- styles ---
            XSSFCellStyle navyHdr   = hdrStyle(wb, "1A3557", "FFFFFF", true, 12);
            XSSFCellStyle navyLegend= hdrStyle(wb, "223D6B", "D4A017", false, 8);
            navyLegend.setFont(italicFont(wb, "D4A017", 8));

            XSSFCellStyle secInfoHdr = hdrStyle(wb, "1A3557", "FFFFFF", true, 9);
            XSSFCellStyle secDayHdr  = hdrStyle(wb, "223D6B", "FFFFFF", true, 9);
            XSSFCellStyle colHdrBlue = hdrStyle(wb, "1A3557", "FFFFFF", true, 9);
            XSSFCellStyle colHdrNav2 = hdrStyle(wb, "223D6B", "FFFFFF", true, 8);
            XSSFCellStyle colHdrWknd = hdrStyle(wb, "2C3E6B", "D4A017", true, 8);

            XSSFCellStyle subGrey    = subStyle(wb, "F0F4FA", "555555", false, 7);
            XSSFCellStyle subWknd    = subStyle(wb, "DCE6F5", "C0392B", true, 7);
            subWknd.setFont(italicBoldFont(wb, "C0392B", 7));

            XSSFCellStyle dataOdd    = dataStyle(wb, "EAF1FB", "222222", false, 9);
            XSSFCellStyle dataEven   = dataStyle(wb, "FFFFFF", "222222", false, 9);
            XSSFCellStyle dataWkndO  = dataStyle(wb, "DCE6F5", "8899BB", false, 8);
            XSSFCellStyle dataWkndE  = dataStyle(wb, "DCE6F5", "8899BB", false, 8);
            XSSFCellStyle dataEmpOdd = dataStyle(wb, "EAF1FB", "1A3557", true,  9);
            XSSFCellStyle dataEmpEvn = dataStyle(wb, "FFFFFF", "1A3557", true,  9);
            XSSFCellStyle dataMetaO  = dataStyle(wb, "EAF1FB", "999999", false, 9);
            XSSFCellStyle dataMetaE  = dataStyle(wb, "FFFFFF", "999999", false, 9);

            XSSFCellStyle sumPresO   = dataStyle(wb, "E8F5E9", "1A6B3C", true,  9);
            XSSFCellStyle sumPresE   = dataStyle(wb, "F1FAF1", "1A6B3C", true,  9);
            XSSFCellStyle sumLopO    = dataStyle(wb, "EAF1FB", "C0392B", false, 9);
            XSSFCellStyle sumLopE    = dataStyle(wb, "FFFFFF", "C0392B", false, 9);
            XSSFCellStyle sumAttO    = dataStyle(wb, "EAF1FB", "1A3557", true,  9);
            XSSFCellStyle sumAttE    = dataStyle(wb, "FFFFFF", "1A3557", true,  9);

            DataFormat fmt = wb.createDataFormat();
            short fmt1d = fmt.getFormat("0.0");
            short fmtPct= fmt.getFormat("0.0%");

            // --- ROW 0: Title ---
            Row r0 = ws.createRow(0); r0.setHeightInPoints(26);
            ws.addMergedRegion(new CellRangeAddress(0,0,0,SUMM_END));
            Cell c0 = r0.createCell(0);
            c0.setCellValue(String.format(
                "ORYFOLKS PAYROLL SYSTEM — MONTHLY ATTENDANCE RECORD — %s  (Cycle: %s — %s)",
                end.format(DateTimeFormatter.ofPattern("MMM yyyy", java.util.Locale.ENGLISH)).toUpperCase(),
                start.format(DateTimeFormatter.ofPattern("MMM dd, yyyy", java.util.Locale.ENGLISH)),
                end.format(DateTimeFormatter.ofPattern("MMM dd, yyyy", java.util.Locale.ENGLISH))));
            c0.setCellStyle(navyHdr);

            // Machine-readable cycle marker (validated on upload). Day-count checks
            // alone let equal-length cycles slip through — a May file (30 days) was
            // accepted for July (also 30 days), QA bug RUN-008. Placed past the
            // summary columns so it never collides with data.
            Cell marker = r0.createCell(SUMM_END + 2);
            marker.setCellValue("CYCLE:" + start + ":" + end);

            // Roster fingerprint: how many employees were active when this file was
            // generated, and when. The upload compares it to the live master so a
            // roster mismatch can say "this template is from 24 Jul, when 6 employees
            // were active; 7 are active now" instead of only naming who is missing.
            Cell rosterMarker = r0.createCell(SUMM_END + 3);
            rosterMarker.setCellValue("ROSTER:" + rows + ":" + LocalDate.now());

            // --- ROW 1: Legend ---
            Row r1 = ws.createRow(1); r1.setHeightInPoints(14);
            ws.addMergedRegion(new CellRangeAddress(1,1,0,SUMM_END));
            Cell c1 = r1.createCell(0);
            c1.setCellValue("P = Present   A = Absent (Paid Leave)   LOP = Loss Of Pay   HL = Half Day, other half LOP   HP = Half Day, other half Paid Leave   WO = Week Off   PH = Public Holiday  |  Sat & Sun auto-marked WO  |  Days before an employee's join date or after their last working day are ignored  |  Source: Manual Upload");
            c1.setCellStyle(navyLegend);

            // --- ROW 2: Section headers ---
            Row r2 = ws.createRow(2); r2.setHeightInPoints(20);
            ws.addMergedRegion(new CellRangeAddress(2,2,0,INFO_END));
            Cell si = r2.createCell(0); si.setCellValue("EMPLOYEE INFORMATION"); si.setCellStyle(secInfoHdr);

            ws.addMergedRegion(new CellRangeAddress(2,2,DAY_START,DAY_END));
            Cell sd = r2.createCell(DAY_START);
            sd.setCellValue(String.format("DAY WISE ATTENDANCE (%s — %s)",
                start.format(DateTimeFormatter.ofPattern("MMM dd, yyyy", java.util.Locale.ENGLISH)),
                end.format(DateTimeFormatter.ofPattern("MMM dd, yyyy", java.util.Locale.ENGLISH))));
            sd.setCellStyle(secDayHdr);

            ws.addMergedRegion(new CellRangeAddress(2,2,SUMM_START,SUMM_END));
            Cell ss = r2.createCell(SUMM_START);
            ss.setCellValue("MONTHLY SUMMARY  (auto-calculated)");
            ss.setCellStyle(secInfoHdr);

            // --- ROW 3: Column headers ---
            Row r3 = ws.createRow(3); r3.setHeightInPoints(30);
            String[] infoLabels = {"S.No","Emp Code","Name","Department","Month","Year"};
            for (int i=0;i<infoLabels.length;i++) {
                Cell c = r3.createCell(i); c.setCellValue(infoLabels[i]); c.setCellStyle(colHdrBlue);
            }
            for (int i=0;i<days.size();i++) {
                LocalDate d = days.get(i);
                boolean we = isWeekend(d);
                Cell c = r3.createCell(DAY_START+i); c.setCellValue(d.getDayOfMonth());
                c.setCellStyle(we ? colHdrWknd : colHdrNav2);
            }
            // Labels match the payroll-run review table's column names 1:1 (Present,
            // Paid Leave, Holidays, Week Offs, LOP) so what HR fills in here reads back
            // identically on the Check & Lock Attendance screen — no re-learning terms.
            // Order matches the SUMM_* constants above exactly.
            String[] summLabels = new String[SUMM_COUNT];
            summLabels[SUMM_MONTHDAYS] = "Month\nDays";
            summLabels[SUMM_WORKDAYS]  = "Working\nDays";
            summLabels[SUMM_PRESENT]   = "Present";
            summLabels[SUMM_PAIDLEAVE] = "Paid\nLeave";
            summLabels[SUMM_HOLIDAYS]  = "Holidays";
            summLabels[SUMM_WEEKOFFS]  = "Week\nOffs";
            summLabels[SUMM_LOP]       = "LOP";
            summLabels[SUMM_ATTPCT]    = "Att%";
            for (int i=0;i<summLabels.length;i++) {
                Cell c = r3.createCell(SUMM_START+i); c.setCellValue(summLabels[i]); c.setCellStyle(colHdrBlue);
            }

            // --- ROW 4: Day-of-week sub-row ---
            Row r4 = ws.createRow(4); r4.setHeightInPoints(13);
            String[] DOW = {"Mo","Tu","We","Th","Fr","Sa","Su"};
            for (int i=0;i<=INFO_END;i++) { Cell c=r4.createCell(i); c.setCellStyle(subGrey); }
            for (int i=0;i<days.size();i++) {
                LocalDate d = days.get(i); boolean we = isWeekend(d);
                Cell c = r4.createCell(DAY_START+i);
                c.setCellValue(DOW[d.getDayOfWeek().getValue()-1]);
                c.setCellStyle(we ? subWknd : subGrey);
            }
            for (int i=0;i<SUMM_COUNT;i++) { Cell c=r4.createCell(SUMM_START+i); c.setCellStyle(subGrey); }

            // --- DATA ROWS: exactly one per active employee (no blank filler) ---
            for (int ri=0;ri<rows;ri++) {
                int excelRow = ri + 5;   // 0-based row index 5 = row 6 in Excel
                boolean odd  = ri % 2 == 0;
                Row row = ws.createRow(excelRow); row.setHeightInPoints(18);

                // S.No (sequential integer 1, 2, 3... - written as a real numeric value so Protected View displays it)
                Cell sno = row.createCell(0);
                sno.setCellValue(ri + 1);
                sno.setCellStyle(odd ? dataMetaO : dataMetaE);

                // Emp Code / Name / Dept — PRE-FILLED for every active employee so a
                // missing person is a deliberate deletion, never an oversight.
                com.ofps.model.Employee emp = ri < actives.size() ? actives.get(ri) : null;
                Cell ec = row.createCell(1); ec.setCellValue(emp != null ? emp.getEmployeeId() : "");
                ec.setCellStyle(odd ? dataEmpOdd : dataEmpEvn);

                Cell nm = row.createCell(2); nm.setCellValue(emp != null && emp.getName() != null ? emp.getName() : "");
                nm.setCellStyle(odd ? dataOdd : dataEven);

                Cell dp = row.createCell(3); dp.setCellValue(emp != null && emp.getDepartment() != null ? emp.getDepartment() : "");
                dp.setCellStyle(odd ? dataOdd : dataEven);

                // Month
                Cell mo = row.createCell(4);
                mo.setCellValue(end.format(DateTimeFormatter.ofPattern("MMM", java.util.Locale.ENGLISH)));
                mo.setCellStyle(odd ? dataMetaO : dataMetaE);

                // Year
                Cell yr = row.createCell(5); yr.setCellValue(end.getYear());
                yr.setCellStyle(odd ? dataMetaO : dataMetaE);

                // Day cells
                for (int di=0;di<days.size();di++) {
                    LocalDate d = days.get(di); boolean we = isWeekend(d);
                    // A weekday that is a company holiday is pre-filled PH (HR-ATT-005), like weekends are pre-filled WO.
                    boolean ph = !we && payPeriodCalculator != null && payPeriodCalculator.isHoliday(d);
                    Cell dc = row.createCell(DAY_START+di);
                    dc.setCellValue(we ? "WO" : ph ? "PH" : "");
                    dc.setCellStyle((we || ph) ? (odd ? dataWkndO : dataWkndE) : (odd ? dataOdd : dataEven));
                }

                // Summary formulas (1-based Excel col letters)
                int xlRow = excelRow + 1;
                String ds = colLetter(DAY_START+1) + xlRow;
                String de = colLetter(DAY_END+1)   + xlRow;

                // Month Days — the cycle span this file actually covers (TOTAL_DAYS), not
                // the pay month's calendar length. A plain constant (same for every row),
                // not a formula. See the TOTAL_DAYS comment above.
                Cell mdays = row.createCell(SUMM_START+SUMM_MONTHDAYS);
                mdays.setCellValue(TOTAL_DAYS);
                mdays.setCellStyle(odd ? dataOdd : dataEven);

                // Working Days — Month Days minus this employee's own Week-Off and
                // Holiday cells in the day grid (self-contained COUNTIF, same style as
                // Present/Paid Leave/etc. below, not a reference to another summary cell).
                Cell wdays = row.createCell(SUMM_START+SUMM_WORKDAYS);
                wdays.setCellFormula(String.format(
                    "%d-COUNTIF(%s:%s,\"WO\")-COUNTIF(%s:%s,\"PH\")", TOTAL_DAYS,ds,de,ds,de));
                wdays.setCellStyle(odd ? dataOdd : dataEven);

                // Pres
                Cell pres = row.createCell(SUMM_START+SUMM_PRESENT);
                // Present = P + half of each half-day, whichever kind (HL: other half LOP,
                // HP: other half paid leave) — the present half is 0.5 either way.
                pres.setCellFormula(String.format(
                    "COUNTIF(%s:%s,\"P\")+COUNTIF(%s:%s,\"HL\")*0.5+COUNTIF(%s:%s,\"HP\")*0.5",
                    ds,de,ds,de,ds,de));
                XSSFCellStyle ps = odd ? sumPresO : sumPresE; ps.setDataFormat(fmt1d);
                pres.setCellStyle(ps);

                // Paid Leave — 'A' (a full paid day off) + half of each paid half-day 'HP'.
                // A LOP half-day (HL) splits 0.5 to Present and 0.5 to LOP in the backend
                // importer (syncFromXlUpload), never to Paid Leave; this formula used to also
                // add 0.5*HL here, overstating the preview.
                Cell lv = row.createCell(SUMM_START+SUMM_PAIDLEAVE);
                lv.setCellFormula(String.format(
                    "COUNTIF(%s:%s,\"A\")+COUNTIF(%s:%s,\"HP\")*0.5", ds,de,ds,de));
                XSSFCellStyle lvs = odd ? dataOdd : dataEven; lvs.setDataFormat(fmt1d);
                lv.setCellStyle(lvs);

                // Holidays
                Cell hl = row.createCell(SUMM_START+SUMM_HOLIDAYS);
                hl.setCellFormula(String.format("COUNTIF(%s:%s,\"PH\")", ds, de));
                hl.setCellStyle(odd ? dataOdd : dataEven);

                // WeekOff
                Cell wo = row.createCell(SUMM_START+SUMM_WEEKOFFS);
                wo.setCellFormula(String.format("COUNTIF(%s:%s,\"WO\")", ds, de));
                wo.setCellStyle(odd ? dataOdd : dataEven);

                // LOP — "A" (Absent) is allocated PAID LEAVE per the HRMS contract and is
                // NEVER deducted (see the Leave/Paid Leave column above, and the backend
                // importer in PayrollAttendanceSyncService.syncFromXlUpload, which only
                // counts explicit "LOP" codes + half of "HL"; a paid half-day "HP" adds NO LOP).
                // This formula used to also
                // COUNTIF "A" here, so the live preview overstated LOP right in front of
                // HR while they filled the sheet in — fixed to match what actually gets
                // imported.
                Cell lop = row.createCell(SUMM_START+SUMM_LOP);
                lop.setCellFormula(String.format(
                    "COUNTIF(%s:%s,\"LOP\")+COUNTIF(%s:%s,\"HL\")*0.5", ds,de,ds,de));
                XSSFCellStyle lops = odd ? sumLopO : sumLopE; lops.setDataFormat(fmt1d);
                lop.setCellStyle(lops);

                // Att% = Present / (TotalDays - WeekOff - Holidays). References go through
                // summCol(SUMM_START, offset) — see its javadoc for why: colLetter() takes
                // a 1-based column number while SUMM_START/offsets are 0-based, and doing
                // that +1 conversion by hand inline (as this formula used to) is exactly
                // what produced a real #VALUE! on every row of a live template before
                // (confirmed via XSSFFormulaEvaluator in AttendanceTemplateControllerTest).
                String woRef = summCol(SUMM_START, SUMM_WEEKOFFS) + xlRow;
                String hlRef = summCol(SUMM_START, SUMM_HOLIDAYS) + xlRow;
                String prRef = summCol(SUMM_START, SUMM_PRESENT)  + xlRow;
                Cell att = row.createCell(SUMM_START+SUMM_ATTPCT);
                att.setCellFormula(String.format(
                    "IF((%d-%s-%s)=0,\"\",%s/(%d-%s-%s))",
                    TOTAL_DAYS,woRef,hlRef,prRef,TOTAL_DAYS,woRef,hlRef));
                XSSFCellStyle atts = odd ? sumAttO : sumAttE; atts.setDataFormat(fmtPct);
                att.setCellStyle(atts);
            }

            // --- Column widths ---
            ws.setColumnWidth(0, 1400);   // S.No
            ws.setColumnWidth(1, 2800);   // Emp Code
            ws.setColumnWidth(2, 5000);   // Name
            ws.setColumnWidth(3, 3600);   // Dept
            ws.setColumnWidth(4, 1800);   // Month
            ws.setColumnWidth(5, 1600);   // Year
            for (int i=0;i<days.size();i++) ws.setColumnWidth(DAY_START+i, 1100);
            for (int i=0;i<SUMM_COUNT;i++) ws.setColumnWidth(SUMM_START+i, 2400);

            // --- Freeze panes ---
            ws.createFreezePane(DAY_START, 5);

            // --- Status Guide sheet ---
            XSSFSheet ws2 = wb.createSheet("Status Guide");
            String[][] guide = {
                {"Code","Meaning","Notes"},
                {"P","Present","Normal working day — counts as 1 present day"},
                {"A","Absent (Paid Leave)","A full day of allocated PAID LEAVE (sick / casual / vacation, as decided by HRMS) — counted in the Paid Leave column, NEVER deducted as LOP"},
                {"LOP","Loss Of Pay","Only this code (and half of HL) reduces pay — mark directly in the cell"},
                {"HL","Half Day - other half LOP","0.5 present + 0.5 LOP: pay is reduced by half a day"},
                {"HP","Half Day - other half Paid Leave","0.5 present + 0.5 paid leave: NO pay deduction"},
                {"WO","Week Off","Saturday / Sunday (pre-filled automatically by template)"},
                {"PH","Public Holiday","Pre-filled for the company holiday calendar. Not a working day: it is taken out of Working Days. Type PH on any other day that is a holiday"},
            };
            for (int ri=0;ri<guide.length;ri++) {
                Row gr = ws2.createRow(ri); gr.setHeightInPoints(22);
                boolean hdr = ri == 0;
                for (int ci=0;ci<3;ci++) {
                    Cell gc = gr.createCell(ci); gc.setCellValue(guide[ri][ci]);
                    gc.setCellStyle(hdr ? colHdrBlue : (ri%2==0 ? dataOdd : dataEven));
                }
            }
            ws2.setColumnWidth(0, 2500); ws2.setColumnWidth(1, 5000); ws2.setColumnWidth(2, 15000);

            wb.setForceFormulaRecalculation(true);
            wb.write(out);
            return out.toByteArray();
        }
    }

    // --- helpers ------------------------------------------------------------
    private boolean isWeekend(LocalDate d) {
        DayOfWeek dw = d.getDayOfWeek();
        return dw == DayOfWeek.SATURDAY || dw == DayOfWeek.SUNDAY;
    }

    private String colLetter(int col1based) {
        int c = col1based - 1;
        if (c < 26) return String.valueOf((char)('A'+c));
        return String.valueOf((char)('A'+(c/26)-1)) + (char)('A'+(c%26));
    }

    /** Column letter for a summary column, given its 0-based offset from SUMM_START
     *  (e.g. SUMM_PRESENT). colLetter() takes a 1-based column number while SUMM_START
     *  and offsets are 0-based, hence the +1 — doing that conversion in exactly one
     *  place is the point (see the SUMM_* comment in buildTemplate). */
    private String summCol(int summStart, int offset) {
        return colLetter(summStart + offset + 1);
    }

    private XSSFCellStyle hdrStyle(XSSFWorkbook wb, String bg, String fg, boolean bold, int size) {
        XSSFCellStyle s = wb.createCellStyle();
        s.setFillForegroundColor(new XSSFColor(hexToBytes(bg), null));
        s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        XSSFFont f = wb.createFont(); f.setBold(bold); f.setColor(new XSSFColor(hexToBytes(fg),null));
        f.setFontName("Arial"); f.setFontHeightInPoints((short)size);
        s.setFont(f);
        s.setAlignment(HorizontalAlignment.CENTER); s.setVerticalAlignment(VerticalAlignment.CENTER);
        s.setWrapText(true);
        setBorder(s); return s;
    }

    private XSSFCellStyle subStyle(XSSFWorkbook wb, String bg, String fg, boolean bold, int size) {
        XSSFCellStyle s = wb.createCellStyle();
        s.setFillForegroundColor(new XSSFColor(hexToBytes(bg), null));
        s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        XSSFFont f = wb.createFont(); f.setBold(bold); f.setColor(new XSSFColor(hexToBytes(fg),null));
        f.setFontName("Arial"); f.setFontHeightInPoints((short)size);
        s.setFont(f);
        s.setAlignment(HorizontalAlignment.CENTER); s.setVerticalAlignment(VerticalAlignment.CENTER);
        setBorder(s); return s;
    }

    private XSSFCellStyle dataStyle(XSSFWorkbook wb, String bg, String fg, boolean bold, int size) {
        XSSFCellStyle s = wb.createCellStyle();
        s.setFillForegroundColor(new XSSFColor(hexToBytes(bg), null));
        s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        XSSFFont f = wb.createFont(); f.setBold(bold); f.setColor(new XSSFColor(hexToBytes(fg),null));
        f.setFontName("Arial"); f.setFontHeightInPoints((short)size);
        s.setFont(f);
        s.setAlignment(HorizontalAlignment.CENTER); s.setVerticalAlignment(VerticalAlignment.CENTER);
        setBorder(s); return s;
    }

    private XSSFFont italicFont(XSSFWorkbook wb, String color, int size) {
        XSSFFont f = wb.createFont(); f.setItalic(true);
        f.setColor(new XSSFColor(hexToBytes(color),null));
        f.setFontName("Arial"); f.setFontHeightInPoints((short)size); return f;
    }

    private XSSFFont italicBoldFont(XSSFWorkbook wb, String color, int size) {
        XSSFFont f = wb.createFont(); f.setItalic(true); f.setBold(true);
        f.setColor(new XSSFColor(hexToBytes(color),null));
        f.setFontName("Arial"); f.setFontHeightInPoints((short)size); return f;
    }

    private void setBorder(XSSFCellStyle s) {
        s.setBorderTop(BorderStyle.THIN);    s.setBorderBottom(BorderStyle.THIN);
        s.setBorderLeft(BorderStyle.THIN);   s.setBorderRight(BorderStyle.THIN);
        XSSFColor bc = new XSSFColor(hexToBytes("B0BEC5"), null);
        s.setTopBorderColor(bc); s.setBottomBorderColor(bc);
        s.setLeftBorderColor(bc); s.setRightBorderColor(bc);
    }

    private byte[] hexToBytes(String hex) {
        return new byte[]{
            (byte)Integer.parseInt(hex.substring(0,2),16),
            (byte)Integer.parseInt(hex.substring(2,4),16),
            (byte)Integer.parseInt(hex.substring(4,6),16)
        };
    }
}
