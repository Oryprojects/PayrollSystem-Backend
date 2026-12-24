package com.ofps.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * "This run of a scheduled job is mine" (table {@code scheduled_job_claims}, migration V114). The server
 * can run more than one instance and each fires the same cron, so a job that must happen once claims a
 * key naming that run first.
 */
@Component
public class ScheduledJobClaims {

    private static final Logger log = LoggerFactory.getLogger(ScheduledJobClaims.class);

    private final JdbcTemplate jdbc;

    public ScheduledJobClaims(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * True if this instance should run the job named by {@code jobKey}; false if another instance already took it.
     * If the claim cannot be recorded at all, true: a repeated mail is better than a job (or its failure
     * alert) silently not happening.
     */
    public boolean claim(String jobKey) {
        try {
            jdbc.update("INSERT INTO scheduled_job_claims (job_key, claimed_at_ms) VALUES (?, ?)",
                    jobKey, System.currentTimeMillis());
            return true;
        } catch (DataIntegrityViolationException taken) {
            return false;
        } catch (RuntimeException e) {
            log.warn("[ScheduledJobClaims] could not claim {} (is migration V114 applied?) — running it anyway: {}",
                    jobKey, e.toString());
            return true;
        }
    }
}
