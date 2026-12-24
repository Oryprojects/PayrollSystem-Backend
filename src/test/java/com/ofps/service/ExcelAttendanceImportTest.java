package com.ofps.service;

import com.ofps.dto.payroll.AttendanceSyncResultDTO;
import com.ofps.dto.payroll.ExcelImportResultDTO;
import com.ofps.model.AttendanceRecord;
import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollAuditLogRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PtSlabRepository;
import com.ofps.repository.SalaryComponentRepository;
import com.ofps.repository.TaxDeclarationRepository;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Excel attendance FALLBACK (requirement 3). Header-driven parse, up-front validation,
 * all-or-nothing import to canonical PayrollAttendanceRecord, plus source-parity with the
 * HRMS model through the real payroll engine. Pure unit tests (no Spring/DB).
 */
class ExcelAttendanceImportTest {

    private static final UUID RUN = UUID.randomUUID();

    private PayrollAttendanceSyncService svc;
    private PayrollRunService runService;
    private PayrollAttendanceRecordRepository attRepo;
    private EmployeeRepository empRepo;
    private PayrollAuditLogRepository auditRepo;
    private AttendanceRecordRepository legacyRepo;
    private AttendanceSyncService attendanceSyncService;

    private final String[] HEADERS = {"Employee Code", "Employee Name", "Working Days", "Present Days", "LOP Days"};

    @BeforeEach
    void setUp() {
        runService = mock(PayrollRunService.class);
        attRepo    = mock(PayrollAttendanceRecordRepository.class);
        empRepo    = mock(EmployeeRepository.class);
        auditRepo  = mock(PayrollAuditLogRepository.class);

        legacyRepo = mock(AttendanceRecordRepository.class);
        attendanceSyncService = mock(AttendanceSyncService.class);

        svc = new PayrollAttendanceSyncService();
        ReflectionTestUtils.setField(svc, "payrollRunService", runService);
        ReflectionTestUtils.setField(svc, "payrollAttendanceRepo", attRepo);
        ReflectionTestUtils.setField(svc, "payrollAttendanceDayRepo", mock(com.ofps.repository.PayrollAttendanceDayRepository.class));
        ReflectionTestUtils.setField(svc, "legacyAttendanceRepo", legacyRepo);
        ReflectionTestUtils.setField(svc, "employeeRepository", empRepo);
        ReflectionTestUtils.setField(svc, "auditLogRepository", auditRepo);
        ReflectionTestUtils.setField(svc, "attendanceSyncService", attendanceSyncService);

        when(attRepo.save(any(PayrollAttendanceRecord.class))).thenAnswer(i -> i.getArgument(0));
        when(runService.transitionStatus(any(), any(), any(), any(), any())).thenReturn(null);
    }

    private PayrollRun run(PayrollRunStatus status) {
        PayrollRun r = new PayrollRun();
        r.setId(RUN);
        r.setStatus(status);
        r.setMonth("June");
        r.setYear(2026);
        r.setCycleStart(LocalDate.of(2026, 5, 21));   // 21→20 window (change-set 5)
        r.setCycleEnd(LocalDate.of(2026, 6, 20));
        return r;
    }

    private Employee emp(String id, String name) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(name);
        e.setStatus("Active");
        return e;
    }

    /**
     * The run both lookups find. The syncs read it with a row lock first ({@code getActiveRunForUpdate}, so two uploads for one run
     * cannot interleave) and again afterwards ({@code getActiveRun}) for the result they return.
     */
    private void runIs(PayrollRun r) {
        when(runService.getActiveRun(RUN)).thenReturn(r);
        when(runService.getActiveRunForUpdate(RUN)).thenReturn(r);
    }

    private void activeRun(PayrollRunStatus status, Employee... employees) {
        PayrollRun r = run(status);
        when(runService.getActiveRun(RUN)).thenReturn(r);
        when(runService.getActiveRunForUpdate(RUN)).thenReturn(r);
        when(empRepo.findAll())
                .thenReturn(List.of(employees));
    }

    /** Build an .xlsx with the given header row + data rows (Integer cells stay numeric). */
    private MultipartFile xlsx(String[] headers, Object[][] rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance");
            Row h = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) h.createCell(i).setCellValue(headers[i]);
            for (int r = 0; r < rows.length; r++) {
                Row row = sheet.createRow(r + 1);
                for (int c = 0; c < rows[r].length; c++) {
                    Cell cell = row.createCell(c);
                    Object v = rows[r][c];
                    if (v instanceof Integer n) cell.setCellValue(n);
                    else if (v != null) cell.setCellValue(v.toString());
                }
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            wb.write(baos);
            return new MockMultipartFile("file", "att.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", baos.toByteArray());
        }
    }

    // ── Happy path ───────────────────────────────────────────────────────────────
    @Test
    @DisplayName("valid .xlsx → canonical records for the period; one per employee")
    void validImport() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"), emp("EMP-2", "Ravi"));
        MultipartFile f = xlsx(HEADERS, new Object[][]{
                {"EMP-1", "Asha", 22, 20, 2},
                {"EMP-2", "Ravi", 22, 22, 0},
        });

        ExcelImportResultDTO res = svc.importAttendanceFromExcel(RUN, f, "hr");

        assertThat(res.isAccepted()).isTrue();
        assertThat(res.getImported()).isEqualTo(2);
        assertThat(res.getRows()).allMatch(ExcelImportResultDTO.RowResult::isOk);

        verify(attRepo).deleteByRunId(RUN);   // idempotent replace
        ArgumentCaptor<PayrollAttendanceRecord> cap = ArgumentCaptor.forClass(PayrollAttendanceRecord.class);
        verify(attRepo, times(2)).save(cap.capture());
        PayrollAttendanceRecord r1 = cap.getAllValues().stream()
                .filter(r -> r.getEmployeeId().equals("EMP-1")).findFirst().orElseThrow();
        assertThat(r1.getTotalWorkingDays()).isEqualTo(22);
        assertThat(r1.getPresentDays()).isEqualTo(20);
        assertThat(r1.getLopDays()).isEqualTo(2);
        assertThat(r1.getSyncSource()).isEqualTo("EXCEL");
        // Sync must NOT transition the run — it stays in DRAFT until explicitly locked
        verify(runService, never()).transitionStatus(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("a mid-cycle joiner has week offs and working days from the joining date only")
    void summaryImportCountsAJoinerFromTheJoiningDate() throws Exception {
        Employee joiner = emp("EMP-1", "Asha");
        joiner.setJoinDate(LocalDate.of(2026, 6, 8));   // cycle 21 May - 20 Jun
        activeRun(PayrollRunStatus.DRAFT, joiner);
        MultipartFile f = xlsx(HEADERS, new Object[][]{ {"EMP-1", "Asha", 22, 10, 0} });

        assertThat(svc.importAttendanceFromExcel(RUN, f, "hr").isAccepted()).isTrue();

        ArgumentCaptor<PayrollAttendanceRecord> cap = ArgumentCaptor.forClass(PayrollAttendanceRecord.class);
        verify(attRepo).save(cap.capture());
        assertThat(cap.getValue().getWeekOffDays()).isEqualTo(3);        // 13, 14 and 20 June; not the 8 of the whole cycle
        assertThat(cap.getValue().getTotalWorkingDays()).isEqualTo(10);
        assertThat(cap.getValue().getAbsentDays()).isZero();
    }

    @Test
    @DisplayName("column order does not matter (header-driven)")
    void reorderedColumnsStillParse() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        String[] reordered = {"LOP Days", "Employee Code", "Present Days", "Working Days"};
        MultipartFile f = xlsx(reordered, new Object[][]{ {2, "EMP-1", 20, 22} });

        ExcelImportResultDTO res = svc.importAttendanceFromExcel(RUN, f, "hr");

        assertThat(res.isAccepted()).isTrue();
        ArgumentCaptor<PayrollAttendanceRecord> cap = ArgumentCaptor.forClass(PayrollAttendanceRecord.class);
        verify(attRepo).save(cap.capture());
        assertThat(cap.getValue().getLopDays()).isEqualTo(2);
        assertThat(cap.getValue().getPresentDays()).isEqualTo(20);
    }

    @Test
    @DisplayName("missing required header → rejected, nothing imported")
    void missingHeaderRejected() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        String[] noLop = {"Employee Code", "Employee Name", "Working Days", "Present Days"};
        MultipartFile f = xlsx(noLop, new Object[][]{ {"EMP-1", "Asha", 22, 20} });

        ExcelImportResultDTO res = svc.importAttendanceFromExcel(RUN, f, "hr");

        assertThat(res.isAccepted()).isFalse();
        assertThat(res.getErrors()).anyMatch(e -> e.contains("LOP Days"));
        verify(attRepo, never()).save(any());
        verify(attRepo, never()).deleteByRunId(any());
    }

    // ── Validation (each blocking error rejects the whole upload) ────────────────
    @Test
    @DisplayName("unknown employee code is flagged → rejected")
    void unknownCodeFlagged() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        MultipartFile f = xlsx(HEADERS, new Object[][]{
                {"EMP-1", "Asha", 22, 20, 2},
                {"EMP-X", "Ghost", 22, 22, 0},
        });

        ExcelImportResultDTO res = svc.importAttendanceFromExcel(RUN, f, "hr");

        assertThat(res.isAccepted()).isFalse();
        ExcelImportResultDTO.RowResult ghost = res.getRows().stream()
                .filter(r -> "EMP-X".equals(r.getEmployeeCode())).findFirst().orElseThrow();
        assertThat(ghost.isOk()).isFalse();
        assertThat(ghost.getMessages()).anyMatch(m -> m.contains("Unknown"));
        verify(attRepo, never()).save(any());
    }

    @Test
    @DisplayName("LOP > period working days is rejected")
    void lopExceedsPeriodRejected() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        MultipartFile f = xlsx(HEADERS, new Object[][]{ {"EMP-1", "Asha", 22, 0, 99} });

        ExcelImportResultDTO res = svc.importAttendanceFromExcel(RUN, f, "hr");

        assertThat(res.isAccepted()).isFalse();
        assertThat(res.getRows().get(0).getMessages()).anyMatch(m -> m.contains("LOP Days"));
        verify(attRepo, never()).save(any());
    }

    @Test
    @DisplayName("negative value is rejected")
    void negativeRejected() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        MultipartFile f = xlsx(HEADERS, new Object[][]{ {"EMP-1", "Asha", 22, -1, 2} });

        ExcelImportResultDTO res = svc.importAttendanceFromExcel(RUN, f, "hr");

        assertThat(res.isAccepted()).isFalse();
        assertThat(res.getRows().get(0).getMessages()).anyMatch(m -> m.toLowerCase().contains("negative"));
        verify(attRepo, never()).save(any());
    }

    @Test
    @DisplayName("duplicate employee row is flagged")
    void duplicateRowFlagged() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        MultipartFile f = xlsx(HEADERS, new Object[][]{
                {"EMP-1", "Asha", 22, 20, 2},
                {"EMP-1", "Asha", 22, 18, 4},
        });

        ExcelImportResultDTO res = svc.importAttendanceFromExcel(RUN, f, "hr");

        assertThat(res.isAccepted()).isFalse();
        assertThat(res.getRows()).anyMatch(r -> r.getMessages().stream().anyMatch(m -> m.contains("Duplicate")));
        verify(attRepo, never()).save(any());
    }

    @Test
    @DisplayName("an employee in the run missing from the file is flagged (never silently zeroed)")
    void missingEmployeeFlagged() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"), emp("EMP-2", "Ravi"));
        MultipartFile f = xlsx(HEADERS, new Object[][]{ {"EMP-1", "Asha", 22, 20, 2} }); // EMP-2 absent

        ExcelImportResultDTO res = svc.importAttendanceFromExcel(RUN, f, "hr");

        assertThat(res.isAccepted()).isFalse();
        assertThat(res.getErrors()).anyMatch(e -> e.contains("EMP-2"));
        verify(attRepo, never()).save(any());
    }

    @Test
    @DisplayName("reject-on-failure: a file with any blocking error imports NOTHING")
    void rejectImportsNothing() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"), emp("EMP-2", "Ravi"));
        // EMP-2 has a negative; whole upload must be rejected
        MultipartFile f = xlsx(HEADERS, new Object[][]{
                {"EMP-1", "Asha", 22, 20, 2},
                {"EMP-2", "Ravi", 22, -5, 0},
        });

        ExcelImportResultDTO res = svc.importAttendanceFromExcel(RUN, f, "hr");

        assertThat(res.isAccepted()).isFalse();
        assertThat(res.getImported()).isZero();
        verify(attRepo, never()).save(any());
        verify(attRepo, never()).deleteByRunId(any());
        verify(runService, never()).transitionStatus(any(), any(), any(), any(), any());
    }

    // ── Gate ──────────────────────────────────────────────────────────────────────
    @Test
    @DisplayName("upload is rejected for a PAID (terminal) run")
    void paidRunRejected() throws Exception {
        activeRun(PayrollRunStatus.PAID, emp("EMP-1", "Asha"));
        MultipartFile f = xlsx(HEADERS, new Object[][]{ {"EMP-1", "Asha", 22, 20, 2} });

        assertThatThrownBy(() -> svc.importAttendanceFromExcel(RUN, f, "hr"))
                .isInstanceOf(IllegalStateException.class);
        verify(attRepo, never()).save(any());
    }

    // ── Idempotency ────────────────────────────────────────────────────────────────
    @Test
    @DisplayName("re-upload before lock replaces the period's attendance")
    void reUploadReplaces() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        MultipartFile f = xlsx(HEADERS, new Object[][]{ {"EMP-1", "Asha", 22, 19, 3} });

        ExcelImportResultDTO res = svc.importAttendanceFromExcel(RUN, f, "hr");

        assertThat(res.isAccepted()).isTrue();
        verify(attRepo).deleteByRunId(RUN);          // existing period attendance cleared first
        verify(attRepo, times(1)).save(any());
    }

    // ── QA regression RUN-007: stale rows must not survive a day-wise upload ─────
    @Test
    @DisplayName("day-wise upload replaces ALL previous records — a stale HRMS row never survives")
    void dayWiseUpload_clearsStaleRecordsFromEarlierSync() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"), emp("EMP-2", "Ravi"));

        // In-memory store simulating the run's attendance table, pre-seeded with a STALE
        // record from an earlier HRMS/stub sync for an employee who is no longer active
        // (the extra "EMP008 / HRMS" row the testers saw in the Attendance Records table).
        List<PayrollAttendanceRecord> store = new ArrayList<>();
        PayrollAttendanceRecord stale = new PayrollAttendanceRecord();
        stale.setRunId(RUN);
        stale.setEmployeeId("EMP-STALE");
        stale.setSyncSource("HRMS");
        store.add(stale);

        org.mockito.Mockito.doAnswer(i -> { store.removeIf(r -> RUN.equals(r.getRunId())); return null; })
                .when(attRepo).deleteByRunId(RUN);
        when(attRepo.save(any(PayrollAttendanceRecord.class)))
                .thenAnswer(i -> { store.add(i.getArgument(0)); return i.getArgument(0); });
        when(attRepo.findByRunId(RUN)).thenAnswer(i -> new ArrayList<>(store));
        when(attRepo.findByRunIdAndEmployeeId(any(), anyString()))
                .thenAnswer(i -> store.stream()
                        .filter(r -> i.getArgument(1).equals(r.getEmployeeId())).findFirst());

        // Day-wise template file (the wizard's Excel Fallback contract): "Emp Code" header +
        // one bare day-number column per cycle day (21 May → 20 Jun 2026 = 31 days).
        MultipartFile f = dayWiseXlsx(31, new String[]{"EMP-1", "EMP-2"});

        svc.syncFromXlUpload(RUN, f, "admin");

        verify(attRepo).deleteByRunId(RUN); // full replace, same semantics as the HRMS path
        assertThat(store).extracting(PayrollAttendanceRecord::getEmployeeId)
                .containsExactlyInAnyOrder("EMP-1", "EMP-2"); // stale EMP-STALE row is gone
        assertThat(store).allMatch(r -> "EXCEL_UPLOAD".equals(r.getSyncSource()));
    }

    /** Day-wise upload file: "Emp Code" + {days} bare day-number columns, all days 'P'/'WO'. */
    private MultipartFile dayWiseXlsx(int days, String[] empCodes) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance");
            Row h = sheet.createRow(0);
            h.createCell(0).setCellValue("Emp Code");
            for (int d = 0; d < days; d++) {
                // Cycle 21 May → 20 Jun: day-of-month labels 21..31 then 1..20
                int label = d < 11 ? 21 + d : d - 10;
                h.createCell(d + 1).setCellValue(String.valueOf(label));
            }
            // Cycle marker — required since the RUN-008 fix; matches run()'s cycle.
            h.createCell(days + 5).setCellValue("CYCLE:2026-05-21:2026-06-20");
            for (int r = 0; r < empCodes.length; r++) {
                Row row = sheet.createRow(r + 1);
                row.createCell(0).setCellValue(empCodes[r]);
                for (int d = 0; d < days; d++) {
                    row.createCell(d + 1).setCellValue(d < 20 ? "P" : "WO");
                }
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            wb.write(baos);
            return new MockMultipartFile("file", "daywise.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", baos.toByteArray());
        }
    }

    // ── SOURCE PARITY: Excel == API model through the payroll engine ─────────────
    @Test
    @DisplayName("attendance via Excel yields the same payroll computation as via the API model")
    void sourceParityWithApiModel() throws Exception {
        // 1) Import via Excel → capture the canonical record.
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        MultipartFile f = xlsx(HEADERS, new Object[][]{ {"EMP-1", "Asha", 22, 20, 2} });
        svc.importAttendanceFromExcel(RUN, f, "hr");
        ArgumentCaptor<PayrollAttendanceRecord> cap = ArgumentCaptor.forClass(PayrollAttendanceRecord.class);
        verify(attRepo).save(cap.capture());
        PayrollAttendanceRecord excelAtt = cap.getValue();

        // 2) The same attendance as the HRMS/API model would have written.
        PayrollAttendanceRecord apiAtt = new PayrollAttendanceRecord();
        apiAtt.setEmployeeId("EMP-1");
        apiAtt.setTotalWorkingDays(22);
        apiAtt.setPresentDays(20.0);
        apiAtt.setLopDays(2.0);
        apiAtt.setSyncSource("HRMS");

        // 3) Run the SAME payroll engine over both records.
        PayrollComputationService comp = engineFor("EMP-1", 86000.0);
        PayrollRun run = run(PayrollRunStatus.PROCESSING);
        PayrollRecord fromExcel = comp.computeRecord(run, excelAtt, "CALENDAR_DAYS", 31);
        PayrollRecord fromApi   = comp.computeRecord(run, apiAtt,   "CALENDAR_DAYS", 31);

        assertThat(fromExcel.getNetPay()).isEqualByComparingTo(fromApi.getNetPay());
        assertThat(fromExcel.getLopAmount()).isEqualByComparingTo(fromApi.getLopAmount());
        assertThat(fromExcel.getTotalDeductions()).isEqualByComparingTo(fromApi.getTotalDeductions());
        // 86000 is the monthly gross (annualCtc = 86000×12 per the real data contract), cycle
        // is June (30 calendar days) → LOP = 86000/30×2 = 5733.33 -> 5733 (whole rupee), identical for both sources.
        // NOTE: this test's PayrollService double never gets a `lopCalculator` injected
        // (see engineFor() below), so computeCore() falls back to the raw monthCalendarDays
        // param here rather than going through the real LopCalculator — the 2026-09-02
        // cycle-days divisor change does NOT apply to this specific test double.
        assertThat(fromExcel.getLopAmount()).isEqualByComparingTo("5733.00");
    }

    // ── HRMS contract: Absent = PAID LEAVE, only explicit LOP reduces pay ────────
    @Test
    @DisplayName("API sync: Absent is PAID LEAVE (not LOP); only explicit LOP + half-days cut pay")
    void apiSync_absentIsPaidLeave_notLop() {
        PayrollRun r = run(PayrollRunStatus.DRAFT);
        when(runService.getActiveRun(RUN)).thenReturn(r);
        when(runService.getActiveRunForUpdate(RUN)).thenReturn(r);
        when(empRepo.findAll())
                .thenReturn(List.of(emp("EMP-1", "Asha")));
        when(attendanceSyncService.syncFromHrms(r.getCycleStart(), r.getCycleEnd()))
                .thenReturn(Map.of("success", true));

        // 20 Present · 2 Absent (allocated paid leave) · 1 explicit LOP · 1 Half Day
        List<AttendanceRecord> days = new ArrayList<>();
        for (int i = 0; i < 20; i++) days.add(att("Present"));
        days.add(att("Absent"));
        days.add(att("Absent"));
        days.add(att("LOP"));
        days.add(att("Half Day"));
        when(legacyRepo.findByDateRange(r.getCycleStart(), r.getCycleEnd())).thenReturn(days);
        when(legacyRepo.findByEmployeeIdAndAttendanceDateBetween("EMP-1", r.getCycleStart(), r.getCycleEnd()))
                .thenReturn(days);

        svc.syncFromHrms(RUN, "hr");

        ArgumentCaptor<PayrollAttendanceRecord> cap = ArgumentCaptor.forClass(PayrollAttendanceRecord.class);
        verify(attRepo).save(cap.capture());
        PayrollAttendanceRecord rec = cap.getValue();
        // LOP = explicit LOP (1) + half-day×0.5 (0.5) = 1.5. The 2 Absents are PAID LEAVE
        // and must NOT inflate LOP (pre-fix bug counted them as LOP → wrongful salary cut).
        // Found 2026-09-11: the half-day used to integer-divide (1/2=0, dropped entirely
        // from both present and LOP) instead of splitting 0.5/0.5 — fixed to never round
        // or skip a half-day's fractional contribution.
        assertThat(rec.getLopDays()).isEqualTo(1.5);
        assertThat(rec.getAbsentDays()).isEqualTo(2.0);   // paid leave: tracked, but never deducted
        assertThat(rec.getPresentDays()).isEqualTo(20.5);
    }

    // ── Day-type breakdown: month days, week-offs, holidays, pay/deduction days ──
    @Test
    @DisplayName("day-wise upload records the full day breakdown + derived pay/deduction days")
    void dayWiseUpload_populatesDayBreakdown() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));

        List<PayrollAttendanceRecord> store = new ArrayList<>();
        org.mockito.Mockito.doAnswer(i -> { store.removeIf(r -> RUN.equals(r.getRunId())); return null; })
                .when(attRepo).deleteByRunId(RUN);
        when(attRepo.save(any(PayrollAttendanceRecord.class)))
                .thenAnswer(i -> { store.add(i.getArgument(0)); return i.getArgument(0); });
        when(attRepo.findByRunId(RUN)).thenAnswer(i -> new ArrayList<>(store));
        when(attRepo.findByRunIdAndEmployeeId(any(), anyString()))
                .thenAnswer(i -> store.stream()
                        .filter(r -> i.getArgument(1).equals(r.getEmployeeId())).findFirst());

        // 31-day cycle: 20 Present · 2 LOP · 2 public holidays · 7 week-offs = 31.
        String[] codes = new String[31];
        for (int d = 0; d < 31; d++) {
            if (d < 20)      codes[d] = "P";
            else if (d < 22) codes[d] = "LOP";
            else if (d < 24) codes[d] = "PH";
            else             codes[d] = "WO";
        }
        MultipartFile f = dayWiseXlsxCoded(codes, "EMP-1");

        svc.syncFromXlUpload(RUN, f, "admin");

        PayrollAttendanceRecord rec = store.stream()
                .filter(r -> "EMP-1".equals(r.getEmployeeId())).findFirst().orElseThrow();
        // The fixture run is "June 2026" (30 calendar days) with a 31-DAY CYCLE SPAN
        // (May 21 - Jun 20). Per the 2026-09-11 product decision (see the "Month Days" comment
        // in PayrollAttendanceSyncService / AttendanceTemplateController), totalMonthDays is the
        // CYCLE SPAN the file covers (31), not the calendar month (30). It is display-only; the
        // real LOP divisor stays YearMonth.lengthOfMonth() via LopCalculator. This test used to
        // expect 30 (the 2026-08-21 rule that the decision reversed).
        assertThat(rec.getTotalMonthDays()).isEqualTo(31);
        assertThat(rec.getPresentDays()).isEqualTo(20);
        assertThat(rec.getLopDays()).isEqualTo(2);
        assertThat(rec.getPublicHolidayDays()).isEqualTo(2);
        assertThat(rec.getWeekOffDays()).isEqualTo(7);
        // Derived (display-only): pay days = month days (cycle span, 31) − LOP; deduction days = LOP.
        assertThat(rec.getPayDays()).isEqualTo(29);
        assertThat(rec.getDeductionDays()).isEqualTo(2);
    }

    // ── Found 2026-09-11: a lone half-day ("HL") in the day-wise template rounded UP
    // independently on BOTH sides (present AND LOP), double-crediting a single half-day
    // as a full present day AND a full LOP day — overcharging the employee's pay by an
    // extra half-day's LOP. Fixed to split exactly 0.5/0.5, never rounded or dropped.
    @Test
    @DisplayName("day-wise upload: a lone half-day splits exactly 0.5 present / 0.5 LOP, never rounds up")
    void dayWiseUpload_loneHalfDay_splitsExactlyInHalf() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));

        List<PayrollAttendanceRecord> store = new ArrayList<>();
        org.mockito.Mockito.doAnswer(i -> { store.removeIf(r -> RUN.equals(r.getRunId())); return null; })
                .when(attRepo).deleteByRunId(RUN);
        when(attRepo.save(any(PayrollAttendanceRecord.class)))
                .thenAnswer(i -> { store.add(i.getArgument(0)); return i.getArgument(0); });
        when(attRepo.findByRunId(RUN)).thenAnswer(i -> new ArrayList<>(store));
        when(attRepo.findByRunIdAndEmployeeId(any(), anyString()))
                .thenAnswer(i -> store.stream()
                        .filter(r -> i.getArgument(1).equals(r.getEmployeeId())).findFirst());

        // 31-day cycle: 20 Present · 1 Half Day · 2 explicit LOP · 1 public holiday · 7 week-offs = 31.
        String[] codes = new String[31];
        for (int d = 0; d < 31; d++) {
            if (d < 20)      codes[d] = "P";
            else if (d < 21) codes[d] = "HL";
            else if (d < 23) codes[d] = "LOP";
            else if (d < 24) codes[d] = "PH";
            else             codes[d] = "WO";
        }
        MultipartFile f = dayWiseXlsxCoded(codes, "EMP-1");

        svc.syncFromXlUpload(RUN, f, "admin");

        PayrollAttendanceRecord rec = store.stream()
                .filter(r -> "EMP-1".equals(r.getEmployeeId())).findFirst().orElseThrow();
        // present = 20 + 0.5×1 = 20.5; lop = 2 (explicit) + 0.5×1 = 2.5 — the half-day's
        // single day of pay-impact must appear exactly ONCE across present+lop, not twice.
        assertThat(rec.getPresentDays()).isEqualTo(20.5);
        assertThat(rec.getLopDays()).isEqualTo(2.5);
        assertThat(rec.getPresentDays() + rec.getLopDays()).isEqualTo(23.0);
    }

    // ── Two kinds of half-day (owner, 2026-10-01): HL = other half LOP (pay reduced by half a day),
    //    HP = other half PAID LEAVE (no deduction). Both are 0.5 present.
    private PayrollAttendanceRecord importCodedRow(String[] codes) throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        List<PayrollAttendanceRecord> store = new ArrayList<>();
        org.mockito.Mockito.doAnswer(i -> { store.removeIf(r -> RUN.equals(r.getRunId())); return null; })
                .when(attRepo).deleteByRunId(RUN);
        when(attRepo.save(any(PayrollAttendanceRecord.class)))
                .thenAnswer(i -> { store.add(i.getArgument(0)); return i.getArgument(0); });
        when(attRepo.findByRunId(RUN)).thenAnswer(i -> new ArrayList<>(store));
        when(attRepo.findByRunIdAndEmployeeId(any(), anyString()))
                .thenAnswer(i -> store.stream()
                        .filter(r -> i.getArgument(1).equals(r.getEmployeeId())).findFirst());
        svc.syncFromXlUpload(RUN, dayWiseXlsxCoded(codes, "EMP-1"), "admin");
        return store.stream().filter(r -> "EMP-1".equals(r.getEmployeeId())).findFirst().orElseThrow();
    }

    private String[] cycle(String... leading) {
        // 31-day cycle: the given codes first, then week-offs for the rest.
        String[] codes = new String[31];
        for (int d = 0; d < 31; d++) codes[d] = d < leading.length ? leading[d] : "WO";
        return codes;
    }

    @Test
    @DisplayName("day-wise upload: a paid half-day (HP) is 0.5 present + 0.5 paid leave and adds NO LOP")
    void dayWiseUpload_paidHalfDay_isHalfPresentHalfPaidLeave() throws Exception {
        // 20 P · 1 HP · 1 A (full paid leave) · 1 LOP
        String[] codes = new String[23];
        for (int d = 0; d < 20; d++) codes[d] = "P";
        codes[20] = "HP"; codes[21] = "A"; codes[22] = "LOP";
        PayrollAttendanceRecord rec = importCodedRow(cycle(codes));

        assertThat(rec.getPresentDays()).isEqualTo(20.5);     // 20 + 0.5
        assertThat(rec.getLopDays()).isEqualTo(1.0);          // only the explicit LOP; HP adds none
        assertThat(rec.getPaidHalfDays()).isEqualTo(1);
        assertThat(rec.getHalfDays()).isEqualTo(0);           // HL (LOP half-days) untouched
        assertThat(rec.getAbsentDays()).isEqualTo(1.5);       // paid leave = 1 full A + half of HP
    }

    @Test
    @DisplayName("day-wise upload: HL (other half LOP) and HP (other half paid) side by side are kept apart")
    void dayWiseUpload_bothHalfDayKinds() throws Exception {
        String[] codes = new String[20];
        for (int d = 0; d < 18; d++) codes[d] = "P";
        codes[18] = "HL"; codes[19] = "HP";
        PayrollAttendanceRecord rec = importCodedRow(cycle(codes));

        assertThat(rec.getPresentDays()).isEqualTo(19.0);     // 18 + 0.5 + 0.5
        assertThat(rec.getLopDays()).isEqualTo(0.5);          // the HL's LOP half only
        assertThat(rec.getAbsentDays()).isEqualTo(0.5);    // the HP's paid half only
        assertThat(rec.getHalfDays()).isEqualTo(1);
        assertThat(rec.getPaidHalfDays()).isEqualTo(1);
    }

    @Test
    @DisplayName("salary effect: an LOP half-day costs half a day's pay, a paid half-day costs nothing")
    void halfDayKinds_payImpact() throws Exception {
        com.ofps.service.calc.LopCalculator calc = new com.ofps.service.calc.LopCalculator(null, null);
        String[] withHl = new String[19]; java.util.Arrays.fill(withHl, "P"); withHl[18] = "HL";
        String[] withHp = new String[19]; java.util.Arrays.fill(withHp, "P"); withHp[18] = "HP";

        double lopForHl = importCodedRow(cycle(withHl)).getLopDays();
        double lopForHp = importCodedRow(cycle(withHp)).getLopDays();

        // Fixture run is June 2026: cycle May21-Jun20 -> divisor 31. 71,757 / 31 x 0.5 = 1,157.37 -> 1,157 whole rupee
        assertThat(calc.calculate(71_757, lopForHl, "CALENDAR_DAYS", 6, 2026)).isEqualTo(1_157.0);
        assertThat(calc.calculate(71_757, lopForHp, "CALENDAR_DAYS", 6, 2026)).isEqualTo(0.0);
    }

    @Test
    @DisplayName("day-wise upload: a sheet containing only HP half-days counts as attendance entered")
    void dayWiseUpload_onlyHp_countsAsEntered() throws Exception {
        PayrollAttendanceRecord rec = importCodedRow(cycle("HP", "HP"));
        assertThat(rec.getPresentDays()).isEqualTo(1.0);
        assertThat(rec.getLopDays()).isEqualTo(0.0);
        assertThat(rec.getAbsentDays()).isEqualTo(1.0);
    }

    // ── Joiners and leavers: days outside their employment are not part of their attendance. The pay run pays only
    //    the days employed, so a LOP typed on a day before they joined would otherwise be deducted a second time.
    private PayrollAttendanceRecord importCodedRowFor(Employee e, String[] codes) throws Exception {
        activeRun(PayrollRunStatus.DRAFT, e);
        List<PayrollAttendanceRecord> store = new ArrayList<>();
        org.mockito.Mockito.doAnswer(i -> { store.removeIf(r -> RUN.equals(r.getRunId())); return null; })
                .when(attRepo).deleteByRunId(RUN);
        when(attRepo.save(any(PayrollAttendanceRecord.class)))
                .thenAnswer(i -> { store.add(i.getArgument(0)); return i.getArgument(0); });
        when(attRepo.findByRunId(RUN)).thenAnswer(i -> new ArrayList<>(store));
        when(attRepo.findByRunIdAndEmployeeId(any(), anyString()))
                .thenAnswer(i -> store.stream()
                        .filter(r -> i.getArgument(1).equals(r.getEmployeeId())).findFirst());
        svc.syncFromXlUpload(RUN, dayWiseXlsxCoded(codes, e.getEmployeeId()), "admin");
        return store.stream().filter(r -> e.getEmployeeId().equals(r.getEmployeeId())).findFirst().orElseThrow();
    }

    /** 31-day cycle 21-May..20-Jun: 'P' on weekdays and 'WO' on weekends inside [from, to], {@code outside} elsewhere. */
    private String[] codesWithin(LocalDate from, LocalDate to, String outside) {
        LocalDate start = LocalDate.of(2026, 5, 21);
        String[] codes = new String[31];
        for (int d = 0; d < 31; d++) {
            LocalDate day = start.plusDays(d);
            boolean inside = !day.isBefore(from) && !day.isAfter(to);
            codes[d] = !inside ? outside : (day.getDayOfWeek().getValue() >= 6 ? "WO" : "P");
        }
        return codes;
    }

    @Test
    @DisplayName("day-wise upload: a joiner's cells before the join date are ignored, so LOP typed there is not deducted")
    void dayWiseUpload_joinersDaysBeforeJoiningAreIgnored() throws Exception {
        Employee joiner = emp("EMP-1", "Manisha");
        joiner.setJoinDate(LocalDate.of(2026, 6, 1));                      // 11 of the cycle's 31 days are before this
        // every pre-join cell says LOP; from 1-Jun it is P on weekdays and WO on weekends
        PayrollAttendanceRecord rec = importCodedRowFor(joiner,
                codesWithin(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 20), "LOP"));

        assertThat(rec.getLopDays()).isEqualTo(0.0);                       // the 11 pre-join "LOP"s never happened
        assertThat(rec.getPresentDays()).isEqualTo(15.0);                  // weekdays 1-Jun .. 19-Jun
        assertThat(rec.getWeekOffDays()).isEqualTo(5);                     // 6, 7, 13, 14, 20 June
        assertThat(rec.getTotalWorkingDays()).isEqualTo(15);               // working days she could have worked
        assertThat(rec.isAnomaly()).isFalse();
    }

    @Test
    @DisplayName("day-wise upload: a leaver's cells after the last working day are ignored")
    void dayWiseUpload_leaversDaysAfterLeavingAreIgnored() throws Exception {
        Employee leaver = emp("EMP-1", "Ravi");
        leaver.setLastWorkingDay(LocalDate.of(2026, 6, 10));               // cycle starts 21-May: 21 days employed
        PayrollAttendanceRecord rec = importCodedRowFor(leaver,
                codesWithin(LocalDate.of(2026, 5, 21), LocalDate.of(2026, 6, 10), "LOP"));

        assertThat(rec.getLopDays()).isEqualTo(0.0);
        assertThat(rec.getPresentDays()).isEqualTo(15.0);
        assertThat(rec.getWeekOffDays()).isEqualTo(6);                     // 23, 24, 30, 31 May and 6, 7 June
        assertThat(rec.getTotalWorkingDays()).isEqualTo(15);
    }

    @Test
    @DisplayName("day-wise upload: LOP inside the employed days still counts for a joiner")
    void dayWiseUpload_joinersLopAfterJoiningStillCounts() throws Exception {
        Employee joiner = emp("EMP-1", "Manisha");
        joiner.setJoinDate(LocalDate.of(2026, 6, 1));
        String[] codes = codesWithin(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 20), "");
        codes[11 + 3] = "LOP";                                             // Thursday 4-Jun
        PayrollAttendanceRecord rec = importCodedRowFor(joiner, codes);

        assertThat(rec.getLopDays()).isEqualTo(1.0);
        assertThat(rec.getPresentDays()).isEqualTo(14.0);
    }

    @Test
    @DisplayName("HRMS sync: records dated before the join date are ignored")
    void hrmsSync_recordsBeforeJoiningAreIgnored() {
        Employee joiner = emp("EMP-1", "Manisha");
        joiner.setJoinDate(LocalDate.of(2026, 6, 1));
        PayrollRun r = run(PayrollRunStatus.DRAFT);
        when(runService.getActiveRun(RUN)).thenReturn(r);
        when(runService.getActiveRunForUpdate(RUN)).thenReturn(r);
        when(empRepo.findAll()).thenReturn(List.of(joiner));
        when(attendanceSyncService.syncFromHrms(r.getCycleStart(), r.getCycleEnd()))
                .thenReturn(Map.of("success", true));

        List<AttendanceRecord> days = new ArrayList<>();
        for (int d = 0; d < 31; d++) {
            LocalDate day = r.getCycleStart().plusDays(d);
            AttendanceRecord a = att(day.isBefore(joiner.getJoinDate()) ? "LOP" : "Present");
            a.setAttendanceDate(day);
            days.add(a);
        }
        when(legacyRepo.findByDateRange(r.getCycleStart(), r.getCycleEnd())).thenReturn(days);
        when(legacyRepo.findByEmployeeIdAndAttendanceDateBetween("EMP-1", r.getCycleStart(), r.getCycleEnd()))
                .thenReturn(days);

        svc.syncFromHrms(RUN, "hr");

        ArgumentCaptor<PayrollAttendanceRecord> cap = ArgumentCaptor.forClass(PayrollAttendanceRecord.class);
        verify(attRepo).save(cap.capture());
        PayrollAttendanceRecord rec = cap.getValue();
        assertThat(rec.getLopDays()).isEqualTo(0.0);                       // the 11 pre-join LOP records are not hers
        assertThat(rec.getPresentDays()).isEqualTo(20.0);                  // 1-Jun .. 20-Jun
        assertThat(rec.getTotalWorkingDays()).isEqualTo(15);               // weekdays she could have worked
        assertThat(rec.getWeekOffDays()).isEqualTo(5);                     // none coded: the weekends in her window
    }

    @Test
    @DisplayName("summary-sheet upload: paid leave = working days - present - LOP, so Present + LOP + Paid leave reconciles")
    void summarySheetUpload_paidLeaveIsTheRemainderNotIncludingLop() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        // Working Days 22, Present 19, LOP 2 -> 1 day of paid leave (it used to be 22 - 19 = 3, which swallowed the LOP days)
        MultipartFile f = xlsx(HEADERS, new Object[][]{ {"EMP-1", "Asha", 22, 19, 2} });

        svc.importAttendanceFromExcel(RUN, f, "hr");

        ArgumentCaptor<PayrollAttendanceRecord> cap = ArgumentCaptor.forClass(PayrollAttendanceRecord.class);
        verify(attRepo).save(cap.capture());
        PayrollAttendanceRecord rec = cap.getValue();
        assertThat(rec.getAbsentDays()).isEqualTo(1.0);
        assertThat(rec.getPresentDays() + rec.getLopDays() + rec.getAbsentDays()).isEqualTo(22.0);
    }

    @Test
    @DisplayName("summary-sheet upload stores the cycle span as Month Days (2026-09-11 decision)")
    void summarySheetUpload_totalMonthDaysUsesCycleSpan() throws Exception {
        // Same fixture: run is "June 2026" (30 calendar days) on a 31-day (May21→Jun20)
        // cycle. All three attendance-ingestion paths store the cycle span as the display-only
        // "Month Days" (product decision 2026-09-11, reversing the 2026-08-21 calendar-month rule).
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        MultipartFile f = xlsx(HEADERS, new Object[][]{ {"EMP-1", "Asha", 22, 20, 2} });

        svc.importAttendanceFromExcel(RUN, f, "hr");

        ArgumentCaptor<PayrollAttendanceRecord> cap = ArgumentCaptor.forClass(PayrollAttendanceRecord.class);
        verify(attRepo).save(cap.capture());
        assertThat(cap.getValue().getTotalMonthDays()).isEqualTo(31);
    }

    // ── RUN-019: a template downloaded and left completely blank must be rejected,
    //    never silently accepted. The template pre-fills weekend cells with "WO" on its
    //    own, so "untouched" still has non-empty cells — only P/A/HL/LOP/PH count as
    //    actual attendance having been entered. ───────────────────────────────────────
    @Test
    @DisplayName("RUN-019: template left completely blank (only auto-filled WO, no P/A/HL/LOP/PH) is rejected")
    void dayWiseUpload_allBlankTemplate_rejected() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"), emp("EMP-2", "Ravi"));
        MultipartFile f = dayWiseXlsxAllBlank(31, new String[]{"EMP-1", "EMP-2"});

        assertThatThrownBy(() -> svc.syncFromXlUpload(RUN, f, "admin"))
                .isInstanceOf(IllegalStateException.class)
                // Every active employee's row IS physically present in the sheet — this is
                // not a roster/count mismatch, it's an unfilled template, so the heading
                // must say so rather than "Employee count mismatch" (misleading when the
                // uploader just downloaded and re-uploaded the current template as-is).
                .hasMessageContaining("No attendance entered")
                .hasMessageNotContaining("Employee count mismatch")
                .hasMessageContaining("Present in the sheet but rejected")
                .hasMessageContaining("EMP-1")
                .hasMessageContaining("EMP-2")
                .hasMessageNotContaining("Missing from the sheet entirely");
        verify(attRepo, never()).save(any());
    }

    @Test
    @DisplayName("BuG-005: an untouched row (auto-filled WO + the template's own holiday PH) is rejected, not imported as zeros")
    void dayWiseUpload_untouchedRowWithPrefilledHolidayPh_rejected() throws Exception {
        LocalDate holiday = LocalDate.of(2026, 6, 1);   // a Monday inside the 21 May -> 20 Jun cycle
        com.ofps.service.PayPeriodCalculator calc = mock(com.ofps.service.PayPeriodCalculator.class);
        when(calc.isHoliday(holiday)).thenReturn(true);
        ReflectionTestUtils.setField(svc, "payPeriodCalculator", calc);
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        MultipartFile f = dayWiseXlsxAllBlank(31, new String[]{"EMP-1"}, holiday);

        assertThatThrownBy(() -> svc.syncFromXlUpload(RUN, f, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No attendance entered")
                .hasMessageContaining("EMP-1");
        verify(attRepo, never()).save(any());
    }

    @Test
    @DisplayName("count-mismatch message distinguishes rows present-but-blank from rows never in the sheet at all")
    void dayWiseUpload_mixedMissingAndBlank_messageDistinguishesBoth() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"), emp("EMP-2", "Ravi"));
        // EMP-1 has a row (Emp Code filled) but no attendance marked; EMP-2 has no row
        // at all — the two must be reported differently, not both as "missing".
        MultipartFile f = dayWiseXlsxAllBlank(31, new String[]{"EMP-1"});

        assertThatThrownBy(() -> svc.syncFromXlUpload(RUN, f, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Present in the sheet but rejected")
                .hasMessageContaining("EMP-1")
                .hasMessageContaining("Missing from the sheet entirely")
                .hasMessageContaining("EMP-2");
        verify(attRepo, never()).save(any());
    }

    /** Day-wise file simulating "download template, save without filling anything in":
     *  weekend cells carry the template's own auto-filled WO, every weekday cell is left
     *  uncreated (blank) — no employee has a single P/A/HL/LOP/PH entered anywhere. */
    private MultipartFile dayWiseXlsxAllBlank(int days, String[] empCodes) throws Exception {
        return dayWiseXlsxAllBlank(days, empCodes, null);
    }

    /** Same, with the template's own pre-filled PH on {@code holiday} (a weekday on the company holiday calendar). */
    private MultipartFile dayWiseXlsxAllBlank(int days, String[] empCodes, LocalDate holiday) throws Exception {
        LocalDate start = LocalDate.of(2026, 5, 21);
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance");
            Row h = sheet.createRow(0);
            h.createCell(0).setCellValue("Emp Code");
            for (int d = 0; d < days; d++) {
                h.createCell(d + 1).setCellValue(String.valueOf(start.plusDays(d).getDayOfMonth()));
            }
            h.createCell(days + 5).setCellValue("CYCLE:2026-05-21:2026-06-20");
            for (int r = 0; r < empCodes.length; r++) {
                Row row = sheet.createRow(r + 1);
                row.createCell(0).setCellValue(empCodes[r]);
                for (int d = 0; d < days; d++) {
                    boolean weekend = start.plusDays(d).getDayOfWeek().getValue() >= 6;
                    if (weekend) row.createCell(d + 1).setCellValue("WO");
                    else if (start.plusDays(d).equals(holiday)) row.createCell(d + 1).setCellValue("PH");
                    // weekday cells intentionally left uncreated — matches an untouched template
                }
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            wb.write(baos);
            return new MockMultipartFile("file", "blank.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", baos.toByteArray());
        }
    }

    // ── RUN-008: equal-length wrong-cycle file must be rejected by the marker ──
    @Test
    @DisplayName("RUN-008: file with a DIFFERENT cycle marker of the SAME length is rejected")
    void wrongCycleSameLength_rejectedByMarker() throws Exception {
        // Run cycle: 21 May → 20 Jun (31 days). File marker: 21 Mar → 20 Apr —
        // ALSO 31 days, so the day-count fallback alone would accept it.
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        MultipartFile f = dayWiseXlsxWithMarker(31, "EMP-1", "CYCLE:2026-03-21:2026-04-20");

        assertThatThrownBy(() -> svc.syncFromXlUpload(RUN, f, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("does not match the current run cycle")
                .hasMessageContaining("2026-03-21")
                .hasMessageContaining("2026-05-21");
    }

    @Test
    @DisplayName("RUN-008: file with the MATCHING cycle marker passes the cycle guard")
    void matchingCycleMarker_passes() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        List<PayrollAttendanceRecord> store = new ArrayList<>();
        org.mockito.Mockito.doAnswer(i -> { store.removeIf(r -> RUN.equals(r.getRunId())); return null; })
                .when(attRepo).deleteByRunId(RUN);
        when(attRepo.save(any(PayrollAttendanceRecord.class)))
                .thenAnswer(i -> { store.add(i.getArgument(0)); return i.getArgument(0); });
        when(attRepo.findByRunId(RUN)).thenAnswer(i -> new ArrayList<>(store));
        when(attRepo.findByRunIdAndEmployeeId(any(), anyString()))
                .thenAnswer(i -> store.stream()
                        .filter(r -> i.getArgument(1).equals(r.getEmployeeId())).findFirst());

        MultipartFile f = dayWiseXlsxWithMarker(31, "EMP-1", "CYCLE:2026-05-21:2026-06-20");
        svc.syncFromXlUpload(RUN, f, "admin");   // must not throw
        assertThat(store).extracting(PayrollAttendanceRecord::getEmployeeId).containsExactly("EMP-1");
    }

    // ── RUN-008 REGRESSION: a markerless file used to be waved through by a day-count
    //    fallback whenever it happened to match the run's cycle LENGTH — exactly how a
    //    stale April/May (30-day) file slipped in for a 30-day July run. The fallback is
    //    now removed entirely: no marker → hard reject, regardless of day count. ────────
    @Test
    @DisplayName("RUN-008 regression: a markerless file is rejected outright, never accepted via day-count")
    void markerlessFile_isRejectedRegardlessOfDayCount() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        // Day count (31) matches the run's cycle exactly — this is precisely the shape of
        // file the old fallback let through silently for the wrong month.
        MultipartFile f = dayWiseXlsxNoMarker(31, "EMP-1");

        assertThatThrownBy(() -> svc.syncFromXlUpload(RUN, f, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no recognised cycle marker");
    }

    /** Day-wise file with NO cycle marker anywhere — the pre-fix "hand-made sheet" shape. */
    private MultipartFile dayWiseXlsxNoMarker(int days, String empCode) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance");
            Row h = sheet.createRow(0);
            h.createCell(0).setCellValue("Emp Code");
            for (int d = 0; d < days; d++) {
                int label = d < 11 ? 21 + d : d - 10;
                h.createCell(d + 1).setCellValue(String.valueOf(label));
            }
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue(empCode);
            for (int d = 0; d < days; d++) row.createCell(d + 1).setCellValue(d < 20 ? "P" : "WO");
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            wb.write(baos);
            return new MockMultipartFile("file", "nomarker.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", baos.toByteArray());
        }
    }

    // ── RUN-009: a Probation employee is still "currently employed" and must be counted
    //    by the completeness guard, not silently invisible to it. ─────────────────────
    @Test
    @DisplayName("RUN-009: a Probation employee missing from the file is flagged, not silently skipped")
    void probationEmployeeMissingFromFile_isFlagged() throws Exception {
        Employee probation = emp("EMP-2", "Priya");
        probation.setStatus("Probation");
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"), probation);
        MultipartFile f = dayWiseXlsx(31, new String[]{"EMP-1"}); // EMP-2 (Probation) omitted

        assertThatThrownBy(() -> svc.syncFromXlUpload(RUN, f, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EMP-2");
    }

    // ── RUN-005: a repeated Emp Code in the sheet used to be resolved by silent
    //    upsert-by-(run,employee) — the LAST row won with no error, so the displayed
    //    record for that employee could hold data the admin never intended. The first
    //    occurrence is now kept and every later one is reported, not swallowed. ───────
    @Test
    @DisplayName("RUN-005: a duplicate Emp Code keeps the FIRST row and flags the rest")
    void dayWiseUpload_duplicateEmpCode_keepsFirstRowAndFlagsRest() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));

        List<PayrollAttendanceRecord> store = new ArrayList<>();
        org.mockito.Mockito.doAnswer(i -> { store.removeIf(r -> RUN.equals(r.getRunId())); return null; })
                .when(attRepo).deleteByRunId(RUN);
        when(attRepo.save(any(PayrollAttendanceRecord.class)))
                .thenAnswer(i -> { store.add(i.getArgument(0)); return i.getArgument(0); });
        when(attRepo.findByRunId(RUN)).thenAnswer(i -> new ArrayList<>(store));
        when(attRepo.findByRunIdAndEmployeeId(any(), anyString()))
                .thenAnswer(i -> store.stream()
                        .filter(r -> i.getArgument(1).equals(r.getEmployeeId())).findFirst());

        // Row 1: EMP-1 all-Present. Row 2 (duplicate): EMP-1 all-LOP. Pre-fix, the second
        // row's upsert silently overwrote the first with no error surfaced anywhere.
        MultipartFile f = dayWiseXlsxDuplicateRows(31, "EMP-1");

        AttendanceSyncResultDTO res = svc.syncFromXlUpload(RUN, f, "admin");

        assertThat(store).hasSize(1);
        assertThat(store.get(0).getPresentDays()).isEqualTo(20); // from row 1, untouched by row 2
        assertThat(store.get(0).getLopDays()).isEqualTo(0);
        assertThat(res.getFailedRows()).anyMatch(m -> m.contains("Duplicate") && m.contains("EMP-1"));
    }

    // ── Day-column count must match the cycle's calendar-day span ────────────────
    @Test
    @DisplayName("day-wise upload: a day column removed after download is rejected, marker notwithstanding")
    void dayWiseUpload_wrongDayColumnCount_rejected() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        // Cycle is 31 days (21 May -> 20 Jun) but the file only has 30 day columns —
        // marker still matches, so only the day-count guard can catch this.
        MultipartFile f = dayWiseXlsx(30, new String[]{"EMP-1"});

        assertThatThrownBy(() -> svc.syncFromXlUpload(RUN, f, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("30 day column")
                .hasMessageContaining("31 day");
    }

    // ── Unknown/inactive employee code is a hard reject, symmetric with the
    //    completeness guard's hard reject for a MISSING employee. ────────────────
    @Test
    @DisplayName("day-wise upload: a code no longer in the active roster hard-rejects the whole file")
    void dayWiseUpload_unknownCode_hardRejectsWholeFile() throws Exception {
        activeRun(PayrollRunStatus.DRAFT, emp("EMP-1", "Asha"));
        MultipartFile f = dayWiseXlsx(31, new String[]{"EMP-1", "EMP-EXITED"});

        // The IllegalStateException is thrown inside @Transactional, so in the real
        // (non-mocked) DB this rolls back the whole write, including EMP-1's row saved
        // moments earlier in the same pass — that rollback semantics is exercised by
        // Spring's @Transactional, not by this Mockito-only unit test.
        assertThatThrownBy(() -> svc.syncFromXlUpload(RUN, f, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EMP-EXITED")
                .hasMessageContaining("not currently active");
    }

    // ── Cycle timing: a cycle that hasn't started yet has no attendance to upload ─
    @Test
    @DisplayName("day-wise upload: a cycle that has not started yet is rejected outright")
    void dayWiseUpload_futureCycle_rejected() throws Exception {
        LocalDate start = LocalDate.now().plusMonths(1);
        LocalDate end = start.plusDays(30);
        PayrollRun future = run(PayrollRunStatus.DRAFT);
        future.setCycleStart(start);
        future.setCycleEnd(end);
        when(runService.getActiveRun(RUN)).thenReturn(future);
        when(runService.getActiveRunForUpdate(RUN)).thenReturn(future);
        when(empRepo.findAll())
                .thenReturn(List.of(emp("EMP-1", "Asha")));
        MultipartFile f = dayWiseXlsxWithCycle(31, "EMP-1", start, end);

        assertThatThrownBy(() -> svc.syncFromXlUpload(RUN, f, "admin"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("has not started yet");
        verify(attRepo, never()).save(any());
    }

    // ── Cycle timing: an in-progress cycle is allowed but flagged with a warning ──
    @Test
    @DisplayName("day-wise upload: an in-progress cycle imports successfully but carries a warning")
    void dayWiseUpload_inProgressCycle_warnsButSucceeds() throws Exception {
        LocalDate start = LocalDate.now().minusDays(5);
        LocalDate end = LocalDate.now().plusDays(10);
        PayrollRun inProgress = run(PayrollRunStatus.DRAFT);
        inProgress.setCycleStart(start);
        inProgress.setCycleEnd(end);
        when(runService.getActiveRun(RUN)).thenReturn(inProgress);
        when(runService.getActiveRunForUpdate(RUN)).thenReturn(inProgress);
        when(empRepo.findAll())
                .thenReturn(List.of(emp("EMP-1", "Asha")));
        List<PayrollAttendanceRecord> store = new ArrayList<>();
        org.mockito.Mockito.doAnswer(i -> { store.removeIf(r -> RUN.equals(r.getRunId())); return null; })
                .when(attRepo).deleteByRunId(RUN);
        when(attRepo.save(any(PayrollAttendanceRecord.class)))
                .thenAnswer(i -> { store.add(i.getArgument(0)); return i.getArgument(0); });
        when(attRepo.findByRunId(RUN)).thenAnswer(i -> new ArrayList<>(store));
        when(attRepo.findByRunIdAndEmployeeId(any(), anyString())).thenReturn(Optional.empty());
        int days = (int) java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1;
        MultipartFile f = dayWiseXlsxWithCycle(days, "EMP-1", start, end);

        AttendanceSyncResultDTO res = svc.syncFromXlUpload(RUN, f, "admin");

        assertThat(res.getWarning()).isNotNull().contains("provisional");
    }

    /** Day-wise file whose header day labels and cycle marker are derived from an explicit window. */
    private MultipartFile dayWiseXlsxWithCycle(int days, String empCode, LocalDate start, LocalDate end) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance");
            Row h = sheet.createRow(0);
            h.createCell(0).setCellValue("Emp Code");
            for (int d = 0; d < days; d++) {
                h.createCell(d + 1).setCellValue(String.valueOf(start.plusDays(d).getDayOfMonth()));
            }
            h.createCell(days + 5).setCellValue("CYCLE:" + start + ":" + end);
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue(empCode);
            for (int d = 0; d < days; d++) {
                boolean weekend = start.plusDays(d).getDayOfWeek().getValue() >= 6;
                row.createCell(d + 1).setCellValue(weekend ? "WO" : "P");
            }
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            wb.write(baos);
            return new MockMultipartFile("file", "daywise.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", baos.toByteArray());
        }
    }

    /** Day-wise file with a marker and TWO data rows for the same Emp Code. */
    private MultipartFile dayWiseXlsxDuplicateRows(int days, String empCode) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance");
            Row h = sheet.createRow(0);
            h.createCell(0).setCellValue("Emp Code");
            for (int d = 0; d < days; d++) {
                int label = d < 11 ? 21 + d : d - 10;
                h.createCell(d + 1).setCellValue(String.valueOf(label));
            }
            h.createCell(days + 5).setCellValue("CYCLE:2026-05-21:2026-06-20");
            Row row1 = sheet.createRow(1);
            row1.createCell(0).setCellValue(empCode);
            for (int d = 0; d < days; d++) row1.createCell(d + 1).setCellValue(d < 20 ? "P" : "WO");
            Row row2 = sheet.createRow(2);
            row2.createCell(0).setCellValue(empCode);
            for (int d = 0; d < days; d++) row2.createCell(d + 1).setCellValue(d < 20 ? "LOP" : "WO");
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            wb.write(baos);
            return new MockMultipartFile("file", "dup.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", baos.toByteArray());
        }
    }

    /** Day-wise file with a cycle-marker cell in row 0 (like the real template). */
    private MultipartFile dayWiseXlsxWithMarker(int days, String empCode, String marker) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance");
            Row r0 = sheet.createRow(0);
            r0.createCell(0).setCellValue("TITLE ROW");
            r0.createCell(days + 8).setCellValue(marker);
            Row h = sheet.createRow(1);
            h.createCell(0).setCellValue("Emp Code");
            for (int d = 0; d < days; d++) {
                int label = d < 11 ? 21 + d : d - 10;
                h.createCell(d + 1).setCellValue(String.valueOf(label));
            }
            Row row = sheet.createRow(2);
            row.createCell(0).setCellValue(empCode);
            for (int d = 0; d < days; d++) row.createCell(d + 1).setCellValue(d < 20 ? "P" : "WO");
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            wb.write(baos);
            return new MockMultipartFile("file", "marked.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", baos.toByteArray());
        }
    }

    /** Day-wise file with an explicit per-day code array for a single employee. */
    private MultipartFile dayWiseXlsxCoded(String[] dayCodes, String empCode) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance");
            Row h = sheet.createRow(0);
            h.createCell(0).setCellValue("Emp Code");
            for (int d = 0; d < dayCodes.length; d++) {
                int label = d < 11 ? 21 + d : d - 10;  // 21 May → 20 Jun day-of-month labels
                h.createCell(d + 1).setCellValue(String.valueOf(label));
            }
            // Cycle marker — required since the RUN-008 fix; matches run()'s cycle.
            h.createCell(dayCodes.length + 5).setCellValue("CYCLE:2026-05-21:2026-06-20");
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue(empCode);
            for (int d = 0; d < dayCodes.length; d++) row.createCell(d + 1).setCellValue(dayCodes[d]);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            wb.write(baos);
            return new MockMultipartFile("file", "daywise.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", baos.toByteArray());
        }
    }

    private AttendanceRecord att(String status) {
        AttendanceRecord a = new AttendanceRecord();
        a.setStatus(status);
        return a;
    }

    /** Minimal real PayrollService + PayrollComputationService for the parity check. */
    private PayrollComputationService engineFor(String empId, double gross) {
        SalaryComponentRepository compRepo = mock(SalaryComponentRepository.class);
        CompanySettingsRepository settingsRepo = mock(CompanySettingsRepository.class);
        TaxDeclarationRepository taxDeclRepo = mock(TaxDeclarationRepository.class);
        PtSlabRepository ptSlabRepo = mock(PtSlabRepository.class);
        when(compRepo.findAll()).thenReturn(List.of());
        when(settingsRepo.findAll()).thenReturn(List.of());
        when(taxDeclRepo.findByEmployeeIdAndFinancialYear(anyString(), anyString())).thenReturn(Optional.empty());
        when(ptSlabRepo.findMatchingSlab(anyString(), anyString(), any())).thenReturn(Optional.empty());

        PayrollService payroll = new PayrollService();
        ReflectionTestUtils.setField(payroll, "salaryComponentRepository", compRepo);
        ReflectionTestUtils.setField(payroll, "companySettingsRepository", settingsRepo);
        ReflectionTestUtils.setField(payroll, "taxDeclarationRepository", taxDeclRepo);
        ReflectionTestUtils.setField(payroll, "ptSlabService", new PtSlabService(ptSlabRepo, org.mockito.Mockito.mock(com.ofps.service.TaxYearLockService.class), org.mockito.Mockito.mock(com.ofps.service.TaxAuditService.class)));
        ReflectionTestUtils.setField(payroll, "taxCalculationService", new TaxCalculationService());

        Employee e = emp(empId, "Asha");
        e.setSalary(BigDecimal.valueOf(gross));
        e.setAnnualCtc(BigDecimal.valueOf(gross * 12)); // data contract: annualCtc = monthlyGross × 12 (AddEmployeeWizard)
        e.setTaxRegime("NEW_REGIME");
        EmployeeRepository er = mock(EmployeeRepository.class);
        when(er.findByEmployeeId(empId)).thenReturn(Optional.of(e));

        PayrollComputationService comp = new PayrollComputationService();
        ReflectionTestUtils.setField(comp, "employeeRepo", er);
        ReflectionTestUtils.setField(comp, "payrollService", payroll);
        ReflectionTestUtils.setField(comp, "compensationResolver",
                new CompensationResolver(org.mockito.Mockito.mock(com.ofps.repository.CompensationRequestRepository.class)));
        return comp;
    }

    // ── HR-ATT-001: working days are holiday-aware, so "present on every weekday incl. a holiday" is flagged ──
    @Test
    @DisplayName("HR-ATT-001: working days exclude company holidays; a day marked P on a holiday trips the anomaly check")
    void workingDaysExcludeHolidays_andPresentOnAHolidayIsFlagged() throws Exception {
        PayPeriodCalculator calc = org.mockito.Mockito.mock(PayPeriodCalculator.class);
        LocalDate holiday = LocalDate.of(2026, 5, 25);                       // a Monday inside the May 21 - Jun 20 cycle
        when(calc.isWorkingDay(any(LocalDate.class))).thenAnswer(i -> {
            LocalDate d = i.getArgument(0);
            return d.getDayOfWeek().getValue() < 6 && !d.equals(holiday);
        });
        ReflectionTestUtils.setField(svc, "payPeriodCalculator", calc);

        String[] codes = new String[31];
        for (int d = 0; d < 31; d++) {
            LocalDate date = LocalDate.of(2026, 5, 21).plusDays(d);
            codes[d] = date.getDayOfWeek().getValue() < 6 ? "P" : "WO";     // P on every weekday, the holiday too
        }

        PayrollAttendanceRecord rec = importCodedRow(codes);

        assertThat(rec.getPresentDays()).isEqualTo(22.0);                    // 22 weekdays marked present
        assertThat(rec.getTotalWorkingDays()).isEqualTo(21);                 // 22 weekdays minus the holiday (used to be 22)
        assertThat(rec.isAnomaly()).isTrue();                                // 22 present > 21 working days
        assertThat(rec.getAnomalyReason()).contains("exceeds workingDaysInCycle(21)");
    }

    @Test
    @DisplayName("HR-ATT-005: a day typed as PH in the sheet is not a working day even when the calendar does not know it")
    void sheetMarkedPublicHolidayIsNotAWorkingDay() throws Exception {
        PayPeriodCalculator calc = org.mockito.Mockito.mock(PayPeriodCalculator.class);
        when(calc.isWorkingDay(any(LocalDate.class))).thenAnswer(i -> ((LocalDate) i.getArgument(0)).getDayOfWeek().getValue() < 6);
        ReflectionTestUtils.setField(svc, "payPeriodCalculator", calc);   // calendar: plain Mon-Fri, no holidays

        LocalDate holiday = LocalDate.of(2026, 5, 25);                       // a Monday in the May 21 - Jun 20 cycle
        String[] codes = new String[31];
        for (int d = 0; d < 31; d++) {
            LocalDate date = LocalDate.of(2026, 5, 21).plusDays(d);
            codes[d] = date.getDayOfWeek().getValue() >= 6 ? "WO" : date.equals(holiday) ? "PH" : "P";
        }

        PayrollAttendanceRecord rec = importCodedRow(codes);

        assertThat(rec.getTotalWorkingDays()).isEqualTo(21);                 // 22 weekdays minus the PH (used to be 22)
        assertThat(rec.getPublicHolidayDays()).isEqualTo(1);
        assertThat(rec.getPresentDays()).isEqualTo(21.0);
        assertThat(rec.isAnomaly()).isFalse();                               // 21 present of 21 working days
    }

    @Test
    @DisplayName("HR-ATT-005: a calendar holiday left blank in the sheet is still not a working day")
    void calendarHolidayLeftBlankIsNotAWorkingDay() throws Exception {
        PayPeriodCalculator calc = org.mockito.Mockito.mock(PayPeriodCalculator.class);
        LocalDate holiday = LocalDate.of(2026, 5, 25);
        when(calc.isWorkingDay(any(LocalDate.class))).thenAnswer(i -> {
            LocalDate d = i.getArgument(0);
            return d.getDayOfWeek().getValue() < 6 && !d.equals(holiday);
        });
        ReflectionTestUtils.setField(svc, "payPeriodCalculator", calc);

        String[] codes = new String[31];
        for (int d = 0; d < 31; d++) {
            LocalDate date = LocalDate.of(2026, 5, 21).plusDays(d);
            codes[d] = date.getDayOfWeek().getValue() >= 6 ? "WO" : date.equals(holiday) ? "A" : "P";   // holiday cell not marked PH
        }

        PayrollAttendanceRecord rec = importCodedRow(codes);

        assertThat(rec.getTotalWorkingDays()).isEqualTo(21);
    }
    // ── the syncs decide on the run they have locked ─────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("an Excel upload and an HRMS sync read the run with a row lock, and refuse on what they find there: a run another request just locked wins")
    void theSyncsDecideOnTheRunTheyHaveLocked() throws Exception {
        PayrollRun readWithoutALock = run(PayrollRunStatus.DRAFT);
        PayrollRun readWithTheLock = run(PayrollRunStatus.ATTENDANCE_LOCKED);
        when(runService.getActiveRun(RUN)).thenReturn(readWithoutALock);
        when(runService.getActiveRunForUpdate(RUN)).thenReturn(readWithTheLock);
        MultipartFile f = xlsx(HEADERS, new Object[][]{{"EMP-1", "Asha", 22, 20, 2}});

        assertThatThrownBy(() -> svc.syncFromXlUpload(RUN, f, "hr"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Cannot sync attendance for a run in status: ATTENDANCE_LOCKED")
                .hasMessageContaining("Only DRAFT runs can be (re-)synced");
        assertThatThrownBy(() -> svc.syncFromHrms(RUN, "hr"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("status: ATTENDANCE_LOCKED");

        verify(runService, times(2)).getActiveRunForUpdate(RUN);
        verify(attRepo, never()).deleteByRunId(any());
        verify(attRepo, never()).save(any());
    }

    @Test
    @DisplayName("only a DRAFT run can be (re-)synced: every later status is refused, by both syncs, before anything is written")
    void everyStatusAfterDraftIsRefused() throws Exception {
        MultipartFile f = xlsx(HEADERS, new Object[][]{{"EMP-1", "Asha", 22, 20, 2}});
        for (PayrollRunStatus status : PayrollRunStatus.values()) {
            if (status == PayrollRunStatus.DRAFT) continue;
            runIs(run(status));

            assertThatThrownBy(() -> svc.syncFromXlUpload(RUN, f, "hr")).as("upload, " + status)
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("status: " + status);
            assertThatThrownBy(() -> svc.syncFromHrms(RUN, "hr")).as("HRMS, " + status)
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("status: " + status);
        }
        verify(attRepo, never()).deleteByRunId(any());
        verify(attRepo, never()).save(any());
    }
}
