package com.ofps.service;

import com.ofps.model.ApprovalHistory;
import com.ofps.model.ApprovalHistory.Decision;
import com.ofps.model.ApprovalHistory.Domain;
import com.ofps.repository.ApprovalHistoryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;

/**
 * The single way a decision gets written to {@code approval_history}.
 *
 * <p>Every approve/reject endpoint in OFPS goes through {@link #record}, so the rules
 * live in exactly one place: a rejection must carry a reason, an approval may, and both
 * are persisted whatever the live entity does with its own columns afterwards.
 *
 * <p>Nothing here updates or deletes. That is the point — {@code resetDepartmentToPending}
 * clears the rejection reason off the live payroll approval row, and before this ledger
 * existed that erased the only copy of why the manager objected.
 */
@Service
public class ApprovalHistoryService {

    @Autowired private ApprovalHistoryRepository repo;

    /** Max rows any feed will return when the caller does not cap it themselves. */
    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT     = 1000;

    // ── Write ─────────────────────────────────────────────────────────────────

    /**
     * Record one decision. Returns the persisted row.
     *
     * @param reason free text. <b>Mandatory when {@code decision} is REJECTED</b> — a blank
     *               one is rejected with 400 rather than silently stored, because a
     *               reasonless rejection is what this table exists to prevent. Optional on
     *               APPROVED, but stored verbatim when supplied.
     * @throws ResponseStatusException 400 if a rejection has no reason.
     */
    public ApprovalHistory record(Domain domain,
                                  String entityId,
                                  String entityLabel,
                                  String subjectEmployeeId,
                                  String subjectName,
                                  Decision decision,
                                  String reason,
                                  String detail,
                                  String decidedBy,
                                  String decidedByRole) {

        String trimmedReason = reason == null ? null : reason.trim();
        if (decision == Decision.REJECTED && (trimmedReason == null || trimmedReason.isEmpty())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A rejection reason is required — say why this was rejected.");
        }
        if (decision == Decision.REVOKED && (trimmedReason == null || trimmedReason.isEmpty())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A reason is required — say why this approval was taken back.");
        }

        ApprovalHistory h = new ApprovalHistory();
        h.setDomain(domain);
        h.setEntityId(entityId != null ? entityId : "unknown");
        h.setEntityLabel(truncate(entityLabel, 255));
        h.setSubjectEmployeeId(truncate(subjectEmployeeId, 50));
        h.setSubjectName(truncate(subjectName, 150));
        h.setDecision(decision);
        h.setReason(emptyToNull(trimmedReason));
        h.setDetail(detail);
        // decided_by is NOT NULL: an unattributed decision is still worth keeping, so it
        // is labelled rather than dropped.
        h.setDecidedBy(truncate(blankTo(decidedBy, "unknown"), 150));
        h.setDecidedByRole(truncate(decidedByRole, 30));
        h.setDecidedAt(LocalDateTime.now());
        return repo.save(h);
    }

    /** Convenience overload for decisions that are not about a single employee. */
    public ApprovalHistory record(Domain domain, String entityId, String entityLabel,
                                  Decision decision, String reason, String detail,
                                  String decidedBy, String decidedByRole) {
        return record(domain, entityId, entityLabel, null, null,
                decision, reason, detail, decidedBy, decidedByRole);
    }

    // ── Read ──────────────────────────────────────────────────────────────────

    /**
     * Decision feed for a set of domains, newest first.
     *
     * @param decidedBy when non-null, only this person's decisions
     * @param limit     &le; 0 means {@link #DEFAULT_LIMIT}; capped at {@link #MAX_LIMIT}
     */
    public List<Map<String, Object>> feed(Collection<Domain> domains, String decidedBy, int limit) {
        if (domains == null || domains.isEmpty()) return List.of();
        Pageable page = PageRequest.of(0, clampLimit(limit));
        String actor = emptyToNull(decidedBy);
        List<ApprovalHistory> rows = actor == null
                ? repo.findFeed(domains, page)
                : repo.findFeedByActor(domains, actor, page);
        return rows.stream().map(ApprovalHistoryService::toMap).toList();
    }

    /** Every decision one entity has received, newest first. */
    public List<Map<String, Object>> trailFor(Domain domain, String entityId) {
        return repo.findByDomainAndEntityIdOrderByDecidedAtDesc(domain, entityId)
                .stream().map(ApprovalHistoryService::toMap).toList();
    }

    /** Decisions made about one employee's requests, newest first. Restricted to
     *  currently-valid domains — see the repository method's javadoc for why. */
    public List<Map<String, Object>> trailForEmployee(String employeeId) {
        return repo.findBySubjectEmployeeIdAndDomainIn(employeeId, List.of(Domain.values()))
                .stream().map(ApprovalHistoryService::toMap).toList();
    }

    // ── Internals ─────────────────────────────────────────────────────────────

    /**
     * Wire shape. Deliberately matches the keys the existing history endpoints already
     * returned (type / decision / decidedBy / decidedAt / reason / detail) so the frontend
     * tables keep rendering while the source underneath them changes.
     */
    private static Map<String, Object> toMap(ApprovalHistory h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", h.getId());
        m.put("type", h.getDomain().name());
        m.put("entityId", h.getEntityId());
        m.put("entityLabel", h.getEntityLabel());
        m.put("employeeId", h.getSubjectEmployeeId());
        m.put("employeeName", h.getSubjectName());
        // Title-case for display: the tables render this string straight into a badge.
        m.put("decision", toTitle(h.getDecision().name()));
        m.put("reason", h.getReason());
        m.put("detail", h.getDetail());
        m.put("decidedBy", h.getDecidedBy());
        m.put("decidedByRole", h.getDecidedByRole());
        m.put("decidedAt", h.getDecidedAt());
        return m;
    }

    private static String toTitle(String s) {
        return s.charAt(0) + s.substring(1).toLowerCase();
    }

    private int clampLimit(int limit) {
        if (limit <= 0) return DEFAULT_LIMIT;
        return Math.min(limit, MAX_LIMIT);
    }

    private static String emptyToNull(String s) {
        return (s == null || s.isBlank()) ? null : s;
    }

    private static String blankTo(String s, String fallback) {
        return (s == null || s.isBlank()) ? fallback : s;
    }

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }
}
