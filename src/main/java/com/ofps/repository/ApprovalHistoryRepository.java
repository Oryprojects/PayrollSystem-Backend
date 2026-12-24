package com.ofps.repository;

import com.ofps.model.ApprovalHistory;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface ApprovalHistoryRepository extends JpaRepository<ApprovalHistory, Long> {

    /**
     * Decision feed, newest first, filtered by domain — every actor's decisions.
     *
     * <p>Split from the actor-filtered variant below rather than a single query with
     * {@code :decidedBy IS NULL OR ...}: binding a null String into the same parameter
     * used inside {@code LOWER(...)} left Postgres unable to infer its type ("function
     * lower(bytea) does not exist"), so the "no filter" and "filtered" cases now run as
     * two separate, unambiguously-typed queries instead.
     */
    @Query("""
        SELECT h FROM ApprovalHistory h
         WHERE h.domain IN :domains
         ORDER BY h.decidedAt DESC, h.id DESC
        """)
    List<ApprovalHistory> findFeed(@Param("domains") Collection<ApprovalHistory.Domain> domains,
                                   Pageable pageable);

    /**
     * Decision feed, newest first, filtered by domain and by who decided (case-insensitive
     * — the same person can arrive as a username or a display name depending on which
     * controller recorded the decision).
     */
    @Query("""
        SELECT h FROM ApprovalHistory h
         WHERE h.domain IN :domains
           AND LOWER(h.decidedBy) = LOWER(:decidedBy)
         ORDER BY h.decidedAt DESC, h.id DESC
        """)
    List<ApprovalHistory> findFeedByActor(@Param("domains") Collection<ApprovalHistory.Domain> domains,
                                          @Param("decidedBy") String decidedBy,
                                          Pageable pageable);

    /** Full trail for one entity — every decision it has ever received, newest first. */
    List<ApprovalHistory> findByDomainAndEntityIdOrderByDecidedAtDesc(
            ApprovalHistory.Domain domain, String entityId);

    /**
     * An employee's own decision trail, for the self-service view. Filtered to currently
     * valid domains (not a bare {@code findBy...}) so a legacy row whose domain has since
     * been retired from the {@link ApprovalHistory.Domain} enum (e.g. the removed LOAN
     * domain) can never reach Hibernate's enum deserialization and 500 this endpoint —
     * the row simply falls out of the employee's own history, which is correct once the
     * feature it belonged to no longer exists.
     */
    @Query("""
        SELECT h FROM ApprovalHistory h
         WHERE h.subjectEmployeeId = :subjectEmployeeId
           AND h.domain IN :domains
         ORDER BY h.decidedAt DESC, h.id DESC
        """)
    List<ApprovalHistory> findBySubjectEmployeeIdAndDomainIn(
            @Param("subjectEmployeeId") String subjectEmployeeId,
            @Param("domains") Collection<ApprovalHistory.Domain> domains);
}
