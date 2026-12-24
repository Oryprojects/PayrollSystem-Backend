package com.ofps.repository;

import com.ofps.model.OtpToken;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

@Repository
public interface OtpTokenRepository extends JpaRepository<OtpToken, Long> {
    Optional<OtpToken> findTopByEmailOrderByCreatedAtDesc(String email);

    /** How many codes this address has been issued since a moment. Codes are never deleted, so this survives a restart. */
    long countByEmailAndCreatedAtAfter(String email, LocalDateTime since);

    /**
     * Uses up one of a code's tries, if it has one left. 1 = the caller may now compare a guess with this code.
     * One statement, so guesses arriving together, on this instance or another, are given the tries one at a time.
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update OtpToken t set t.failedAttempts = t.failedAttempts + 1 "
            + "where t.id = :id and t.used = false and t.failedAttempts < :limit")
    int takeAttempt(@Param("id") Long id, @Param("limit") int limit);
}
