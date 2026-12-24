package com.ofps.service;

import java.util.UUID;

/**
 * A Reporting Manager's approval was withdrawn because a figure in it changed afterwards (see
 * {@link PayrollApprovalService#reopenIfSignedOff}). Published inside the transaction that changed the figure and acted on after its
 * commit ({@link PayrollSignOffNotifier}), so a notice is never sent for a change that was then rolled back.
 *
 * @param team        what the approval covers: "Reports of Demo Manager" (see {@link PayrollApprovalService#teamLabel})
 * @param signedOffBy the username that had approved it: who is told
 * @param what        one sentence on what changed, as written to the approval ledger
 */
public record DepartmentReopenedEvent(UUID runId, String periodLabel, String team, String signedOffBy, String what) {
}
