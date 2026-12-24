package com.ofps.controller;

import com.ofps.model.AttendanceFlag;
import com.ofps.repository.AttendanceFlagRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** MGR-ATT-003: what HR sees for a manager's flag, and how it is closed. */
class HrAttendanceFlagControllerTest {

    private HrAttendanceFlagController ctrl;
    private AttendanceFlagRepository repo;

    @BeforeEach
    void setUp() {
        repo = mock(AttendanceFlagRepository.class);
        ctrl = new HrAttendanceFlagController();
        ReflectionTestUtils.setField(ctrl, "flagRepository", repo);
        when(repo.save(org.mockito.ArgumentMatchers.any(AttendanceFlag.class))).thenAnswer(i -> i.getArgument(0));
    }

    private AttendanceFlag flag(long id, String status) {
        AttendanceFlag f = new AttendanceFlag();
        f.setId(id);
        f.setEmployeeId("EMP-DEMO");
        f.setEmployeeName("Demo Employee");
        f.setPeriodLabel("July 2026");
        f.setManagerEmail("manager1@oryfolks.com");
        f.setManagerNote("Present days (31) exceeds total calendar days (22).");
        f.setStatus(status);
        f.setCreatedAt(java.time.LocalDateTime.of(2026, 10, 6, 10, 9));
        return f;
    }

    @Test
    @SuppressWarnings("unchecked")
    void listShowsEmployeeNamePeriodManagerNoteAndTimestamp() {
        when(repo.findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc("OPEN")).thenReturn(List.of(flag(1, "OPEN")));

        List<Map<String, Object>> rows = ctrl.list("OPEN").getBody().getData();

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("employeeName", "Demo Employee")
                .containsEntry("period", "July 2026")
                .containsEntry("managerEmail", "manager1@oryfolks.com")
                .containsEntry("managerNote", "Present days (31) exceeds total calendar days (22).")
                .containsEntry("status", "OPEN");
        assertThat(rows.get(0).get("flaggedAt")).isNotNull();
    }

    @Test
    void allReturnsOpenAndResolvedNewestFirst() {
        when(repo.findByDeletedAtIsNullOrderByCreatedAtDesc()).thenReturn(List.of(flag(2, "OPEN"), flag(1, "RESOLVED")));

        assertThat(ctrl.list("all").getBody().getData()).extracting(m -> m.get("id")).containsExactly(2L, 1L);
    }

    @Test
    void resolveRecordsWhoWhenAndWhy_andCannotBeDoneTwice() {
        AttendanceFlag f = flag(1, "OPEN");
        when(repo.findById(1L)).thenReturn(Optional.of(f));
        HrAttendanceFlagController.ResolveRequest body = new HrAttendanceFlagController.ResolveRequest();
        body.note = "  Sheet typo, corrected  ";

        var first = ctrl.resolve(1L, body, () -> "hr.priya");

        assertThat(first.getStatusCode().value()).isEqualTo(200);
        assertThat(f.getStatus()).isEqualTo("RESOLVED");
        assertThat(f.getResolvedBy()).isEqualTo("hr.priya");
        assertThat(f.getResolvedAt()).isNotNull();
        assertThat(f.getResolutionNote()).isEqualTo("Sheet typo, corrected");
        assertThat(ctrl.resolve(1L, body, () -> "hr.priya").getStatusCode().value()).isEqualTo(409);
        assertThat(ctrl.resolve(99L, body, () -> "hr.priya").getStatusCode().value()).isEqualTo(404);
    }
}
