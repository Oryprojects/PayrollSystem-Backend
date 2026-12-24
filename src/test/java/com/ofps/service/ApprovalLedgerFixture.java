package com.ofps.service;

import com.ofps.model.ApprovalHistory;
import com.ofps.repository.ApprovalHistoryRepository;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * In-memory stand-in for {@code approval_history}, so decision-trail tests can drive the
 * real {@link ApprovalHistoryService} instead of asserting against a mock's interactions.
 *
 * <p>Ordering mirrors the real query — {@code decided_at DESC, id DESC}. The id tiebreak
 * matters: decisions recorded inside one test land on the same clock tick, and without it
 * "newest first" would be nondeterministic here while being perfectly stable in Postgres.
 *
 * <p>Deliberately offers no update or delete. The production table is append-only, and a
 * fixture that allowed mutation could let a test pass against behaviour the schema forbids.
 */
public final class ApprovalLedgerFixture {

    private final List<ApprovalHistory> rows = new ArrayList<>();
    private final ApprovalHistoryRepository repo;
    private final ApprovalHistoryService service;

    public ApprovalLedgerFixture() {
        repo = mock(ApprovalHistoryRepository.class);

        when(repo.save(any(ApprovalHistory.class))).thenAnswer(inv -> {
            ApprovalHistory h = inv.getArgument(0);
            h.setId((long) rows.size() + 1);
            if (h.getDecidedAt() == null) h.setDecidedAt(LocalDateTime.now());
            rows.add(h);
            return h;
        });

        when(repo.findFeed(any(), any())).thenAnswer(inv -> {
            Collection<ApprovalHistory.Domain> domains = inv.getArgument(0);
            Pageable page    = inv.getArgument(1);
            return rows.stream()
                    .filter(h -> domains.contains(h.getDomain()))
                    .sorted(Comparator.comparing(ApprovalHistory::getDecidedAt)
                            .thenComparing(ApprovalHistory::getId)
                            .reversed())
                    .limit(page.getPageSize())
                    .toList();
        });

        when(repo.findFeedByActor(any(), any(), any())).thenAnswer(inv -> {
            Collection<ApprovalHistory.Domain> domains = inv.getArgument(0);
            String decidedBy = inv.getArgument(1);
            Pageable page    = inv.getArgument(2);
            return rows.stream()
                    .filter(h -> domains.contains(h.getDomain()))
                    .filter(h -> decidedBy.equalsIgnoreCase(h.getDecidedBy()))
                    .sorted(Comparator.comparing(ApprovalHistory::getDecidedAt)
                            .thenComparing(ApprovalHistory::getId)
                            .reversed())
                    .limit(page.getPageSize())
                    .toList();
        });

        when(repo.findByDomainAndEntityIdOrderByDecidedAtDesc(any(), anyString()))
                .thenAnswer(inv -> {
                    ApprovalHistory.Domain domain = inv.getArgument(0);
                    String entityId = inv.getArgument(1);
                    return rows.stream()
                            .filter(h -> h.getDomain() == domain && entityId.equals(h.getEntityId()))
                            .sorted(Comparator.comparing(ApprovalHistory::getDecidedAt)
                                    .thenComparing(ApprovalHistory::getId)
                                    .reversed())
                            .toList();
                });

        when(repo.findBySubjectEmployeeIdAndDomainIn(anyString(), any()))
                .thenAnswer(inv -> {
                    String employeeId = inv.getArgument(0);
                    Collection<ApprovalHistory.Domain> domains = inv.getArgument(1);
                    return rows.stream()
                            .filter(h -> employeeId.equals(h.getSubjectEmployeeId())
                                    && domains.contains(h.getDomain()))
                            .sorted(Comparator.comparing(ApprovalHistory::getDecidedAt)
                                    .thenComparing(ApprovalHistory::getId)
                                    .reversed())
                            .toList();
                });

        service = new ApprovalHistoryService();
        org.springframework.test.util.ReflectionTestUtils.setField(service, "repo", repo);
    }

    /** The real service, wired to this in-memory ledger. */
    public ApprovalHistoryService service() { return service; }

    /** Everything written so far, in insertion order. */
    public List<ApprovalHistory> rows() { return rows; }
}
