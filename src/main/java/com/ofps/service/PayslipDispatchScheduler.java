package com.ofps.service;

import com.ofps.model.CompanyPayrollSettings;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.PayslipDispatchLog;
import com.ofps.repository.CompanyPayrollSettingsRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipDispatchLogRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.Month;
import java.util.List;

/**
 * Auto-dispatches payslips ON the salary day. Runs daily; for every run whose computed
 * salary day ({@link PayPeriodCalculator#getSalaryDay}, last working day, holiday-preponed)
 * is today, it dispatches the run if it is LOCKED/FINALIZED and not yet sent. Gated by the
 * {@code auto_dispatch_enabled} config. A run that is due but NOT locked is alerted and
 * skipped — never auto-sent.
 */
@Component
public class PayslipDispatchScheduler {

    @Autowired private PayrollRunRepository runRepository;
    @Autowired private PayPeriodCalculator payPeriodCalculator;
    @Autowired private CompanyPayrollSettingsRepository payrollSettingsRepository;
    @Autowired private PayslipDispatchLogRepository dispatchLogRepository;
    @Autowired private AsyncPayslipDispatcher asyncDispatcher;
    @Autowired private PayslipDispatchService dispatchService;

    /** Daily at 09:30 — finds runs whose salary day is today and dispatches the locked ones. */
    @Scheduled(cron = "0 30 9 * * ?")
    public void runDailyAutoDispatch() {
        runDailyDispatch(LocalDate.now());
    }

    /** Testable core — pass the date explicitly. */
    public void runDailyDispatch(LocalDate today) {
        boolean enabled = payrollSettingsRepository.findFirstByOrderByIdAsc()
                .map(s -> Boolean.TRUE.equals(s.getAutoDispatchEnabled()))
                .orElse(false);
        if (!enabled) {
            System.out.println("[PayslipDispatchScheduler] auto-dispatch disabled — skipping " + today);
            return;
        }

        for (PayrollRun run : runRepository.findAll()) {
            if (run.getMonth() == null || run.getYear() == null) continue;

            int monthNum;
            try {
                monthNum = Month.valueOf(run.getMonth().toUpperCase()).getValue();
            } catch (Exception e) {
                continue;
            }
            LocalDate salaryDay = payPeriodCalculator.getSalaryDay(monthNum, run.getYear());
            if (!salaryDay.equals(today)) continue; // not due today

            if (run.getStatus() != PayrollRunStatus.PAYMENT_INITIATED
                    && run.getStatus() != PayrollRunStatus.PAID) {
                // Due today but numbers are NOT frozen → alert, never auto-send.
                System.err.println("[PayslipDispatchScheduler] ALERT: run " + run.getPeriodLabel()
                        + " (" + run.getId() + ") is due for dispatch on " + today
                        + " but is NOT locked (status " + run.getStatus() + ") — skipping auto-dispatch.");
                continue;
            }

            // Skip runs already fully dispatched.
            List<PayslipDispatchLog> logs = dispatchLogRepository.findByRunId(run.getId());
            boolean fullyDispatched = !logs.isEmpty()
                    && logs.stream().allMatch(l -> "SENT".equals(l.getStatus()));
            if (fullyDispatched) continue;

            System.out.println("[PayslipDispatchScheduler] dispatching run " + run.getPeriodLabel()
                    + " (" + run.getId() + ") — salary day " + today);
            // Claim through the same database lock a manual send uses, so a scheduled run and an HR click (or another node)
            // can never mail the same payslip twice; a run someone is already sending is simply left to them.
            try {
                List<String> queued = dispatchService.queue(run.getId(), null, false);
                if (!queued.isEmpty()) asyncDispatcher.dispatch(run.getId(), false, new java.util.LinkedHashSet<>(queued));
            } catch (org.springframework.web.server.ResponseStatusException busy) {
                System.out.println("[PayslipDispatchScheduler] run " + run.getPeriodLabel() + " already being sent - skipping: " + busy.getReason());
            }
        }
    }
}
