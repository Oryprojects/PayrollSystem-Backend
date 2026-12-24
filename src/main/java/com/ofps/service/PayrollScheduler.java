package com.ofps.service;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.Month;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

@Component
public class PayrollScheduler {

    private final AttendanceSyncService attendanceSyncService;
    private final EmailService emailService;
    private final PayPeriodCalculator payPeriodCalculator;
    private final com.ofps.repository.CompanySettingsRepository settingsRepository;
    private final ScheduledJobClaims jobClaims;

    public PayrollScheduler(AttendanceSyncService attendanceSyncService,
                            EmailService emailService,
                            PayPeriodCalculator payPeriodCalculator,
                            com.ofps.repository.CompanySettingsRepository settingsRepository,
                            ScheduledJobClaims jobClaims) {
        this.attendanceSyncService = attendanceSyncService;
        this.emailService = emailService;
        this.payPeriodCalculator = payPeriodCalculator;
        this.settingsRepository = settingsRepository;
        this.jobClaims = jobClaims;
    }

    /** Alert recipient comes from Settings (payroll_alert_email) — the previous
     *  hardcoded hr@/admin@oryfolks.com addresses silently mailed mailboxes that
     *  may not exist. Null when unconfigured: the caller skips the send and logs,
     *  rather than inventing an address. */
    private String alertRecipient() {
        return settingsRepository.findFirstByOrderByIdDesc()
                .map(com.ofps.model.CompanySettings::getPayrollAlertEmail)
                .filter(e -> e != null && !e.isBlank())
                .orElse(null);
    }

    /**
     * Looks every day at 18:00 and pulls attendance on the last day of the pay cycle (the 20th on the default cycle), when the
     * cycle's attendance is complete.
     */
    @Scheduled(cron = "0 0 18 * * ?")
    public void executeMonthlyAutoSync() {
        runMonthlyAutoSync(LocalDate.now());
    }

    /** Testable core — pass the date explicitly. Every instance fires; only the one that claims the month runs it
     *  (and sends its success or failure mail). */
    void runMonthlyAutoSync(LocalDate today) { // e.g. Jan 20 2026
        java.time.YearMonth payMonth = PayPeriodCalculator.payMonthContaining(today);
        LocalDate cycleEnd = payPeriodCalculator.getPayPeriodEnd(payMonth.getMonthValue(), payMonth.getYear()); // Jan 20 2026
        if (!today.equals(cycleEnd)) return;
        if (!jobClaims.claim("payroll-auto-sync:" + payMonth)) {
            System.out.println("[PayrollScheduler] Another instance is running this month's auto-sync — nothing to do here");
            return;
        }
        LocalDate cycleStart = payPeriodCalculator.getPayPeriodStart(payMonth.getMonthValue(), payMonth.getYear()); // Dec 21 2025

        String payMonthName = capitalize(payMonth.getMonth().toString());
        int payYear = payMonth.getYear();

        System.out.println("[PayrollScheduler] Starting auto-sync for " + payMonthName + " " + payYear
                + " (cycle " + cycleStart + " → " + cycleEnd + ")");

        trySync(payMonthName, payYear, cycleStart, cycleEnd, 1);
    }

    private void trySync(String payMonthName, int payYear,
                         LocalDate cycleStart, LocalDate cycleEnd, int attempt) {
        try {
            Map<String, Object> result = attendanceSyncService.syncFromHrms(cycleStart, cycleEnd);
            boolean success = Boolean.TRUE.equals(result.get("success"));

            if (success) {
                int syncedCount = result.get("synced") instanceof Number
                        ? ((Number) result.get("synced")).intValue() : 0;
                int monthNum = Month.valueOf(payMonthName.toUpperCase()).getValue();
                int workingDays = payPeriodCalculator.getWorkingDaysInPeriod(monthNum, payYear);
                String periodLabel = payPeriodCalculator.getPayPeriodLabel(monthNum, payYear);

                System.out.println("[PayrollScheduler] Sync successful: " + syncedCount + " records");
                String recipient = alertRecipient();
                if (recipient != null) {
                    emailService.sendAttendanceSyncSuccess(
                            recipient, payMonthName, payYear,
                            syncedCount, periodLabel, workingDays);
                } else {
                    System.err.println("[PayrollScheduler] No payroll alert email configured in Settings — sync-success mail skipped");
                }
            } else {
                String msg = result.getOrDefault("message", "Unknown error").toString();
                System.err.println("[PayrollScheduler] Sync attempt " + attempt + " returned failure: " + msg);
                scheduleRetry(payMonthName, payYear, cycleStart, cycleEnd, attempt);
            }
        } catch (Exception e) {
            System.err.println("[PayrollScheduler] Sync attempt " + attempt + " threw: " + e.getMessage());
            scheduleRetry(payMonthName, payYear, cycleStart, cycleEnd, attempt);
        }
    }

    private void scheduleRetry(String payMonthName, int payYear,
                                LocalDate cycleStart, LocalDate cycleEnd, int attempt) {
        if (attempt >= 3) {
            System.err.println("[PayrollScheduler] All 3 attempts exhausted. Alerting admin.");
            String recipient = alertRecipient();
            if (recipient != null) {
                emailService.sendSyncFailureAlert(recipient, payMonthName, payYear, attempt);
            } else {
                System.err.println("[PayrollScheduler] No payroll alert email configured in Settings — failure alert skipped");
            }
            return;
        }
        System.out.println("[PayrollScheduler] Scheduling retry " + (attempt + 1) + " in 2 hours");
        // Non-blocking: uses a daemon thread in the common pool after a 2-hour delay.
        // Payroll scheduler thread is NOT blocked.
        CompletableFuture.runAsync(
                () -> trySync(payMonthName, payYear, cycleStart, cycleEnd, attempt + 1),
                CompletableFuture.delayedExecutor(7200, TimeUnit.SECONDS)
        );
    }

    private String capitalize(String s) {
        if (s == null || s.isBlank()) return s;
        return s.substring(0, 1).toUpperCase() + s.substring(1).toLowerCase();
    }
}
