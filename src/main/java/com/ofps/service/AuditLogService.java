package com.ofps.service;

import com.ofps.model.AuditLog;
import com.ofps.repository.AuditLogRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class AuditLogService {

    @Autowired
    private AuditLogRepository auditLogRepository;

    public void log(String username, String action, String category, String details) {
        AuditLog entry = new AuditLog();
        entry.setTimestamp(LocalDateTime.now());
        entry.setUsername(username);
        entry.setAction(action);
        entry.setCategory(category);
        entry.setDetails(details);
        auditLogRepository.save(entry);
    }

    /**
     * {@link #log} in a transaction of its own, committed before this returns. For code that runs AFTER a commit (an
     * {@code AFTER_COMMIT} listener): there {@code log} joins the transaction that has just finished, and what it writes is never
     * committed, so the line silently goes missing. Found 2026-10-18; the lines it lost included "could not be recomputed, do it
     * by hand". Everywhere else {@code log} is right: it commits or rolls back with the work it records.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logCommitted(String username, String action, String category, String details) {
        log(username, action, category, details);
    }

    /** Returns the N most recent audit log entries across all categories. */
    public List<AuditLog> getRecentLogs(int limit) {
        return auditLogRepository.findTop50ByOrderByTimestampDesc();
    }

    /** Returns the N most recent audit log entries for a specific category. */
    public List<AuditLog> getRecentLogsByCategory(String category, int limit) {
        return auditLogRepository.findTop50ByCategoryOrderByTimestampDesc(category);
    }
}
