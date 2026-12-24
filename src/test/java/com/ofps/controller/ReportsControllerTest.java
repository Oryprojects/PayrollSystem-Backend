package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA bug RPT-006 (RC-4): the Attendance Report used to read the legacy DAILY
 * attendance_records table (one row per employee PER DAY, filtered by calendar month) —
 * wrong source, wrong grain, wrong window. It now reads PayrollAttendanceRecord (one row
 * per employee per RUN — the exact data the wizard's attendance step locked in).
 */
class ReportsControllerTest {

    private static final UUID RUN = UUID.randomUUID();

    private ReportsController ctrl;
    private EmployeeRepository empRepo;
    private PayrollRunRepository runRepo;
    private PayrollAttendanceRecordRepository attRepo;
    private PayrollRecordRepository recRepo;
    private PayslipRepository payslipRepo;
    private com.ofps.service.PayrollService payrollService;

    @BeforeEach
    void setUp() {
        empRepo = mock(EmployeeRepository.class);
        runRepo = mock(PayrollRunRepository.class);
        attRepo = mock(PayrollAttendanceRecordRepository.class);
        recRepo = mock(PayrollRecordRepository.class);
        payslipRepo = mock(PayslipRepository.class);
        payrollService = mock(com.ofps.service.PayrollService.class);
        when(payrollService.isPfDeductible(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(true);

        ctrl = new ReportsController();
        ReflectionTestUtils.setField(ctrl, "employeeRepository", empRepo);
        ReflectionTestUtils.setField(ctrl, "payslipRepository", payslipRepo);
        ReflectionTestUtils.setField(ctrl, "payrollRunRepository", runRepo);
        ReflectionTestUtils.setField(ctrl, "payrollAttendanceRecordRepository", attRepo);
        ReflectionTestUtils.setField(ctrl, "payrollRecordRepository", recRepo);
        ReflectionTestUtils.setField(ctrl, "payrollService", payrollService);
    }

    private Employee emp(String id, String name, String dept) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(name);
        e.setDepartment(dept);
        return e;
    }

    private PayrollAttendanceRecord att(String empId, String name, String dept,
            double present, int absent, double lop, boolean anomaly) {
        PayrollAttendanceRecord r = new PayrollAttendanceRecord();
        r.setRunId(RUN);
        r.setEmployeeId(empId);
        r.setEmployeeName(name);
        r.setDepartment(dept);
        r.setPresentDays(present);
        r.setAbsentDays((double) absent);
        r.setLopDays(lop);
        r.setHalfDays(0);
        r.setWeekOffDays(9);
        r.setPublicHolidayDays(1);
        r.setAnomaly(anomaly);
        return r;
    }

    private PayrollRecord payrollRecord(String empId, double basic, double hra, double medical,
            double conveyance, double special, double gross, double pf, double esi,
            double pt, double tds, double lop, double net) {
        PayrollRecord r = new PayrollRecord();
        r.setEmployeeId(empId);
        r.setBasic(BigDecimal.valueOf(basic));
        r.setHra(BigDecimal.valueOf(hra));
        r.setMedical(BigDecimal.valueOf(medical));
        r.setConveyance(BigDecimal.valueOf(conveyance));
        r.setSpecialAllowance(BigDecimal.valueOf(special));
        r.setGrossEarnings(BigDecimal.valueOf(gross));
        r.setPf(BigDecimal.valueOf(pf));
        r.setEsi(BigDecimal.valueOf(esi));
        r.setProfessionalTax(BigDecimal.valueOf(pt));
        r.setTds(BigDecimal.valueOf(tds));
        r.setLopAmount(BigDecimal.valueOf(lop));
        r.setNetPay(BigDecimal.valueOf(net));
        return r;
    }

    private double numericCell(ResponseEntity<byte[]> resp, int rowIdx, int colIdx) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(resp.getBody()))) {
            return wb.getSheetAt(0).getRow(rowIdx).getCell(colIdx).getNumericCellValue();
        }
    }

    private List<String> textRow(ResponseEntity<byte[]> resp, int rowIdx) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(resp.getBody()))) {
            Row row = wb.getSheetAt(0).getRow(rowIdx);
            List<String> out = new java.util.ArrayList<>();
            for (int c = 0; c < row.getLastCellNum(); c++) {
                var cell = row.getCell(c);
                out.add(cell == null ? "" : cell.toString());
            }
            return out;
        }
    }

    /** Reads the generated workbook's data rows back into a simple list for assertions. */
    private List<List<String>> readRows(ResponseEntity<byte[]> resp) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(resp.getBody()))) {
            Sheet sheet = wb.getSheetAt(0);
            List<List<String>> rows = new java.util.ArrayList<>();
            for (int r = 0; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                if (row == null) continue;
                List<String> cells = new java.util.ArrayList<>();
                for (int c = 0; c < row.getLastCellNum(); c++) {
                    var cell = row.getCell(c);
                    cells.add(cell == null ? "" : cell.toString());
                }
                rows.add(cells);
            }
            return rows;
        }
    }

    @Test
    @DisplayName("RPT-006: one row per active employee, sourced from PayrollAttendanceRecord (the locked wizard data)")
    void oneRowPerEmployee_fromLockedWizardData() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        run.setMonth("May");
        run.setYear(2026);
        when(runRepo.findFirstByMonthAndYearOrderByCreatedAtDesc("May", 2026))
                .thenReturn(Optional.of(run));

        when(empRepo.findAll()).thenReturn(List.of(
                emp("EMP-1", "Asha", "Engineering"),
                emp("EMP-2", "Ravi", "Sales")));
        when(attRepo.findByRunIdAndDeletedFalse(RUN)).thenReturn(List.of(
                att("EMP-1", "Asha", "Engineering", 20, 0, 2, false),
                att("EMP-2", "Ravi", "Sales", 22, 0, 0, false)));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.attendanceReport(5, 2026);
        List<List<String>> rows = readRows(resp);

        assertThat(rows.get(0)).containsExactly(
                "Emp ID", "Name", "Department", "Present Days", "Absent Days", "LOP Days",
                "Half Days", "Week Off Days", "Public Holiday Days");
        assertThat(rows).hasSize(3); // header + 2 employees, not one row per day
        assertThat(rows.get(1)).containsExactly("EMP-1", "Asha", "Engineering", "20", "0", "2", "0", "9", "1");
        assertThat(rows.get(2)).containsExactly("EMP-2", "Ravi", "Sales", "22", "0", "0", "0", "9", "1");
    }

    @Test
    @DisplayName("BUG-008: 'Absent Days' header carries a note that it is paid leave, not LOP")
    void absentHeaderExplainsItIsPaidLeave() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        run.setMonth("May");
        run.setYear(2026);
        when(runRepo.findFirstByMonthAndYearOrderByCreatedAtDesc("May", 2026)).thenReturn(Optional.of(run));
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1", "Asha", "Engineering")));
        when(attRepo.findByRunIdAndDeletedFalse(RUN))
                .thenReturn(List.of(att("EMP-1", "Asha", "Engineering", 19, 0, 2, false)));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.attendanceReport(5, 2026);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(resp.getBody()))) {
            var note = wb.getSheetAt(0).getRow(0).getCell(4).getCellComment();
            assertThat(note).isNotNull();
            assertThat(note.getString().getString()).contains("paid leave").contains("NOT loss of pay");
        }
    }

    @Test
    @DisplayName("RPT-006: LOP totals reconcile exactly with the locked wizard attendance (no drift)")
    void lopDaysMatchLockedWizardTotals() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        run.setMonth("June");
        run.setYear(2026);
        when(runRepo.findFirstByMonthAndYearOrderByCreatedAtDesc("June", 2026))
                .thenReturn(Optional.of(run));
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1", "Asha", "Engineering")));
        when(attRepo.findByRunIdAndDeletedFalse(RUN))
                .thenReturn(List.of(att("EMP-1", "Asha", "Engineering", 18, 0, 3, false)));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.attendanceReport(6, 2026);
        List<List<String>> rows = readRows(resp);

        int lopCol = rows.get(0).indexOf("LOP Days");
        assertThat(rows.get(1).get(lopCol)).isEqualTo("3");
    }

    @Test
    @DisplayName("RPT-006: no PayrollRun for the period → empty report, not a wrong-window daily dump")
    void noRunForPeriod_emptyReport() throws Exception {
        when(runRepo.findFirstByMonthAndYearOrderByCreatedAtDesc("July", 2026))
                .thenReturn(Optional.empty());
        when(empRepo.findAll()).thenReturn(List.of());

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.attendanceReport(7, 2026);
        List<List<String>> rows = readRows(resp);

        assertThat(rows).hasSize(1); // header only
    }

    // ── RPT-003: Payroll Summary — ESI column + Gross/Net Pay totals reconcile with the KPI ──

    @Test
    @DisplayName("RPT-003: Payroll Summary includes an ESI column with correct per-employee values")
    void payrollSummary_includesEsiColumn() throws Exception {
        var settingsRepo = mock(com.ofps.repository.CompanySettingsRepository.class);
        when(settingsRepo.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());
        ReflectionTestUtils.setField(ctrl, "companySettingsRepository", settingsRepo);

        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        run.setTotalGrossPay(BigDecimal.valueOf(100_000));
        run.setTotalNetPay(BigDecimal.valueOf(90_000));
        when(runRepo.findFirstByMonthAndYearOrderByCreatedAtDesc("May", 2026)).thenReturn(Optional.of(run));
        // statutoryRows() now shares pfReport's "scan newest-first for a run with records"
        // resolution (RPT-003 fix) instead of a second independent findFirst... call.
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("May", 2026)).thenReturn(List.of(run));
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(
                payrollRecord("EMP-1", 40000, 20000, 6250, 11250, 22500, 100000, 1800, 750, 200, 5000, 0, 90000)));
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1", "Asha", "Engineering")));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.payrollSummary("May", 2026);

        // Row 0-1: letterhead. Row 2: header. Row 3: EMP-1's data.
        List<String> header = textRow(resp, 2);
        assertThat(header).containsExactly(
                "Emp ID", "Name", "Department", "Basic", "HRA", "Medical",
                "Conveyance", "Special", "Perf. Allowance", "Arrears", "Bonus", "Gross", "PF", "ESI", "PT", "TDS", "LOP", "Net Pay");
        int esiCol = header.indexOf("ESI");
        assertThat(numericCell(resp, 3, esiCol)).isEqualTo(750.0);
    }

    @Test
    @DisplayName("RPT-003: Gross/Net Pay totals reconcile exactly with PayrollRun's own KPI totals, not a re-summed double drift")
    void payrollSummary_totalsReconcileWithRunKpis() throws Exception {
        var settingsRepo = mock(com.ofps.repository.CompanySettingsRepository.class);
        when(settingsRepo.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());
        ReflectionTestUtils.setField(ctrl, "companySettingsRepository", settingsRepo);

        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        // Deliberately DIFFERENT from what summing the two records' netPay/gross below would
        // give — proves the totals row is sourced from the run's KPI, not re-derived.
        run.setTotalGrossPay(BigDecimal.valueOf(86_100.00));
        run.setTotalNetPay(BigDecimal.valueOf(64_350.01));
        when(runRepo.findFirstByMonthAndYearOrderByCreatedAtDesc("May", 2026)).thenReturn(Optional.of(run));
        // statutoryRows() now shares pfReport's "scan newest-first for a run with records"
        // resolution (RPT-003 fix) instead of a second independent findFirst... call.
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("May", 2026)).thenReturn(List.of(run));
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(
                payrollRecord("EMP-1", 17220, 8610, 2691, 4842, 9686, 43050, 900, 0, 200, 2500, 0, 32200.00),
                payrollRecord("EMP-2", 17220, 8610, 2691, 4842, 9686, 43050, 900, 0, 200, 2500, 0, 32150.00)));
        // Naive double-sum of the two Net Pay values above = 64,350.00 exactly — one paisa
        // off from the run's authoritative 64,350.01, so this also proves the fix isn't
        // coincidentally matching.
        when(empRepo.findAll()).thenReturn(List.of(
                emp("EMP-1", "Asha", "Engineering"), emp("EMP-2", "Ravi", "Sales")));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.payrollSummary("May", 2026);

        List<String> header = textRow(resp, 2);
        int grossCol = header.indexOf("Gross");
        int netCol   = header.indexOf("Net Pay");
        int totalsRow = 5; // letterhead(0,1) + header(2) + 2 data rows(3,4) + totals(5)

        assertThat(numericCell(resp, totalsRow, grossCol)).isEqualTo(86_100.00);
        assertThat(numericCell(resp, totalsRow, netCol)).isEqualTo(64_350.01);
    }

    // ── RPT-001: PF Report empty despite a real PAID run for the period ──────────────────

    @Test
    @DisplayName("RPT-001: single computed run with records → PF Report has one row per employee (baseline, unchanged)")
    void pfReport_singleRunWithRecords_happyPath() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("May", 2026)).thenReturn(List.of(run));
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(
                payrollRecord("EMP-1", 40000, 20000, 6250, 11250, 22500, 100000, 1800, 0, 200, 5000, 0, 90000)));
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1", "Asha", "Engineering")));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.pfReport("May", 2026);

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(textRow(resp, 1).get(0)).isEqualTo("EMP-1");
    }

    @Test
    @DisplayName("RPT-001 residual: a newer record-less run for the same period doesn't blank the report when an older run has real, PAID data")
    void pfReport_skipsNewerRecordlessRunForRealData() throws Exception {
        // Simulates the legacy AdminPayrollController.processPayroll() path creating/reusing
        // a run for the same (month,year) with status COMPUTED but no payroll_records — if
        // that legacy run is the newest row, naively picking "the latest run" returns empty
        // even though an older, fully-computed PAID run exists for the same period.
        PayrollRun legacyEmptyRun = new PayrollRun();
        legacyEmptyRun.setId(UUID.randomUUID());
        PayrollRun paidRun = new PayrollRun();
        paidRun.setId(UUID.randomUUID());

        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("May", 2026))
                .thenReturn(List.of(legacyEmptyRun, paidRun)); // newest first
        when(recRepo.findByRunId(legacyEmptyRun.getId())).thenReturn(List.of());
        when(recRepo.findByRunId(paidRun.getId())).thenReturn(List.of(
                payrollRecord("EMP-1", 40000, 20000, 6250, 11250, 22500, 100000, 1800, 0, 200, 5000, 0, 90000)));
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1", "Asha", "Engineering")));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.pfReport("May", 2026);

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(textRow(resp, 1).get(0)).isEqualTo("EMP-1");
    }

    @Test
    @DisplayName("RPT-001: no run at all has records → falls back to legacy payslips, still not a silent blank sheet")
    void pfReport_noRunHasRecords_fallsBackToPayslips() throws Exception {
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("May", 2026)).thenReturn(List.of());
        when(payslipRepo.findByMonthAndYear("May", 2026)).thenReturn(List.of());
        when(empRepo.findAll()).thenReturn(List.of());

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.pfReport("May", 2026);

        assertThat(resp.getStatusCode().value()).isEqualTo(404);
    }

    // ── PT / TDS reports: previously zero coverage (found during the 2026-08-21 Reports &
    // Compliance QA pass). These pin the report's actual live-join behavior: Gross/PT/TDS
    // come from the frozen PayrollRecord for the reported month, but Name/Department/PAN
    // are joined live against the CURRENT employees table at download time. That live join
    // is what let a DataSeeder bug (see DataSeederTest) resurrect a soft-deleted employee
    // back into these reports — these tests just pin the join itself, not that bug.

    @Test
    @DisplayName("PT Report: Gross/PT come from the run's frozen PayrollRecord; Department is a live join, plus a totals row")
    void ptReport_frozenMoneyLiveDepartment() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("August", 2026)).thenReturn(List.of(run));
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(
                payrollRecord("EMP-1", 40000, 20000, 6250, 11250, 22500, 100000, 1800, 0, 200, 5000, 0, 90000)));

        Employee current = emp("EMP-1", "Asha", "Finance"); // department changed since the run was computed
        when(empRepo.findAll()).thenReturn(List.of(current));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.ptReport("August", 2026);

        List<String> header = textRow(resp, 0);
        assertThat(header).containsExactly("Emp ID", "Name", "Department", "Gross Salary", "PT Amount");
        List<String> dataRow = textRow(resp, 1);
        assertThat(dataRow.get(2)).isEqualTo("Finance"); // reflects CURRENT department, not the run's
        assertThat(numericCell(resp, 1, 3)).isEqualTo(100000.0); // Gross frozen from PayrollRecord
        assertThat(numericCell(resp, 1, 4)).isEqualTo(200.0);    // PT frozen from PayrollRecord

        List<String> totals = textRow(resp, 2);
        assertThat(totals.get(0)).isEqualTo("TOTAL");
        assertThat(numericCell(resp, 2, 3)).isEqualTo(100000.0);
        assertThat(numericCell(resp, 2, 4)).isEqualTo(200.0);
    }

    @Test
    @DisplayName("TDS Report: PAN is a live join and Annual figures are monthly x 12, computed inline")
    void tdsReport_panAndAnnualFigures() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("August", 2026)).thenReturn(List.of(run));
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(
                payrollRecord("EMP-1", 40000, 20000, 6250, 11250, 22500, 100000, 1800, 0, 200, 5000, 0, 90000)));

        Employee current = emp("EMP-1", "Asha", "Engineering");
        current.setPanNumber("ABCPS1234D");
        when(empRepo.findAll()).thenReturn(List.of(current));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.tdsReport("August", 2026);

        List<String> header = textRow(resp, 0);
        assertThat(header).containsExactly(
                "Emp ID", "Name", "PAN Number", "Gross Salary (Monthly)", "Annual Salary (full-month gross x 12)",
                "TDS Monthly", "TDS Annual (monthly x 12)");
        List<String> dataRow = textRow(resp, 1);
        assertThat(dataRow.get(2)).isEqualTo("ABCPS1234D");
        assertThat(numericCell(resp, 1, 3)).isEqualTo(100000.0);   // monthly gross
        assertThat(numericCell(resp, 1, 4)).isEqualTo(1_200_000.0); // annual = monthly * 12
        assertThat(numericCell(resp, 1, 5)).isEqualTo(5000.0);      // monthly TDS
        assertThat(numericCell(resp, 1, 6)).isEqualTo(60_000.0);    // annual TDS = monthly * 12
    }

    @Test
    @DisplayName("TDS Report: the annual salary of a part-month joiner is the full month they are on, not what the month paid")
    void tdsReport_joinerAnnualSalaryUsesTheFullMonth() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("August", 2026)).thenReturn(List.of(run));
        PayrollRecord joiner = payrollRecord("EMP-J", 6000, 3000, 500, 500, 1000, 9677, 0, 0, 0, 0, 0, 9677);
        joiner.setFullMonthGross(BigDecimal.valueOf(15000));
        PayrollRecord older = payrollRecord("EMP-O", 40000, 20000, 6250, 11250, 22500, 100000, 1800, 0, 200, 5000, 0, 90000);
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(joiner, older));
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-J", "Jo", "Engineering"), emp("EMP-O", "Old", "Engineering")));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.tdsReport("August", 2026);

        assertThat(numericCell(resp, 1, 3)).isEqualTo(9677.0);        // what the month paid
        assertThat(numericCell(resp, 1, 4)).isEqualTo(180_000.0);     // 15,000 x 12, not 9,677 x 12
        assertThat(numericCell(resp, 2, 4)).isEqualTo(1_200_000.0);   // no full-month figure stored: falls back to the gross
    }

    @Test
    @DisplayName("TDS Report: ends with a TOTAL row, as the PF, PT and bank-file sheets do")
    void tdsReport_hasATotalRow() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("August", 2026)).thenReturn(List.of(run));
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(
                payrollRecord("EMP-1", 40000, 20000, 6250, 11250, 22500, 100000, 1800, 0, 200, 5000, 0, 90000),
                payrollRecord("EMP-2", 20000, 10000, 3125, 5625, 11250, 50000, 1800, 0, 200, 1000, 0, 47000)));
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1", "A", "Engineering"), emp("EMP-2", "B", "Engineering")));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.tdsReport("August", 2026);

        assertThat(textRow(resp, 3).get(2)).isEqualTo("TOTAL");
        assertThat(numericCell(resp, 3, 3)).isEqualTo(150_000.0);
        assertThat(numericCell(resp, 3, 4)).isEqualTo(1_800_000.0);
        assertThat(numericCell(resp, 3, 5)).isEqualTo(6_000.0);
        assertThat(numericCell(resp, 3, 6)).isEqualTo(72_000.0);
    }

    @Test
    @DisplayName("Reports given a run id use exactly that run, even when another run shares the month")
    void reportsByRunIdUseThatRun() throws Exception {
        UUID other = UUID.randomUUID();
        PayrollRun newer = new PayrollRun();
        newer.setId(other);
        PayrollRun wanted = new PayrollRun();
        wanted.setId(RUN);
        // the month lookup would pick the newer run; the run id must win
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("August", 2026)).thenReturn(List.of(newer, wanted));
        when(runRepo.findById(RUN)).thenReturn(Optional.of(wanted));
        when(recRepo.findByRunId(other)).thenReturn(List.of(
                payrollRecord("EMP-X", 1000, 500, 100, 100, 300, 2000, 0, 0, 0, 0, 0, 2000)));
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(
                payrollRecord("EMP-1", 40000, 20000, 6250, 11250, 22500, 100000, 1800, 0, 200, 5000, 0, 90000)));
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1", "A", "Engineering"), emp("EMP-X", "X", "Engineering")));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> pt = (ResponseEntity<byte[]>) ctrl.ptReport("August", 2026, RUN);
        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> tds = (ResponseEntity<byte[]>) ctrl.tdsReport("August", 2026, RUN);
        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> pf = (ResponseEntity<byte[]>) ctrl.pfReport("August", 2026, RUN);

        assertThat(textRow(pt, 1).get(0)).isEqualTo("EMP-1");
        assertThat(textRow(tds, 1).get(0)).isEqualTo("EMP-1");
        assertThat(textRow(pf, 1).get(0)).isEqualTo("EMP-1");
    }

    @Test
    @DisplayName("PT/TDS reports: no run with records for the period returns 404, not a blank sheet")
    void ptAndTdsReports_noDataReturns404() throws Exception {
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("January", 2026)).thenReturn(List.of());
        when(payslipRepo.findByMonthAndYear("January", 2026)).thenReturn(List.of());

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> ptResp = (ResponseEntity<byte[]>) ctrl.ptReport("January", 2026);
        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> tdsResp = (ResponseEntity<byte[]>) ctrl.tdsReport("January", 2026);

        assertThat(ptResp.getStatusCode().value()).isEqualTo(404);
        assertThat(tdsResp.getStatusCode().value()).isEqualTo(404);
    }

    @Test
    @DisplayName("RPT-006: an anomaly row (present+LOP exceeding working days) is distinguishable from a clean row")
    void anomalyRowIsColourCodedDifferentlyFromClean() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        run.setMonth("May");
        run.setYear(2026);
        when(runRepo.findFirstByMonthAndYearOrderByCreatedAtDesc("May", 2026))
                .thenReturn(Optional.of(run));
        when(empRepo.findAll()).thenReturn(List.of(
                emp("EMP-1", "Asha", "Engineering"), emp("EMP-2", "Ravi", "Sales")));
        when(attRepo.findByRunIdAndDeletedFalse(RUN)).thenReturn(List.of(
                att("EMP-1", "Asha", "Engineering", 30, 0, 5, true),   // anomaly
                att("EMP-2", "Ravi", "Sales", 20, 0, 0, false)));      // clean

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.attendanceReport(5, 2026);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(resp.getBody()))) {
            Sheet sheet = wb.getSheetAt(0);
            short anomalyColor = sheet.getRow(1).getCell(0).getCellStyle().getFillForegroundColor();
            short cleanColor   = sheet.getRow(2).getCell(0).getCellStyle().getFillForegroundColor();
            assertThat(anomalyColor).isNotEqualTo(cleanColor);
        }
    }

    // ── QA bug found 2026-08-21 (Final Phase code review): PF/PT/TDS statutory report
    // totals (and the PF report's EPS/EPF split) used to accumulate in double — the exact
    // "double for money" pattern CLAUDE.md §6.4/§15 bans, on the exact document class
    // (government filings) where it matters most. These pin BigDecimal correctness on
    // values shaped to actually drift under naive double summation (100 rows of a value
    // with a non-terminating binary fraction) and on the PF split's internal consistency.

    @Test
    @DisplayName("PT Report: totals sum exactly for 100 rows of a value that drifts under double summation")
    void ptReport_totalsAreExactAcrossManyLossyRows() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("August", 2026)).thenReturn(List.of(run));

        List<PayrollRecord> records = new java.util.ArrayList<>();
        List<Employee> employees = new java.util.ArrayList<>();
        for (int i = 0; i < 100; i++) {
            String id = "EMP-" + i;
            // 33333.37 repeated 100x is a classic double-drift shape (non-terminating
            // binary fraction); the exact BigDecimal sum is unambiguous: 3,333,337.00.
            records.add(payrollRecord(id, 0, 0, 0, 0, 0, 33333.37, 0, 0, 150, 0, 0, 0));
            employees.add(emp(id, id, "Engineering"));
        }
        when(recRepo.findByRunId(RUN)).thenReturn(records);
        when(empRepo.findAll()).thenReturn(employees);

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.ptReport("August", 2026);

        // Totals row is at index 101 (header + 100 data rows).
        assertThat(numericCell(resp, 101, 3)).isEqualTo(3_333_337.00);
        assertThat(numericCell(resp, 101, 4)).isEqualTo(15_000.00); // 150 x 100
    }

    @Test
    @DisplayName("Payroll Summary: per-column totals sum exactly for many lossy-under-double rows")
    void payrollSummary_perColumnTotalsAreExact() throws Exception {
        var settingsRepo = mock(com.ofps.repository.CompanySettingsRepository.class);
        when(settingsRepo.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());
        ReflectionTestUtils.setField(ctrl, "companySettingsRepository", settingsRepo);

        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        // Gross/Net (columns 5/11) deliberately source from the run's own KPI fields, not
        // this re-sum (RPT-003) — left null/unset here on purpose; this test only asserts
        // the columns that DO come from the row re-sum (Basic, PF, TDS).
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("August", 2026)).thenReturn(List.of(run));

        List<PayrollRecord> records = new java.util.ArrayList<>();
        List<Employee> employees = new java.util.ArrayList<>();
        for (int i = 0; i < 100; i++) {
            String id = "EMP-" + i;
            records.add(payrollRecord(id, 40000.11, 20000.11, 6250.11, 11250.11, 22500.11,
                    100000.55, 1800.11, 0, 150, 5000.11, 0.11, 90000.44));
            employees.add(emp(id, id, "Engineering"));
        }
        when(recRepo.findByRunId(RUN)).thenReturn(records);
        when(empRepo.findAll()).thenReturn(employees);

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.payrollSummary("August", 2026);

        // Company title + header take up rows 0..N; totals row is the last row of the sheet.
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(resp.getBody()))) {
            int totalsRowIdx = wb.getSheetAt(0).getLastRowNum();
            List<String> header = textRow(resp, 2);
            assertThat(numericCell(resp, totalsRowIdx, header.indexOf("Basic"))).isEqualTo(4_000_011.00);
            assertThat(numericCell(resp, totalsRowIdx, header.indexOf("PF"))).isEqualTo(180_011.00);
            assertThat(numericCell(resp, totalsRowIdx, header.indexOf("TDS"))).isEqualTo(500_011.00);
        }
    }

    // ── Compensation: what a bonus, a performance allowance or arrears paid is visible, and every row adds up ──

    @Test
    @DisplayName("Payroll Summary: a payment from Compensation has its own columns, so every row's earnings add up to Gross and Gross less deductions is Net")
    void payrollSummary_showsWhatCompensationPaid_andEveryRowAddsUp() throws Exception {
        var settingsRepo = mock(com.ofps.repository.CompanySettingsRepository.class);
        when(settingsRepo.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());
        ReflectionTestUtils.setField(ctrl, "companySettingsRepository", settingsRepo);

        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("October", 2026)).thenReturn(List.of(run));
        // EMP-1: a whole month at the new pay (93,500) plus 1,66,321 of arrears; EMP-2: a 1,000 spot award; EMP-3: a 5,000 quarterly
        // allowance; EMP-4: nothing extra (the old shape of a row must still add up)
        PayrollRecord withArrears = payrollRecord("EMP-1", 37400, 18700, 5844, 10519, 21037, 259821, 1800, 0, 200, 63514, 0, 194307);
        withArrears.setArrears(BigDecimal.valueOf(166321));
        PayrollRecord withBonus = payrollRecord("EMP-2", 24000, 12000, 3750, 6750, 13500, 61000, 1800, 0, 200, 0, 0, 59000);
        withBonus.setBonus(BigDecimal.valueOf(1000));
        PayrollRecord withAllowance = payrollRecord("EMP-3", 32000, 16000, 5000, 9000, 18000, 85000, 1800, 0, 200, 0, 0, 83000);
        withAllowance.setPerformanceAllowance(BigDecimal.valueOf(5000));
        PayrollRecord plain = payrollRecord("EMP-4", 32000, 16000, 5000, 9000, 18000, 80000, 1800, 0, 200, 0, 0, 78000);
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(withArrears, withBonus, withAllowance, plain));
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1", "Rahul", "HR"), emp("EMP-2", "Asha", "Engineering"),
                emp("EMP-3", "Ravi", "Finance"), emp("EMP-4", "Neel", "Sales")));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.payrollSummary("October", 2026);

        List<String> header = textRow(resp, 2);
        List<String> earnings = List.of("Basic", "HRA", "Medical", "Conveyance", "Special", "Perf. Allowance", "Arrears", "Bonus");
        List<String> deductions = List.of("PF", "ESI", "PT", "TDS", "LOP");
        assertThat(numericCell(resp, 3, header.indexOf("Arrears"))).isEqualTo(166_321.0);
        assertThat(numericCell(resp, 4, header.indexOf("Bonus"))).isEqualTo(1_000.0);
        assertThat(numericCell(resp, 5, header.indexOf("Perf. Allowance"))).isEqualTo(5_000.0);
        for (int row = 3; row <= 6; row++) {                       // letterhead 0-1, header 2, data 3-6, totals 7
            double earned = 0;
            for (String column : earnings) earned += numericCell(resp, row, header.indexOf(column));
            double deducted = 0;
            for (String column : deductions) deducted += numericCell(resp, row, header.indexOf(column));
            double gross = numericCell(resp, row, header.indexOf("Gross"));
            assertThat(earned).as("row " + row + ": the earnings columns add up to Gross").isEqualTo(gross);
            assertThat(gross - deducted).as("row " + row + ": Gross less deductions is Net")
                    .isEqualTo(numericCell(resp, row, header.indexOf("Net Pay")));
        }
        assertThat(numericCell(resp, 7, header.indexOf("Arrears"))).as("totals row").isEqualTo(166_321.0);
        assertThat(numericCell(resp, 7, header.indexOf("Bonus"))).isEqualTo(1_000.0);
        assertThat(numericCell(resp, 7, header.indexOf("Perf. Allowance"))).isEqualTo(5_000.0);
    }

    @Test
    @DisplayName("Payroll Summary: when it is read from the payslips (no run has records) the payment columns come from the payslip")
    void payrollSummary_payslipFallbackCarriesThePaymentColumns() throws Exception {
        var settingsRepo = mock(com.ofps.repository.CompanySettingsRepository.class);
        when(settingsRepo.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());
        ReflectionTestUtils.setField(ctrl, "companySettingsRepository", settingsRepo);
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("October", 2026)).thenReturn(List.of());
        com.ofps.model.Payslip slip = new com.ofps.model.Payslip();
        slip.setEmployeeId("EMP-1");
        slip.setEmployeeName("Rahul");
        slip.setBasicSalary(BigDecimal.valueOf(37400));
        slip.setArrears(BigDecimal.valueOf(166321));
        slip.setBonus(BigDecimal.valueOf(2000));
        slip.setPerformanceAllowance(BigDecimal.valueOf(1500));
        slip.setGrossSalary(BigDecimal.valueOf(207221));
        slip.setNetSalary(BigDecimal.valueOf(205221));
        when(payslipRepo.findByMonthAndYear("October", 2026)).thenReturn(List.of(slip));
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1", "Rahul", "HR")));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.payrollSummary("October", 2026);

        List<String> header = textRow(resp, 2);
        assertThat(numericCell(resp, 3, header.indexOf("Arrears"))).isEqualTo(166_321.0);
        assertThat(numericCell(resp, 3, header.indexOf("Bonus"))).isEqualTo(2_000.0);
        assertThat(numericCell(resp, 3, header.indexOf("Perf. Allowance"))).isEqualTo(1_500.0);
    }

    @Test
    @DisplayName("PF Report: EPS + Employer EPF always reconciles exactly to Employer Total (no leftover paise from independent rounding)")
    void pfReport_epsAndErEpfReconcileExactlyToErTotal() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("May", 2026)).thenReturn(List.of(run));
        // Basic above the ₹15,000 PF-wage cap, and a PF figure the real engine would produce
        // (nearest-rupee, per Money.java's documented policy) — the split must still be
        // internally consistent to the rupee.
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(
                payrollRecord("EMP-1", 40000, 20000, 6250, 11250, 22500, 100000, 1800, 0, 200, 5000, 0, 90000)));
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1", "Asha", "Engineering")));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.pfReport("May", 2026);

        double eps     = numericCell(resp, 1, 6);
        double erEpf   = numericCell(resp, 1, 7);
        double erTotal = numericCell(resp, 1, 8);
        assertThat(eps + erEpf).isEqualTo(erTotal);
        assertThat(eps).isEqualTo(1250);   // 8.33% of the ₹15,000 ceiling, half a rupee up; not 8%
        assertThat(erEpf).isEqualTo(550);  // the rest of the employer's 12% (₹1,800)
    }

    @Test
    @DisplayName("PF Report: below the ceiling the employer's share is still 8.33% EPS and the rest EPF")
    void pfReport_epsIsEightPointThreeThreePercentBelowTheCeiling() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("May", 2026)).thenReturn(List.of(run));
        // Basic ₹12,000: employee PF 12% = ₹1,440; EPS 8.33% = ₹999.60, so ₹1,000; EPF = ₹440.
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(
                payrollRecord("EMP-1", 12000, 6000, 1350, 750, 2700, 30000, 1440, 0, 200, 0, 0, 28360)));
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1", "Asha", "Engineering")));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.pfReport("May", 2026);

        assertThat(numericCell(resp, 1, 4)).isEqualTo(12000.0);   // PF wage
        assertThat(numericCell(resp, 1, 6)).isEqualTo(1000.0);    // EPS
        assertThat(numericCell(resp, 1, 7)).isEqualTo(440.0);     // EPF
        assertThat(numericCell(resp, 1, 8)).isEqualTo(1440.0);    // employer total
    }

    @Test
    @DisplayName("PF Report: employees with zero PF deduction (e.g. probationers or interns) are excluded from the report")
    void pfReport_skipsEmployeesWithZeroPfDeduction() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("May", 2026)).thenReturn(List.of(run));
        // EMP-1 has 1800 PF, EMP-2 has 0 PF (probation exempt)
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(
                payrollRecord("EMP-1", 40000, 20000, 6250, 11250, 22500, 100000, 1800, 0, 200, 5000, 0, 90000),
                payrollRecord("EMP-2", 16667, 6667, 3333, 1875, 4792, 16667, 0, 0, 150, 0, 0, 16517)));
        when(empRepo.findAll()).thenReturn(List.of(
                emp("EMP-1", "Asha", "Engineering"),
                emp("EMP-2", "Manisha", "Engineering")));

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.pfReport("May", 2026);

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        // Row 1 should be EMP-1, and Row 2 should be TOTAL (no row for EMP-2)
        assertThat(textRow(resp, 1).get(0)).isEqualTo("EMP-1");
        assertThat(textRow(resp, 2).get(2)).isEqualTo("TOTAL");
    }

    @Test
    @DisplayName("PF Report: interns/probationers exempt from PF are excluded even if stored record has PF")
    void pfReport_skipsEmployeesExemptFromPfEvenIfStoredRecordHasPf() throws Exception {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        when(runRepo.findByMonthAndYearOrderByCreatedAtDesc("September", 2026)).thenReturn(List.of(run));
        // EMP-1 has 1800 PF, EMP-2 (Manisha) has 720 PF stored in historical record
        when(recRepo.findByRunId(RUN)).thenReturn(List.of(
                payrollRecord("EMP-1", 40000, 20000, 6250, 11250, 22500, 100000, 1800, 0, 200, 5000, 0, 90000),
                payrollRecord("EMP-2026-001", 6000, 3000, 1687, 937, 3376, 15000, 720, 0, 0, 0, 0, 13796)));

        Employee regular = emp("EMP-1", "Asha", "Engineering");
        Employee manisha = emp("EMP-2026-001", "Manisha Bathala", "Engineering");
        manisha.setEmploymentType("Intern");
        manisha.setDesignation("Intern");
        manisha.setStatus("Active");
        manisha.setProbationEndDate(java.time.LocalDate.of(2027, 2, 1));

        when(empRepo.findAll()).thenReturn(List.of(regular, manisha));
        when(payrollService.isPfDeductible(manisha, 9, 2026)).thenReturn(false);

        @SuppressWarnings("unchecked")
        ResponseEntity<byte[]> resp = (ResponseEntity<byte[]>) ctrl.pfReport("September", 2026);

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        // Row 1 should be EMP-1, and Row 2 should be TOTAL (Manisha EMP-2026-001 excluded)
        assertThat(textRow(resp, 1).get(0)).isEqualTo("EMP-1");
        assertThat(textRow(resp, 2).get(2)).isEqualTo("TOTAL");
    }
}

