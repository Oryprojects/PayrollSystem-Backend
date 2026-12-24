package com.ofps.service;

import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollAuditLogRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.ofps.model.PayrollRunStatus.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * findLastAttendanceLockedRun() backs the HR "Attendance" page's default period
 * selection — it must land HR on the period whose attendance genuinely got locked
 * in (ATTENDANCE_LOCKED or later, including PAID), not an in-progress DRAFT/
 * ATTENDANCE_REVIEW run that may still be empty.
 */
@ExtendWith(MockitoExtension.class)
class PayrollRunServiceTest {

    @Mock private PayrollRunRepository runRepo;
    @Mock private PayrollAuditLogRepository auditRepo;

    private PayrollRunService service;

    @BeforeEach
    void setUp() {
        service = new PayrollRunService(runRepo, auditRepo);
    }

    private PayrollRun run(PayrollRunStatus status, LocalDateTime createdAt) {
        PayrollRun r = new PayrollRun();
        r.setId(UUID.randomUUID());
        r.setStatus(status);
        r.setCreatedAt(createdAt);
        return r;
    }

    @Test
    @DisplayName("picks the most recent run at ATTENDANCE_LOCKED or later, ignoring DRAFT/ATTENDANCE_REVIEW")
    void picksMostRecentLockedOrLaterRun() {
        PayrollRun draft   = run(DRAFT, LocalDateTime.of(2026, 8, 1, 0, 0));
        PayrollRun review  = run(ATTENDANCE_REVIEW, LocalDateTime.of(2026, 8, 3, 0, 0));
        PayrollRun locked  = run(ATTENDANCE_LOCKED, LocalDateTime.of(2026, 7, 1, 0, 0));
        PayrollRun paid    = run(PAID, LocalDateTime.of(2026, 6, 1, 0, 0));
        when(runRepo.findAll()).thenReturn(List.of(draft, review, locked, paid));

        Optional<PayrollRun> result = service.findLastAttendanceLockedRun();

        assertThat(result).contains(locked);
    }

    @Test
    @DisplayName("PAID counts as attendance-locked — a completed run was still used for payroll")
    void paidRunCountsAsLastLocked() {
        PayrollRun paid = run(PAID, LocalDateTime.of(2026, 7, 1, 0, 0));
        when(runRepo.findAll()).thenReturn(List.of(paid));

        assertThat(service.findLastAttendanceLockedRun()).contains(paid);
    }

    @Test
    @DisplayName("empty when every run is still DRAFT or ATTENDANCE_REVIEW")
    void emptyWhenNoRunHasReachedLocked() {
        PayrollRun draft  = run(DRAFT, LocalDateTime.of(2026, 8, 1, 0, 0));
        PayrollRun review = run(ATTENDANCE_REVIEW, LocalDateTime.of(2026, 8, 3, 0, 0));
        when(runRepo.findAll()).thenReturn(List.of(draft, review));

        assertThat(service.findLastAttendanceLockedRun()).isEmpty();
    }

    @Test
    @DisplayName("empty when there are no runs at all")
    void emptyWhenNoRuns() {
        when(runRepo.findAll()).thenReturn(List.of());

        assertThat(service.findLastAttendanceLockedRun()).isEmpty();
    }
}
