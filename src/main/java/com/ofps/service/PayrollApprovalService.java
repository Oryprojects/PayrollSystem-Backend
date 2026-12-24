package com.ofps.service;

import com.ofps.dto.payroll.ApprovalStatusDTO;
import com.ofps.model.Employee;
import com.ofps.model.PayrollApproval;
import com.ofps.model.PayrollApprovalSignOff;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollApprovalRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.UserRepository;
import com.ofps.common.Money;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Approval of COMPUTED payroll (REDESIGN.md §2): one approval per Reporting Manager.
 *
 * <p>Owner rule (2026-11-30, restated 2026-12-08): whoever is named as an employee's Reporting Manager is the only one who reviews
 * that employee's salary calculation and approves or rejects it, whatever department either of them sits in. Departments never
 * decide. So a run in MANAGER_REVIEW holds one approval row per Reporting Manager who has someone in the run. The row is keyed by
 * that login's e-mail in {@code department_name}, the run-unique key every caller already uses. A Reporting Manager may be a
 * MANAGER login. An Admin decides nobody's pay (owner, 2026-12-14). A manager with no manager above them (they report to
 * the Admin) approves their own pay, together with their team's. A run holding anyone else whose Reporting Manager is no
 * Manager login ({@link #NO_MANAGER}) cannot be sent for approval until they are given one. The
 * run advances to APPROVED when every row is APPROVED.
 *
 * <p>Runs approved before this have one row per DEPARTMENT (V20), with per-manager sign-offs in {@code payroll_approval_signoffs}
 * (V108). Those rows are history and are only read. A run still in MANAGER_REVIEW with department rows is restarted with
 * Reporting-Manager rows the first time it is touched, and nobody's earlier sign-off carries over.
 */
@Service
public class PayrollApprovalService {

    /**
     * The key of the people, other than managers, whose Reporting Manager is no Manager login (nobody, an Admin, themselves).
     * Nobody can decide such a row. A run is not sent for approval with one; if a reporting line breaks during the review, the
     * row shows it until they are given a manager. The stored value predates this name.
     */
    public static final String NO_MANAGER = "@admin";

    @Autowired private PayrollRunService payrollRunService;
    @Autowired private PayrollApprovalRepository approvalRepo;
    @Autowired private PayrollAttendanceRecordRepository attendanceRepo;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private AuditLogService auditLogService;
    @Autowired private ApprovalHistoryService approvalHistoryService;
    @Autowired private NotificationService notificationService;
    @Autowired private UserRepository userRepository;
    @Autowired private com.ofps.repository.PayrollRunRepository payrollRunRepository;
    /** Read only: the per-manager sign-offs of department rows from before one approval per Reporting Manager. */
    @Autowired private com.ofps.repository.PayrollApprovalSignOffRepository signOffRepo;
    @Autowired(required = false) private ApplicationEventPublisher events;
    @Autowired private EmailService emailService;
    /** Used only to read an approval row again once it is locked ({@link #lockRow}). Null in a unit test. */
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    /** Label a run for the decision trail without assuming it still exists — a deleted
     *  test run must not drop its decisions or blow up rendering them. */
    private String runLabel(UUID runId) {
        return payrollRunRepository.findById(runId)
                .map(r -> r.getPeriodLabel() != null ? r.getPeriodLabel()
                        : (r.getMonth() + " " + r.getYear()))
                .orElse("deleted run");
    }

    /** True for a row of the per-Reporting-Manager kind: every such key holds an "@", a department name never does. */
    public static boolean isTeamKey(String key) {
        return key != null && key.contains("@");
    }

    /**
     * May the login with this e-mail decide this row? Only its Reporting Manager may. A department row (history) and the
     * {@link #NO_MANAGER} row are nobody's to decide.
     */
    public static boolean decides(String key, String myEmail) {
        if (!isTeamKey(key) || NO_MANAGER.equals(key)) return false;
        return myEmail != null && key.equals(lower(myEmail));
    }

    // ── Create the approval rows + transition to MANAGER_REVIEW ──────────────
    @Transactional
    public List<PayrollApproval> submitForApproval(UUID runId, String actorName, String actorRole) {
        // Every decision on a run's approvals takes the run's lock first, in this order (run, then approval rows), so they
        // take turns: see approveByManager.
        PayrollRun run = payrollRunService.getActiveRunForUpdate(runId);
        boolean fromComputed = run.getStatus() == PayrollRunStatus.COMPUTED;
        // Allow re-seeding while already in review: this self-heals a run that reached MANAGER_REVIEW via a generic status
        // transition (which does not create approval rows). Re-seeding only fills MISSING rows; it never wipes or resets a row
        // that has already been approved or rejected, and does not re-transition.
        boolean reseed = run.getStatus() == PayrollRunStatus.MANAGER_REVIEW;
        if (!fromComputed && !reseed) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Cannot submit for manager review from status: " + run.getStatus()
                + ". Run must be COMPUTED (or MANAGER_REVIEW to re-seed missing approvals).");
        }

        if (fromComputed) {
            // Fresh submit: clear any stale rows.
            approvalRepo.deleteAll(approvalRepo.findByRunId(runId));
        }
        Map<String, List<Employee>> teams = teamsOf(runId);
        if (fromComputed) requireManagerForEveryone(teams);
        List<PayrollApproval> created = syncTeamRows(runId, teams, actorName);

        if (fromComputed) {
            payrollRunService.transitionStatus(runId, PayrollRunStatus.MANAGER_REVIEW,
                    null, actorRole, "Submitted for manager review by " + actorName
                            + " (" + Math.max(1, teams.size()) + " reporting manager approval(s))");
            // QA feedback: managers got no signal at all that a run was waiting on them. Notify them (only on the fresh submit,
            // not the re-seed path, so re-seeding a run already in MANAGER_REVIEW never re-spams this).
            notifyApprovers(run, teams);
        }

        // On the reseed path every row may already exist: return them all, so the caller always gets a meaningful list.
        if (reseed && created.isEmpty()) {
            return approvalRepo.findByRunId(runId);
        }
        return created;
    }

    /** Nobody else may approve a person's pay, so a run cannot wait for approval while someone in it has no manager. */
    private void requireManagerForEveryone(Map<String, List<Employee>> teams) {
        if (teams.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This run has nobody in it, so there is nothing to approve.");
        }
        List<Employee> without = teams.getOrDefault(NO_MANAGER, List.of());
        if (without.isEmpty()) return;
        throw new ResponseStatusException(HttpStatus.CONFLICT, "Each person's pay is approved by their Reporting Manager. "
                + "Choose a manager as Reporting Manager for " + without.stream().map(e -> e.getName() + " (" + e.getEmployeeId() + ")")
                        .sorted().collect(Collectors.joining(", "))
                + " in Edit Employee, then send the run again.");
    }

    /**
     * Brings a run's approval rows in line with who reports to whom now. Department rows (from before) are replaced. A row is
     * added for a Reporting Manager who has someone in the run and no row yet (a reporting line changed during the review). A
     * PENDING row whose people have all moved to someone else is dropped, as it could never be decided. Approved and rejected
     * rows are kept.
     */
    private List<PayrollApproval> syncTeamRows(UUID runId, Map<String, List<Employee>> teams, String actorName) {
        List<PayrollApproval> rows = approvalRepo.findByRunId(runId);
        if (rows.stream().anyMatch(a -> !isTeamKey(a.getDepartmentName()))) {
            approvalRepo.deleteAll(rows);
            auditLogService.log(actorName, "APPROVALS_RESTARTED", "PAYROLL_APPROVAL",
                    "Run " + runId + ": the department approvals were replaced by one approval per Reporting Manager. "
                            + "Sign-offs given per department do not carry over.");
            rows = List.of();
        }
        Set<String> wanted = teams.keySet();
        Set<String> existing = new HashSet<>();
        for (PayrollApproval a : rows) {
            if (a.getStatus() == PayrollApproval.ApprovalStatus.PENDING && !wanted.contains(a.getDepartmentName())) {
                approvalRepo.delete(a);
            } else {
                existing.add(a.getDepartmentName());
            }
        }
        List<PayrollApproval> created = new ArrayList<>();
        for (String key : new TreeSet<>(wanted)) {
            if (existing.contains(key)) continue;
            PayrollApproval a = new PayrollApproval();
            a.setRunId(runId);
            a.setDepartmentName(key);
            a.setStatus(PayrollApproval.ApprovalStatus.PENDING);
            created.add(approvalRepo.save(a));
        }
        return created;
    }

    // ── The Reporting Manager approves the pay of their reports ──────────────
    @Transactional
    public ApprovalStatusDTO approveByManager(UUID runId, String key, String actorName, String actorRole) {
        return approveByManager(runId, key, actorName, actorRole, null);
    }

    /**
     * @param key     the row: the Reporting Manager's login e-mail, or {@link #NO_MANAGER}
     * @param remarks optional note explaining the sign-off. Not required (an approval is the expected outcome) but recorded
     *                permanently when given, because "approved after confirming the LOP with HR offline" is precisely what an
     *                audit later asks for.
     */
    @Transactional
    public ApprovalStatusDTO approveByManager(UUID runId, String key, String actorName, String actorRole, String remarks) {
        // The run is locked before anything else, and held to the end. Two Reporting Managers approving together each locked only
        // their own row, then each counted the rows: neither saw the other's approval yet, so neither moved the run on and it
        // stayed in MANAGER_REVIEW with every row approved (reproduced 2026-12-09, six rounds out of six). The same lock makes a
        // double approval of one row (a double click, two tabs) take turns, so the second finds it already approved.
        PayrollRun run = payrollRunService.getActiveRunForUpdate(runId);
        if (run.getStatus() != PayrollRunStatus.MANAGER_REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, notInReview(run, "approved"));
        }
        Map<String, List<Employee>> teams = teamsOf(runId);
        syncTeamRows(runId, teams, actorName);
        PayrollApproval approval = lockRow(runId, key);
        if (approval.getStatus() != PayrollApproval.ApprovalStatus.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, alreadyDecided(key, approval, "approved"));
        }
        checkMayDecide(approval.getDepartmentName(), actorName);

        approval.setStatus(PayrollApproval.ApprovalStatus.APPROVED);
        approval.setApprovedBy(limit(actorName));
        approval.setApprovedAt(LocalDateTime.now());
        approvalRepo.save(approval);

        String label = teamLabel(approval.getDepartmentName());
        List<Employee> signed = teams.getOrDefault(approval.getDepartmentName(), List.of());
        int people = signed.size();
        String own = holds(signed, approval.getDepartmentName()) ? ", their own pay included" : "";
        approvalHistoryService.record(
                com.ofps.model.ApprovalHistory.Domain.PAYROLL_DEPARTMENT,
                runId.toString(), runLabel(runId),
                com.ofps.model.ApprovalHistory.Decision.APPROVED,
                remarks, "Team: " + label,
                actorName, actorRole);
        auditLogService.log(actorName, "MANAGER_APPROVE", "PAYROLL_APPROVAL",
                label + " (" + people + " people" + own + ") approved for run " + runId
                        + (remarks == null || remarks.isBlank() ? "" : " — note: " + remarks));

        // Auto-advance: MANAGER_REVIEW → APPROVED only when NO row blocks it (PENDING = not yet decided, REJECTED = flagged and
        // must be fixed and reset to PENDING first). An empty set also blocks: there is nothing approved.
        List<PayrollApproval> all = approvalRepo.findByRunId(runId);
        boolean anyBlocking = all.isEmpty()
            || all.stream().anyMatch(a -> a.getStatus() != PayrollApproval.ApprovalStatus.APPROVED);
        if (!anyBlocking) {
            payrollRunService.transitionStatus(runId, PayrollRunStatus.APPROVED,
                    null, actorRole, "Every Reporting Manager approved — last approval by " + actorName + " (" + label + ")");
        }
        return buildStatusDTO(runId);
    }

    // ── The Reporting Manager rejects — FLAGS their reports' pay, HOLDS the run in MANAGER_REVIEW ──
    // Reason MANDATORY. The run does NOT bounce to COMPUTED; the rejected row simply blocks the run from advancing to APPROVED
    // until HR fixes it and resets it to PENDING (see resetDepartmentToPending). Every other Reporting Manager's approval stays.
    @Transactional
    public ApprovalStatusDTO rejectByManager(UUID runId, String key, String actorName, String actorRole, String rejectionReason) {
        if (rejectionReason == null || rejectionReason.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A non-blank rejection reason is required.");
        }
        PayrollRun run = payrollRunService.getActiveRunForUpdate(runId);
        if (run.getStatus() != PayrollRunStatus.MANAGER_REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, notInReview(run, "rejected"));
        }
        Map<String, List<Employee>> teams = teamsOf(runId);
        syncTeamRows(runId, teams, actorName);
        PayrollApproval approval = lockRow(runId, key);
        if (approval.getStatus() != PayrollApproval.ApprovalStatus.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, alreadyDecided(key, approval, "rejected"));
        }
        checkMayDecide(approval.getDepartmentName(), actorName);

        approval.setStatus(PayrollApproval.ApprovalStatus.REJECTED);
        approval.setRejectionReason(rejectionReason);
        approval.setRejectedAt(LocalDateTime.now());
        approval.setRejectedBy(actorName);
        approval.setApprovedBy(null);
        approval.setApprovedAt(null);
        approvalRepo.save(approval);

        String label = teamLabel(approval.getDepartmentName());
        approvalHistoryService.record(
                com.ofps.model.ApprovalHistory.Domain.PAYROLL_DEPARTMENT,
                runId.toString(), runLabel(runId),
                com.ofps.model.ApprovalHistory.Decision.REJECTED,
                rejectionReason, "Team: " + label,
                actorName, actorRole);
        auditLogService.log(actorName, "MANAGER_REJECT", "PAYROLL_APPROVAL",
                label + " rejected for run " + runId + " — run held in MANAGER_REVIEW. Reason: " + rejectionReason);
        return buildStatusDTO(runId);
    }

    // ── Clear a REJECTED flag back to PENDING ─────────────────────────────────
    // After HR/Admin fixes what the Reporting Manager flagged, this un-blocks the run by resetting the rejected row to PENDING
    // (the Reporting Manager can then approve). Only valid while the run is still MANAGER_REVIEW and the row is REJECTED.
    @Transactional
    public ApprovalStatusDTO resetDepartmentToPending(UUID runId, String key, String actorName) {
        return resetDepartmentToPending(runId, key, actorName, null, null);
    }

    /**
     * @param note optional explanation of what was fixed before re-opening the row for sign-off. Recorded permanently — this
     *             method wipes rejection_reason off the live row, so without the ledger the original objection would be gone.
     */
    @Transactional
    public ApprovalStatusDTO resetDepartmentToPending(UUID runId, String key, String actorName, String actorRole, String note) {
        PayrollRun run = payrollRunService.getActiveRunForUpdate(runId);
        if (run.getStatus() != PayrollRunStatus.MANAGER_REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Cannot reset an approval from status: " + run.getStatus() + ". Run must be MANAGER_REVIEW.");
        }
        syncTeamRows(runId, teamsOf(runId), actorName);
        PayrollApproval approval = lockRow(runId, key);
        if (approval.getStatus() != PayrollApproval.ApprovalStatus.REJECTED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                teamLabel(key) + " is " + approval.getStatus() + ", not REJECTED — nothing to reset.");
        }

        // Capture what is about to be erased off the live row, so the trail still shows which objection this reset cleared.
        String clearedReason = approval.getRejectionReason();
        String clearedBy     = approval.getRejectedBy();

        approval.setStatus(PayrollApproval.ApprovalStatus.PENDING);
        approval.setRejectionReason(null);
        approval.setRejectedAt(null);
        approval.setRejectedBy(null);
        approvalRepo.save(approval);

        String label = teamLabel(approval.getDepartmentName());
        approvalHistoryService.record(
                com.ofps.model.ApprovalHistory.Domain.PAYROLL_DEPARTMENT,
                runId.toString(), runLabel(runId),
                com.ofps.model.ApprovalHistory.Decision.RESET,
                note, "Team: " + label
                        + " — cleared rejection by " + (clearedBy == null ? "unknown" : clearedBy)
                        + (clearedReason == null || clearedReason.isBlank() ? "" : " (\"" + clearedReason + "\")"),
                actorName, actorRole);
        auditLogService.log(actorName, "APPROVAL_RESET", "PAYROLL_APPROVAL",
                label + " reset to PENDING for run " + runId + " — rejection cleared, awaiting the Reporting Manager's re-approval.");
        return buildStatusDTO(runId);
    }

    // ── Withdraw a sign-off whose numbers have since changed ──────────────────
    /**
     * What moved in someone's pay after their Reporting Manager signed it off: whose pay, from what to what, and why.
     *
     * @param oldNet null when the person had no record before (their computation had failed)
     * @param cause  in words, without a full stop: "a Bonus of ₹5,000 was added"
     */
    public record FigureChange(String employeeId, String employeeName, BigDecimal oldNet, BigDecimal newNet, String cause) {
        /** "After the sign-off, Priya's net pay went from ₹57,000 to ₹59,000: a Performance allowance of ₹2,000 was added." */
        String sentence() {
            String pay = oldNet == null
                    ? employeeName + " now has a net pay of ₹" + Money.inr(newNet)
                    : employeeName + "'s net pay went from ₹" + Money.inr(oldNet) + " to ₹" + Money.inr(newNet);
            return "After the sign-off, " + pay + ": " + cause + ".";
        }
    }

    /**
     * A sign-off is for the numbers the Reporting Manager saw. When one of their reports' records changes afterwards (a payment
     * added or removed, a raise recalculating the pay), those numbers are gone, so that Reporting Manager's approval goes back to
     * PENDING and they are told: otherwise the run can reach APPROVED, and be paid, on figures nobody looked at (found 2026-10-23:
     * a back-dated raise took one person's net from ₹75,333 to ₹1,04,355 under an approval that stayed green). No other Reporting
     * Manager's approval is touched: they never saw that figure.
     *
     * <p>Does nothing unless the run is in MANAGER_REVIEW and that approval is APPROVED: a PENDING one is still to be looked at, a
     * rejected one is being fixed, and from an APPROVED run on the numbers are not changed at all. Written to the approval ledger
     * as a RESET; the signer is told after the commit ({@link DepartmentReopenedEvent}).
     *
     * @return true when a sign-off was withdrawn
     */
    @Transactional
    public boolean reopenIfSignedOff(UUID runId, String employeeId, FigureChange change, String actorName) {
        // Under the run's lock like every decision here: otherwise the last approval could count this team as still approved,
        // move the run to APPROVED, and only then see the sign-off withdrawn - APPROVED on figures nobody looked at.
        PayrollRun run = payrollRunService.getActiveRunForUpdate(runId);
        if (run.getStatus() != PayrollRunStatus.MANAGER_REVIEW) return false;
        Employee emp = employeeId == null ? null : employeeRepository.findByEmployeeId(employeeId).orElse(null);
        if (emp == null) return false;
        PayrollApproval approval = approvalRepo.findByRunIdAndDepartmentNameForUpdate(runId, teamKeyOf(emp)).orElse(null);
        if (approval == null || approval.getStatus() != PayrollApproval.ApprovalStatus.APPROVED) return false;

        String signer = approval.getApprovedBy();
        approval.setStatus(PayrollApproval.ApprovalStatus.PENDING);
        approval.setApprovedBy(null);
        approval.setApprovedAt(null);
        approvalRepo.save(approval);

        String label = teamLabel(approval.getDepartmentName());
        String what = change.sentence();
        approvalHistoryService.record(
                com.ofps.model.ApprovalHistory.Domain.PAYROLL_DEPARTMENT,
                runId.toString(), runLabel(runId),
                com.ofps.model.ApprovalHistory.Decision.RESET,
                what, "Team: " + label + " — sign-off by " + (signer == null ? "unknown" : signer)
                        + " withdrawn, to be signed off again",
                actorName, null);
        auditLogService.log(actorName, "APPROVAL_REOPENED", "PAYROLL_APPROVAL",
                label + " sign-off by " + (signer == null ? "unknown" : signer) + " withdrawn for run " + runId
                        + ", back to PENDING. " + what + " (" + change.employeeId() + ")");

        // the one who made the change is not told of their own action
        if (events != null && signer != null && !signer.equalsIgnoreCase(actorName)) {
            events.publishEvent(new DepartmentReopenedEvent(runId, runLabel(runId), label, signer, what));
        }
        return true;
    }

    // ── Read approval status (self-healing) ───────────────────────────────────
    @Transactional
    public ApprovalStatusDTO getApprovalStatus(UUID runId) {
        PayrollRun run = payrollRunService.getActiveRun(runId);
        // A run in MANAGER_REVIEW must have one row per Reporting Manager with someone in it. If it reached this state without
        // them (a generic status change), or a reporting line changed since, put that right now so every screen shows it.
        if (run.getStatus() == PayrollRunStatus.MANAGER_REVIEW) {
            syncTeamRows(runId, teamsOf(runId), "system");
        }
        return buildStatusDTO(runId);
    }

    /** The approval this person's pay waits on in this run (their Reporting Manager's), or null when there is none. */
    @Transactional
    public ApprovalStatusDTO.DepartmentApproval approvalOf(UUID runId, String employeeId) {
        Employee emp = employeeRepository.findByEmployeeId(employeeId).orElse(null);
        if (emp == null) return null;
        String key = teamKeyOf(emp);
        return getApprovalStatus(runId).getApprovals().stream()
                .filter(a -> key.equals(a.getDepartmentName()))
                .findFirst().orElse(null);
    }

    /**
     * The runs in MANAGER_REVIEW with an approval still PENDING on this login: what its menu badge counts and its Payroll
     * Approvals page lists.
     */
    @Transactional
    public List<Map<String, Object>> waitingOn(String myEmail) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (PayrollRun run : payrollRunRepository.findByStatus(PayrollRunStatus.MANAGER_REVIEW)) {
            for (ApprovalStatusDTO.DepartmentApproval a : getApprovalStatus(run.getId()).getApprovals()) {
                if ("PENDING".equals(a.getStatus()) && decides(a.getDepartmentName(), myEmail)) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("runId", run.getId());
                    m.put("periodLabel", run.getPeriodLabel());
                    m.put("teamKey", a.getDepartmentName());
                    m.put("team", a.getApproverName());
                    m.put("people", a.getEmployeeIds().size());
                    out.add(m);
                }
            }
        }
        return out;
    }

    /**
     * The same status cut down to the rows {@code mine} accepts, with the counts worked out over those alone, so another Reporting
     * Manager's approval (and what was decided on it) is not a manager's to see. The run's own status is the run's, so it stays.
     */
    public static ApprovalStatusDTO restrictedTo(ApprovalStatusDTO status,
                                                 java.util.function.Predicate<ApprovalStatusDTO.DepartmentApproval> mine) {
        List<ApprovalStatusDTO.DepartmentApproval> kept = status.getApprovals() == null ? List.of()
                : status.getApprovals().stream().filter(mine).toList();
        ApprovalStatusDTO dto = new ApprovalStatusDTO();
        dto.setRunId(status.getRunId());
        dto.setOverallStatus(status.getOverallStatus());
        dto.setApprovals(kept);
        dto.setPendingCount((int) kept.stream().filter(a -> "PENDING".equals(a.getStatus())).count());
        dto.setAllApproved(!kept.isEmpty() && kept.stream().allMatch(a -> "APPROVED".equals(a.getStatus())));
        return dto;
    }

    // ── Internal builder ──────────────────────────────────────────────────────
    private ApprovalStatusDTO buildStatusDTO(UUID runId) {
        PayrollRun run = payrollRunService.getActiveRun(runId);
        List<PayrollApproval> all = approvalRepo.findByRunId(runId);

        long pendingCount = all.stream()
            .filter(a -> a.getStatus() == PayrollApproval.ApprovalStatus.PENDING).count();
        boolean allApproved = !all.isEmpty()
            && all.stream().allMatch(a -> a.getStatus() == PayrollApproval.ApprovalStatus.APPROVED);

        // Who is in each row is worked out from today's reporting lines: for a run decided long ago it shows who reports to that
        // manager now, while approvedBy keeps who actually decided.
        Map<String, List<Employee>> teams = all.isEmpty() ? Map.of() : teamsOf(runId);
        Map<String, String> labels = new HashMap<>();
        all.forEach(a -> labels.computeIfAbsent(String.valueOf(a.getDepartmentName()), k -> teamLabel(a.getDepartmentName())));
        List<ApprovalStatusDTO.DepartmentApproval> rows = all.stream()
                .sorted(Comparator.comparing((PayrollApproval a) -> NO_MANAGER.equals(a.getDepartmentName()))
                        .thenComparing(a -> labels.get(String.valueOf(a.getDepartmentName()))))
                .map(a -> {
            ApprovalStatusDTO.DepartmentApproval da = new ApprovalStatusDTO.DepartmentApproval();
            String key = a.getDepartmentName();
            da.setDepartmentName(key);
            da.setStatus(a.getStatus().name());
            da.setApprovedBy(a.getApprovedBy());
            da.setApprovedAt(com.ofps.common.ApiTime.instant(a.getApprovedAt()));
            da.setRejectionReason(a.getRejectionReason());
            da.setRejectedBy(a.getRejectedBy());
            da.setRejectedAt(com.ofps.common.ApiTime.instant(a.getRejectedAt()));
            List<Employee> people;
            if (isTeamKey(key)) {
                people = teams.getOrDefault(key, List.of());
                da.setTeam(true);
                da.setApproverEmail(NO_MANAGER.equals(key) ? null : key);
                da.setApproverName(labels.get(key));
                String approver = NO_MANAGER.equals(key) ? "nobody yet" : key;
                da.setSignedOffBy(a.getStatus() == PayrollApproval.ApprovalStatus.APPROVED ? List.of(approver) : List.of());
                da.setWaitingFor(a.getStatus() == PayrollApproval.ApprovalStatus.PENDING ? List.of(approver) : List.of());
            } else {
                // a department row from before: read only
                people = teams.values().stream().flatMap(List::stream)
                        .filter(e -> departmentOf(e).equalsIgnoreCase(key)).toList();
                da.setApproverName(key);
                da.setSignedOffBy(signOffRepo.findByApprovalId(a.getId()).stream()
                        .map(PayrollApprovalSignOff::getManagerEmail).sorted().toList());
            }
            da.setEmployeeIds(people.stream().map(Employee::getEmployeeId).filter(Objects::nonNull).sorted().toList());
            da.setDepartments(people.stream().map(PayrollApprovalService::departmentOf).distinct().sorted().toList());
            return da;
        }).toList();

        ApprovalStatusDTO dto = new ApprovalStatusDTO();
        dto.setRunId(runId);
        dto.setApprovals(rows);
        dto.setOverallStatus(run.getStatus().name());
        dto.setPendingCount((int) pendingCount);
        dto.setAllApproved(allApproved);
        return dto;
    }

    /**
     * Decided sign-offs, newest first — the manager-side approval history.
     *
     * <p>Kept separate from the admin approvals feed on purpose: payroll sign-offs are the Reporting Manager's decision, so they
     * belong to that person's panel.
     *
     * @param actor when non-null, only decisions recorded against this person
     * @param limit max rows returned (&le; 0 means no cap)
     */
    public List<Map<String, Object>> getDecisionHistory(String actor, int limit) {
        // Sourced from approval_history, not from the live payroll_approvals rows: a re-decided row overwrites its own past, a
        // reset nulls the rejection reason, and a fresh submit deletes every row. Ledger rows are never touched again.
        List<Map<String, Object>> rows = approvalHistoryService.feed(
                List.of(com.ofps.model.ApprovalHistory.Domain.PAYROLL_DEPARTMENT), actor, limit);

        // Keep the wire shape this endpoint has always returned (runId / period / department), so the tables render unchanged.
        // "department" carries the team ("Reports of Demo Manager") for decisions made per Reporting Manager.
        return rows.stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>(r);
            m.put("type", "PAYROLL_RUN");
            m.put("runId", r.get("entityId"));
            m.put("period", r.get("entityLabel"));
            Object detail = r.get("detail");
            boolean team = detail instanceof String s && s.startsWith("Team: ");
            String what = detail instanceof String s && (s.startsWith("Department: ") || s.startsWith("Team: "))
                    ? s.substring(s.indexOf(": ") + 2).split(" — ")[0]
                    : detail == null ? null : detail.toString();
            m.put("department", what);
            m.put("team", team);
            return m;
        }).toList();
    }

    // ── Who answers for whom ──────────────────────────────────────────────────

    /** The approval key of this person's pay: their Reporting Manager's login e-mail, or {@link #NO_MANAGER}. */
    public String teamKeyOf(Employee emp) {
        return teamKeyOf(emp, approverKeys());
    }

    /** {@link #teamKeyOf(Employee)} against keys from {@link #approverKeys(UserRepository, EmployeeRepository)}. */
    public static String teamKeyOf(Employee emp, Map<String, String> keys) {
        if (!hasNoManagerAbove(emp, keys)) return keys.get(lower(emp.getReportingManager()));
        // a manager with no manager above them approves their own pay (owner, 2026-12-14); anyone else needs a manager
        String own = lower(emp.getEmail());
        return !own.isEmpty() && own.equals(keys.get(own)) ? own : NO_MANAGER;
    }

    /** No other Manager login is named above this person: nobody, an Admin, HR, someone who left, or themselves. */
    public static boolean hasNoManagerAbove(Employee emp, Map<String, String> keys) {
        String approver = keys.get(lower(emp.getReportingManager()));
        return approver == null || approver.equals(lower(emp.getEmail()));
    }

    /** Does this person's pay wait on their own approval, as the pay of a manager with no manager above them does? */
    public boolean approvesOwnPay(String employeeId, String myEmail) {
        if (employeeId == null || myEmail == null) return false;
        return employeeRepository.findByEmployeeId(employeeId).map(e -> teamKeyOf(e).equals(lower(myEmail))).orElse(false);
    }

    private Map<String, String> approverKeys() {
        return approverKeys(userRepository, employeeRepository);
    }

    /**
     * Reporting Manager value (lower case) to that person's login e-mail, for every MANAGER login, the logins that approve pay.
     * The field is free text and may hold the e-mail,
     * username, employee ID or name, as in {@code AuthorizationService.directReportIds}. Shared with {@code AuthorizationService},
     * so that whoever approves a person's pay is also the one who proposes for them and edits their run lines.
     */
    public static Map<String, String> approverKeys(UserRepository userRepository, EmployeeRepository employeeRepository) {
        List<User> approvers = new ArrayList<>();
        approvers.addAll(userRepository.findByRole(Role.MANAGER));
        approvers.removeIf(u -> u == null || u.getEmail() == null || u.getEmail().isBlank());
        Map<String, String> byKey = new HashMap<>();
        // e-mails first, so one person's name can never take over another's address
        for (User u : approvers) byKey.put(lower(u.getEmail()), lower(u.getEmail()));
        for (User u : approvers) {
            String email = lower(u.getEmail());
            if (u.getUsername() != null) byKey.putIfAbsent(lower(u.getUsername()), email);
            employeeRepository.findByEmailIgnoreCase(u.getEmail().trim()).ifPresent(e -> {
                if (e.getEmployeeId() != null) byKey.putIfAbsent(lower(e.getEmployeeId()), email);
                if (e.getName() != null) byKey.putIfAbsent(lower(e.getName()), email);
            });
        }
        byKey.remove("");
        return byKey;
    }

    /** The people of a run (attendance not deleted, employee on the books), by the approval their pay needs. */
    private Map<String, List<Employee>> teamsOf(UUID runId) {
        Map<String, String> keys = approverKeys();
        Map<String, List<Employee>> teams = new TreeMap<>();
        Set<String> seen = new HashSet<>();
        for (PayrollAttendanceRecord rec : attendanceRepo.findByRunId(runId)) {
            if (rec.isDeleted() || rec.getEmployeeId() == null || !seen.add(rec.getEmployeeId())) continue;
            employeeRepository.findByEmployeeId(rec.getEmployeeId())
                    .filter(emp -> !Boolean.TRUE.equals(emp.getIsDeleted()))
                    .ifPresent(emp -> teams.computeIfAbsent(teamKeyOf(emp, keys), k -> new ArrayList<>()).add(emp));
        }
        return teams;
    }

    /** "Reports of Demo Manager"; "People with no reporting manager login"; a department row's own name. */
    public String teamLabel(String key) {
        if (NO_MANAGER.equals(key)) return "People with no manager as their Reporting Manager";
        if (!isTeamKey(key)) return key;
        return "Reports of " + approverNameOf(key);
    }

    /** Who decides the approval with this key: the Reporting Manager's name; nobody yet for {@link #NO_MANAGER}. */
    public String approverNameOf(String key) {
        if (NO_MANAGER.equals(key)) return "nobody yet";
        if (!isTeamKey(key)) return "the managers of " + key;
        return employeeRepository.findByEmailIgnoreCase(key)
                .map(Employee::getName).filter(n -> n != null && !n.isBlank())
                .orElse(key);
    }

    /** Why a decision on a run that is no longer waiting for managers is refused: said the way a person reads it. */
    static String notInReview(PayrollRun run, String what) {
        String period = run.getPeriodLabel() != null && !run.getPeriodLabel().isBlank() ? run.getPeriodLabel() : "This payroll run";
        return period + " is no longer waiting for manager approval (status now " + run.getStatus() + "), so it cannot be " + what
                + ". It was most likely already decided - by you in another tab, or by someone else - or HR has taken it back."
                + " Refresh the page to see where it stands.";
    }

    /** Why a second decision on one team's approval is refused (a double click or a second tab). */
    private String alreadyDecided(String key, PayrollApproval approval, String what) {
        String was = approval.getStatus() == PayrollApproval.ApprovalStatus.APPROVED ? "already approved"
                : approval.getStatus() == PayrollApproval.ApprovalStatus.REJECTED ? "already rejected - HR has to fix it and send it back to you first"
                : "not waiting for a decision (" + approval.getStatus() + ")";
        return teamLabel(key) + " is " + was + ", so it cannot be " + what + " again. Refresh the page to see where it stands.";
    }

    private PayrollApproval lockRow(UUID runId, String key) {
        String wanted = isTeamKey(key) && !NO_MANAGER.equals(key) ? lower(key) : key;
        PayrollApproval row = approvalRepo.findByRunIdAndDepartmentNameForUpdate(runId, wanted)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                "No approval for " + teamLabel(wanted) + " in this run."));
        // The rows were read just before (syncTeamRows), so Hibernate would hand back that older copy whatever the row now says;
        // refreshing after the lock makes a decision that waited see the one that went first.
        if (entityManager != null && entityManager.contains(row)) entityManager.refresh(row);
        return row;
    }

    /** Only the row's Reporting Manager decides it. */
    private void checkMayDecide(String key, String actorName) {
        String me = managerEmailOf(actorName);
        if (!decides(key, me)) {
            throw new AccessDeniedException(NO_MANAGER.equals(key)
                    ? "These people have no manager as their Reporting Manager. Choose one for them in Edit Employee."
                    : "Only their Reporting Manager (" + key + ") reviews and approves the pay of these people.");
        }
    }

    private String managerEmailOf(String actorName) {
        return lower(userRepository.findByUsernameIgnoreCase(actorName)
                .or(() -> userRepository.findByEmailIgnoreCase(actorName))
                .map(User::getEmail)
                .orElse(actorName));
    }

    /** Is the pay of the person who signs in with {@code email} among these? */
    private static boolean holds(List<Employee> people, String email) {
        return people.stream().anyMatch(e -> lower(email).equals(lower(e.getEmail())));
    }

    private static String departmentOf(Employee emp) {
        return emp.getDepartment() != null && !emp.getDepartment().isBlank() ? emp.getDepartment().trim() : "General";
    }

    private static String lower(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    /** approved_by is VARCHAR(255). */
    private static String limit(String names) {
        return names == null || names.length() <= 255 ? names : names.substring(0, 255);
    }

    // ── Tell each Reporting Manager that a run now needs their approval ───────
    // Only those with someone of theirs in the run, each told how many people. Only the company-wide switch applies
    // (NotificationService.notifyByEmail), no per-employee preference.
    private void notifyApprovers(PayrollRun run, Map<String, List<Employee>> teams) {
        for (Map.Entry<String, List<Employee>> team : teams.entrySet()) {
            List<User> who = userRepository.findByEmailIgnoreCase(team.getKey()).map(List::of).orElse(List.of());
            int people = team.getValue().size();
            boolean own = holds(team.getValue(), team.getKey());
            String whose = own ? (people == 1 ? "(your own)" : "(yours included)") : people == 1 ? "who reports to you" : "who report to you";
            for (User approver : who) {
                if (approver.getEmail() == null || approver.getEmail().isBlank()) continue;
                notificationService.notifyByEmail(approver.getEmail(),
                        com.ofps.model.NotificationPreference.Category.PAYROLL_PROCESSED,
                        "Payroll Ready for Your Approval",
                        run.getPeriodLabel() + " payroll has been computed. The pay of " + people
                                + (people == 1 ? " person " : " people ") + whose + " is waiting on your approval.",
                        "info", run.getId().toString());
                if (emailService != null) {
                    try {
                        String page = "/manager/approvals";
                        emailService.sendManagerReviewRequest(approver.getEmail(), approver.getUsername(),
                                run.getPeriodLabel(), people, whose, emailService.getFrontendUrl() + page);
                    } catch (Exception ex) {
                        // best effort
                    }
                }
            }
        }
    }
}
