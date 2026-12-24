package com.ofps.service;

import com.ofps.model.SalaryComponent;
import com.ofps.model.SalaryStructureChangeRequest;
import com.ofps.repository.SalaryComponentRepository;
import com.ofps.repository.SalaryStructureChangeRequestRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * Admin-initiated, Admin-approved requests to change one of the five fixed-split
 * earning components (BASIC/HRA/CONV/MEDICAL/SPECIAL — CLAUDE.md §6.1). Direct edits
 * to these five are rejected unconditionally by {@link SalaryComponentService}
 * (see the 2026-07-29 drift incident); this is the request an Admin files instead,
 * and the percentage only actually changes when a second Admin approves it here.
 */
@Service
public class SalaryStructureChangeRequestService {

    private static final Set<String> FIXED_SPLIT_CODES =
            Set.of("BASIC", "HRA", "CONV", "MEDICAL", "SPECIAL");

    @Autowired private SalaryStructureChangeRequestRepository repository;
    @Autowired private SalaryComponentRepository componentRepository;
    /** Used only to read a request again once its row is locked ({@link #getForUpdate}). Null in a unit test. */
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;
    @Autowired private SalaryComponentService salaryComponentService;

    // ── Requester side (Admin) ──────────────────────────────────────────────

    public SalaryStructureChangeRequest request(String componentCode, BigDecimal requestedPercentage,
                                                  String reason, String actor) {
        String code = componentCode == null ? "" : componentCode.trim().toUpperCase();
        if (!FIXED_SPLIT_CODES.contains(code)) {
            throw new IllegalArgumentException(
                    "'" + componentCode + "' is not part of the fixed salary split — it can be edited directly.");
        }
        if (requestedPercentage == null || requestedPercentage.compareTo(BigDecimal.ZERO) <= 0
                || requestedPercentage.compareTo(new BigDecimal("100")) > 0) {
            throw new IllegalArgumentException("Requested percentage must be between 0.01 and 100");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A reason is required to request a salary structure change");
        }

        SalaryComponent component = componentRepository.findByCode(code)
                .orElseThrow(() -> new IllegalArgumentException("Component not found: " + code));

        if (component.getPercentage() != null && requestedPercentage.compareTo(component.getPercentage()) == 0) {
            throw new IllegalArgumentException(
                    component.getName() + " is already at " + requestedPercentage + "%");
        }

        repository.findByComponentCodeAndStatusAndDeletedAtIsNull(code, "PENDING")
                .ifPresent(existing -> {
                    throw new IllegalStateException(
                            "There is already a pending change request for " + component.getName());
                });

        SalaryStructureChangeRequest r = new SalaryStructureChangeRequest();
        r.setComponentCode(code);
        r.setCurrentPercentage(component.getPercentage());
        r.setRequestedPercentage(requestedPercentage);
        r.setReason(reason.trim());
        r.setEffectiveFrom(nextCycleStart());
        r.setStatus("PENDING");
        r.setCreatedBy(actor);
        r.setUpdatedBy(actor);
        return repository.save(r);
    }

    public List<SalaryStructureChangeRequest> listAll() {
        return repository.findByDeletedAtIsNullOrderByCreatedAtDesc();
    }

    /** Returns the request regardless of requester — this is an Admin-to-Admin queue. */
    public SalaryStructureChangeRequest getAny(Long id) {
        return repository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new IllegalArgumentException("Request not found"));
    }

    /**
     * The request, row-locked and read again: a decision that waited for another on the same request then sees what it did
     * (Hibernate would otherwise hand back a copy read before the wait) and is refused, not repeated.
     */
    private SalaryStructureChangeRequest getForUpdate(Long id) {
        SalaryStructureChangeRequest r = repository.lockById(id)
                .orElseThrow(() -> new IllegalArgumentException("Request not found"));
        if (entityManager != null) entityManager.refresh(r);
        return r;
    }

    @Transactional
    public void cancel(Long id, String actor) {
        SalaryStructureChangeRequest r = getForUpdate(id);
        if (!"PENDING".equals(r.getStatus())) {
            throw new IllegalStateException("Only a pending request can be cancelled");
        }
        r.setStatus("CANCELLED");
        r.setUpdatedBy(actor);
        repository.save(r);
    }

    // ── Approver side (a second Admin) ──────────────────────────────────────

    public List<SalaryStructureChangeRequest> listQueue(String status) {
        if (status == null || status.isBlank()) {
            return repository.findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc("PENDING");
        }
        if ("all".equalsIgnoreCase(status)) {
            return repository.findByDeletedAtIsNullOrderByCreatedAtDesc();
        }
        return repository.findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(status.toUpperCase());
    }

    @Transactional
    public SalaryStructureChangeRequest approve(Long id, String reviewer, String note) {
        SalaryStructureChangeRequest r = getForUpdate(id);
        if (!"PENDING".equals(r.getStatus())) {
            throw new IllegalStateException("Only a pending request can be approved");
        }

        salaryComponentService.applyApprovedPercentageChange(
                r.getComponentCode(), r.getRequestedPercentage(), r.getEffectiveFrom(), reviewer);

        r.setStatus("APPROVED");
        r.setReviewedBy(reviewer);
        r.setReviewedAt(LocalDateTime.now());
        r.setReviewNote(note);
        r.setUpdatedBy(reviewer);
        return repository.save(r);
    }

    @Transactional
    public SalaryStructureChangeRequest reject(Long id, String reviewer, String reason) {
        SalaryStructureChangeRequest r = getForUpdate(id);
        if (!"PENDING".equals(r.getStatus())) {
            throw new IllegalStateException("Only a pending request can be rejected");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalStateException("A rejection reason is required");
        }
        r.setStatus("REJECTED");
        r.setReviewedBy(reviewer);
        r.setReviewedAt(LocalDateTime.now());
        r.setReviewNote(reason);
        r.setUpdatedBy(reviewer);
        return repository.save(r);
    }

    // ── Internals ────────────────────────────────────────────────────────────

    /** The start of the pay cycle after the current one: the same date the direct-edit screen is given by the server. */
    private LocalDate nextCycleStart() {
        return PayPeriodCalculator.shiftCycle(PayPeriodCalculator.cycleStartContaining(LocalDate.now()), 1);
    }
}
