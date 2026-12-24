package com.ofps.service;

import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRecordRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * What the Admin needs from a pay run before a payment can be asked for from it ({@code CompensationRequestService.proposeInRun}):
 * the run must be in manager review, because the payment is folded into its records, and the employee must be on it. These are
 * the refusals the manual adjustment always gave, asked before anything is saved.
 */
class PayrollComputationServiceManualPaymentTest {

    private static final UUID RUN_ID = UUID.randomUUID();

    private PayrollComputationService svc;
    private PayrollRunService runService;
    private PayrollAttendanceRecordRepository attendance;
    private PayrollRecordRepository records;
    private PayrollRun run;

    @BeforeEach
    void setUp() {
        runService = mock(PayrollRunService.class);
        attendance = mock(PayrollAttendanceRecordRepository.class);
        records = mock(PayrollRecordRepository.class);

        svc = new PayrollComputationService();
        ReflectionTestUtils.setField(svc, "runService", runService);
        ReflectionTestUtils.setField(svc, "attendanceRepo", attendance);
        ReflectionTestUtils.setField(svc, "recordRepository", records);

        run = new PayrollRun();
        run.setId(RUN_ID);
        run.setCycleStart(LocalDate.of(2026, 9, 21));
        run.setStatus(PayrollRunStatus.MANAGER_REVIEW);
        when(runService.getActiveRun(RUN_ID)).thenReturn(run);
        when(attendance.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(Optional.of(new PayrollAttendanceRecord()));
    }

    @Test
    @DisplayName("a run in manager review that the employee is on is the run the payment goes into")
    void aRunInManagerReviewWithTheEmployeeOnIt() {
        assertThat(svc.runForManualPayment(RUN_ID, "EMP-1")).isSameAs(run);
    }

    @Test
    @DisplayName("any other state is refused with the state named, because the figures are downstream of sign-off")
    void anyOtherStateIsRefused() {
        for (PayrollRunStatus status : PayrollRunStatus.values()) {
            if (status == PayrollRunStatus.MANAGER_REVIEW) continue;
            run.setStatus(status);
            assertThatThrownBy(() -> svc.runForManualPayment(RUN_ID, "EMP-1"))
                    .as(status.name())
                    .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                        assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                        assertThat(e.getReason()).isEqualTo("Adjustments allowed only in MANAGER_REVIEW. Current: " + status);
                    });
        }
    }

    @Test
    @DisplayName("an employee who is not on the run is a 404 naming them")
    void anEmployeeNotOnTheRun() {
        assertThatThrownBy(() -> svc.runForManualPayment(RUN_ID, "EMP-GONE"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(e.getReason()).isEqualTo("Attendance record not found for employee: EMP-GONE");
                });
    }

    @Test
    @DisplayName("the record of one employee in a run is read as it stands, and a missing one is a 404")
    void theRecordOfOneEmployee() {
        PayrollRecord rec = new PayrollRecord();
        when(records.findByRunIdAndEmployeeId(RUN_ID, "EMP-1")).thenReturn(Optional.of(rec));
        when(records.findByRunIdAndEmployeeId(RUN_ID, "EMP-GONE")).thenReturn(Optional.empty());

        assertThat(svc.recordOf(RUN_ID, "EMP-1")).isSameAs(rec);
        assertThatThrownBy(() -> svc.recordOf(RUN_ID, "EMP-GONE"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(e.getReason()).isEqualTo("No payroll record for EMP-GONE in this run.");
                });
    }
}
