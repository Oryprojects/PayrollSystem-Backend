package com.ofps.service;

import com.ofps.model.TaxRegimeChangeRequest;
import com.ofps.model.TaxRegimeHistory;
import com.ofps.repository.TaxRegimeChangeRequestRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * Employee-initiated, HR-approved tax regime changes. Employee self-service can no
 * longer flip {@code employees.tax_regime} directly (see
 * {@code TaxDeclarationController.saveDeclaration}) — this is the request they file
 * instead, and the regime only actually changes when HR approves it here.
 *
 * <p>A request can be filed at any time of the year and in any financial year, as often as the employee's
 * situation changes; the only limit is one undecided request at a time. When HR approves, the change is made through
 * {@link TaxRegimeService} and stamped with the moment of approval.
 */
@Service
public class TaxRegimeChangeRequestService {

    /** Longest reason / note accepted anywhere in the regime-change flow (matches the screens' counter). */
    public static final int MAX_NOTE_LENGTH = com.ofps.common.NoteText.MAX;

    /** Over the limit. An IllegalArgumentException so the employee endpoint answers 400; the HR endpoint maps it to 400 too (it reads IllegalArgument as "not found"). */
    public static class NoteTooLongException extends IllegalArgumentException {
        public NoteTooLongException(String message) { super(message); }
    }

    /** The trimmed text, or null if blank; {@link NoteTooLongException} if it is over {@link #MAX_NOTE_LENGTH}. */
    public static String limitedText(String text, String what) {
        if (text == null || text.isBlank()) return null;
        String t = text.trim();
        if (t.length() > MAX_NOTE_LENGTH) {
            throw new NoteTooLongException(what + " must be " + MAX_NOTE_LENGTH + " characters or fewer (it is " + t.length() + ").");
        }
        return t;
    }


    @Autowired private TaxRegimeChangeRequestRepository repository;
    @Autowired private TaxRegimeService taxRegimeService;
    @Autowired(required = false) private NotificationService notifications;
    /** Used only to read a request again once its row is locked ({@link #getForUpdate}). Null in a unit test. */
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    // ── Employee side ────────────────────────────────────────────────────────

    public TaxRegimeChangeRequest request(String employeeId, String requestedRegime, String reason, String actor) {
        String regime = requestedRegime == null ? "" : requestedRegime.trim().toUpperCase();
        if (!"OLD_REGIME".equals(regime) && !"NEW_REGIME".equals(regime)) {
            throw new IllegalArgumentException("requestedRegime must be OLD_REGIME or NEW_REGIME");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A reason is required to request a regime change");
        }

        String currentRegime = taxRegimeService.currentRegime(employeeId);
        if (regime.equals(currentRegime)) {
            throw new IllegalArgumentException("You are already on the "
                    + ("OLD_REGIME".equals(regime) ? "Old" : "New") + " Regime");
        }

        // One undecided request at a time - whichever financial year it was filed in.
        pendingFor(employeeId).ifPresent(existing -> {
            throw new IllegalStateException(
                    "You already have a pending regime change request. Cancel it, or wait for HR to decide it, "
                            + "before filing another.");
        });

        // The financial year is recorded for reference only (when it was filed); it limits nothing.
        String fy = currentFinancialYear();

        TaxRegimeChangeRequest r = new TaxRegimeChangeRequest();
        r.setEmployeeId(employeeId);
        r.setFinancialYear(fy);
        r.setCurrentRegime(currentRegime);
        r.setRequestedRegime(regime);
        r.setReason(limitedText(reason, "The reason"));
        r.setStatus("PENDING");
        r.setCreatedBy(actor);
        r.setUpdatedBy(actor);
        TaxRegimeChangeRequest saved = repository.save(r);
        // HR decides it: tell every HR login that it waits (until 2026-12-10 nobody was told)
        if (notifications != null) {
            String regimeName = "OLD_REGIME".equals(regime) ? "Old Regime" : "New Regime";
            notifications.notifyHrTeam(com.ofps.model.NotificationPreference.Category.APPROVAL_REQUESTS,
                    "Tax regime change requested — " + notifications.nameAndId(employeeId),
                    notifications.nameAndId(employeeId) + " asks to move to the " + regimeName + ". Reason: " + saved.getReason(),
                    "info", saved.getId() == null ? null : String.valueOf(saved.getId()));
        }
        return saved;
    }

    public List<TaxRegimeChangeRequest> listMine(String employeeId) {
        return repository.findByEmployeeIdAndDeletedAtIsNullOrderByCreatedAtDesc(employeeId);
    }

    /** The employee's undecided request, if they have one. */
    public Optional<TaxRegimeChangeRequest> pendingFor(String employeeId) {
        return repository.findFirstByEmployeeIdAndStatusAndDeletedAtIsNullOrderByCreatedAtDesc(employeeId, "PENDING");
    }

    /** Returns the request only if owned by employeeId; throws otherwise (never leak existence). */
    public TaxRegimeChangeRequest getOwned(Long id, String employeeId) {
        return repository.findByIdAndEmployeeIdAndDeletedAtIsNull(id, employeeId)
                .orElseThrow(() -> new IllegalArgumentException("Request not found"));
    }

    /**
     * The request, row-locked and read again: a decision that waited for another on the same request then sees what it did
     * (Hibernate would otherwise hand back a copy read before the wait) and is refused, not repeated.
     */
    private TaxRegimeChangeRequest getForUpdate(Long id) {
        TaxRegimeChangeRequest r = repository.lockById(id)
                .orElseThrow(() -> new IllegalArgumentException("Request not found"));
        if (entityManager != null) entityManager.refresh(r);
        return r;
    }

    @Transactional
    public void cancelMine(Long id, String employeeId) {
        getOwned(id, employeeId);   // whose it is first, so a stranger learns nothing
        TaxRegimeChangeRequest r = getForUpdate(id);
        if (!"PENDING".equals(r.getStatus())) {
            throw new IllegalStateException("Only a pending request can be cancelled");
        }
        r.setStatus("CANCELLED");
        r.setUpdatedBy(employeeId);
        repository.save(r);
    }

    // ── HR side ──────────────────────────────────────────────────────────────

    /** Returns the request regardless of owner — HR is not scoped to one employee. */
    public TaxRegimeChangeRequest getAny(Long id) {
        return repository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new IllegalArgumentException("Request not found"));
    }

    public List<TaxRegimeChangeRequest> listForHrQueue(String status) {
        if (status == null || status.isBlank()) {
            return repository.findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc("PENDING");
        }
        if ("all".equalsIgnoreCase(status)) {
            return repository.findByDeletedAtIsNullOrderByCreatedAtDesc();
        }
        return repository.findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(status.toUpperCase());
    }

    /**
     * Approve: the employee's regime changes now, whatever financial year the request was filed in, and the
     * request's decision time and the regime's change time are the same instant. If HR already moved the employee
     * to the requested regime in the meantime there is nothing left to change; the request is still closed as approved.
     */
    @Transactional
    public TaxRegimeChangeRequest approve(Long id, String reviewer, String note) {
        note = limitedText(note, "The note");
        TaxRegimeChangeRequest r = getForUpdate(id);
        if (!"PENDING".equals(r.getStatus())) {
            throw new IllegalStateException("Only a pending request can be approved");
        }

        // Microseconds, which is what the database keeps: the response and every later read show the same instant.
        LocalDateTime now = LocalDateTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        taxRegimeService.switchRegime(r.getEmployeeId(), r.getRequestedRegime(), reviewer,
                TaxRegimeHistory.SOURCE_REQUEST_APPROVED, r.getReason(), note, r.getId(), now);

        r.setStatus("APPROVED");
        r.setReviewedBy(reviewer);
        r.setReviewedAt(now);
        r.setReviewNote(note);
        r.setUpdatedBy(reviewer);
        return repository.save(r);
    }

    @Transactional
    public TaxRegimeChangeRequest reject(Long id, String reviewer, String reason) {
        TaxRegimeChangeRequest r = getForUpdate(id);
        if (!"PENDING".equals(r.getStatus())) {
            throw new IllegalStateException("Only a pending request can be rejected");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalStateException("A rejection reason is required");
        }
        reason = limitedText(reason, "The rejection reason");
        r.setStatus("REJECTED");
        r.setReviewedBy(reviewer);
        r.setReviewedAt(LocalDateTime.now());
        r.setReviewNote(reason);
        r.setUpdatedBy(reviewer);
        return repository.save(r);
    }

    // ── Internals ────────────────────────────────────────────────────────────

    private String currentFinancialYear() {
        return TaxRegimeService.financialYearOf(LocalDate.now());
    }
}
