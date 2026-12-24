package com.ofps.service;

import com.ofps.model.CompanyPayrollSettings;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.CompanyPayrollSettingsRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipDispatchLogRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PayslipDispatchSchedulerTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 6, 30); // June salary day in tests

    private PayrollRunRepository runRepo;
    private PayPeriodCalculator calc;
    private CompanyPayrollSettingsRepository settingsRepo;
    private PayslipDispatchLogRepository logRepo;
    private AsyncPayslipDispatcher asyncDispatcher;
    private PayslipDispatchService dispatchService;

    private PayslipDispatchScheduler scheduler(boolean autoEnabled, PayrollRun run) {
        runRepo = mock(PayrollRunRepository.class);
        calc = mock(PayPeriodCalculator.class);
        settingsRepo = mock(CompanyPayrollSettingsRepository.class);
        logRepo = mock(PayslipDispatchLogRepository.class);
        asyncDispatcher = mock(AsyncPayslipDispatcher.class);
        dispatchService = mock(PayslipDispatchService.class);
        when(dispatchService.queue(any(), any(), eq(false))).thenReturn(java.util.List.of("EMP-1"));

        CompanyPayrollSettings cfg = new CompanyPayrollSettings();
        cfg.setAutoDispatchEnabled(autoEnabled);
        when(settingsRepo.findFirstByOrderByIdAsc()).thenReturn(Optional.of(cfg));
        when(runRepo.findAll()).thenReturn(List.of(run));
        // June run's salary day == TODAY (due today); not-yet-dispatched (no logs)
        when(calc.getSalaryDay(eq(6), eq(2026))).thenReturn(TODAY);
        when(logRepo.findByRunId(run.getId())).thenReturn(List.of());

        PayslipDispatchScheduler s = new PayslipDispatchScheduler();
        ReflectionTestUtils.setField(s, "runRepository", runRepo);
        ReflectionTestUtils.setField(s, "payPeriodCalculator", calc);
        ReflectionTestUtils.setField(s, "payrollSettingsRepository", settingsRepo);
        ReflectionTestUtils.setField(s, "dispatchLogRepository", logRepo);
        ReflectionTestUtils.setField(s, "asyncDispatcher", asyncDispatcher);
        ReflectionTestUtils.setField(s, "dispatchService", dispatchService);
        return s;
    }

    private PayrollRun run(PayrollRunStatus status) {
        PayrollRun r = new PayrollRun();
        r.setId(UUID.randomUUID());
        r.setStatus(status);
        r.setMonth("June");
        r.setYear(2026);
        r.setPeriodLabel("JUN 2026");
        return r;
    }

    @Test
    @DisplayName("LOCKED run whose salary day is today is auto-dispatched")
    void lockedDueRunDispatched() {
        PayrollRun run = run(PayrollRunStatus.PAYMENT_INITIATED);
        scheduler(true, run).runDailyDispatch(TODAY);
        verify(asyncDispatcher, times(1)).dispatch(eq(run.getId()), eq(false), eq(new java.util.LinkedHashSet<>(java.util.List.of("EMP-1"))));
    }

    @Test
    @DisplayName("a due run that is NOT locked is alerted, never auto-sent")
    void unlockedDueRunNotSent() {
        PayrollRun run = run(PayrollRunStatus.MANAGER_REVIEW); // due today but not frozen
        scheduler(true, run).runDailyDispatch(TODAY);
        verify(asyncDispatcher, never()).dispatch(eq(run.getId()), anyBooleanWrapper());
    }

    @Test
    @DisplayName("auto_dispatch_enabled = false suppresses the scheduler")
    void autoDispatchDisabledSuppresses() {
        PayrollRun run = run(PayrollRunStatus.PAYMENT_INITIATED);
        scheduler(false, run).runDailyDispatch(TODAY);
        verify(asyncDispatcher, never()).dispatch(eq(run.getId()), anyBooleanWrapper());
    }

    @Test
    @DisplayName("a run whose salary day is NOT today is left alone")
    void notDueTodayIgnored() {
        PayrollRun run = run(PayrollRunStatus.PAYMENT_INITIATED);
        PayslipDispatchScheduler s = scheduler(true, run);
        when(calc.getSalaryDay(eq(6), eq(2026))).thenReturn(TODAY.minusDays(3)); // not today
        s.runDailyDispatch(TODAY);
        verify(asyncDispatcher, never()).dispatch(eq(run.getId()), anyBooleanWrapper());
    }

    // helper: Mockito boolean matcher returning a primitive
    private static boolean anyBooleanWrapper() {
        return org.mockito.ArgumentMatchers.anyBoolean();
    }
}
