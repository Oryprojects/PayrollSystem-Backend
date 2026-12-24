package com.ofps.service;

import com.ofps.model.AttendanceRecord;
import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceDay;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceDayRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollAuditLogRepository;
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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * BUG-008 (EMP-HOL-003): the employee must be able to see WHICH days were LOP, and that weekends and holidays were not.
 * The day-wise sheet and the HRMS statuses carry the date of every day; sync now keeps them (payroll_attendance_days)
 * next to the monthly totals worked out from them, and flags a loss of pay marked on a weekend or a holiday.
 *
 * <p>Cycle used throughout: 21 May - 20 Jun 2026 (31 days; 21 May is a Thursday).
 */
class PayrollAttendanceDaysIngestTest {

    private static final UUID RUN = UUID.randomUUID();
    private static final LocalDate START = LocalDate.of(2026, 5, 21);
    private static final LocalDate END = LocalDate.of(2026, 6, 20);

    private PayrollAttendanceSyncService svc;
    private PayrollAttendanceRecordRepository attRepo;
    private PayrollAttendanceDayRepository dayRepo;
    private AttendanceRecordRepository legacyRepo;
    private AttendanceSyncService attendanceSyncService;
    private EmployeeRepository empRepo;
    private final List<PayrollAttendanceRecord> savedRecords = new ArrayList<>();

    @BeforeEach
    void setUp() {
        PayrollRunService runService = mock(PayrollRunService.class);
        attRepo = mock(PayrollAttendanceRecordRepository.class);
        dayRepo = mock(PayrollAttendanceDayRepository.class);
        legacyRepo = mock(AttendanceRecordRepository.class);
        attendanceSyncService = mock(AttendanceSyncService.class);
        empRepo = mock(EmployeeRepository.class);

        svc = new PayrollAttendanceSyncService();
        ReflectionTestUtils.setField(svc, "payrollRunService", runService);
        ReflectionTestUtils.setField(svc, "payrollAttendanceRepo", attRepo);
        ReflectionTestUtils.setField(svc, "payrollAttendanceDayRepo", dayRepo);
        ReflectionTestUtils.setField(svc, "legacyAttendanceRepo", legacyRepo);
        ReflectionTestUtils.setField(svc, "employeeRepository", empRepo);
        ReflectionTestUtils.setField(svc, "auditLogRepository", mock(PayrollAuditLogRepository.class));
        ReflectionTestUtils.setField(svc, "attendanceSyncService", attendanceSyncService);

        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        run.setStatus(PayrollRunStatus.DRAFT);
        run.setMonth("June");
        run.setYear(2026);
        run.setCycleStart(START);
        run.setCycleEnd(END);
        when(runService.getActiveRun(RUN)).thenReturn(run);
        when(runService.getActiveRunForUpdate(RUN)).thenReturn(run);

        when(attRepo.save(any(PayrollAttendanceRecord.class))).thenAnswer(i -> { savedRecords.add(i.getArgument(0)); return i.getArgument(0); });
        when(attRepo.findByRunId(RUN)).thenAnswer(i -> new ArrayList<>(savedRecords));
        when(attRepo.findByRunIdAndEmployeeId(any(), anyString())).thenReturn(java.util.Optional.empty());
    }

    private Employee emp(String id) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName("Name " + id);
        e.setStatus("Active");
        return e;
    }

    // ── Excel (day-wise sheet) ───────────────────────────────────────────────────────────────────────────────

    /** A day-wise sheet for one employee: weekdays 'P', weekends 'WO', with the given overrides by date. */
    private MultipartFile sheet(String empCode, Map<LocalDate, String> overrides) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance");
            Row h = sheet.createRow(0);
            h.createCell(0).setCellValue("Emp Code");
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue(empCode);
            int days = 31;
            for (int d = 0; d < days; d++) {
                LocalDate date = START.plusDays(d);
                h.createCell(d + 1).setCellValue(String.valueOf(date.getDayOfMonth()));
                String code = overrides.containsKey(date) ? overrides.get(date)
                        : (date.getDayOfWeek().getValue() >= 6 ? "WO" : "P");
                if (code != null) row.createCell(d + 1).setCellValue(code);
            }
            h.createCell(days + 5).setCellValue("CYCLE:2026-05-21:2026-06-20");
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            wb.write(baos);
            return new MockMultipartFile("file", "daywise.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", baos.toByteArray());
        }
    }

    @SuppressWarnings("unchecked")
    private Map<LocalDate, String> savedDays() {
        ArgumentCaptor<Iterable<PayrollAttendanceDay>> cap = ArgumentCaptor.forClass(Iterable.class);
        verify(dayRepo, org.mockito.Mockito.atLeastOnce()).saveAll(cap.capture());
        Map<LocalDate, String> out = new HashMap<>();
        for (Iterable<PayrollAttendanceDay> batch : cap.getAllValues()) {
            for (PayrollAttendanceDay d : batch) out.put(d.getDay(), d.getCode());
        }
        return out;
    }

    @Test
    @DisplayName("a day-wise upload keeps every coded day with its date: P, A, HL, HP, LOP, WO, PH - and the totals still add up from them")
    void excelUpload_keepsEachDayWithItsDate() throws Exception {
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1")));
        Map<LocalDate, String> overrides = new HashMap<>();
        overrides.put(LocalDate.of(2026, 5, 26), "LOP");   // Tue
        overrides.put(LocalDate.of(2026, 5, 27), "LOP");   // Wed
        overrides.put(LocalDate.of(2026, 6, 1), "HL");     // Mon  half day, other half LOP
        overrides.put(LocalDate.of(2026, 6, 2), "HP");     // Tue  half day, other half paid
        overrides.put(LocalDate.of(2026, 6, 3), "A");      // Wed  paid leave
        overrides.put(LocalDate.of(2026, 5, 25), "PH");    // Mon  public holiday

        svc.syncFromXlUpload(RUN, sheet("EMP-1", overrides), "hr");

        Map<LocalDate, String> days = savedDays();
        assertThat(days).hasSize(31);
        assertThat(days.get(LocalDate.of(2026, 5, 26))).isEqualTo("LOP");
        assertThat(days.get(LocalDate.of(2026, 5, 27))).isEqualTo("LOP");
        assertThat(days.get(LocalDate.of(2026, 6, 1))).isEqualTo("HL");
        assertThat(days.get(LocalDate.of(2026, 6, 2))).isEqualTo("HP");
        assertThat(days.get(LocalDate.of(2026, 6, 3))).isEqualTo("A");
        assertThat(days.get(LocalDate.of(2026, 5, 25))).isEqualTo("PH");
        assertThat(days.get(LocalDate.of(2026, 5, 23))).isEqualTo("WO");      // Saturday
        assertThat(days.get(LocalDate.of(2026, 5, 21))).isEqualTo("P");

        // the monthly totals the same days produce (LOP 2 + 0.5, present 0.5 + 0.5 + the P days, paid leave 1 + 0.5)
        PayrollAttendanceRecord rec = savedRecords.get(0);
        assertThat(rec.getLopDays()).isEqualTo(2.5);
        assertThat(rec.getAbsentDays()).isEqualTo(1.5);
        com.ofps.common.AttendanceDays.Totals fromDays = com.ofps.common.AttendanceDays.totals(
                days.entrySet().stream().map(e -> new PayrollAttendanceDay(RUN, "EMP-1", e.getKey(), e.getValue())).collect(Collectors.toList()));
        assertThat(fromDays.lop()).isEqualTo(rec.getLopDays());
        assertThat(fromDays.paidLeave()).isEqualTo(rec.getAbsentDays());
        assertThat(fromDays.present()).isEqualTo(rec.getPresentDays());
    }

    @Test
    @DisplayName("blank cells are not invented as days; the previous run's day rows are cleared first (a re-upload replaces them)")
    void excelUpload_blankCellsAreNotDays_andReUploadReplaces() throws Exception {
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1")));
        Map<LocalDate, String> overrides = new HashMap<>();
        overrides.put(LocalDate.of(2026, 5, 28), null);    // left blank

        svc.syncFromXlUpload(RUN, sheet("EMP-1", overrides), "hr");

        verify(dayRepo).deleteByRunId(RUN);
        assertThat(savedDays()).hasSize(30).doesNotContainKey(LocalDate.of(2026, 5, 28));
    }

    @Test
    @DisplayName("LOP marked on a Saturday is flagged for HR (anomaly + reason naming the date); LOP on a weekday is not")
    void excelUpload_flagsLopOnAWeekend() throws Exception {
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1")));
        Map<LocalDate, String> overrides = new HashMap<>();
        overrides.put(LocalDate.of(2026, 5, 23), "LOP");   // Saturday
        overrides.put(LocalDate.of(2026, 5, 26), "LOP");   // Tuesday

        svc.syncFromXlUpload(RUN, sheet("EMP-1", overrides), "hr");

        PayrollAttendanceRecord rec = savedRecords.get(0);
        assertThat(rec.isAnomaly()).isTrue();
        assertThat(rec.getAnomalyReason()).contains("LOP marked on a weekend or holiday").contains("Sat 23 May").doesNotContain("26 May");
        // and the day itself is kept as it was marked - the data is not corrected behind HR's back
        assertThat(savedDays().get(LocalDate.of(2026, 5, 23))).isEqualTo("LOP");
    }

    @Test
    @DisplayName("LOP only on working days raises no anomaly")
    void excelUpload_lopOnWorkingDaysIsClean() throws Exception {
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1")));
        Map<LocalDate, String> overrides = new HashMap<>();
        overrides.put(LocalDate.of(2026, 5, 26), "LOP");
        overrides.put(LocalDate.of(2026, 5, 27), "LOP");

        svc.syncFromXlUpload(RUN, sheet("EMP-1", overrides), "hr");

        assertThat(savedRecords.get(0).isAnomaly()).isFalse();
        assertThat(savedRecords.get(0).getAnomalyReason()).isNull();
    }

    @Test
    @DisplayName("days before the join date are not the employee's days: not stored")
    void excelUpload_daysBeforeJoiningAreNotStored() throws Exception {
        Employee joiner = emp("EMP-1");
        joiner.setJoinDate(LocalDate.of(2026, 6, 1));
        when(empRepo.findAll()).thenReturn(List.of(joiner));

        svc.syncFromXlUpload(RUN, sheet("EMP-1", new HashMap<>()), "hr");

        Map<LocalDate, String> days = savedDays();
        assertThat(days).doesNotContainKey(LocalDate.of(2026, 5, 29));
        assertThat(days).containsKey(LocalDate.of(2026, 6, 1));
        assertThat(days).hasSize(20);                                   // 1 Jun .. 20 Jun
    }

    @Test
    @DisplayName("a sheet with an unrecognised code for the employee stores none of their days (all or nothing per row)")
    void excelUpload_rejectedRowStoresNoDays() throws Exception {
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1")));
        Map<LocalDate, String> overrides = new HashMap<>();
        overrides.put(LocalDate.of(2026, 5, 26), "ZZ");

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> svc.syncFromXlUpload(RUN, sheet("EMP-1", overrides), "hr"))
                .isInstanceOf(RuntimeException.class);      // the file is refused (and the transaction rolls back)

        verify(dayRepo, never()).saveAll(any());
    }

    // ── HRMS / stub sync ─────────────────────────────────────────────────────────────────────────────────────

    private AttendanceRecord hrmsDay(String emp, LocalDate date, String status) {
        AttendanceRecord r = new AttendanceRecord();
        r.setEmployeeId(emp);
        r.setAttendanceDate(date);
        r.setStatus(status);
        return r;
    }

    @Test
    @DisplayName("HRMS sync keeps each day under the sheet code its status means, and the monthly totals are unchanged by it")
    void hrmsSync_keepsEachDay_andTotalsAreUnchanged() {
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1")));
        when(attendanceSyncService.syncFromHrms(START, END)).thenReturn(Map.of("success", true, "provider", "STUB"));
        List<AttendanceRecord> raw = new ArrayList<>();
        String[] statuses = new String[31];
        java.util.Arrays.fill(statuses, "Present");
        statuses[2] = "Week Off";             // Sat 23 May
        statuses[3] = "Week Off";             // Sun 24 May
        statuses[4] = "Public Holiday";       // Mon 25 May
        statuses[5] = "LOP";                  // Tue 26 May
        statuses[6] = "Half Day";             // Wed 27 May  - other half LOP
        statuses[7] = "Half Day (Paid)";      // Thu 28 May  - other half paid leave
        statuses[8] = "Leave";                // Fri 29 May  - paid leave
        statuses[9] = "Absent";               // Sat 30 May  - 'A' = paid leave
        statuses[10] = "WFH";                 // Sun 31 May  - counts as present
        for (int d = 0; d < 31; d++) raw.add(hrmsDay("EMP-1", START.plusDays(d), statuses[d]));
        when(legacyRepo.findByDateRange(START, END)).thenReturn(raw);
        when(legacyRepo.findByEmployeeIdAndAttendanceDateBetween("EMP-1", START, END)).thenReturn(raw);

        svc.syncFromHrms(RUN, "admin");

        verify(dayRepo).deleteByRunId(RUN);
        Map<LocalDate, String> days = savedDays();
        assertThat(days).hasSize(31);
        assertThat(days.get(LocalDate.of(2026, 5, 23))).isEqualTo("WO");
        assertThat(days.get(LocalDate.of(2026, 5, 25))).isEqualTo("PH");
        assertThat(days.get(LocalDate.of(2026, 5, 26))).isEqualTo("LOP");
        assertThat(days.get(LocalDate.of(2026, 5, 27))).isEqualTo("HL");
        assertThat(days.get(LocalDate.of(2026, 5, 28))).isEqualTo("HP");
        assertThat(days.get(LocalDate.of(2026, 5, 29))).isEqualTo("A");
        assertThat(days.get(LocalDate.of(2026, 5, 30))).isEqualTo("A");
        assertThat(days.get(LocalDate.of(2026, 5, 31))).isEqualTo("P");
        assertThat(days.get(LocalDate.of(2026, 5, 21))).isEqualTo("P");

        // totals exactly as before the day rows existed (31 days, 9 of them overridden above, so 22 plain 'Present' days):
        // present 22 + WFH 1 + the present half of each half day 0.5 + 0.5; LOP 1 + 0.5; paid leave 1 ('Absent') + 0.5 (paid half)
        PayrollAttendanceRecord rec = savedRecords.get(0);
        assertThat(rec.getPresentDays()).isEqualTo(22 + 1 + 0.5 + 0.5);
        assertThat(rec.getLopDays()).isEqualTo(1.5);
        assertThat(rec.getAbsentDays()).isEqualTo(1.0 + 0.5);              // 'Absent' + paid half
        assertThat(rec.getLeaveDays()).isEqualTo(1);
        assertThat(rec.getWfhDays()).isEqualTo(1);
        assertThat(rec.getHalfDays()).isEqualTo(1);
        assertThat(rec.getPaidHalfDays()).isEqualTo(1);
        assertThat(rec.getPublicHolidayDays()).isEqualTo(1);
        assertThat(rec.getWeekOffDays()).isEqualTo(2);
    }

    @Test
    @DisplayName("whatever the HRMS status says, the day rows kept add up to exactly the monthly totals the sync stored")
    void hrmsSync_dayRowsAlwaysAddUpToTheMonthlyTotals() {
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1")));
        when(attendanceSyncService.syncFromHrms(START, END)).thenReturn(Map.of("success", true, "provider", "STUB"));
        String[] statuses = {
            "Present", "present", "P", "WFH", "Work From Home", "Absent", "A", "Leave", "Paid Leave", "Leave Without Pay",
            "LOP", "Loss of Pay", "Unpaid Leave", "Half Day", "Half-Day", "HL", "Half Day (Paid)", "half day paid",
            "Half Day Unpaid", "Half Day LOP", "Half Day Leave", "Holiday", "Public Holiday", "PH", "H", "Week Off", "Weekly Off",
            "WO", "WH", "Offsite", "Holiday Half Day", "WFH Half Day", "Absent - LOP", "XYZ", ""
        };
        int checked = 0;
        for (String status : statuses) {
            // A status that just says "Leave" is counted in the separate leave_days figure (HR's "CL days"), never in the
            // Paid Leave figure - it always was, and the monthly totals are deliberately unchanged here. It is kept as
            // day code A. The difference is pinned by hrmsLeaveStatus_isKeptAsPaidLeaveButNotInThePaidLeaveTotal below.
            if (com.ofps.common.HrmsDayStatus.classify(status) == com.ofps.common.HrmsDayStatus.Kind.LEAVE) continue;
            for (int pattern = 0; pattern < 2; pattern++) {          // the status on every day, and mixed in among 'Present'
                savedRecords.clear();
                org.mockito.Mockito.clearInvocations(dayRepo);
                List<AttendanceRecord> raw = new ArrayList<>();
                for (int d = 0; d < 31; d++) {
                    raw.add(hrmsDay("EMP-1", START.plusDays(d), pattern == 0 || d % 7 == 3 ? status : "Present"));
                }
                when(legacyRepo.findByDateRange(START, END)).thenReturn(raw);
                when(legacyRepo.findByEmployeeIdAndAttendanceDateBetween("EMP-1", START, END)).thenReturn(raw);

                svc.syncFromHrms(RUN, "admin");

                PayrollAttendanceRecord rec = savedRecords.get(0);
                List<PayrollAttendanceDay> kept = savedDays().entrySet().stream()
                        .map(e -> new PayrollAttendanceDay(RUN, "EMP-1", e.getKey(), e.getValue())).collect(Collectors.toList());
                com.ofps.common.AttendanceDays.Totals fromDays = com.ofps.common.AttendanceDays.totals(kept);
                String where = "status [" + status + "] pattern " + pattern;
                assertThat(fromDays.present()).as(where + " present").isEqualTo(rec.getPresentDays());
                assertThat(fromDays.paidLeave()).as(where + " paid leave").isEqualTo(rec.getAbsentDays());
                assertThat(fromDays.lop()).as(where + " lop").isEqualTo(rec.getLopDays());
                checked++;
            }
        }
        assertThat(checked).isGreaterThan(50);              // the loop really covered the list (not just skipped it)
    }

    @Test
    @DisplayName("a plain 'Leave' status keeps its day as A (paid leave) and counts in CL days, but - as it always did - not in the Paid Leave total")
    void hrmsLeaveStatus_isKeptAsPaidLeaveButNotInThePaidLeaveTotal() {
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1")));
        when(attendanceSyncService.syncFromHrms(START, END)).thenReturn(Map.of("success", true, "provider", "STUB"));
        List<AttendanceRecord> raw = new ArrayList<>();
        for (int d = 0; d < 31; d++) raw.add(hrmsDay("EMP-1", START.plusDays(d), d == 5 ? "Leave" : "Present"));
        when(legacyRepo.findByDateRange(START, END)).thenReturn(raw);
        when(legacyRepo.findByEmployeeIdAndAttendanceDateBetween("EMP-1", START, END)).thenReturn(raw);

        svc.syncFromHrms(RUN, "admin");

        PayrollAttendanceRecord rec = savedRecords.get(0);
        assertThat(savedDays().get(START.plusDays(5))).isEqualTo("A");
        assertThat(rec.getLeaveDays()).isEqualTo(1);
        assertThat(rec.getAbsentDays()).isEqualTo(0.0);
        assertThat(rec.getLopDays()).isEqualTo(0.0);        // and it never costs pay
    }

    @Test
    @DisplayName("whatever codes a day-wise sheet carries, the day rows kept add up to exactly the monthly totals stored")
    void excelUpload_dayRowsAlwaysAddUpToTheMonthlyTotals() throws Exception {
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1")));
        String[] codes = {"P", "A", "HL", "HP", "LOP", "WO", "PH", "p", "lop", "H", "WH"};
        java.util.Random random = new java.util.Random(20260921L);
        for (int sheetNo = 0; sheetNo < 30; sheetNo++) {
            savedRecords.clear();
            org.mockito.Mockito.clearInvocations(dayRepo);
            Map<LocalDate, String> overrides = new HashMap<>();
            for (int d = 0; d < 31; d++) {
                int pick = random.nextInt(codes.length + 2);            // two extra slots = a blank cell
                overrides.put(START.plusDays(d), pick >= codes.length ? null : codes[pick]);
            }

            svc.syncFromXlUpload(RUN, sheet("EMP-1", overrides), "hr");

            PayrollAttendanceRecord rec = savedRecords.get(0);
            List<PayrollAttendanceDay> kept = savedDays().entrySet().stream()
                    .map(e -> new PayrollAttendanceDay(RUN, "EMP-1", e.getKey(), e.getValue())).collect(Collectors.toList());
            com.ofps.common.AttendanceDays.Totals fromDays = com.ofps.common.AttendanceDays.totals(kept);
            assertThat(fromDays.present()).as("sheet " + sheetNo + " present").isEqualTo(rec.getPresentDays());
            assertThat(fromDays.paidLeave()).as("sheet " + sheetNo + " paid leave").isEqualTo(rec.getAbsentDays());
            assertThat(fromDays.lop()).as("sheet " + sheetNo + " lop").isEqualTo(rec.getLopDays());
        }
    }

    @Test
    @DisplayName("HRMS sync flags LOP (or a half day) on a weekend too, naming the dates; LOP on a weekday is clean")
    void hrmsSync_flagsLopOnAWeekend() {
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1"), emp("EMP-2")));
        when(attendanceSyncService.syncFromHrms(START, END)).thenReturn(Map.of("success", true, "provider", "STUB"));
        List<AttendanceRecord> weekendLop = new ArrayList<>();
        List<AttendanceRecord> weekdayLop = new ArrayList<>();
        for (int d = 0; d < 31; d++) {
            LocalDate date = START.plusDays(d);
            boolean weekend = date.getDayOfWeek().getValue() >= 6;
            String base = weekend ? "Week Off" : "Present";
            weekendLop.add(hrmsDay("EMP-1", date, date.equals(LocalDate.of(2026, 5, 23)) ? "LOP"
                    : date.equals(LocalDate.of(2026, 5, 24)) ? "Half Day" : base));
            weekdayLop.add(hrmsDay("EMP-2", date, date.equals(LocalDate.of(2026, 5, 26)) ? "LOP" : base));
        }
        List<AttendanceRecord> all = new ArrayList<>(weekendLop);
        all.addAll(weekdayLop);
        when(legacyRepo.findByDateRange(START, END)).thenReturn(all);
        when(legacyRepo.findByEmployeeIdAndAttendanceDateBetween("EMP-1", START, END)).thenReturn(weekendLop);
        when(legacyRepo.findByEmployeeIdAndAttendanceDateBetween("EMP-2", START, END)).thenReturn(weekdayLop);

        svc.syncFromHrms(RUN, "admin");

        PayrollAttendanceRecord flagged = savedRecords.stream().filter(r -> r.getEmployeeId().equals("EMP-1")).findFirst().orElseThrow();
        PayrollAttendanceRecord clean = savedRecords.stream().filter(r -> r.getEmployeeId().equals("EMP-2")).findFirst().orElseThrow();
        assertThat(flagged.isAnomaly()).isTrue();
        assertThat(flagged.getAnomalyReason()).contains("LOP marked on a weekend or holiday").contains("Sat 23 May").contains("Sun 24 May");
        assertThat(clean.isAnomaly()).isFalse();
        assertThat(clean.getAnomalyReason()).isNull();
    }

    // ── Totals-only import ───────────────────────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("a totals-only import clears older day rows (they would contradict the new totals) and writes none of its own")
    void summaryImport_clearsDayRows() throws Exception {
        when(empRepo.findAll()).thenReturn(List.of(emp("EMP-1")));
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance");
            String[] headers = {"Employee Code", "Employee Name", "Working Days", "Present Days", "LOP Days"};
            Row h = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) h.createCell(i).setCellValue(headers[i]);
            Row r = sheet.createRow(1);
            r.createCell(0).setCellValue("EMP-1"); r.createCell(1).setCellValue("Name");
            r.createCell(2).setCellValue(22); r.createCell(3).setCellValue(20); r.createCell(4).setCellValue(2);
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            wb.write(baos);

            svc.importAttendanceFromExcel(RUN, new MockMultipartFile("file", "att.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", baos.toByteArray()), "hr");
        }

        verify(dayRepo).deleteByRunId(RUN);
        verify(dayRepo, never()).saveAll(any());
    }
}
