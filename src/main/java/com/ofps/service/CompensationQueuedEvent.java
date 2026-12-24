package com.ofps.service;

import java.time.LocalDate;

/**
 * A bonus, performance allowance or arrears entry is now APPROVED and waiting for the pay run of the cycle opening on
 * {@code cycleStart}. Published inside the transaction that approved it; {@link CompensationPayrollSync} reacts after the commit by
 * putting it into that run if the run has already been computed.
 */
public record CompensationQueuedEvent(String employeeId, Long requestId, LocalDate cycleStart, String actor) {}
