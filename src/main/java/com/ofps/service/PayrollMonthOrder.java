package com.ofps.service;

import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;

import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.HashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Pay months go in order. A month's payroll is not started, and does not move forward, while an earlier month is still unpaid.
 *
 * <p>"Earlier" runs from the first month the company has a run for. A month before that was never run in this system (the
 * company's history before it), so it is nothing owed. From there on every month needs a PAID run: one with no run at all, or a
 * run that has not reached PAID, is owed, and everything after it waits. Without this a month could be skipped (AUG left in DRAFT
 * while SEP was paid, OCT and NOV never run before DEC was opened), and its people simply went unpaid for that month.
 *
 * <p>The month is the one the cycle ends in, the same pay month the run's label names (cycle 21 Jul to 20 Aug is AUG).
 */
public final class PayrollMonthOrder {

    private static final DateTimeFormatter LABEL = DateTimeFormatter.ofPattern("MMM uuuu", Locale.ENGLISH);

    private PayrollMonthOrder() { }

    /** The pay month a run belongs to, or null when it names none. */
    public static YearMonth monthOf(PayrollRun run) {
        if (run == null) return null;
        if (run.getCycleEnd() != null) return YearMonth.from(run.getCycleEnd());
        if (run.getPeriodLabel() != null && !run.getPeriodLabel().isBlank()) {
            String[] parts = run.getPeriodLabel().trim().split("\\s+");
            if (parts.length == 2) {
                try {
                    return YearMonth.parse(parts[0].charAt(0) + parts[0].substring(1).toLowerCase(Locale.ENGLISH) + " " + parts[1], LABEL);
                } catch (RuntimeException ignored) {
                    // falls through: a label that does not parse names no month
                }
            }
        }
        return null;
    }

    /** "AUG 2026". */
    public static String label(YearMonth month) {
        return month.getMonth().name().substring(0, 3) + " " + month.getYear();
    }

    /**
     * The earliest month before {@code month} that is not paid yet, counted from the first month that has a run; empty when
     * every one of them is paid (or nothing has been run before {@code month}).
     */
    public static Optional<YearMonth> firstOwedBefore(YearMonth month, Collection<PayrollRun> runs) {
        if (month == null || runs == null || runs.isEmpty()) return Optional.empty();
        YearMonth first = null;
        Set<YearMonth> paid = new HashSet<>();
        for (PayrollRun run : runs) {
            YearMonth m = monthOf(run);
            if (m == null) continue;
            if (first == null || m.isBefore(first)) first = m;
            if (run.getStatus() == PayrollRunStatus.PAID) paid.add(m);
        }
        if (first == null) return Optional.empty();
        for (YearMonth m = first; m.isBefore(month); m = m.plusMonths(1)) {
            if (!paid.contains(m)) return Optional.of(m);
        }
        return Optional.empty();
    }

    /**
     * The earliest unpaid month among the months from the first run up to the latest run: where the company is actually behind.
     * Empty when every month in that span is paid.
     */
    public static Optional<YearMonth> firstOwed(Collection<PayrollRun> runs) {
        if (runs == null || runs.isEmpty()) return Optional.empty();
        YearMonth last = null;
        for (PayrollRun run : runs) {
            YearMonth m = monthOf(run);
            if (m != null && (last == null || m.isAfter(last))) last = m;
        }
        return last == null ? Optional.empty() : firstOwedBefore(last.plusMonths(1), runs);
    }

    /** What is wrong with {@code owed}, for the sentence that names it: no run, or the state its run is stuck in. */
    public static String stateOf(YearMonth owed, Collection<PayrollRun> runs) {
        for (PayrollRun run : runs) {
            if (owed.equals(monthOf(run))) return "its payroll run is " + niceStatus(run.getStatus());
        }
        return "no payroll run has been started for it";
    }

    /**
     * The sentence shown when {@code month} is held back by {@code owed}: what is owed, why, and what to do.
     *
     * @param what the thing that cannot happen, e.g. "can't be started" or "can't move forward"
     */
    public static String blockedMessage(YearMonth month, YearMonth owed, Collection<PayrollRun> runs, String what) {
        return "Pay months go in order. " + label(owed) + " is not paid yet (" + stateOf(owed, runs) + "), so "
                + label(month) + " " + what + ". Finish " + label(owed) + " first.";
    }

    private static String niceStatus(PayrollRunStatus status) {
        return status == null ? "not started" : status.name().toLowerCase(Locale.ENGLISH).replace('_', ' ');
    }
}
