package com.ofps.service;

import com.ofps.model.PayrollAdjustment;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollAdjustmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Guards on removing a pay adjustment. Adjustments could previously only be ADDED, so a
 * mistyped bonus during manager review could only be escaped by reverting the whole run.
 * Removal is now possible, but it moves gross/TDS/net — so it must be impossible once the
 * run has left MANAGER_REVIEW, and it must not act on an id from another run.
 *
 * These cases all short-circuit before the recompute, which is what keeps them cheap to
 * pin without standing up the whole computation chain.
 */
class RemoveAdjustmentGuardTest {

    private static final UUID RUN = UUID.randomUUID();

    private PayrollComputationService svc;
    private PayrollRunService runService;
    private PayrollAdjustmentRepository adjustmentRepository;

    @BeforeEach
    void setUp() {
        runService           = mock(PayrollRunService.class);
        adjustmentRepository = mock(PayrollAdjustmentRepository.class);

        svc = new PayrollComputationService();
        ReflectionTestUtils.setField(svc, "runService", runService);
        ReflectionTestUtils.setField(svc, "adjustmentRepository", adjustmentRepository);
    }

    private void runInStatus(PayrollRunStatus status) {
        PayrollRun run = new PayrollRun();
        run.setId(RUN);
        run.setStatus(status);
        when(runService.getActiveRun(RUN)).thenReturn(run);
    }

    private PayrollAdjustment adjustment(UUID owningRun) {
        PayrollAdjustment a = new PayrollAdjustment();
        a.setId(7L);
        a.setRunId(owningRun);
        a.setEmployeeId("EMP-2024-001");
        a.setType(PayrollAdjustment.AdjustmentType.BONUS);
        a.setAmount(new BigDecimal("5000.00"));
        a.setReason("typo");
        return a;
    }

    @Test
    @DisplayName("cannot remove an adjustment once the run has left MANAGER_REVIEW")
    void rejectsOutsideManagerReview() {
        runInStatus(PayrollRunStatus.APPROVED);

        assertThatThrownBy(() -> svc.removeAdjustment(RUN, 7L, "manager"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                        .isEqualTo(HttpStatus.CONFLICT))
                .hasMessageContaining("MANAGER_REVIEW");

        verify(adjustmentRepository, never()).delete(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("unknown adjustment id is a 404, not a silent no-op")
    void rejectsUnknownAdjustment() {
        runInStatus(PayrollRunStatus.MANAGER_REVIEW);
        when(adjustmentRepository.findById(7L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> svc.removeAdjustment(RUN, 7L, "manager"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                        .isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    @DisplayName("an adjustment belonging to a DIFFERENT run cannot be removed via this run")
    void rejectsCrossRunAdjustment() {
        runInStatus(PayrollRunStatus.MANAGER_REVIEW);
        when(adjustmentRepository.findById(7L)).thenReturn(Optional.of(adjustment(UUID.randomUUID())));

        assertThatThrownBy(() -> svc.removeAdjustment(RUN, 7L, "manager"))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode())
                        .isEqualTo(HttpStatus.BAD_REQUEST))
                .hasMessageContaining("does not belong to run");

        verify(adjustmentRepository, never()).delete(org.mockito.ArgumentMatchers.any());
    }
}
