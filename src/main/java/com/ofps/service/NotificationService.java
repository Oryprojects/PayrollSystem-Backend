package com.ofps.service;

import com.ofps.model.CompanySettings;
import com.ofps.model.Employee;
import com.ofps.model.Notification;
import com.ofps.model.NotificationPreference;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.NotificationPreferenceRepository;
import com.ofps.repository.NotificationRepository;
import com.ofps.repository.UserRepository;
import com.ofps.model.Role;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Single gate every in-app notification must pass through. Replaces the pattern of
 * every controller/service constructing {@code new Notification()} directly — those
 * call sites bypassed both the company-wide switch (never actually read) and any
 * per-employee preference (which didn't exist). See CLAUDE.md §15 "single X" rule —
 * this is that single entry point for notification creation.
 *
 * <p>A notification fires only when BOTH the company-wide master switch for its
 * category AND the recipient's own preference are enabled. A missing preference row
 * means enabled (this table is never backfilled — absence must not silently mute
 * everyone). {@link #notifyByEmail} is for role-fanout sites (e.g. "tell every
 * MANAGER") that have no single owning employee to check a preference for — only
 * the company switch applies there.
 */
@Service
public class NotificationService {

    @Autowired private NotificationRepository notificationRepository;
    @Autowired private NotificationPreferenceRepository preferenceRepository;
    @Autowired private CompanySettingsRepository companySettingsRepository;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired(required = false) private UserRepository userRepository;

    /** The address role-level alerts to HR go to: the one set in Settings, or the default. */
    public String hrAlertRecipient() {
        return companySettingsRepository.findFirstByOrderByIdDesc()
                .map(CompanySettings::getHrAlertEmail)
                .filter(e -> e != null && !e.isBlank())
                .orElse("hr@oryfolks.com");
    }

    /** The address role-level alerts to Admin go to: the one set in Settings, or the default. */
    public String adminAlertRecipient() {
        return companySettingsRepository.findFirstByOrderByIdDesc()
                .map(CompanySettings::getAdminAlertEmail)
                .filter(e -> e != null && !e.isBlank())
                .orElse("admin@oryfolks.com");
    }

    /**
     * Where an alert for HR goes: the address set in Settings and every HR login, each once. Until 2026-12-10 the compensation
     * queue, a manager's attendance flag and the like went to the Settings address only, so a second HR login (hr2@) never heard
     * of work waiting in the queue it shares.
     */
    public java.util.Set<String> hrTeamEmails() {
        return roleEmails(hrAlertRecipient(), Role.HR);
    }

    /** Where an alert for Admin goes: the address set in Settings and every Admin login, each once. */
    public java.util.Set<String> adminEmails() {
        return roleEmails(adminAlertRecipient(), Role.ADMIN);
    }

    /** Tells every HR login ({@link #hrTeamEmails}). Only the company switch applies, as for {@link #notifyByEmail}. */
    public void notifyHrTeam(Category category, String title, String message, String type, String relatedEntityId) {
        hrTeamEmails().forEach(email -> notifyByEmail(email, category, title, message, type, relatedEntityId));
    }

    /** Tells every Admin login ({@link #adminEmails}). */
    public void notifyAdmins(Category category, String title, String message, String type, String relatedEntityId) {
        adminEmails().forEach(email -> notifyByEmail(email, category, title, message, type, relatedEntityId));
    }

    /** "Priya Sharma (EMP-2026-004)", or the ID alone when there is no such employee: for a line that names who did something. */
    public String nameAndId(String employeeId) {
        if (employeeId == null) return "An employee";
        return employeeRepository.findByEmployeeId(employeeId)
                .map(e -> (e.getName() == null || e.getName().isBlank() ? "" : e.getName() + " (") + employeeId
                        + (e.getName() == null || e.getName().isBlank() ? "" : ")"))
                .orElse(employeeId);
    }

    private java.util.Set<String> roleEmails(String settingsAddress, Role role) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        if (settingsAddress != null && !settingsAddress.isBlank()) out.add(settingsAddress.trim().toLowerCase());
        if (userRepository != null) {
            for (com.ofps.model.User u : userRepository.findByRole(role)) {
                if (u.getEmail() != null && !u.getEmail().isBlank()) out.add(u.getEmail().trim().toLowerCase());
            }
        }
        return out;
    }

    /** Employee-scoped: checks the company switch AND the employee's own preference. */
    public void notify(String employeeId, Category category, String title, String message,
                        String type, String relatedEntityId) {
        if (employeeId == null) return;
        Employee employee = employeeRepository.findByEmployeeId(employeeId).orElse(null);
        String email = employee != null ? employee.getEmail() : null;
        if (email == null || email.isBlank()) return;

        if (!companySwitchEnabled(category)) return;
        if (!employeePreferenceEnabled(employeeId, category)) return;

        save(email, title, message, type, relatedEntityId);
    }

    /** Fanout to a fixed/role-resolved email — only the company-wide switch applies,
     *  since there is no single employee to hold a preference for this recipient. */
    public void notifyByEmail(String email, Category category, String title, String message,
                               String type, String relatedEntityId) {
        if (email == null || email.isBlank()) return;
        if (!companySwitchEnabled(category)) return;
        save(email, title, message, type, relatedEntityId);
    }

    /** Batch-scoped notify for run completion / fanout: avoids N separate DB round-trips. */
    public void notifyEmployees(java.util.Collection<String> employeeIds, Category category, String title, String message,
                                String type, String relatedEntityId) {
        if (employeeIds == null || employeeIds.isEmpty()) return;
        if (!companySwitchEnabled(category)) return;

        java.util.List<Employee> employees = employeeRepository.findByEmployeeIdIn(employeeIds);
        java.util.Map<String, String> emailByEmpId = new java.util.HashMap<>();
        for (Employee e : employees) {
            if (e.getEmployeeId() != null && e.getEmail() != null && !e.getEmail().isBlank()) {
                emailByEmpId.put(e.getEmployeeId().trim().toUpperCase(), e.getEmail().trim().toLowerCase());
            }
        }

        java.util.List<NotificationPreference> prefs = preferenceRepository.findByEmployeeIdInAndCategory(employeeIds, category);
        java.util.Set<String> disabledEmpIds = new java.util.HashSet<>();
        for (NotificationPreference p : prefs) {
            if (p.getEmployeeId() != null && !p.isEnabled()) {
                disabledEmpIds.add(p.getEmployeeId().trim().toUpperCase());
            }
        }

        java.util.List<Notification> toSave = new java.util.ArrayList<>();
        for (String empId : employeeIds) {
            if (empId == null) continue;
            String norm = empId.trim().toUpperCase();
            if (disabledEmpIds.contains(norm)) continue;
            String email = emailByEmpId.get(norm);
            if (email == null) continue;

            Notification n = new Notification();
            n.setRecipientId(email);
            n.setTitle(title);
            n.setMessage(message);
            n.setType(type);
            n.setRelatedEntityId(relatedEntityId);
            n.setRead(false);
            toSave.add(n);
        }
        if (!toSave.isEmpty()) {
            notificationRepository.saveAll(toSave);
        }
    }

    private void save(String email, String title, String message, String type, String relatedEntityId) {
        try {
            Notification n = new Notification();
            n.setRecipientId(email.trim().toLowerCase());
            n.setTitle(title);
            n.setMessage(message);
            n.setType(type);
            n.setRelatedEntityId(relatedEntityId);
            n.setRead(false);
            notificationRepository.save(n);
        } catch (Exception ex) {
            System.err.println("[NotificationService] Notification failed for " + email + ": " + ex.getMessage());
        }
    }

    /** Counts unread notifications for {@code email} and {@code type}, grouped by {@code relatedEntityId}. */
    public java.util.Map<String, Integer> unreadCountsByEntity(String email, String type) {
        if (email == null || email.isBlank() || type == null || notificationRepository == null) {
            return java.util.Map.of();
        }
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        for (Notification n : notificationRepository.findByRecipientIdIgnoreCaseAndTypeAndIsReadFalse(email.trim(), type)) {
            if (n.getRelatedEntityId() != null && !n.getRelatedEntityId().isBlank()) {
                counts.merge(n.getRelatedEntityId().trim(), 1, Integer::sum);
            }
        }
        return counts;
    }

    /** Marks unread notifications for one entity ({@code relatedEntityId}) as read for {@code email}. */
    @org.springframework.transaction.annotation.Transactional
    public int markEntityNotificationsRead(String email, String type, String relatedEntityId) {
        if (email == null || email.isBlank() || type == null || relatedEntityId == null || notificationRepository == null) {
            return 0;
        }
        java.util.List<Notification> unread = notificationRepository
                .findByRecipientIdIgnoreCaseAndTypeAndRelatedEntityIdAndIsReadFalse(email.trim(), type, relatedEntityId.trim());
        if (unread.isEmpty()) return 0;
        unread.forEach(n -> n.setRead(true));
        notificationRepository.saveAll(unread);
        return unread.size();
    }

    private boolean employeePreferenceEnabled(String employeeId, Category category) {
        return preferenceRepository.findByEmployeeIdAndCategory(employeeId, category)
                .map(NotificationPreference::isEnabled)
                .orElse(true); // missing row = enabled
    }

    private boolean companySwitchEnabled(Category category) {
        CompanySettings s = companySettingsRepository.findFirstByOrderByIdDesc().orElse(null);
        if (s == null) return true; // unconfigured — don't mute everything before Settings is ever saved
        Boolean v = switch (category) {
            case PAY_RUN_COMPLETION -> s.getPayRunCompletionAlerts();
            case APPROVAL_REQUESTS -> s.getApprovalRequests();
            case TAX_FILING_REMINDERS -> s.getTaxFilingReminders();
            case ATTENDANCE_SYNCED -> s.getNotifyAttendanceSynced();
            case ATTENDANCE_APPROVED -> s.getNotifyAttendanceApproved();
            case PAYSLIP_GENERATED -> s.getNotifyPayslipGenerated();
            case SYNC_FAILURE -> s.getNotifySyncFailure();
            case PAYROLL_PROCESSED -> s.getNotifyPayrollProcessed();
            case DAILY_REMINDERS -> s.getDailyReminders();
            case GENERAL -> Boolean.TRUE; // no company-wide switch for the catch-all category
        };
        return v == null || v; // null (unset) treated as enabled
    }
}
