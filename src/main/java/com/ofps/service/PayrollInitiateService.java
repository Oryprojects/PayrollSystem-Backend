package com.ofps.service;

import com.ofps.dto.payroll.InitiateSummaryDTO;
import com.ofps.model.PayrollAuditLog;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAuditLogRepository;
import com.ofps.repository.PayrollRunRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;

@Service
public class PayrollInitiateService {

    @Autowired private PayrollRunRepository payrollRunRepository;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private PayPeriodCalculator payPeriodCalculator;
    @Autowired private PayrollAuditLogRepository auditLogRepository;
    @Autowired private PayrollRunResetService runResetService;

    /**
     * Which pay month is actually being worked on {@code today}.
     *
     * <p>Pay month M covers the cycle (M-1)-21 → M-20 and is paid on the last working
     * day of M. So the window in which M is processed runs from its cutoff (M-20) right
     * through to its pay date (end of M) — that whole stretch is when attendance is
     * frozen, payroll computed, approved and paid.
     *
     * <p>This used to pivot on the CYCLE END (the 20th): from the 21st onward it jumped
     * straight to M+1. That made the 21st→month-end window — precisely when month M is
     * paid — suggest M+1 instead, so on 27 Jul the wizard offered AUG and July could
     * never be initiated at all. That was fixed by pivoting on the PAY DATE instead —
     * but a pure date comparison still only asks "has M's pay date passed?", not "was M
     * actually paid?". Those silently diverge the moment a run falls behind: on 28 Jul
     * 2026 the wizard offered AUG (today was already past 21 Jul, inside August's own
     * window) while JUL 2026 sat unpaid in DRAFT — an AUG run got created and computed
     * on top of it, and July was never recovered until someone noticed by hand.
     *
     * <p>Both directions are now driven by the actual run status instead of the
     * calendar: roll forward past a month only once it has genuinely reached PAID, and
     * roll backward through any run of earlier months that were started but never
     * finished — landing on the oldest one still owed. A month with no run at all is
     * never treated as backlog (nothing to resume), so a company's pre-OFPS history
     * can't turn into a phantom multi-month walk-back.
     */
    public YearMonth parsePeriodLabel(String periodLabel) {
        if (periodLabel == null || periodLabel.isBlank()) {
            throw new IllegalArgumentException("periodLabel is required");
        }
        String normalized = periodLabel.trim();
        String[] parts = normalized.split("\\s+");
        if (parts.length != 2) {
            throw new IllegalArgumentException("Invalid period label '" + periodLabel + "'. Expected 'MMM YYYY' (e.g. 'JAN 2025')");
        }
        String canonical = parts[0].substring(0, 1).toUpperCase()
                + parts[0].substring(1).toLowerCase()
                + " " + parts[1];
        return YearMonth.parse(canonical, DateTimeFormatter.ofPattern("MMM uuuu", Locale.ENGLISH));
    }

    public YearMonth getRunYearMonth(PayrollRun run) {
        if (run == null) return null;
        if (run.getPeriodLabel() != null) {
            try {
                return parsePeriodLabel(run.getPeriodLabel());
            } catch (Exception ignored) {}
        }
        if (run.getMonth() != null && run.getYear() != null) {
            try {
                Month m = Month.valueOf(run.getMonth().toUpperCase().trim());
                return YearMonth.of(run.getYear(), m);
            } catch (Exception ignored) {}
        }
        if (run.getCycleEnd() != null) {
            return YearMonth.of(run.getCycleEnd().getYear(), run.getCycleEnd().getMonth());
        }
        return null;
    }

    public YearMonth getLatestPaidMonth() {
        return getLatestPaidMonth(null);
    }

    public YearMonth getLatestPaidMonth(java.util.List<PayrollRun> allRuns) {
        YearMonth candidate = YearMonth.of(LocalDate.now().getYear(), LocalDate.now().getMonth());
        for (int i = 0; i <= 24; i++) {
            YearMonth ym = candidate.minusMonths(i);
            Optional<PayrollRun> run = findRunForMonth(ym, allRuns);
            if (run.isPresent() && run.get().getStatus() == PayrollRunStatus.PAID) {
                return ym;
            }
        }
        return null;
    }

    public YearMonth suggestedPayMonth(LocalDate today) {
        return suggestedPayMonth(today, null);
    }

    /**
     * The month to work on now: by the calendar and the latest paid month (see {@link #suggestedByDate}), but never past a
     * month that was skipped. If an earlier month has no run or is not paid, that one is owed first ({@link PayrollMonthOrder}),
     * so the wizard cannot jump ahead to a later month and leave it behind.
     */
    public YearMonth suggestedPayMonth(LocalDate today, java.util.List<PayrollRun> allRuns) {
        java.util.List<PayrollRun> runs = allRuns != null ? allRuns : payrollRunRepository.findAll();
        YearMonth byDate = suggestedByDate(today, runs);
        return PayrollMonthOrder.firstOwed(runs)
                .filter(owed -> owed.isBefore(byDate))
                .orElse(byDate);
    }

    private YearMonth suggestedByDate(LocalDate today, java.util.List<PayrollRun> allRuns) {
        YearMonth candidate = YearMonth.of(today.getYear(), today.getMonth());

        // Forward: skip past months that are genuinely PAID already (bounded)
        for (int guard = 0; guard < 24 && isMonthPaid(candidate, allRuns); guard++) {
            YearMonth next = candidate.plusMonths(1);
            LocalDate nextCycleStart = payPeriodCalculator.getPayPeriodStart(next.getMonthValue(), next.getYear());
            if (nextCycleStart.isAfter(today)) break;
            candidate = next;
        }

        // Backward: Find if there is any PAID run in the last 24 months.
        YearMonth lastPaidMonth = null;
        for (int i = 1; i <= 24; i++) {
            YearMonth ym = candidate.minusMonths(i);
            Optional<PayrollRun> run = findRunForMonth(ym, allRuns);
            if (run.isPresent() && run.get().getStatus() == PayrollRunStatus.PAID) {
                lastPaidMonth = ym;
                break;
            }
        }

        if (lastPaidMonth != null) {
            // Check if any month between lastPaidMonth and candidate was deleted for correction
            java.util.Set<String> correctedAwayPeriods = auditLogRepository
                    .findByAction("PAID_RUN_DELETED_FOR_CORRECTION").stream()
                    .map(PayrollAuditLog::getNotes)
                    .filter(java.util.Objects::nonNull)
                    .collect(java.util.stream.Collectors.toSet());

            for (YearMonth ym = lastPaidMonth.minusMonths(12); ym.isBefore(lastPaidMonth); ym = ym.plusMonths(1)) {
                String label = ym.getMonth().name().substring(0, 3) + " " + ym.getYear();
                boolean wasCorrected = correctedAwayPeriods.stream()
                        .anyMatch(notes -> notes.contains("Run " + label + " "));
                if (wasCorrected && !isMonthPaid(ym, allRuns)) {
                    return ym;
                }
            }

            // Next owed month is lastPaidMonth.plusMonths(1)
            YearMonth nextOwed = lastPaidMonth.plusMonths(1);
            LocalDate nextCycleStart = payPeriodCalculator.getPayPeriodStart(nextOwed.getMonthValue(), nextOwed.getYear());
            if (!nextCycleStart.isAfter(today)) {
                return nextOwed;
            }
            return lastPaidMonth;
        }

        // If no past month was paid, check if an earlier month was started (DRAFT/COMPUTED)
        for (int i = 1; i <= 24; i++) {
            YearMonth prev = candidate.minusMonths(1);
            Optional<PayrollRun> prevRun = findRunForMonth(prev, allRuns);
            if (prevRun.isPresent()) {
                candidate = prev;
            } else {
                break;
            }
        }

        return candidate;
    }

    private Optional<PayrollRun> findRunForMonth(YearMonth ym) {
        return findRunForMonth(ym, null);
    }

    private Optional<PayrollRun> findRunForMonth(YearMonth ym, java.util.List<PayrollRun> allRuns) {
        LocalDate cycleStart = payPeriodCalculator.getPayPeriodStart(ym.getMonthValue(), ym.getYear());
        LocalDate cycleEnd   = payPeriodCalculator.getPayPeriodEnd(ym.getMonthValue(), ym.getYear());
        if (allRuns != null && !allRuns.isEmpty()) {
            return allRuns.stream()
                    .filter(r -> cycleStart.equals(r.getCycleStart()) && cycleEnd.equals(r.getCycleEnd()))
                    .findFirst();
        }
        return payrollRunRepository.findByCycleStartAndCycleEnd(cycleStart, cycleEnd);
    }

    private boolean isMonthPaid(YearMonth ym) {
        return isMonthPaid(ym, null);
    }

    private boolean isMonthPaid(YearMonth ym, java.util.List<PayrollRun> allRuns) {
        return findRunForMonth(ym, allRuns).map(r -> r.getStatus() == PayrollRunStatus.PAID).orElse(false);
    }

    boolean isClosedPeriod(LocalDate payDate, LocalDate today) {
        return today.isAfter(payDate);
    }

    boolean isNextSequentialMonth(YearMonth ym, LocalDate today) {
        java.util.List<PayrollRun> allRuns = payrollRunRepository.findAll();
        YearMonth latestPaid = getLatestPaidMonth(allRuns);
        if (latestPaid != null) {
            return !ym.isBefore(latestPaid.plusMonths(1));
        }
        YearMonth suggested = suggestedPayMonth(today, allRuns);
        return !ym.isBefore(suggested);
    }

    public InitiateSummaryDTO getInitiateSummary() {
        return getInitiateSummary(null);
    }

    public InitiateSummaryDTO getInitiateSummary(String requestedPeriodLabel) {
        LocalDate today = LocalDate.now();
        java.util.List<PayrollRun> allRuns = payrollRunRepository.findAll();
        YearMonth suggested = suggestedPayMonth(today, allRuns);
        YearMonth target;
        if (requestedPeriodLabel != null && !requestedPeriodLabel.isBlank()) {
            try {
                target = parsePeriodLabel(requestedPeriodLabel);
            } catch (Exception e) {
                target = suggested;
            }
        } else {
            target = suggested;
        }

        String periodLabel = target.getMonth().name().substring(0, 3) + " " + target.getYear();
        LocalDate cycleStart = payPeriodCalculator.getPayPeriodStart(target.getMonthValue(), target.getYear());
        LocalDate cycleEnd   = payPeriodCalculator.getPayPeriodEnd(target.getMonthValue(), target.getYear());
        LocalDate payDate    = payPeriodCalculator.getSalaryDay(target.getMonthValue(), target.getYear());

        int activeCount = com.ofps.common.ActiveRoster.count(employeeRepository, cycleStart, cycleEnd);

        Optional<PayrollRun> existingRun = findRunForMonth(target, allRuns);

        InitiateSummaryDTO dto = new InitiateSummaryDTO();
        dto.setPeriodLabel(periodLabel);
        dto.setCycleStart(cycleStart);
        dto.setCycleEnd(cycleEnd);
        dto.setPayDate(payDate);
        dto.setActiveEmployeeCount(activeCount);
        existingRun.ifPresent(r -> {
            dto.setExistingRunId(r.getId());
            dto.setExistingRunStatus(r.getStatus() != null ? r.getStatus().name() : null);
        });
        dto.setNothingOpenYet(existingRun.isPresent() && existingRun.get().getStatus() == PayrollRunStatus.PAID
                && target.equals(suggested));

        dto.setAvailablePeriods(buildAvailablePeriods(target));

        // A month cannot be worked on while an earlier one is unpaid: say which, so the wizard can send the admin there.
        Optional<YearMonth> owed = PayrollMonthOrder.firstOwedBefore(target, allRuns);
        if (owed.isPresent()) {
            dto.setBlockedByPeriod(PayrollMonthOrder.label(owed.get()));
            dto.setBlockedMessage(PayrollMonthOrder.blockedMessage(target, owed.get(), allRuns, "can't be worked on yet"));
        }

        return dto;
    }

    /**
     * The one month the wizard offers: the month being worked on, never a later one. Months go in order, so after the current
     * month is paid the next one is what is due, and nothing beyond it is offered to jump to.
     */
    public java.util.List<String> buildAvailablePeriods(YearMonth target) {
        return java.util.List.of(PayrollMonthOrder.label(target));
    }

    @Transactional
    public PayrollRun initiateRun(String actorName, String periodLabel) {
        return initiateRun(actorName, periodLabel, LocalDate.now(), false);
    }

    /**
     * Start (or re-enter) the payroll run for {@code periodLabel}.
     *
     * <p><b>Open periods are idempotent.</b> The current month may be worked through
     * as many times as the team needs — computed, reverted, deleted, redone — so
     * asking to initiate a period that already has a run is not an error: the
     * existing run is simply returned and the caller continues where it left off.
     * One run row per cycle is still the invariant (unique index
     * {@code idx_payroll_runs_period}); "many runs a month" means many passes over
     * the same run, not many rows.
     *
     * <p><b>Closed periods are refused</b> — unless the caller explicitly opts into
     * "run old payroll" via {@code allowClosedPeriod}. See the 4-arg overload.
     *
     * @param today injected so the closed-period rule is testable without freezing the clock.
     */
    @Transactional
    public PayrollRun initiateRun(String actorName, String periodLabel, LocalDate today) {
        return initiateRun(actorName, periodLabel, today, false);
    }

    /**
     * Same as the 3-arg overload, with an explicit escape hatch for backdated payroll.
     *
     * <p>{@code allowClosedPeriod} is the "Run Old Payroll" override — ADMIN-only,
     * enforced by the controller, not this service. With it {@code true}, a period whose
     * pay date has already passed and that was NEVER started can still be created fresh
     * (normally refused outright — see {@link #isClosedPeriod}). This is a deliberate
     * bypass of the "corrections belong in arrears" rule for cases that genuinely need a
     * backdated run (a missed month, historical data entry, etc.); every use is written
     * to {@code payroll_audit_log} with an explicit override note so it stays traceable.
     * An existing run for the period is unaffected by this flag — it was already
     * resumable regardless (see above).
     */
    @Transactional
    public PayrollRun initiateRun(String actorName, String periodLabel, LocalDate today, boolean allowClosedPeriod) {
        // Parse "MMM YYYY" (e.g. "JAN 2025", "JUN 2026") using DateTimeFormatter
        // so all 3-letter abbreviations work, not just MAY
        YearMonth ym = parsePeriodLabel(periodLabel);

        Month month = ym.getMonth();
        int year    = ym.getYear();
        LocalDate cycleStart = payPeriodCalculator.getPayPeriodStart(month.getValue(), year);
        LocalDate cycleEnd   = payPeriodCalculator.getPayPeriodEnd(month.getValue(), year);
        LocalDate payDate    = payPeriodCalculator.getSalaryDay(month.getValue(), year);

        String abbrevLabel = month.name().substring(0, 3) + " " + year;

        // Existing run → always resumable here, regardless of whether its pay date has
        // since passed. Re-entering the month in progress is the normal path
        // (delete-and-redo, a second browser tab, a refreshed wizard, or a run that fell
        // behind schedule and is only being picked up now), not a conflict — hand back
        // the run that is already there rather than 409-ing or refusing it as "closed".
        // suggestedPayMonth() can now point at exactly such a run (see its doc), so this
        // path must actually work, not just Payroll Management's separate resume button.
        Optional<PayrollRun> existing = payrollRunRepository
                .findByCycleStartAndCycleEnd(cycleStart, cycleEnd);
        if (existing.isPresent()) {
            return existing.get();
        }

        // Months are paid in order, and no override skips one: not "Run Old Payroll", not an Admin. AUG left unpaid means SEP
        // cannot be started, and a month with no run at all (never started) counts the same.
        java.util.List<PayrollRun> allRuns = payrollRunRepository.findAll();
        PayrollMonthOrder.firstOwedBefore(ym, allRuns).ifPresent(owed -> {
            throw new IllegalStateException(PayrollMonthOrder.blockedMessage(ym, owed, allRuns, "can't be started"));
        });

        // No existing run AND the cycle hasn't started yet → refuse outright, no override.
        // "Run Old Payroll" exists for periods that are CLOSED (pay date already passed),
        // never for ones still ahead of us — this is the create-time twin of the guard
        // suggestedPayMonth() and the sync endpoints now also enforce (found 2026-09-04:
        // this exact gap is how OCT 2026 got created 17 days before its cycle opened).
        if (cycleStart.isAfter(today)) {
            throw new IllegalArgumentException(
                    abbrevLabel + " can't be initiated yet — its attendance cycle opens on " + cycleStart
                    + ". Future-month payroll can't process before its cycle actually starts.");
        }

        boolean closed = isClosedPeriod(payDate, today);

        // No existing run AND the period is closed → refuse creating one from scratch,
        // unless the caller explicitly opted into the "Run Old Payroll" override,
        // or this period is the next sequential unrun month in chronological order.
        if (closed && !allowClosedPeriod && !isNextSequentialMonth(ym, today)) {
            throw new IllegalArgumentException(
                    abbrevLabel + " is closed — its pay date (" + payDate + ") has passed. "
                    + "Past cycles cannot be initiated or re-run; post corrections as arrears "
                    + "in the current cycle instead. Use \"Run Old Payroll\" to override.");
        }

        // Build the full entity with all NOT NULL fields before the single save
        String monthName = month.name().charAt(0) + month.name().substring(1).toLowerCase();
        // Re-run of a month: keep only the updated run. Any older run for this same
        // month/year (e.g. from a different cycle window) is deleted with its related data
        // first; PAID/PAYMENT_INITIATED ones block instead (see supersedeOlderRunsForMonth).
        runResetService.supersedeOlderRunsForMonth(monthName, year, actorName);

        PayrollRun run = new PayrollRun();
        run.setPeriodLabel(abbrevLabel);  // from parsed YearMonth: JUNE→"JUN 2026", JANUARY→"JAN 2025"
        run.setCycleStart(cycleStart);
        run.setCycleEnd(cycleEnd);
        run.setPayDate(payDate);
        run.setStatus(PayrollRunStatus.DRAFT);
        run.setMonth(monthName);
        run.setYear(year);
        run.setInitiatedBy(actorName);
        payrollRunRepository.save(run);

        // Initial audit log
        PayrollAuditLog entry = new PayrollAuditLog();
        entry.setRunId(run.getId());
        entry.setToStatus(PayrollRunStatus.DRAFT.name());
        entry.setAction("INITIATED");
        entry.setPerformedBy(actorName != null ? actorName : "system");
        entry.setPerformedAt(LocalDateTime.now());
        entry.setNotes((closed && allowClosedPeriod ? "RUN OLD PAYROLL OVERRIDE — " : "")
                + "Payroll run initiated for period: " + periodLabel
                + " | cycle: " + cycleStart + " → " + cycleEnd + " | payDate: " + payDate
                + (closed && allowClosedPeriod
                        ? " | pay date already passed at initiation — closed-period refusal bypassed"
                        : ""));
        auditLogRepository.save(entry);

        return run;
    }
}
