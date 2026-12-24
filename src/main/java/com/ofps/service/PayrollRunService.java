package com.ofps.service;

import com.ofps.exception.ResourceNotFoundException;
import com.ofps.model.PayrollAuditLog;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollAuditLogRepository;
import com.ofps.repository.PayrollRunRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static com.ofps.model.PayrollRunStatus.*;

/**
 * Payroll run FSM (REDESIGN.md §2 — authoritative).
 *
 * <p>Every transition is validated SERVER-SIDE against both the allowed-transition
 * map and the per-transition allowed-roles table. SYSTEM-only transitions
 * (PROCESSING → COMPUTED, PROCESSING → ATTENDANCE_LOCKED) are reachable only via
 * {@link #systemTransition} — never through the public PATCH endpoint, because the
 * controller can only supply a real user role (ADMIN / HR / MANAGER).
 *
 * <p>Every transition writes an immutable {@code payroll_audit_log} row
 * (from, to, actor, reason, timestamp).
 */
@Service
public class PayrollRunService {

    /** Pseudo-role for transitions performed by internal services. */
    public static final String ROLE_SYSTEM = "SYSTEM";

    private final PayrollRunRepository payrollRunRepository;
    private final PayrollAuditLogRepository auditLogRepository;

    /**
     * Used only to read a run's state again once its row is locked ({@link #getActiveRunForUpdate}). Null in a unit test, where the
     * repository hands back a fresh object anyway.
     */
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public PayrollRunService(PayrollRunRepository payrollRunRepository,
                             PayrollAuditLogRepository auditLogRepository) {
        this.payrollRunRepository = payrollRunRepository;
        this.auditLogRepository = auditLogRepository;
    }

    // ── FSM: exhaustive allowed-transition map (REDESIGN.md §2) ───────────────
    private static final Map<PayrollRunStatus, Set<PayrollRunStatus>> ALLOWED_TRANSITIONS;

    // ── Per-transition allowed roles (REDESIGN.md §2) ─────────────────────────
    private static final Map<String, Set<String>> ALLOWED_ROLES;

    // ── Transitions that require a non-blank reason ────────────────────────────
    private static final Set<String> REASON_REQUIRED;

    private static String edge(PayrollRunStatus from, PayrollRunStatus to) {
        return from.name() + "->" + to.name();
    }

    static {
        Map<PayrollRunStatus, Set<PayrollRunStatus>> m = new EnumMap<>(PayrollRunStatus.class);
        m.put(DRAFT,             EnumSet.of(ATTENDANCE_REVIEW));
        m.put(ATTENDANCE_REVIEW, EnumSet.of(ATTENDANCE_LOCKED, DRAFT));   // DRAFT = reject, back to edit
        m.put(ATTENDANCE_LOCKED, EnumSet.of(PROCESSING, DRAFT));          // DRAFT = admin unlock
        m.put(PROCESSING,        EnumSet.of(COMPUTED, ATTENDANCE_LOCKED)); // back-edge on failure
        m.put(COMPUTED,          EnumSet.of(MANAGER_REVIEW, PROCESSING));  // PROCESSING = recompute
        m.put(MANAGER_REVIEW,    EnumSet.of(APPROVED, COMPUTED));          // COMPUTED = manager reject
        m.put(APPROVED,          EnumSet.of(PAYMENT_INITIATED));
        m.put(PAYMENT_INITIATED, EnumSet.of(PAID));
        m.put(PAID,              EnumSet.noneOf(PayrollRunStatus.class));  // terminal / immutable
        ALLOWED_TRANSITIONS = Collections.unmodifiableMap(m);

        Map<String, Set<String>> r = new HashMap<>();
        r.put(edge(DRAFT, ATTENDANCE_REVIEW),             Set.of("HR", "ADMIN"));
        r.put(edge(ATTENDANCE_REVIEW, ATTENDANCE_LOCKED), Set.of("HR", "ADMIN"));
        r.put(edge(ATTENDANCE_REVIEW, DRAFT),             Set.of("HR", "ADMIN"));      // reject, reason required
        r.put(edge(ATTENDANCE_LOCKED, DRAFT),      Set.of("ADMIN"));            // unlock, reason required
        r.put(edge(ATTENDANCE_LOCKED, PROCESSING), Set.of("ADMIN"));
        r.put(edge(PROCESSING, COMPUTED),          Set.of(ROLE_SYSTEM));        // internal only
        r.put(edge(PROCESSING, ATTENDANCE_LOCKED), Set.of(ROLE_SYSTEM));        // internal only
        r.put(edge(COMPUTED, PROCESSING),          Set.of("ADMIN"));            // recompute
        r.put(edge(COMPUTED, MANAGER_REVIEW),      Set.of("HR", "ADMIN"));
        r.put(edge(MANAGER_REVIEW, APPROVED),      Set.of("MANAGER", "ADMIN")); // dept-level, auto-advance
        r.put(edge(MANAGER_REVIEW, COMPUTED),      Set.of("MANAGER"));          // rejection, reason required
        r.put(edge(APPROVED, PAYMENT_INITIATED),   Set.of("ADMIN"));
        r.put(edge(PAYMENT_INITIATED, PAID),       Set.of("ADMIN"));
        ALLOWED_ROLES = Collections.unmodifiableMap(r);

        REASON_REQUIRED = Set.of(
                edge(ATTENDANCE_REVIEW, DRAFT),   // attendance review rejection
                edge(ATTENDANCE_LOCKED, DRAFT),   // admin unlock
                edge(MANAGER_REVIEW, COMPUTED));  // manager rejection
    }

    /** Read-only view of the transition map (used by tests/UI helpers). */
    public static Map<PayrollRunStatus, Set<PayrollRunStatus>> allowedTransitions() {
        return ALLOWED_TRANSITIONS;
    }

    /** True when {@code actorRole} may perform {@code from → to}. */
    public static boolean isRoleAllowed(PayrollRunStatus from, PayrollRunStatus to, String actorRole) {
        Set<String> allowed = ALLOWED_ROLES.get(edge(from, to));
        if (allowed == null || actorRole == null) return false;
        return allowed.contains(actorRole.trim().toUpperCase());
    }

    // ── Validate + apply status transition, always writes audit log ───────────

    /**
     * Validate and apply a status transition.
     *
     * @param runId     payroll run id
     * @param target    requested target status
     * @param actorId   user UUID when known (nullable)
     * @param actorRole "HR" | "ADMIN" | "MANAGER" | {@link #ROLE_SYSTEM}
     * @param reason    free-text reason; mandatory for back-edges
     *                  (ATTENDANCE_LOCKED→DRAFT, MANAGER_REVIEW→COMPUTED)
     * @throws IllegalStateException    transition not in the map (→ 409)
     * @throws AccessDeniedException    role not allowed for this transition (→ 403)
     * @throws IllegalArgumentException mandatory reason missing (→ 400)
     */
    @Transactional
    public PayrollRun transitionStatus(UUID runId, PayrollRunStatus target,
                                       UUID actorId, String actorRole, String reason) {
        // Every move of a run goes through here, so the lock is taken here: two requests for the same move (a double click,
        // two tabs, two HR users) take turns, and the second finds the run already moved and is refused instead of repeating
        // the move and whatever the caller does after it (found 2026-12-09: Mark as paid sent twice ran the whole paid
        // cascade twice - two PAID audit rows and every employee told twice).
        PayrollRun run = getActiveRunForUpdate(runId);
        PayrollRunStatus fromStatus = run.getStatus();

        Set<PayrollRunStatus> allowed = ALLOWED_TRANSITIONS.getOrDefault(
                fromStatus, EnumSet.noneOf(PayrollRunStatus.class));

        if (!allowed.contains(target)) {
            throw new IllegalStateException(String.format(
                    "Invalid status transition: %s → %s. Allowed from %s: %s. The run is %s now - most likely someone else already moved it"
                            + " (a second click, another tab, another user). Refresh the page to see where it stands.",
                    fromStatus, target, fromStatus, allowed, fromStatus));
        }

        if (!isRoleAllowed(fromStatus, target, actorRole)) {
            throw new AccessDeniedException(String.format(
                    "Role %s is not allowed to perform transition %s → %s",
                    actorRole, fromStatus, target));
        }

        if (REASON_REQUIRED.contains(edge(fromStatus, target))
                && (reason == null || reason.isBlank())) {
            throw new IllegalArgumentException(
                    "A non-blank reason is required for transition "
                            + fromStatus + " → " + target);
        }

        requireEarlierMonthsPaid(run, fromStatus, target);

        run.setStatus(target);
        if (target == ATTENDANCE_LOCKED && fromStatus == ATTENDANCE_REVIEW) run.setLockedAt(LocalDateTime.now());
        if (target == PAID)                                     run.setFinalizedAt(LocalDateTime.now());
        if (target == APPROVED && actorId != null)              run.setApprovedBy(actorId.toString());

        PayrollRun saved = payrollRunRepository.save(run);

        // Every transition writes an immutable audit record
        PayrollAuditLog entry = new PayrollAuditLog();
        entry.setRunId(runId);
        entry.setFromStatus(fromStatus.name());
        entry.setToStatus(target.name());
        entry.setActorId(actorId);
        entry.setNotes(reason);
        entry.setPerformedAt(LocalDateTime.now());
        // Legacy fields for existing controllers still using cycleId/action
        entry.setAction(fromStatus.name() + " → " + target.name());
        entry.setPerformedBy(actorId != null ? actorId.toString()
                : (actorRole != null ? actorRole.toLowerCase() : "system"));
        entry.setRemarks(reason);
        auditLogRepository.save(entry);

        return saved;
    }

    /**
     * A run does not move forward while an earlier pay month is unpaid ({@link PayrollMonthOrder}). Only forward edges are
     * held: sending it back (a rejection, an unlock, a recompute) is always allowed, and an earlier month can always be worked
     * on, since it has nothing owed before it.
     */
    private void requireEarlierMonthsPaid(PayrollRun run, PayrollRunStatus from, PayrollRunStatus target) {
        if (target.ordinal() <= from.ordinal()) return;
        java.time.YearMonth month = PayrollMonthOrder.monthOf(run);
        if (month == null) return;
        List<PayrollRun> all = payrollRunRepository.findAll();
        PayrollMonthOrder.firstOwedBefore(month, all).ifPresent(owed -> {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    PayrollMonthOrder.blockedMessage(month, owed, all, "can't move forward"));
        });
    }

    /**
     * SYSTEM-internal transition (PROCESSING → COMPUTED, PROCESSING → ATTENDANCE_LOCKED,
     * and service-orchestrated edges). NOT reachable via the public PATCH endpoint.
     */
    @Transactional
    public PayrollRun systemTransition(UUID runId, PayrollRunStatus target, String reason) {
        PayrollRun run = getActiveRunForUpdate(runId);
        PayrollRunStatus from = run.getStatus();
        Set<PayrollRunStatus> allowed = ALLOWED_TRANSITIONS.getOrDefault(
                from, EnumSet.noneOf(PayrollRunStatus.class));
        if (!allowed.contains(target)) {
            throw new IllegalStateException(String.format(
                    "Invalid status transition: %s → %s. Allowed from %s: %s",
                    from, target, from, allowed));
        }

        run.setStatus(target);
        if (target == PAID) run.setFinalizedAt(LocalDateTime.now());
        PayrollRun saved = payrollRunRepository.save(run);

        PayrollAuditLog entry = new PayrollAuditLog();
        entry.setRunId(runId);
        entry.setFromStatus(from.name());
        entry.setToStatus(target.name());
        entry.setNotes(reason);
        entry.setPerformedAt(LocalDateTime.now());
        entry.setAction(from.name() + " → " + target.name());
        entry.setPerformedBy("system");
        entry.setRemarks(reason);
        auditLogRepository.save(entry);

        return saved;
    }

    /**
     * Writes down how a run was paid. Called in the same transaction as the move to PAID, so the date and the reference are there
     * or the run is not PAID. Nothing else about the run changes.
     */
    @Transactional
    public PayrollRun recordPayment(UUID runId, LocalDate paymentDate, String paymentReference) {
        PayrollRun run = getActiveRun(runId);
        run.setPaymentDate(paymentDate);
        run.setPaymentReference(paymentReference);
        return payrollRunRepository.save(run);
    }

    // ── Fetch run or throw 404 ────────────────────────────────────────────────
    public PayrollRun getActiveRun(UUID runId) {
        return payrollRunRepository.findById(runId)
                .orElseThrow(() -> new ResourceNotFoundException("PayrollRun not found: " + runId));
    }

    /**
     * Same as getActiveRun but row-locks the run until the transaction ends (callers must be @Transactional).
     *
     * <p>Taking the lock is not enough. A caller often reads the run before it asks for the decision (to check a date, or an
     * earlier step of the same request already loaded it), and Hibernate hands that older copy back whatever the row now says,
     * so a second decision that waited for the first would still see the status from before it. Refreshing after the lock makes
     * it see what the first one did. (Anything not yet written is flushed by the locking query itself, so nothing is lost.)
     */
    public PayrollRun getActiveRunForUpdate(UUID runId) {
        PayrollRun run = payrollRunRepository.findByIdForUpdate(runId)
                .orElseThrow(() -> new ResourceNotFoundException("PayrollRun not found: " + runId));
        if (entityManager != null && entityManager.contains(run)) entityManager.refresh(run);
        return run;
    }

    // ── All runs (review-queue / status lookups) ──────────────────────────────
    public List<PayrollRun> findAllRuns() {
        return payrollRunRepository.findAll();
    }

    // ── Most recent non-PAID run (null if none) ───────────────────────────────
    public Optional<PayrollRun> findMostRecentActiveRun() {
        return payrollRunRepository.findAll().stream()
                .filter(r -> r.getStatus() != PAID)
                .max(Comparator.comparing(r -> r.getCreatedAt() != null ? r.getCreatedAt() : LocalDateTime.MIN));
    }

    // ── Most recent run whose attendance was actually locked in (empty if none) ──
    // "Locked or later" — ATTENDANCE_LOCKED through PAID — mirrors the fsmLocked
    // idiom in AdminPayrollController (status.ordinal() >= ATTENDANCE_LOCKED.ordinal()):
    // a run at this stage or beyond genuinely had its attendance synced+approved,
    // unlike DRAFT/ATTENDANCE_REVIEW which may be empty or mid-review.
    public Optional<PayrollRun> findLastAttendanceLockedRun() {
        return payrollRunRepository.findAll().stream()
                .filter(r -> r.getStatus().ordinal() >= ATTENDANCE_LOCKED.ordinal())
                .max(Comparator.comparing(r -> r.getCreatedAt() != null ? r.getCreatedAt() : LocalDateTime.MIN));
    }

    // ── Create a new run for a given period ───────────────────────────────────
    @Transactional
    public PayrollRun createRun(String periodLabel, LocalDate cycleStart, LocalDate cycleEnd,
                                LocalDate payDate, UUID createdBy) {
        if (existsForPeriod(cycleStart, cycleEnd)) {
            throw new IllegalStateException(
                    "A PayrollRun already exists for cycle " + cycleStart + " → " + cycleEnd);
        }
        if (cycleEnd != null) {
            java.time.YearMonth month = java.time.YearMonth.from(cycleEnd);
            List<PayrollRun> all = payrollRunRepository.findAll();
            PayrollMonthOrder.firstOwedBefore(month, all).ifPresent(owed -> {
                throw new IllegalStateException(PayrollMonthOrder.blockedMessage(month, owed, all, "can't be started"));
            });
        }
        PayrollRun run = new PayrollRun();
        run.setPeriodLabel(periodLabel);
        run.setCycleStart(cycleStart);
        run.setCycleEnd(cycleEnd);
        run.setPayDate(payDate);
        run.setCreatedBy(createdBy);
        run.setStatus(DRAFT);
        return payrollRunRepository.save(run);
    }

    // ── Period uniqueness guard ───────────────────────────────────────────────
    public boolean existsForPeriod(LocalDate cycleStart, LocalDate cycleEnd) {
        return payrollRunRepository.existsByCycleStartAndCycleEnd(cycleStart, cycleEnd);
    }
}