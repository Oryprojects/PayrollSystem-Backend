package com.ofps.controller;

import com.ofps.model.OtpToken;
import com.ofps.repository.OtpTokenRepository;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.when;

/**
 * Stands in for {@code OtpTokenRepository.takeAttempt} on a mocked repository: the same rule, applied to the object the
 * test holds. The real statement is exercised on PostgreSQL in {@code PostgresSchemaCheckIT}.
 */
final class OtpTries {

    private OtpTries() {}

    static void on(OtpTokenRepository repository, OtpToken token) {
        when(repository.takeAttempt(any(), anyInt())).thenAnswer(call -> {
            int limit = call.getArgument(1);
            if (token.isUsed() || token.getFailedAttempts() >= limit) return 0;
            token.setFailedAttempts(token.getFailedAttempts() + 1);
            return 1;
        });
    }
}
