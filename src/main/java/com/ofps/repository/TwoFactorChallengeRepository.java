package com.ofps.repository;

import com.ofps.model.TwoFactorChallenge;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface TwoFactorChallengeRepository extends JpaRepository<TwoFactorChallenge, Long> {
    Optional<TwoFactorChallenge> findByToken(String token);

    /** Drop every pending (or spent) 2FA login challenge of one user — used when an admin resets
     *  their 2FA, so no half-finished login can point at a secret that no longer exists. */
    void deleteByUserId(Long userId);
}
