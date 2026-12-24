package com.ofps.service;

import com.ofps.dto.payroll.AttendanceUpdateDTO;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.AttendanceAuditLogRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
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
 * Regression tests for CALC-UI-001: the Attendance table accepted a negative
 * LOP value (-1) and saved it, silently inflating derived pay days
 * (month days − lop_days) past the calendar month. Day counts must be
 * rejected with a 400 BEFORE anything is persisted or audited.
 */
class AttendanceNegativeLopValidationTest {

    private static final UUID RUN = UUID.randomUUID();
    private static final long REC = 42L;

    private AttendanceReviewService svc;
    private PayrollAttendanceRecordRepository attendanceRepo;
    private AttendanceAuditLogRepository auditRepo;
    private PayrollAttendanceRecord rec;

    @BeforeEach
    void setUp() {
        PayrollRunService runService = mock(PayrollRunService.class);
        attendanceRepo = mock(PayrollAttendanceRecordRepository.class);
        auditRepo = mock(AttendanceAuditLogRepository.class);
        AuditLogService auditLogService = mock(AuditLogService.class);

        PayrollRun run = new PayrollRun();
        run.setStatus(PayrollRunStatus.DRAFT);           // editable state — Step 1 of the wizard
        when(runService.getActiveRun(RUN)).thenReturn(run);

        rec = new PayrollAttendanceRecord();
        rec.setRunId(RUN);
        rec.setEmployeeId("EMP-2024-001");
        rec.setTotalWorkingDays(22);
        rec.setTotalMonthDays(31);
        rec.setPresentDays(22.0);
        rec.setLopDays(0.0);
        when(attendanceRepo.findById(REC)).thenReturn(Optional.of(rec));
        when(attendanceRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        svc = new AttendanceReviewService();
        ReflectionTestUtils.setField(svc, "payrollRunService", runService);
        ReflectionTestUtils.setField(svc, "attendanceRepo", attendanceRepo);
        ReflectionTestUtils.setField(svc, "auditLogRepo", auditRepo);
        ReflectionTestUtils.setField(svc, "auditLogService", auditLogService);
    }

    private AttendanceUpdateDTO lop(Double days) {
        AttendanceUpdateDTO dto = new AttendanceUpdateDTO();
        dto.setLopDays(days);
        return dto;
    }

    @Test
    @DisplayName("lopDays = -1 is rejected with 400 'LOP days cannot be negative' and nothing is saved")
    void negativeLopIsRejectedAndNotSaved() {
        assertThatThrownBy(() -> svc.updateAttendanceRecord(RUN, REC, lop(-1.0), "admin"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("LOP days cannot be negative.");
                });

        verify(attendanceRepo, never()).save(any());
        verify(auditRepo, never()).save(any());
        assertThat(rec.getLopDays()).isZero();           // record untouched
    }

    @Test
    @DisplayName("negative presentDays is likewise rejected before anything is persisted")
    void negativePresentDaysIsRejected() {
        AttendanceUpdateDTO dto = new AttendanceUpdateDTO();
        dto.setPresentDays(-3.0);

        assertThatThrownBy(() -> svc.updateAttendanceRecord(RUN, REC, dto, "admin"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e ->
                        assertThat(e.getReason()).isEqualTo("Present days cannot be negative."));

        verify(attendanceRepo, never()).save(any());
    }

    @Test
    @DisplayName("bulk-update with a negative LOP fails the whole request instead of silently updating nothing")
    void bulkNegativeLopFailsUpFront() {
        assertThatThrownBy(() -> svc.bulkUpdateLopDays(RUN, List.of(REC), -1, "admin"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("LOP days cannot be negative.");
                });

        verify(attendanceRepo, never()).save(any());
    }

    @Test
    @DisplayName("control: a valid LOP edit (0 → 2) still saves and keeps pay days inside the month")
    void validLopStillSaves() {
        rec.setPresentDays(20.0);                        // 20 + 2 ≤ 22 working days
        PayrollAttendanceRecord saved = svc.updateAttendanceRecord(RUN, REC, lop(2.0), "admin");

        assertThat(saved.getLopDays()).isEqualTo(2.0);
        assertThat(saved.getPayDays()).isEqualTo(29.0);  // 31 − 2, never above month days
        verify(attendanceRepo).save(any());
    }
}
