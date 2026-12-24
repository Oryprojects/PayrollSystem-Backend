package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** When a mistyped salary may still be typed over (the payslip case is covered over HTTP in PayCorrectionIntegrationTest). */
class PayCorrectionServiceTest {

    private final PayrollRecordRepository records = mock(PayrollRecordRepository.class);
    private final PayrollRunRepository runs = mock(PayrollRunRepository.class);
    private final CompensationRequestRepository requests = mock(CompensationRequestRepository.class);
    private final PayCorrectionService service = new PayCorrectionService();
    private final Employee employee = new Employee();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "payslipRepository", mock(PayslipRepository.class));
        ReflectionTestUtils.setField(service, "recordRepository", records);
        ReflectionTestUtils.setField(service, "runRepository", runs);
        ReflectionTestUtils.setField(service, "requests", requests);
        employee.setEmployeeId("EMP-1");
    }

    private void inRun(PayrollRunStatus status) {
        UUID id = UUID.randomUUID();
        PayrollRun run = new PayrollRun();
        run.setId(id);
        run.setStatus(status);
        run.setPeriodLabel("NOV 2026");
        PayrollRecord record = new PayrollRecord();
        record.setRunId(id);
        record.setEmployeeId("EMP-1");
        when(records.findByEmployeeId("EMP-1")).thenReturn(List.of(record));
        when(runs.findById(id)).thenReturn(Optional.of(run));
    }

    private void raise(CompensationRequest.Status status) {
        when(requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull("EMP-1",
                Set.of(CompensationRequest.Kind.INCREMENT), status == CompensationRequest.Status.PENDING
                        ? Set.of(status) : Set.of(CompensationRequest.Status.APPROVED, CompensationRequest.Status.APPLIED)))
                .thenReturn(List.of(new CompensationRequest()));
    }

    @Test
    @DisplayName("a pay run still open for calculation does not lock it")
    void openRunsDoNotLock() {
        inRun(PayrollRunStatus.MANAGER_REVIEW);
        assertThat(service.refusal(employee)).isNull();
    }

    @Test
    @DisplayName("a signed-off pay run locks it, and says which")
    void approvedRunLocks() {
        inRun(PayrollRunStatus.APPROVED);
        assertThat(service.refusal(employee)).contains("approved NOV 2026 pay run");
    }

    @Test
    @DisplayName("an approved raise locks it; a waiting one has to be decided first")
    void raisesLock() {
        raise(CompensationRequest.Status.APPROVED);
        assertThat(service.refusal(employee)).contains("raise is on record");
    }

    @Test
    @DisplayName("a raise waiting for HR")
    void waitingRaise() {
        raise(CompensationRequest.Status.PENDING);
        assertThat(service.refusal(employee)).contains("waiting for HR");
    }
}
