package com.ofps.service;

import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollRunRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Which pay cycles can still take a payment, in one place.
 *
 * <p>A run that is signed off (APPROVED, PAYMENT_INITIATED, PAID) is final: nothing may be added to it, and a correction becomes a
 * line in a LATER cycle (ENGINEERING_GUIDE §7). So a cycle can take a payment when its run exists and is not yet signed off, or when
 * it has no run and is not already in the past. A past month with no run is owed, not gone, once the company has run an earlier
 * month: months are paid in order ({@link PayrollMonthOrder}), so its run is still to come and pays it on what is in force then.
 * Only a month before the company's first run (its history before OFPS) has nothing to pay into. Arrears from a back-dated raise and
 * a manager's queued bonus both ask this.
 *
 * <p>Until 2026-12-10 every past month with no run counted as gone, so a month that was simply not run yet could be "paid in full"
 * as arrears of a raise and then paid again by its own run (found on the SEP 2026 payslip of EMP-DEMO, whose OCT 2026 was so paid).
 */
@Service
public class PayableCycles {

    /** Runs whose figures are final: a change in someone's pay no longer reaches them. */
    public static final Set<PayrollRunStatus> SIGNED_OFF =
            EnumSet.of(PayrollRunStatus.APPROVED, PayrollRunStatus.PAYMENT_INITIATED, PayrollRunStatus.PAID);

    /** How far ahead to look for a cycle that can take a payment (a guard against a loop, not a business limit). */
    private static final int MAX_MONTHS_SCANNED = 60;

    @Autowired private PayrollRunRepository runRepository;
    @Autowired private PayPeriodCalculator payPeriodCalculator;

    public static boolean isSignedOff(PayrollRun run) {
        return run != null && SIGNED_OFF.contains(run.getStatus());
    }

    /** Every run by the start of the cycle it covers. */
    public Map<LocalDate, PayrollRun> runsByCycleStart() {
        return runRepository.findAll().stream()
                .filter(r -> r.getCycleStart() != null)
                .collect(Collectors.toMap(PayrollRun::getCycleStart, r -> r, (a, b) -> a));
    }

    /** Can the cycle opening on {@code cycleStart} still take a payment, as of {@code today}? */
    public boolean canTakePayment(LocalDate cycleStart, LocalDate today) {
        return canTakePayment(cycleStart, today, runsByCycleStart());
    }

    /** {@link #canTakePayment(LocalDate, LocalDate)} against runs the caller has already read (a list of many cycles). */
    public boolean canTakePayment(LocalDate cycleStart, LocalDate today, Map<LocalDate, PayrollRun> runsByCycleStart) {
        PayrollRun run = runsByCycleStart.get(cycleStart);
        if (run != null) return !isSignedOff(run);
        if (!cycleStart.isBefore(payPeriodCalculator.getPayPeriodStartContaining(today))) return true;
        // in the past with no run: owed (its run comes, in order) when the company has run an earlier month
        return runsByCycleStart.keySet().stream().anyMatch(c -> c.isBefore(cycleStart));
    }

    /** Where a cycle stands as far as a payment into it goes. */
    public enum CycleState {
        /** It can still take a payment: its run is not signed off, or it has no run and is not in the past. */
        OPEN,
        /** Its run is signed off (APPROVED or PAYMENT_INITIATED) but the money has not been confirmed paid. */
        SIGNED_OFF,
        /** Its run is PAID. */
        PAID,
        /** It is in the past and has no run: nothing was paid for it in OFPS and there is no run to pay into. */
        NO_RUN
    }

    public CycleState stateOf(LocalDate cycleStart, LocalDate today, Map<LocalDate, PayrollRun> runsByCycleStart) {
        PayrollRun run = runsByCycleStart.get(cycleStart);
        if (run == null) {
            return canTakePayment(cycleStart, today, runsByCycleStart) ? CycleState.OPEN : CycleState.NO_RUN;
        }
        if (!isSignedOff(run)) return CycleState.OPEN;
        return run.getStatus() == PayrollRunStatus.PAID ? CycleState.PAID : CycleState.SIGNED_OFF;
    }

    /** The first cycle from {@code from} on that can still take a payment. */
    public LocalDate firstPayableFrom(LocalDate from, LocalDate today) {
        return firstPayableFrom(from, today, runsByCycleStart());
    }

    LocalDate firstPayableFrom(LocalDate from, LocalDate today, Map<LocalDate, PayrollRun> runsByCycleStart) {
        LocalDate cycle = from;
        for (int i = 0; i < MAX_MONTHS_SCANNED; i++) {
            if (canTakePayment(cycle, today, runsByCycleStart)) return cycle;
            cycle = PayPeriodCalculator.shiftCycle(cycle, 1);
        }
        return cycle;
    }
}
