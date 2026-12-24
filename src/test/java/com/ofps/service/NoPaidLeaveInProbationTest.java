package com.ofps.service;

import com.ofps.common.PaidLeaveRule;
import com.ofps.dto.payroll.AttendanceSyncResultDTO;
import com.ofps.dto.payroll.AttendanceUpdateDTO;
import com.ofps.model.AttendanceRecord;
import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.AttendanceAuditLogRepository;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Owner, 2026-12-22: interns and people in probation have no paid leave. A leave in their attendance sheet is loss of
 * pay, and whoever uploads or reviews it is told so by name.
 *
 * <p>Cycle used throughout: 21 May - 20 Jun 2026 (31 days; 21 May is a Thursday).
 */
class NoPaidLeaveInProbationTest {

    private static final UUID RUN = UUID.randomUUID();
    private static final LocalDate START = LocalDate.of(2026, 5, 21);
    private static final LocalDate END = LocalDate.of(2026, 6, 20);

    private PayrollAttendanceSyncService upload;
    private EmployeeRepository employees;
    private final List<PayrollAttendanceRecord> saved = new ArrayList<>();
    private PayrollRun run;
    private PayrollRunService runs;

    @BeforeEach
    void setUp() {
        runs = mock(PayrollRunService.class);
        PayrollAttendanceRecordRepository records = mock(PayrollAttendanceRecordRepository.class);
        employees = mock(EmployeeRepository.class);
        upload = new PayrollAttendanceSyncService();
        ReflectionTestUtils.setField(upload, "payrollRunService", runs);
        ReflectionTestUtils.setField(upload, "payrollAttendanceRepo", records);
        ReflectionTestUtils.setField(upload, "payrollAttendanceDayRepo", mock(PayrollAttendanceDayRepository.class));
        ReflectionTestUtils.setField(upload, "legacyAttendanceRepo", mock(AttendanceRecordRepository.class));
        ReflectionTestUtils.setField(upload, "employeeRepository", employees);
        ReflectionTestUtils.setField(upload, "auditLogRepository", mock(PayrollAuditLogRepository.class));
        ReflectionTestUtils.setField(upload, "attendanceSyncService", mock(AttendanceSyncService.class));

        run = new PayrollRun();
        run.setId(RUN);
        run.setStatus(PayrollRunStatus.DRAFT);
        run.setMonth("June");
        run.setYear(2026);
        run.setCycleStart(START);
        run.setCycleEnd(END);
        when(runs.getActiveRun(RUN)).thenReturn(run);
        when(runs.getActiveRunForUpdate(RUN)).thenReturn(run);
        when(records.save(any(PayrollAttendanceRecord.class))).thenAnswer(i -> { saved.add(i.getArgument(0)); return i.getArgument(0); });
        when(records.findByRunId(RUN)).thenAnswer(i -> new ArrayList<>(saved));
    }

    private static Employee employee(String id, String name, LocalDate probationEnd, LocalDate internshipEnd) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(name);
        e.setStatus("Active");
        e.setEmploymentType("Full-Time");
        e.setProbationEndDate(probationEnd);
        e.setInternshipEndDate(internshipEnd);
        return e;
    }

    /** Weekdays 'P', weekends 'WO', with the given days overridden. */
    private static MultipartFile sheet(String code, Map<LocalDate, String> overrides) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("Emp Code");
            Row row = sheet.createRow(1);
            row.createCell(0).setCellValue(code);
            for (int d = 0; d < 31; d++) {
                LocalDate date = START.plusDays(d);
                header.createCell(d + 1).setCellValue(String.valueOf(date.getDayOfMonth()));
                row.createCell(d + 1).setCellValue(overrides.getOrDefault(date, date.getDayOfWeek().getValue() >= 6 ? "WO" : "P"));
            }
            header.createCell(36).setCellValue("CYCLE:2026-05-21:2026-06-20");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            wb.write(out);
            return new MockMultipartFile("file", "daywise.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", out.toByteArray());
        }
    }

    private AttendanceSyncResultDTO uploadFor(Employee e, Map<LocalDate, String> days) throws Exception {
        when(employees.findAll()).thenReturn(List.of(e));
        return upload.syncFromXlUpload(RUN, sheet(e.getEmployeeId(), days), "admin");
    }

    private static Map<LocalDate, String> aDayAndAHalfOfLeave() {
        Map<LocalDate, String> days = new HashMap<>();
        days.put(LocalDate.of(2026, 5, 26), "A");    // Tue
        days.put(LocalDate.of(2026, 6, 2), "HP");    // Tue, half day with the other half paid
        return days;
    }

    @Test
    @DisplayName("in probation, a leave is LOP and a paid half-day is a LOP half-day, and the upload says who and which days")
    void probationLeaveBecomesLop() throws Exception {
        AttendanceSyncResultDTO result = uploadFor(employee("E1", "Asha", LocalDate.of(2026, 12, 31), null), aDayAndAHalfOfLeave());

        PayrollAttendanceRecord rec = saved.get(0);
        assertThat(rec.getLopDays()).isEqualTo(1.5);
        assertThat(rec.getAbsentDays()).isZero();
        assertThat(rec.getLeaveDays()).isZero();
        assertThat(rec.getHalfDays()).isEqualTo(1);
        assertThat(rec.getPaidHalfDays()).isZero();
        assertThat(rec.isAnomaly()).as("an anomaly would switch HR's Approve off").isFalse();
        assertThat(rec.getNotes()).isEqualTo(
                "No paid leave (in probation until 31 Dec 2026): 26 May, 02 Jun (half day) marked as leave, counted as LOP.");
        assertThat(result.getLeaveWarnings()).containsExactly("Asha (E1): " + rec.getNotes());
    }

    @Test
    @DisplayName("an intern has no paid leave either")
    void internLeaveBecomesLop() throws Exception {
        uploadFor(employee("E1", "Asha", LocalDate.of(2027, 4, 26), LocalDate.of(2026, 10, 1)), aDayAndAHalfOfLeave());

        assertThat(saved.get(0).getLopDays()).isEqualTo(1.5);
        assertThat(saved.get(0).getNotes()).startsWith("No paid leave (an intern until 01 Oct 2026)");
    }

    @Test
    @DisplayName("after probation the leave is paid, as before, with no warning")
    void confirmedStaffKeepPaidLeave() throws Exception {
        AttendanceSyncResultDTO result = uploadFor(employee("E1", "Asha", LocalDate.of(2025, 10, 30), null), aDayAndAHalfOfLeave());

        assertThat(saved.get(0).getLopDays()).isZero();
        assertThat(saved.get(0).getAbsentDays()).isEqualTo(1.5);
        assertThat(saved.get(0).getNotes()).isNull();
        assertThat(result.getLeaveWarnings()).isEmpty();
    }

    @Test
    @DisplayName("probation ending inside the month: leave before the end is LOP, leave after it is paid")
    void judgedDayByDay() throws Exception {
        uploadFor(employee("E1", "Asha", LocalDate.of(2026, 5, 31), null), aDayAndAHalfOfLeave());

        assertThat(saved.get(0).getLopDays()).isEqualTo(1.0);      // 26 May
        assertThat(saved.get(0).getAbsentDays()).isEqualTo(0.5);   // 02 Jun, after probation
    }

    @Test
    @DisplayName("attendance pulled from HRMS follows the same rule: its Leave is LOP for someone in probation")
    void hrmsLeaveBecomesLop() {
        AttendanceRecordRepository hrms = mock(AttendanceRecordRepository.class);
        ReflectionTestUtils.setField(upload, "legacyAttendanceRepo", hrms);
        AttendanceSyncService connector = (AttendanceSyncService) ReflectionTestUtils.getField(upload, "attendanceSyncService");
        when(connector.syncFromHrms(START, END)).thenReturn(Map.of("success", true, "provider", "STUB"));
        List<AttendanceRecord> raw = new ArrayList<>();
        for (int d = 0; d < 31; d++) {
            AttendanceRecord r = new AttendanceRecord();
            r.setEmployeeId("E1");
            r.setAttendanceDate(START.plusDays(d));
            r.setStatus(d == 5 ? "Leave" : START.plusDays(d).getDayOfWeek().getValue() >= 6 ? "Week Off" : "Present");   // d5 = Tue 26 May
            raw.add(r);
        }
        when(hrms.findByDateRange(START, END)).thenReturn(raw);
        when(hrms.findByEmployeeIdAndAttendanceDateBetween("E1", START, END)).thenReturn(raw);
        Employee asha = employee("E1", "Asha", LocalDate.of(2026, 12, 31), null);
        when(employees.findAll()).thenReturn(List.of(asha));

        AttendanceSyncResultDTO result = upload.syncFromHrms(RUN, "admin");

        assertThat(saved.get(0).getLopDays()).isEqualTo(1.0);
        assertThat(saved.get(0).getAbsentDays()).isZero();
        assertThat(result.getLeaveWarnings()).singleElement().asString().startsWith("Asha (E1): No paid leave").contains("26 May");
    }

    @Test
    @DisplayName("leave cannot be typed back in by hand on the review page")
    void handEditCannotGivePaidLeave() {
        AttendanceReviewService review = new AttendanceReviewService();
        PayrollAttendanceRecordRepository records = mock(PayrollAttendanceRecordRepository.class);
        ReflectionTestUtils.setField(review, "payrollRunService", runs);
        ReflectionTestUtils.setField(review, "attendanceRepo", records);
        ReflectionTestUtils.setField(review, "auditLogRepo", mock(AttendanceAuditLogRepository.class));
        ReflectionTestUtils.setField(review, "auditLogService", mock(AuditLogService.class));
        ReflectionTestUtils.setField(review, "employeeRepository", employees);
        PayrollAttendanceRecord rec = new PayrollAttendanceRecord();
        rec.setRunId(RUN);
        rec.setEmployeeId("E1");
        rec.setTotalWorkingDays(22);
        rec.setPresentDays(21.0);
        rec.setLopDays(1.0);
        when(records.findById(7L)).thenReturn(Optional.of(rec));
        when(employees.findByEmployeeId("E1")).thenReturn(Optional.of(employee("E1", "Asha", LocalDate.of(2026, 12, 31), null)));
        AttendanceUpdateDTO dto = new AttendanceUpdateDTO();
        dto.setAbsentDays(1.0);
        dto.setLopDays(0.0);

        assertThatThrownBy(() -> review.updateAttendanceRecord(RUN, 7L, dto, "hr"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Asha is in probation until 31 Dec 2026, so paid leave is not allowed. Enter the leave as LOP.");
        verify(records, never()).save(any());
    }

    @Test
    @DisplayName("someone on the Probation status with no end date is still in probation; an intern by job title is an intern")
    void statusAndTitleCountWhenNoDates() {
        Employee onStatus = employee("E1", "Asha", null, null);
        onStatus.setStatus("Probation");
        Employee byTitle = employee("E2", "Ravi", null, null);
        byTitle.setDesignation("Software Intern");

        assertThat(PaidLeaveRule.reason(onStatus, START)).isEqualTo("in probation");
        assertThat(PaidLeaveRule.reason(byTitle, START)).isEqualTo("an intern");
        assertThat(PaidLeaveRule.reason(employee("E3", "Sana", null, null), START)).isNull();
    }
}
