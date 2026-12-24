package com.ofps.dto.payroll;

import lombok.Data;
import java.time.LocalDate;
import java.util.UUID;

@Data
public class InitiateSummaryDTO {
    private String periodLabel;
    private LocalDate cycleStart;
    private LocalDate cycleEnd;
    private LocalDate payDate;
    private int activeEmployeeCount;
    /** The run already covering this cycle, if any — a resume target, never a blocker. */
    private UUID existingRunId;
    /** FSM status of {@link #existingRunId}, so the wizard can say what state it is in. */
    private String existingRunStatus;
    /**
     * True when every month up to and including {@link #periodLabel} is already PAID
     * and the next cycle after it genuinely hasn't started yet — i.e. there is nothing
     * open to sync or continue right now. cycleStart/cycleEnd/payDate above describe
     * that already-PAID period in this case (for display only, never to act on); the
     * frontend should show {@link #periodLabel} as done and say when the next one opens.
     */
    private boolean nothingOpenYet;
    /** Always just {@link #periodLabel}: the month being worked on. Months go in order, so there is no later month to choose. */
    private java.util.List<String> availablePeriods;
    /** The earlier month (e.g. "AUG 2026") that must be paid before {@link #periodLabel} can be worked on; null when none. */
    private String blockedByPeriod;
    /** The sentence that says so, ready to show. */
    private String blockedMessage;
}
