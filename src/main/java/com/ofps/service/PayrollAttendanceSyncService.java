package com.ofps.service;

import com.ofps.common.AttendanceDayCode;
import com.ofps.common.PaidLeaveRule;
import com.ofps.common.AttendanceDays;
import com.ofps.common.EmployeeStatuses;
import com.ofps.common.HrmsDayStatus;
import com.ofps.dto.payroll.AttendanceSyncResultDTO;
import com.ofps.dto.payroll.ExcelImportResultDTO;
import com.ofps.model.AttendanceRecord;
import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceDay;
import com.ofps.model.PayrollAuditLog;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceDayRepository;
import com.ofps.repository.PayrollAuditLogRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class PayrollAttendanceSyncService {

    @Autowired private PayrollRunService payrollRunService;
    @Autowired private PayrollAttendanceRecordRepository payrollAttendanceRepo;
    /** The day-by-day input behind the monthly totals (V89), kept so an employee can be shown which days were LOP. */
    @Autowired private PayrollAttendanceDayRepository payrollAttendanceDayRepo;
    @Autowired private AttendanceRecordRepository legacyAttendanceRepo;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private PayrollAuditLogRepository auditLogRepository;
    @Autowired private AttendanceSyncService attendanceSyncService;
    @Autowired private InternCompletionService internCompletion;
    /** Holiday-aware working-day rule shared with the HR attendance card and the Excel template (BUG HR-ATT-001). */
    @Autowired(required = false) private PayPeriodCalculator payPeriodCalculator;
    @Autowired(required = false) private com.ofps.repository.AttendancePeriodRepository attendancePeriodRepo;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    /**
     * Hibernate's {@code default_schema} (blank = the connection's own schema, i.e. 'public' in production).
     *
     * <p>Every JPA entity is read and written under this schema, but the raw-JDBC batch insert below bypasses
     * Hibernate and used to name the table unqualified, so it landed in whatever schema the connection's
     * search_path resolves - not the schema the pay run lives in. On any environment with a non-default
     * schema that rejected the upload with
     * {@code payroll_attendance_days_run_id_fkey ... Key (run_id) is not present in table "payroll_runs"}
     * (the run exists in the app's schema, but the FK checked the other schema's table).
     */
    @Value("${spring.jpa.properties.hibernate.default_schema:}")
    private String defaultSchema;

    /**
     * A schema name is spliced into the SQL text (a table name cannot be a bind variable), so it has to be a plain
     * identifier. It comes from configuration, not from a user, but a stray quote or space there would otherwise turn
     * into a confusing SQL error - or worse - at the first attendance upload.
     */
    private static final java.util.regex.Pattern SCHEMA_IDENTIFIER =
            java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_$]*");

    /** The INSERT for one day row, with the table qualified by the schema Hibernate is configured to use. */
    static String dayInsertSql(String schema) {
        String table = "payroll_attendance_days";
        if (schema != null && !schema.isBlank()) {
            String name = schema.trim();
            if (!SCHEMA_IDENTIFIER.matcher(name).matches()) {
                throw new IllegalStateException(
                        "spring.jpa.properties.hibernate.default_schema is not a plain schema name: '" + name + "'");
            }
            table = name + "." + table;
        }
        return "INSERT INTO " + table + " (run_id, employee_id, day, code) VALUES (?, ?, ?, ?)";
    }

    /**
     * Writes the day rows with one JDBC batch. A failure is not retried through JPA: on PostgreSQL a failed statement
     * aborts the surrounding transaction, so a retry could only fail again with "current transaction is aborted" and
     * bury the real cause (a missing run, a duplicate day, a bad schema) that the caller needs to see.
     */
    void batchInsertDays(List<PayrollAttendanceDay> days) {
        if (days == null || days.isEmpty()) return;
        if (jdbcTemplate == null) {
            payrollAttendanceDayRepo.saveAll(days);
            return;
        }
        jdbcTemplate.batchUpdate(dayInsertSql(defaultSchema), new org.springframework.jdbc.core.BatchPreparedStatementSetter() {
            @Override
            public void setValues(java.sql.PreparedStatement ps, int i) throws java.sql.SQLException {
                PayrollAttendanceDay d = days.get(i);
                ps.setObject(1, d.getRunId());
                ps.setString(2, d.getEmployeeId());
                ps.setDate(3, java.sql.Date.valueOf(d.getDay()));
                ps.setString(4, d.getCode());
            }

            @Override
            public int getBatchSize() {
                return days.size();
            }
        });
    }

    @Transactional
    public AttendanceSyncResultDTO syncFromHrms(UUID runId, String actorName) {
        PayrollRun run = payrollRunService.getActiveRunForUpdate(runId);
        guardSyncStatus(run);
        completeInternships(run);

        // Same cycle-timing guard as the Excel paths (see importAttendanceFromExcel) —
        // the HRMS/stub sync had it least of the three, and the stub provider will
        // happily fabricate "present" days for a period that hasn't started at all.
        LocalDate today0 = LocalDate.now();
        if (run.getCycleStart() != null && today0.isBefore(run.getCycleStart())) {
            throw new IllegalStateException(String.format(
                    "This pay cycle (%s → %s) has not started yet — there is nothing to sync "
                    + "for a period that hasn't begun.",
                    run.getCycleStart(), run.getCycleEnd()));
        }

        // Symmetric guard at the OTHER end (2026-09-10): the stub provider fabricates
        // "Present" for every day in [from, to] regardless of whether that day has
        // actually happened yet (see StubAttendanceProvider.fetchAttendance's plain
        // date loop) — a real HRMS would have the same blind spot, since it can't
        // report attendance for days that haven't occurred. The "Early Attendance
        // Sync" panel (StageInitiateSync.jsx) exists precisely for a still-open cycle
        // and deliberately opens the Excel Fallback tab for that reason — this closes
        // the gap of someone switching to the HRMS tab from there and pulling ten
        // days of invented future "Present" records. Excel/upload stay open throughout
        // the cycle since a human is entering only the real, known-so-far days.
        if (run.getCycleEnd() != null && today0.isBefore(run.getCycleEnd())) {
            throw new IllegalStateException(String.format(
                    "This pay cycle (%s → %s) hasn't ended yet — HRMS/stub sync can't know "
                    + "attendance for days that haven't happened. Use the Excel Fallback to enter "
                    + "known-so-far attendance, or wait until %s.",
                    run.getCycleStart(), run.getCycleEnd(), run.getCycleEnd()));
        }

        LocalDate from = run.getCycleStart();
        LocalDate to   = run.getCycleEnd();

        // 1. Fetch attendance records from the configured provider (stub or api)
        Map<String, Object> syncResponse = attendanceSyncService.syncFromHrms(from, to);
        if (Boolean.FALSE.equals(syncResponse.get("success"))) {
            throw new IllegalStateException((String) syncResponse.get("message"));
        }
        // "HRMS" is only true when hrms.provider=api actually served this fetch. The
        // default/fallback path is the deterministic StubAttendanceProvider (no real
        // HRMS connection) — mislabeling those records "HRMS" hid that fact from HR/Admin.
        String providerName = String.valueOf(syncResponse.get("provider"));
        String syncSourceLabel = "STUB".equals(providerName) ? "STUB" : "HRMS";

        // 2. Double-check that records were actually written/synced
        List<AttendanceRecord> rawRecords = legacyAttendanceRepo.findByDateRange(from, to);
        if (rawRecords.isEmpty()) {
            throw new IllegalStateException("No attendance records found for this period. Please configure HRMS or upload an Excel file.");
        }

        int workingDaysInCycle = computeWorkingDays(from, to);

        List<Employee> employees = com.ofps.common.ActiveRoster.list(employeeRepository, from, to);
        List<String> failedRows  = new ArrayList<>();
        int successCount = 0, anomalyCount = 0;
        List<String> leaveWarnings = new ArrayList<>();

        // Full re-sync: delete existing records for this run (and the day-by-day rows behind them)
        payrollAttendanceRepo.deleteByRunId(runId);
        payrollAttendanceDayRepo.deleteByRunId(runId);

        List<PayrollAttendanceRecord> recordsToSave = new ArrayList<>();
        List<PayrollAttendanceDay> allDayRows = new ArrayList<>();

        for (Employee emp : employees) {
            try {
                List<AttendanceRecord> rawRecs = from != null && to != null
                        ? legacyAttendanceRepo.findByEmployeeIdAndAttendanceDateBetween(
                                emp.getEmployeeId(), from, to)
                        : List.of();

                // Collapse to ONE record per calendar date. The attendance_records table
                // has no unique (employee_id, attendance_date) constraint, so a rare
                // double/concurrent sync can leave two rows for the same day — which would
                // otherwise inflate present/week-off tallies past the days in the month
                // (observed: presentDays=42 in a 31-day cycle). Last write wins per date;
                // any record without a date is kept as-is (never silently dropped).
                java.util.Map<LocalDate, AttendanceRecord> byDate = new java.util.LinkedHashMap<>();
                List<AttendanceRecord> records = new ArrayList<>();
                for (AttendanceRecord r : rawRecs) {
                    if (r.getAttendanceDate() == null) records.add(r);
                    // A day before the join date or after the last working day is not part of this employee's pay
                    // (the pay run already pays only the days employed), so it must not count as worked or as lost.
                    else if (com.ofps.common.EmploymentWindow.employedOn(emp, r.getAttendanceDate()))
                        byDate.put(r.getAttendanceDate(), r);
                }
                records.addAll(byDate.values());

                int presentDays = 0, absentDays = 0, halfDays = 0, paidHalfDays = 0, wfhDays = 0, leaveDays = 0, explicitLopDays = 0;
                int weekOffDays = 0, publicHolidayDays = 0;
                // The day-by-day rows kept for this employee (V89): only real dated statuses, never an allocation.
                List<PayrollAttendanceDay> dayRows = new ArrayList<>();
                List<LocalDate> leaveAsLop = new ArrayList<>(), halfLeaveAsLop = new ArrayList<>();
                for (AttendanceRecord r : records) {
                    HrmsDayStatus.Kind kind = HrmsDayStatus.classify(r.getStatus());
                    // Interns and people in probation have no paid leave: what HRMS calls leave is loss of pay.
                    LocalDate on = r.getAttendanceDate();
                    if (on != null && isCalendarWorkingDay(on) && PaidLeaveRule.allowed(emp, on, kind.code()) != kind.code()) {
                        boolean half = kind.code() == AttendanceDayCode.HP;
                        (half ? halfLeaveAsLop : leaveAsLop).add(on);
                        kind = half ? HrmsDayStatus.Kind.HALF : HrmsDayStatus.Kind.LOP;
                    }
                    if (r.getAttendanceDate() != null) {
                        dayRows.add(new PayrollAttendanceDay(runId, emp.getEmployeeId(), r.getAttendanceDate(), kind.code().name()));
                    }
                    switch (kind) {
                        case PUBLIC_HOLIDAY -> publicHolidayDays++;      // public holiday - no pay impact
                        case WEEK_OFF       -> weekOffDays++;            // weekly off (Sat/Sun) - no pay impact
                        case WFH            -> wfhDays++;
                        case PAID_HALF      -> paidHalfDays++;           // other half is paid leave, no deduction
                        case HALF           -> halfDays++;               // other half LOP
                        case LOP            -> explicitLopDays++;        // real loss of pay
                        case LEAVE          -> leaveDays++;              // paid leave
                        case ABSENT         -> absentDays++;             // 'A' = paid leave per contract
                        case PRESENT        -> presentDays++;
                    }
                }
                // The days this employee is on the payroll within the cycle (all of it unless they joined or left
                // part-way through).
                LocalDate empFrom = from != null ? com.ofps.common.EmploymentWindow.firstDay(emp, from) : null;
                LocalDate empTo   = to   != null ? com.ofps.common.EmploymentWindow.lastDay(emp, to)    : null;
                int empWorkingDays = (empFrom != null && empTo != null) ? computeWorkingDays(empFrom, empTo) : workingDaysInCycle;

                // When the source carried no explicit WO codes, derive Sat/Sun from the calendar.
                if (weekOffDays == 0) weekOffDays = countWeekendDays(empFrom, empTo);

                // A half-day ("HL") splits into exactly 0.5 present + 0.5 LOP. Found
                // 2026-09-11: this used to do halfDays/2 (integer division) added ONLY to
                // lopDays, with nothing at all credited to present — a lone half-day (or
                // any odd count) vanished from the tally entirely instead of contributing
                // its 0.5/0.5 split. Never round or drop this; keep it fractional.
                double totalPresent = presentDays + wfhDays + 0.5 * halfDays + 0.5 * paidHalfDays;
                // LOP = explicit loss-of-pay codes + half-days ONLY. Absent ('A') is allocated
                // PAID LEAVE per the HRMS contract and must NOT reduce pay.
                double lopDays   = explicitLopDays + 0.5 * halfDays;

                // Anomaly: present_days + lop_days must not exceed working_days_in_cycle
                boolean anomaly = false;
                String anomalyReason = null;
                if ((totalPresent + lopDays) > empWorkingDays) {
                    anomaly = true;
                    anomalyReason = String.format(
                            "presentDays(%s) + lopDays(%s) = %s exceeds workingDaysInCycle(%d)",
                            totalPresent, lopDays, totalPresent + lopDays, empWorkingDays);
                }
                // Loss of pay on a weekend or a holiday is never meant: flag it for HR to look at before lock.
                String lopOnOffDays = AttendanceDays.lopOnNonWorkingNote(
                        AttendanceDays.lopOnNonWorkingDays(dayRows, this::isCalendarWorkingDay));
                if (lopOnOffDays != null) {
                    anomaly = true;
                    anomalyReason = anomalyReason == null ? lopOnOffDays : anomalyReason + "; " + lopOnOffDays;
                }
                if (anomaly) anomalyCount++;

                PayrollAttendanceRecord rec = new PayrollAttendanceRecord();
                rec.setRunId(runId);
                rec.setEmployeeId(emp.getEmployeeId());
                rec.setEmployeeName(emp.getName());
                rec.setDepartment(emp.getDepartment());
                rec.setTotalWorkingDays(empWorkingDays);
                // "Month Days" = the 21st-20th cycle SPAN (informational display field only
                // — never read by the real compute path, see PayrollComputationService/
                // LopCalculator, which independently derive the real LOP-amount divisor from
                // run.getMonth()/getYear() via YearMonth.lengthOfMonth() regardless of this
                // field). This briefly matched the pay month's calendar length instead
                // (2026-08-11 fix) to avoid disagreeing with that divisor, but display-only
                // "Month Days" was never actually read by it, so that wasn't a real
                // discrepancy — just cosmetic. Reverted 2026-09-11 (user decision) so the
                // app's "Month Days" matches the cycle span every other attendance-sync path
                // uses and what the uploaded Excel template itself shows.
                rec.setTotalMonthDays((int) cycleDayCount(from, to));
                rec.setWeekOffDays(weekOffDays);
                rec.setPublicHolidayDays(publicHolidayDays);
                rec.setPresentDays(totalPresent);
                // Paid leave = full 'A' days + the paid half of each paid half-day (never deducted).
                rec.setAbsentDays(absentDays + 0.5 * paidHalfDays);
                rec.setHalfDays(halfDays);
                rec.setPaidHalfDays(paidHalfDays);
                rec.setWfhDays(wfhDays);
                rec.setLeaveDays(leaveDays);
                rec.setLopDays(lopDays);
                rec.setSyncSource(syncSourceLabel);
                rec.setAnomaly(anomaly);
                rec.setAnomalyReason(anomalyReason);
                String leaveNote = PaidLeaveRule.note(emp, leaveAsLop, halfLeaveAsLop);
                rec.setNotes(leaveNote);
                if (leaveNote != null) leaveWarnings.add(emp.getName() + " (" + emp.getEmployeeId() + "): " + leaveNote);
                recordsToSave.add(rec);
                allDayRows.addAll(dayRows);
                successCount++;

            } catch (Exception e) {
                failedRows.add(emp.getEmployeeId() + ": " + e.getMessage());
            }
        }

        for (PayrollAttendanceRecord rec : recordsToSave) {
            payrollAttendanceRepo.save(rec);
        }
        batchInsertDays(allDayRows);

        // Run stays in DRAFT — HR reviews attendance inside DRAFT, then explicitly
        // locks it (DRAFT → ATTENDANCE_LOCKED) via the review/lock endpoint.
        PayrollRun updated = payrollRunService.getActiveRun(runId);
        writeAuditLog(runId, actorName, "HRMS_SYNC",
                "Synced " + successCount + "/" + employees.size()
                + " employees. Anomalies: " + anomalyCount + ". Errors: " + failedRows.size());

        AttendanceSyncResultDTO result = new AttendanceSyncResultDTO();
        result.setRunId(runId);
        result.setTotalEmployees(employees.size());
        result.setSuccessCount(successCount);
        result.setAnomalyCount(anomalyCount);
        result.setFailedRows(failedRows);
        result.setStatus(updated.getStatus());
        result.setLeaveWarnings(leaveWarnings);
        return result;
    }

    @Transactional
    public AttendanceSyncResultDTO syncFromXlUpload(UUID runId, MultipartFile file, String actorName) {
        PayrollRun run = payrollRunService.getActiveRunForUpdate(runId);
        guardSyncStatus(run);
        completeInternships(run);

        int workingDaysInCycle = computeWorkingDays(run.getCycleStart(), run.getCycleEnd());

        // Cycle timing: reject a cycle that hasn't started (attendance can't exist yet for
        // days that haven't happened), but allow an in-progress cycle through with a warning —
        // HR sometimes needs a provisional run before the 20th cutoff, and blocking that
        // outright was more disruptive than useful.
        LocalDate today = LocalDate.now();
        if (run.getCycleStart() != null && today.isBefore(run.getCycleStart())) {
            throw new IllegalStateException(String.format(
                    "This pay cycle (%s → %s) has not started yet — there is no attendance to "
                    + "upload for a period that hasn't begun.",
                    run.getCycleStart(), run.getCycleEnd()));
        }
        String cycleWarning = (run.getCycleEnd() != null && today.isBefore(run.getCycleEnd()))
                ? String.format("This cycle runs through %s — attendance for the remaining days is "
                        + "provisional and will need re-sync once the cycle ends.", run.getCycleEnd())
                : null;

        List<String> failedRows = new ArrayList<>();
        List<String> leaveWarnings = new ArrayList<>();
        int successCount = 0, anomalyCount = 0, totalRows = 0;

        // This parser reads the DAY-WISE template produced by AttendanceTemplateController
        // (the file the "Download Template" button streams): a rich multi-row header followed
        // by one row per employee whose day columns carry P / A / HL / LOP / WO / PH codes.
        // The template and this parser are a single contract — download → fill → upload with
        // no manual reshaping. We recompute the canonical day counts server-side rather than
        // trusting the spreadsheet's auto-summary formulas.
        DataFormatter fmt = new DataFormatter();

        try (InputStream is = file.getInputStream();
             Workbook workbook = new XSSFWorkbook(is)) {

            Sheet sheet = workbook.getSheetAt(0);

            // 1. Locate the column-header row (the one carrying "Emp Code") and the day columns.
            //    Scanning makes us robust to the title/legend/section rows above it.
            int headerRowIdx = -1, empCodeCol = -1;
            for (int r = 0; r <= Math.min(8, sheet.getLastRowNum()) && headerRowIdx < 0; r++) {
                Row row = sheet.getRow(r);
                if (row == null) continue;
                for (Cell c : row) {
                    if (norm(fmt.formatCellValue(c)).equals(norm("Emp Code"))) {
                        headerRowIdx = r;
                        empCodeCol = c.getColumnIndex();
                        break;
                    }
                }
            }
            if (headerRowIdx < 0) {
                throw new IllegalStateException(
                        "Unrecognised file — could not find the 'Emp Code' header. Please upload the "
                        + "file produced by 'Download Template' without deleting its header rows.");
            }

            // Day columns = header cells whose label is a bare day-of-month number (1..31).
            List<Integer> dayCols = new ArrayList<>();
            for (Cell c : sheet.getRow(headerRowIdx)) {
                if (fmt.formatCellValue(c).trim().matches("\\d{1,2}")) dayCols.add(c.getColumnIndex());
            }
            if (dayCols.isEmpty()) {
                throw new IllegalStateException(
                        "Unrecognised file — no day columns were found in the header row.");
            }

            // Cycle-match guard — the template embeds "CYCLE:start:end"; the marker is
            // REQUIRED, not merely preferred. A day-count-only fallback for markerless
            // files was tried here previously and is exactly how QA bug RUN-008
            // reproduced: two cycles of equal length (e.g. a 30-day April file and a
            // 30-day July cycle) are indistinguishable by day count alone, so a stale
            // markerless file silently passed. Fail closed instead: no marker → reject.
            String fileCycle = null;
            for (int r = 0; r <= Math.min(3, sheet.getLastRowNum()) && fileCycle == null; r++) {
                Row row = sheet.getRow(r);
                if (row == null) continue;
                for (Cell c : row) {
                    String v = fmt.formatCellValue(c).trim();
                    if (v.matches("CYCLE:\\d{4}-\\d{2}-\\d{2}:\\d{4}-\\d{2}-\\d{2}")) { fileCycle = v; break; }
                }
            }
            if (fileCycle == null) {
                throw new IllegalStateException(
                        "Uploaded file has no recognised cycle marker — it may be hand-edited or "
                        + "downloaded from an older template version, so its pay cycle can't be "
                        + "verified. Download a fresh template for this run ('Download Template') "
                        + "and re-upload without altering its header rows.");
            }
            String[] parts = fileCycle.split(":");
            LocalDate fileStart = LocalDate.parse(parts[1]);
            LocalDate fileEnd   = LocalDate.parse(parts[2]);
            if (!fileStart.equals(run.getCycleStart()) || !fileEnd.equals(run.getCycleEnd())) {
                throw new IllegalStateException(String.format(
                        "Uploaded file cycle (%s → %s) does not match the current run cycle (%s → %s). "
                        + "This sheet was downloaded for a different pay month — download a fresh "
                        + "template for this run and re-upload.",
                        fileStart, fileEnd, run.getCycleStart(), run.getCycleEnd()));
            }

            // Day-column count must equal the cycle's calendar-day span. The marker check
            // above proves the file was downloaded for the right cycle; it does NOT prove no
            // day columns were deleted afterwards while hand-editing. A shortened grid would
            // otherwise import with totalMonthDays silently wrong, skewing every LOP/pay-day
            // ratio computed against it downstream.
            long expectedDays = cycleDayCount(run.getCycleStart(), run.getCycleEnd());
            if (dayCols.size() != expectedDays) {
                throw new IllegalStateException(String.format(
                        "This file has %d day column(s) but the %s → %s cycle spans %d day(s). "
                        + "A day column was likely added or deleted while editing — download a "
                        + "fresh template and fill it in without changing its columns.",
                        dayCols.size(), run.getCycleStart(), run.getCycleEnd(), expectedDays));
            }

            // 2. Index active employees by code — the SAME roster the template was built from
            // (ActiveRoster), so "who must be in this file" never disagrees between the two.
            Map<String, Employee> byCode = com.ofps.common.ActiveRoster.byCode(
                    employeeRepository, run.getCycleStart(), run.getCycleEnd());

            // Full re-sync: replace ALL previous records for this run, whatever their source.
            // Upsert-only left rows from an earlier HRMS/stub sync in place (QA bug RUN-007 —
            // the table showed uploaded employees PLUS a stale HRMS row for a since-removed
            // employee), and a stale row could both feed computation and satisfy the
            // completeness guard below for an employee actually missing from the sheet.
            // @Transactional rolls this back if any later guard rejects the file.
            payrollAttendanceRepo.deleteByRunId(runId);
            payrollAttendanceDayRepo.deleteByRunId(runId);

            // 3. Data rows: everything below the header. The day-of-week sub-row and any spacer/
            //    unfilled rows have a blank Emp Code cell, so we simply skip blanks.
            Set<String> seenCodes = new HashSet<>();
            List<String> unknownCodes = new ArrayList<>();
            List<PayrollAttendanceRecord> recordsToSave = new ArrayList<>();
            List<PayrollAttendanceDay> allDayRows = new ArrayList<>();

            for (int i = headerRowIdx + 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null) continue;
                String code = fmt.formatCellValue(row.getCell(empCodeCol)).trim();
                if (code.isEmpty()) continue;
                totalRows++;

                // A repeated Emp Code (copy-paste error while filling the sheet) used to be
                // silently resolved by upsert-by-(run,employee), so the LAST matching row won
                // with no error shown — QA bug RUN-005 ("attendance section shows employee
                // details that don't match the uploaded file"). Keep the first occurrence and
                // report every later one instead of overwriting silently.
                if (!seenCodes.add(code)) {
                    failedRows.add("Row " + (i + 1) + " [" + code + "]: Duplicate row for employee "
                            + code + " — only the first occurrence in the file was kept");
                    continue;
                }

                Employee emp = byCode.get(code);
                if (emp == null) {
                    // Hard reject rather than skip-and-continue: a code that isn't in the live
                    // active roster means the sheet was filled in against a stale roster (someone
                    // exited, or the wrong template) — symmetric with the completeness guard
                    // below, which already hard-rejects for someone MISSING from the sheet.
                    unknownCodes.add(code + " (row " + (i + 1) + ")");
                    continue;
                }

                // Tally the day codes for this employee.
                int p = 0, a = 0, hl = 0, hp = 0, lop = 0, wo = 0, ph = 0, prefilledPh = 0, unknown = 0;
                String firstBad = null;
                // Working days of THIS row (HR-ATT-005): a cycle day counts only if it is a weekday, not on the
                // company holiday calendar, and not marked WO/PH in the sheet. A public holiday typed as PH was
                // still counted as a working day because only the calendar was consulted.
                int rowWorkingDays = 0;
                int dayIdx = 0;
                // The day-by-day rows kept for this employee (V89): each cell that holds a code, with its date.
                List<PayrollAttendanceDay> dayRows = new ArrayList<>();
                List<LocalDate> leaveAsLop = new ArrayList<>(), halfLeaveAsLop = new ArrayList<>();
                for (int dc : dayCols) {
                    String s = fmt.formatCellValue(row.getCell(dc)).trim().toUpperCase();
                    java.time.LocalDate dayDate = run.getCycleStart() != null ? run.getCycleStart().plusDays(dayIdx) : null;
                    dayIdx++;
                    // Before the join date or after the last working day the employee is not on the payroll: whatever
                    // is typed in those cells is ignored, so such a day is neither worked nor lost. (The pay run pays
                    // only the days employed, so a LOP typed there would otherwise be deducted a second time.)
                    if (dayDate != null && !com.ofps.common.EmploymentWindow.employedOn(emp, dayDate)) continue;
                    boolean markedOff = s.equals("WO") || s.equals("WH") || s.equals("PH") || s.equals("H");
                    boolean calendarWorkingDay = dayDate == null
                            ? true
                            : (payPeriodCalculator != null ? payPeriodCalculator.isWorkingDay(dayDate)
                                                           : dayDate.getDayOfWeek().getValue() < 6);
                    if (calendarWorkingDay && !markedOff) rowWorkingDays++;
                    if (s.isEmpty()) continue;
                    AttendanceDayCode dayCode = AttendanceDayCode.fromSheetCell(s);
                    // Interns and people in probation have no paid leave: a leave typed for them is loss of pay.
                    if (dayCode != null && dayDate != null && calendarWorkingDay
                            && PaidLeaveRule.allowed(emp, dayDate, dayCode) != dayCode) {
                        boolean half = dayCode == AttendanceDayCode.HP;
                        (half ? halfLeaveAsLop : leaveAsLop).add(dayDate);
                        dayCode = half ? AttendanceDayCode.HL : AttendanceDayCode.LOP;
                        s = dayCode.name();
                    }
                    if (dayCode != null && dayDate != null) {
                        dayRows.add(new PayrollAttendanceDay(runId, emp.getEmployeeId(), dayDate, dayCode.name()));
                    }
                    switch (s) {
                        case "P"        -> p++;
                        case "A"        -> a++;
                        case "HL"       -> hl++;  // half-day, other half LOP
                        case "HP"       -> hp++;  // half-day, other half paid leave (no deduction)
                        case "LOP"      -> lop++;
                        case "WO", "WH" -> wo++;  // week-off — no pay impact
                        case "PH", "H"  -> {      // public holiday — no pay impact
                            ph++;
                            // The template pre-fills PH on company-calendar holidays, so such a PH is not something HR typed.
                            if (dayDate != null && payPeriodCalculator != null && payPeriodCalculator.isHoliday(dayDate)) prefilledPh++;
                        }
                        default         -> { unknown++; if (firstBad == null) firstBad = s; }
                    }
                }
                if (unknown > 0) {
                    failedRows.add("Row " + (i + 1) + " [" + code + "]: " + unknown
                            + " unrecognised status code(s) (e.g. '" + firstBad
                            + "') — allowed: P, A, HL, HP, LOP, WO, PH");
                    continue;
                }
                // A row with an Emp Code but no ACTUAL attendance entered used to import
                // silently as presentDays=0/lopDays=0 — indistinguishable from a genuinely
                // clean record (0+0 never exceeds workingDaysInCycle, so it never tripped the
                // anomaly check) and still paid in full, since only LOP reduces pay days.
                // Checking `filled == 0` alone doesn't catch this: the downloaded template
                // pre-fills every Saturday/Sunday cell with "WO" before the user touches
                // anything, so an untouched, saved-as-is file always has filled > 0 from those
                // auto-marked cells even though HR entered nothing. WO is the only code the
                // template writes on its own — require at least one of the codes a human
                // actually has to type (P/A/HL/HP/LOP/PH) before accepting the row.
                // BuG-005: the template also pre-fills PH on company holidays, which used to count as an entry here,
                // so an untouched row imported as a zero-attendance record and showed up on HR's review page
                // as an extra employee. Only a PH typed on a non-holiday counts.
                if (p + a + hl + hp + lop + (ph - prefilledPh) == 0) {
                    failedRows.add("Row " + (i + 1) + " [" + code + "]: no attendance entered for any "
                            + "working day (only the auto-filled Week-Off / Holiday cells are present) — mark "
                            + "P/A/HL/HP/LOP/PH for each working day and re-upload.");
                    continue;
                }

                // Canonical day counts. LOP = explicit 'LOP' codes + 0.5*half-days ONLY.
                // 'A' (Absent) = allocated PAID LEAVE per the HRMS contract — tracked in
                // leaveDays/absentDays but NEVER deducted. presentDays/lopDays are fractional
                // (Double, not Integer) so a lone half-day splits exactly 0.5/0.5 instead of
                // rounding — found 2026-09-11: rounding EACH side up independently (HALF_UP)
                // double-credited a single half-day as a full present day AND a full LOP day,
                // overcharging the employee's pay by an extra half-day's LOP. Never round this.
                // Two kinds of half-day, both worth 0.5 present: HL's other half is LOP (deducted),
                // HP's other half is paid leave (not deducted).
                double presentDays = p + 0.5 * hl + 0.5 * hp;
                double lopDays     = lop + 0.5 * hl;

                // Instantiate new record; deleteByRunId already cleared all old records for this run.
                PayrollAttendanceRecord rec = new PayrollAttendanceRecord();
                rec.setRunId(runId);
                rec.setEmployeeId(emp.getEmployeeId());
                rec.setEmployeeName(emp.getName());
                rec.setDepartment(emp.getDepartment());
                // Per-row working days from the sheet and the holiday calendar; the cycle-level count is the fallback.
                int rowWorking = run.getCycleStart() != null ? rowWorkingDays : workingDaysInCycle;
                rec.setTotalWorkingDays(rowWorking);
                // "Month Days" = dayCols.size(), the actual cycle span this uploaded file
                // covers (display-only — see the syncFromHrms comment above for why this
                // isn't the LOP-amount divisor; reverted to the cycle span 2026-09-11 per
                // user decision, matching the Excel template's own "Month Days" column).
                rec.setTotalMonthDays(dayCols.size());
                rec.setWeekOffDays(wo > 0 ? wo : (run.getCycleStart() != null && run.getCycleEnd() != null
                        ? countWeekendDays(com.ofps.common.EmploymentWindow.firstDay(emp, run.getCycleStart()),
                                           com.ofps.common.EmploymentWindow.lastDay(emp, run.getCycleEnd()))
                        : 0));
                rec.setPublicHolidayDays(ph);
                rec.setPresentDays(presentDays);
                // Paid leave = full 'A' days + the paid half of each HP half-day (never deducted).
                rec.setAbsentDays(a + 0.5 * hp);
                rec.setHalfDays(hl);
                rec.setPaidHalfDays(hp);
                rec.setLeaveDays(a);
                rec.setLopDays(lopDays);
                rec.setSyncSource("EXCEL_UPLOAD");

                boolean overWorking = (presentDays + lopDays) > rowWorking;
                // Loss of pay on a weekend or a holiday is never meant: flag it for HR to look at before lock.
                String lopOnOffDays = AttendanceDays.lopOnNonWorkingNote(
                        AttendanceDays.lopOnNonWorkingDays(dayRows, this::isCalendarWorkingDay));
                boolean anomaly = overWorking || lopOnOffDays != null;
                if (anomaly) anomalyCount++;
                rec.setAnomaly(anomaly);
                String overReason = overWorking
                        ? String.format("presentDays(%s) + lopDays(%s) exceeds workingDaysInCycle(%d)",
                                        presentDays, lopDays, rowWorking)
                        : null;
                rec.setAnomalyReason(overReason != null && lopOnOffDays != null ? overReason + "; " + lopOnOffDays
                        : overReason != null ? overReason : lopOnOffDays);
                String leaveNote = PaidLeaveRule.note(emp, leaveAsLop, halfLeaveAsLop);
                rec.setNotes(leaveNote);
                if (leaveNote != null) leaveWarnings.add(emp.getName() + " (" + code + "): " + leaveNote);
                recordsToSave.add(rec);
                allDayRows.addAll(dayRows);
                successCount++;
            }

            if (!unknownCodes.isEmpty()) {
                throw new IllegalStateException(
                        "This sheet lists " + unknownCodes.size() + " employee code(s) that are not "
                        + "currently active: " + String.join(", ", unknownCodes) + ". The roster may "
                        + "have changed since this template was downloaded — download a fresh "
                        + "template (it lists only currently-active employees) and re-upload.");
            }

            // Completeness guard: every ACTIVE employee must have a row for this run.
            Set<String> savedCodes = recordsToSave.stream()
                    .map(PayrollAttendanceRecord::getEmployeeId)
                    .collect(Collectors.toSet());
            List<String> missingCodes = byCode.keySet().stream()
                    .filter(code -> !savedCodes.contains(code))
                    .sorted()
                    .collect(Collectors.toList());
            if (!missingCodes.isEmpty()) {
                // A "missing" code is either (a) genuinely absent from the sheet — no row
                // at all — or (b) present with an Emp Code but rejected for another reason
                // (blank attendance, duplicate row) and already explained in failedRows.
                // Conflating the two under "missing from the sheet" was itself the bug:
                // the untouched-template case (RUN-019) has every employee's row physically
                // in the sheet, so telling the user they're "missing" contradicts the file
                // they just uploaded. Split the two groups and describe each accurately.
                List<String> notInFileAtAll = missingCodes.stream()
                        .filter(code -> !seenCodes.contains(code))
                        .collect(Collectors.toList());
                List<String> presentButRejected = missingCodes.stream()
                        .filter(seenCodes::contains)
                        .collect(Collectors.toList());

                // Lead with a heading that matches what's actually wrong. "Employee count
                // mismatch" is accurate when rows are genuinely absent from the file (the
                // roster and the sheet disagree on WHO). It is misleading — and was reported
                // as such — when every active employee's row IS in the file (notInFileAtAll
                // empty) and the only problem is that none of them has attendance filled in;
                // that's an unfilled-template case, not a count/roster mismatch, even though
                // the resulting valid-row count also happens to be 0.
                StringBuilder msg = new StringBuilder();
                if (notInFileAtAll.isEmpty()) {
                    msg.append("No attendance entered: all ").append(byCode.size())
                            .append(" active employee(s) have a row in the uploaded sheet, but ")
                            .append(presentButRejected.size()).append(" of them have no attendance "
                                    + "marked for any working day. ");
                } else {
                    msg.append("Employee count mismatch: the uploaded sheet "
                            + "produced " + savedCodes.size() + " valid attendance row(s) but the employee "
                            + "master has " + byCode.size() + " active employee(s). ");
                }
                if (!notInFileAtAll.isEmpty()) {
                    msg.append("Missing from the sheet entirely (").append(notInFileAtAll.size())
                            .append("): ").append(String.join(", ", notInFileAtAll)).append(". ");
                }
                if (!presentButRejected.isEmpty()) {
                    msg.append("Present in the sheet but rejected (").append(presentButRejected.size())
                            .append("): ").append(String.join(", ", presentButRejected))
                            .append(" — no attendance (P/A/HL/LOP/PH) was marked for any working day, "
                                    + "only auto-filled Week-Off cells were present. ");
                }
                msg.append("Download a fresh template for this run (it pre-lists all active employees) "
                        + "and re-upload with every employee's attendance filled in.");
                throw new IllegalStateException(msg.toString());
            }

            for (PayrollAttendanceRecord rec : recordsToSave) {
                payrollAttendanceRepo.save(rec);
            }
            batchInsertDays(allDayRows);

        } catch (IllegalStateException e) {
            throw e;
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            // The run row vanished under us (deleted/re-run elsewhere) — report it as a missing
            // run so the UI can recover, not as a "file parse error" with raw SQL in it.
            if (String.valueOf(e.getMessage()).contains("payroll_attendance_days_run_id_fkey")) {
                throw new com.ofps.exception.ResourceNotFoundException("PayrollRun not found: " + runId);
            }
            throw new IllegalStateException("File parse error: " + e.getMessage(), e);
        } catch (Exception e) {
            throw new IllegalStateException("File parse error: " + e.getMessage(), e);
        }

        if (totalRows == 0) {
            throw new IllegalStateException(
                    "The uploaded Excel file does not contain any employee rows. "
                    + "Fill in the Emp Code column on the downloaded template, then re-upload.");
        }
        if (successCount == 0) {
            String errorMsg = "Failed to import any attendance records from the file.";
            if (!failedRows.isEmpty()) {
                errorMsg += " Errors: " + String.join(", ", failedRows);
            }
            throw new IllegalStateException(errorMsg);
        }

        // Run stays in DRAFT — locking is an explicit, separate step.
        PayrollRun updated = payrollRunService.getActiveRun(runId);
        writeAuditLog(runId, actorName, "EXCEL_SYNC",
                "Day-wise Excel upload: " + successCount + "/" + totalRows
                + " synced. Anomalies: " + anomalyCount + ". Errors: " + failedRows.size());

        AttendanceSyncResultDTO result = new AttendanceSyncResultDTO();
        result.setRunId(runId);
        result.setTotalEmployees(totalRows);
        result.setSuccessCount(successCount);
        result.setAnomalyCount(anomalyCount);
        result.setFailedRows(failedRows);
        result.setStatus(updated.getStatus());
        result.setWarning(cycleWarning);
        result.setLeaveWarnings(leaveWarnings);
        return result;
    }

    /** Anyone whose internship ended before this cycle opened is paid Full-Time for it. */
    private void completeInternships(PayrollRun run) {
        if (internCompletion == null || run.getCycleStart() == null) return;
        LocalDate today = LocalDate.now();
        internCompletion.completeDue(run.getCycleStart().isAfter(today) ? today : run.getCycleStart());
    }

    private void guardSyncStatus(PayrollRun run) {
        if (run.getStatus() != PayrollRunStatus.DRAFT) {
            throw new IllegalStateException(
                    "Cannot sync attendance for a run in status: " + run.getStatus()
                    + ". Only DRAFT runs can be (re-)synced — unlock the run first if it is locked.");
        }
    }

    /**
     * Working days in the cycle = weekdays that are not company holidays. This used to count every Monday-Friday, so a
     * cycle with one holiday stored 21 here while the HR card and the Excel template said 20; an employee marked
     * present on all 21 weekdays then showed "21 present of 20 working days" (HR-ATT-001). Same rule as
     * {@link PayPeriodCalculator#isWorkingDay}; falls back to plain weekdays only when no calculator is wired.
     */
    private int computeWorkingDays(LocalDate from, LocalDate to) {
        if (from == null || to == null) return 26;
        return (int) from.datesUntil(to.plusDays(1))
                         .filter(d -> payPeriodCalculator != null
                                 ? payPeriodCalculator.isWorkingDay(d)
                                 : d.getDayOfWeek().getValue() < 6)
                         .count();
    }

    /** Inclusive calendar-day span of the cycle (e.g. 21st → 20th); 0 when either bound is null. */
    private long cycleDayCount(LocalDate from, LocalDate to) {
        if (from == null || to == null) return 0;
        return ChronoUnit.DAYS.between(from, to) + 1;
    }

    /** Saturdays + Sundays inside the inclusive window — the company week-off policy. */
    private int countWeekendDays(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) return 0;
        return (int) from.datesUntil(to.plusDays(1))
                         .filter(d -> d.getDayOfWeek().getValue() >= 6)
                         .count();
    }

    private void writeAuditLog(UUID runId, String actorName, String action, String notes) {
        PayrollAuditLog log = new PayrollAuditLog();
        log.setRunId(runId);
        log.setAction(action);
        log.setPerformedBy(actorName != null ? actorName : "system");
        log.setPerformedAt(LocalDateTime.now());
        log.setNotes(notes);
        auditLogRepository.save(log);
    }

    // ════════════════════════════════════════════════════════════════════════════
    // Header-based Excel attendance FALLBACK (requirement 3, change-set 8)
    // ════════════════════════════════════════════════════════════════════════════
    // Writes the SAME canonical PayrollAttendanceRecord rows the HRMS path writes, so the
    // payroll engine is source-agnostic. Header-driven (column order irrelevant), validated
    // up-front, and ALL-OR-NOTHING — any blocking error imports nothing.

    static final String COL_CODE    = "Employee Code";
    static final String COL_NAME    = "Employee Name";
    static final String COL_WORK    = "Working Days";
    static final String COL_PRESENT = "Present Days";
    static final String COL_LOP     = "LOP Days";
    private static final List<String> REQUIRED_HEADERS = List.of(COL_CODE, COL_WORK, COL_PRESENT, COL_LOP);

    @Transactional
    public ExcelImportResultDTO importAttendanceFromExcel(UUID runId, MultipartFile file, String actorName) {
        PayrollRun run = payrollRunService.getActiveRun(runId);
        guardSyncStatus(run); // rejects FINALIZED (and any non-DRAFT/ATTENDANCE_SYNCED) run
        completeInternships(run);

        // Same cycle-timing guard syncFromXlUpload already has — missing here (found
        // 2026-09-04, alongside a run that got initiated 17 days before its own cycle
        // started): this is the method the "Excel Fallback" tab actually calls, so a
        // future-cycle run reached full Excel parsing with no attendance to make sense
        // of, instead of a clear rejection up front.
        LocalDate today0 = LocalDate.now();
        if (run.getCycleStart() != null && today0.isBefore(run.getCycleStart())) {
            throw new IllegalStateException(String.format(
                    "This pay cycle (%s → %s) has not started yet — there is no attendance to "
                    + "import for a period that hasn't begun.",
                    run.getCycleStart(), run.getCycleEnd()));
        }

        ExcelImportResultDTO result = new ExcelImportResultDTO();
        result.setRunId(runId);
        List<ExcelImportResultDTO.RowResult> rowResults = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        LocalDate from = run.getCycleStart(), to = run.getCycleEnd();
        int periodDays = (from != null && to != null) ? (int) ChronoUnit.DAYS.between(from, to) + 1 : 31;
        int workingDaysInCycle = computeWorkingDays(from, to);

        // ── Parse (header-driven; column order does not matter) ──────────────────
        DataFormatter fmt = new DataFormatter();
        List<ParsedRow> parsed = new ArrayList<>();
        try (InputStream is = file.getInputStream(); Workbook wb = new XSSFWorkbook(is)) {
            Sheet sheet = wb.getSheetAt(0);
            Row header = sheet.getRow(0);
            if (header == null) {
                errors.add("The sheet is empty — no header row found.");
                return reject(result, run, rowResults, errors);
            }
            Map<String, Integer> col = new HashMap<>();
            for (Cell c : header) {
                String h = norm(fmt.formatCellValue(c));
                if (!h.isEmpty()) col.putIfAbsent(h, c.getColumnIndex());
            }
            for (String req : REQUIRED_HEADERS) {
                if (!col.containsKey(norm(req))) errors.add("Missing required column header: \"" + req + "\"");
            }
            if (!errors.isEmpty()) return reject(result, run, rowResults, errors);

            int cCode = col.get(norm(COL_CODE)), cWork = col.get(norm(COL_WORK)),
                cPres = col.get(norm(COL_PRESENT)), cLop = col.get(norm(COL_LOP));
            Integer cName = col.get(norm(COL_NAME));

            for (int i = 1; i <= sheet.getLastRowNum(); i++) {
                Row row = sheet.getRow(i);
                if (row == null || isRowBlank(row, fmt)) continue;
                ParsedRow pr = new ParsedRow();
                pr.rowNum = i + 1;
                pr.code = fmt.formatCellValue(row.getCell(cCode)).trim();
                pr.name = cName != null ? fmt.formatCellValue(row.getCell(cName)).trim() : null;
                pr.msgs = new ArrayList<>();
                if (pr.code.isEmpty()) pr.msgs.add("Employee Code is required");
                pr.work    = parseIntCell(fmt, row, cWork, COL_WORK, pr.msgs);
                pr.present = parseDoubleCell(fmt, row, cPres, COL_PRESENT, pr.msgs);
                pr.lop     = parseDoubleCell(fmt, row, cLop, COL_LOP, pr.msgs);
                parsed.add(pr);
            }
        } catch (Exception e) {
            errors.add("Could not read the .xlsx file: " + e.getMessage());
            return reject(result, run, rowResults, errors);
        }

        if (parsed.isEmpty()) {
            errors.add("The uploaded Excel file does not contain any valid employee attendance rows.");
            return reject(result, run, rowResults, errors);
        }

        // ── Validate against the run's employees ─────────────────────────────────
        Map<String, Employee> byCode = com.ofps.common.ActiveRoster.byCode(employeeRepository, from, to);

        Set<String> seen = new HashSet<>();
        for (ParsedRow pr : parsed) {
            List<String> msgs = new ArrayList<>(pr.msgs);
            if (!pr.code.isEmpty()) {
                if (!byCode.containsKey(pr.code)) msgs.add("Unknown or inactive employee code");
                if (!seen.add(pr.code))           msgs.add("Duplicate row for employee " + pr.code);
            }
            if (pr.work != null && pr.present != null && pr.lop != null) {
                if (pr.work < 0 || pr.present < 0 || pr.lop < 0)
                    msgs.add("Values cannot be negative");
                if (pr.work > periodDays)
                    msgs.add("Working Days (" + pr.work + ") exceeds the pay-period length (" + periodDays + " days)");
                if (pr.lop > workingDaysInCycle)
                    msgs.add("LOP Days (" + pr.lop + ") exceeds working days in the period (" + workingDaysInCycle + ")");
                if (pr.present > pr.work)
                    msgs.add("Present Days (" + pr.present + ") exceeds Working Days (" + pr.work + ")");
            }
            rowResults.add(new ExcelImportResultDTO.RowResult(pr.rowNum, pr.code, msgs.isEmpty(), msgs));
        }
        // Every employee in the run MUST appear — never silently zero a missing one.
        for (Employee e : byCode.values()) {
            if (!seen.contains(e.getEmployeeId())) {
                errors.add("Missing attendance for employee in run: " + e.getEmployeeId()
                        + (e.getName() != null ? " (" + e.getName() + ")" : ""));
            }
        }

        boolean anyRowError = rowResults.stream().anyMatch(r -> !r.isOk());
        if (anyRowError || !errors.isEmpty()) {
            return reject(result, run, rowResults, errors); // ALL-OR-NOTHING: write nothing
        }

        // ── Commit canonical records (idempotent replace) ────────────────────────
        // This import carries monthly totals only, so no day-by-day rows come with it - and any received earlier
        // would now contradict the totals.
        payrollAttendanceRepo.deleteByRunId(runId);
        payrollAttendanceDayRepo.deleteByRunId(runId);
        List<PayrollAttendanceRecord> recordsToSave = new ArrayList<>();
        for (ParsedRow pr : parsed) {
            Employee e = byCode.get(pr.code);
            PayrollAttendanceRecord rec = new PayrollAttendanceRecord();
            rec.setRunId(runId);
            rec.setEmployeeId(e.getEmployeeId());
            rec.setEmployeeName(e.getName());
            rec.setDepartment(e.getDepartment());
            // Someone who joined or left part-way has only the week offs and working days from those dates.
            LocalDate on = from != null ? com.ofps.common.EmploymentWindow.firstDay(e, from) : null;
            LocalDate off = to != null ? com.ofps.common.EmploymentWindow.lastDay(e, to) : null;
            boolean partial = com.ofps.common.EmploymentWindow.partialDays(e, from, to) != null;
            int working = partial ? Math.min(pr.work, computeWorkingDays(on, off)) : pr.work;
            rec.setTotalWorkingDays(working);
            // "Month Days" = periodDays, the cycle span this run covers (display-only — see
            // the syncFromHrms comment above; reverted to the cycle span 2026-09-11 per user
            // decision). This summary sheet has no per-employee day-level detail to derive
            // it from directly, so the run's own cycle span is the closest real datum.
            // Week-offs derived from the calendar, holidays unknown (0) — summary sheet
            // carries no day-level detail for those.
            rec.setTotalMonthDays(periodDays);
            rec.setWeekOffDays(countWeekendDays(on, off));
            rec.setPublicHolidayDays(0);
            rec.setPresentDays(pr.present);
            // absentDays = PAID LEAVE (HRMS "A"). This summary sheet has no day-level codes to count them
            // from, so it is the remainder of the working days: work - present - LOP, which keeps
            // Present + LOP + Paid leave landing exactly on the working days (HR review's reconcile check).
            // It used to be work - present, i.e. it swallowed the LOP days too. Display-only: never affects pay.
            rec.setAbsentDays(Math.max(0.0, working - pr.present - pr.lop));
            rec.setLopDays(pr.lop);
            // Interns and people in probation have no paid leave: what would be left over as leave is loss of pay.
            double extra = rec.getAbsentDays() - PaidLeaveRule.paidLeaveAllowed(e, on, off, this::isCalendarWorkingDay);
            if (extra > 0) {
                rec.setAbsentDays(rec.getAbsentDays() - extra);
                rec.setLopDays(pr.lop + extra);
                rec.setNotes(PaidLeaveRule.note(e, on, extra));
            }
            rec.setSyncSource("EXCEL");
            int limit = partial ? working : workingDaysInCycle;
            boolean anomaly = (pr.present + pr.lop) > limit;
            rec.setAnomaly(anomaly);
            rec.setAnomalyReason(anomaly
                    ? "presentDays(" + pr.present + ") + lopDays(" + pr.lop
                      + ") exceeds workingDays(" + limit + ")"
                    : null);
            recordsToSave.add(rec);
        }
        for (PayrollAttendanceRecord rec : recordsToSave) {
            payrollAttendanceRepo.save(rec);
        }
        // Sync no longer transitions the run — attendance stays editable in DRAFT
        // until HR/Admin explicitly locks it (DRAFT -> ATTENDANCE_LOCKED).
        writeAuditLog(runId, actorName, "EXCEL_FALLBACK_IMPORT",
                "Excel fallback: imported " + parsed.size() + " canonical attendance records for the pay period.");

        PayrollRun updated = payrollRunService.getActiveRun(runId);
        result.setAccepted(true);
        result.setTotalRows(parsed.size());
        result.setImported(parsed.size());
        result.setRows(rowResults);
        result.setErrors(errors);
        result.setRunStatus(updated.getStatus().name());
        return result;
    }

    /**
     * Auto-syncs daily attendance_records from a run's PayrollAttendanceRecord summaries.
     * Ensures perfect mathematical alignment for historical data or summary-only Excel uploads.
     */
    @Transactional
    public void autoSyncDailyAttendanceFromPayroll(UUID runId) {
        PayrollRun run = payrollRunService.getActiveRun(runId);
        List<PayrollAttendanceRecord> summaryRecords = payrollAttendanceRepo.findByRunId(runId);
        if (summaryRecords.isEmpty()) return;

        LocalDate cycleStart = run.getCycleStart();
        LocalDate cycleEnd = run.getCycleEnd();
        if (cycleStart == null || cycleEnd == null) return;

        // Clear all previous attendance for this cycle window before regenerating
        legacyAttendanceRepo.deleteByAttendanceDateBetween(cycleStart, cycleEnd);
        
        List<AttendanceRecord> dailyRecords = new ArrayList<>();
        for (PayrollAttendanceRecord rec : summaryRecords) {
            int remainingPresent = (int) Math.round(rec.getPresentDays() != null ? rec.getPresentDays() : 0);
            int remainingLop = (int) Math.round(rec.getLopDays() != null ? rec.getLopDays() : 0);
            
            LocalDate cursor = cycleStart;
            while (!cursor.isAfter(cycleEnd)) {
                AttendanceRecord daily = new AttendanceRecord();
                daily.setEmployeeId(rec.getEmployeeId());
                daily.setEmployeeName(rec.getEmployeeName());
                daily.setAttendanceDate(cursor);
                daily.setSource("AUTO_SYNC");
                daily.setCheckIn("-");
                daily.setCheckOut("-");
                daily.setHoursWorked("-");
                
                if (cursor.getDayOfWeek().getValue() >= 6) {
                    daily.setStatus("Week Off");
                } else {
                    if (remainingPresent > 0) {
                        daily.setStatus("Present");
                        remainingPresent--;
                    } else if (remainingLop > 0) {
                        daily.setStatus("Absent");
                        remainingLop--;
                    } else {
                        daily.setStatus("Present"); 
                    }
                }
                dailyRecords.add(daily);
                cursor = cursor.plusDays(1);
            }
        }
        if (!dailyRecords.isEmpty()) {
            try {
                if (jdbcTemplate != null) {
                    String table = (defaultSchema != null && !defaultSchema.isBlank())
                            ? defaultSchema.trim() + ".attendance_records"
                            : "attendance_records";
                    String sql = "INSERT INTO " + table + " (employee_id, employee_name, attendance_date, status, check_in, check_out, hours_worked, source, synced_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
                    java.sql.Timestamp now = java.sql.Timestamp.valueOf(LocalDateTime.now());
                    jdbcTemplate.batchUpdate(sql, new org.springframework.jdbc.core.BatchPreparedStatementSetter() {
                        @Override
                        public void setValues(java.sql.PreparedStatement ps, int i) throws java.sql.SQLException {
                            AttendanceRecord r = dailyRecords.get(i);
                            ps.setString(1, r.getEmployeeId());
                            ps.setString(2, r.getEmployeeName());
                            ps.setDate(3, r.getAttendanceDate() != null ? java.sql.Date.valueOf(r.getAttendanceDate()) : null);
                            ps.setString(4, r.getStatus());
                            ps.setString(5, r.getCheckIn());
                            ps.setString(6, r.getCheckOut());
                            ps.setString(7, r.getHoursWorked());
                            ps.setString(8, r.getSource());
                            ps.setTimestamp(9, now);
                        }

                        @Override
                        public int getBatchSize() {
                            return dailyRecords.size();
                        }
                    });
                } else {
                    legacyAttendanceRepo.saveAll(dailyRecords);
                }
            } catch (Exception e) {
                legacyAttendanceRepo.saveAll(dailyRecords);
            }
        }

        if (attendancePeriodRepo != null && run.getMonth() != null && run.getYear() != null) {
            List<String> variants = PayrollRunResetService.getMonthVariants(run.getMonth());
            List<com.ofps.model.AttendancePeriod> periods = attendancePeriodRepo.findByPayMonthInAndPayYear(variants, run.getYear());
            com.ofps.model.AttendancePeriod period;
            if (!periods.isEmpty()) {
                period = periods.get(0);
                if (periods.size() > 1) {
                    attendancePeriodRepo.deleteAll(periods.subList(1, periods.size()));
                }
            } else {
                period = new com.ofps.model.AttendancePeriod();
                period.setPayMonth(run.getMonth());
                period.setPayYear(run.getYear());
                period.setPeriodStart(cycleStart);
                period.setPeriodEnd(cycleEnd);
            }
            period.setStatus("LOCKED");
            period.setSyncSource("AUTO_SYNC");
            period.setTotalEmployees(summaryRecords.size());
            period.setApprovedAt(LocalDateTime.now());
            period.setApprovedBy("System");
            attendancePeriodRepo.save(period);
        }
    }

    /** A weekday that is not on the company holiday calendar (the sheet's own WO/PH marks are not consulted). */
    private boolean isCalendarWorkingDay(LocalDate date) {
        return payPeriodCalculator != null ? payPeriodCalculator.isWorkingDay(date) : date.getDayOfWeek().getValue() < 6;
    }

    /** The downloadable .xlsx template — exact canonical headers HR must use. */
    public byte[] buildExcelTemplate() {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance");
            CellStyle hs = wb.createCellStyle();
            Font f = wb.createFont();
            f.setBold(true);
            hs.setFont(f);
            hs.setFillForegroundColor(IndexedColors.LIGHT_BLUE.getIndex());
            hs.setFillPattern(FillPatternType.SOLID_FOREGROUND);

            String[] cols = { COL_CODE, COL_NAME, COL_WORK, COL_PRESENT, COL_LOP };
            Row h = sheet.createRow(0);
            for (int i = 0; i < cols.length; i++) {
                Cell c = h.createCell(i);
                c.setCellValue(cols[i]);
                c.setCellStyle(hs);
                sheet.setColumnWidth(i, 5200);
            }
            Object[][] samples = {
                {"EMP-2024-001", "Sample Employee", 22, 20, 2},
                {"EMP-2024-002", "Another Employee", 22, 22, 0},
            };
            for (int r = 0; r < samples.length; r++) {
                Row row = sheet.createRow(r + 1);
                for (int c = 0; c < samples[r].length; c++) {
                    Cell cell = row.createCell(c);
                    Object v = samples[r][c];
                    if (v instanceof Integer n) cell.setCellValue(n);
                    else cell.setCellValue(v.toString());
                }
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            wb.write(baos);
            return baos.toByteArray();
        } catch (Exception e) {
            throw new RuntimeException("Template generation failed: " + e.getMessage(), e);
        }
    }

    private ExcelImportResultDTO reject(ExcelImportResultDTO result, PayrollRun run,
                                        List<ExcelImportResultDTO.RowResult> rows, List<String> errors) {
        result.setAccepted(false);
        result.setImported(0);
        result.setTotalRows(rows.size());
        result.setRows(rows);
        result.setErrors(errors);
        result.setRunStatus(run.getStatus().name());
        return result;
    }

    private Integer parseIntCell(DataFormatter fmt, Row row, int idx, String label, List<String> msgs) {
        String s = fmt.formatCellValue(row.getCell(idx)).trim();
        if (s.isEmpty()) { msgs.add(label + " is required"); return null; }
        try {
            return (int) Math.round(Double.parseDouble(s));
        } catch (NumberFormatException e) {
            msgs.add(label + " is not a valid number: '" + s + "'");
            return null;
        }
    }

    /** Same as {@link #parseIntCell} but keeps the fraction — Present/LOP Days must
     *  accept a half-day value (e.g. "0.5") without rounding it to a whole day. */
    private Double parseDoubleCell(DataFormatter fmt, Row row, int idx, String label, List<String> msgs) {
        String s = fmt.formatCellValue(row.getCell(idx)).trim();
        if (s.isEmpty()) { msgs.add(label + " is required"); return null; }
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            msgs.add(label + " is not a valid number: '" + s + "'");
            return null;
        }
    }

    private boolean isRowBlank(Row row, DataFormatter fmt) {
        for (Cell c : row) {
            if (!fmt.formatCellValue(c).trim().isEmpty()) return false;
        }
        return true;
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase().replaceAll("\\s+", " ");
    }

    /** Mutable holder for one parsed spreadsheet row (pre-validation). */
    private static class ParsedRow {
        int rowNum;
        String code;
        String name;
        Integer work;
        Double present, lop; // fractional — a half-day LOP must survive as 0.5, not round
        List<String> msgs;
    }
}