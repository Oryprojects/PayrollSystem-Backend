package com.ofps.service;

import com.ofps.common.PaidLeaveRule;
import com.ofps.repository.EmployeeRepository;
import com.ofps.dto.payroll.AttendanceReviewSummaryDTO;
import com.ofps.dto.payroll.AttendanceUpdateDTO;
import com.ofps.model.AttendanceAuditLog;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.AttendanceAuditLogRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.ofps.model.CompanySettings;
import com.ofps.model.NotificationPreference;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.UserRepository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

@Service
public class AttendanceReviewService {

    @Autowired private PayrollRunService payrollRunService;
    @Autowired private PayrollAttendanceRecordRepository attendanceRepo;
    @Autowired private AttendanceAuditLogRepository auditLogRepo;
    @Autowired private AuditLogService auditLogService;
    @Autowired private ApprovalHistoryService approvalHistoryService;
    @Autowired private com.ofps.repository.PayrollAuditLogRepository payrollAuditLogRepository;
    @Autowired private com.ofps.repository.PayrollRunRepository payrollRunRepository;
    @Autowired private NotificationService notificationService;
    @Autowired private UserRepository userRepository;
    @Autowired private CompanySettingsRepository companySettingsRepository;
    @Autowired private EmailService emailService;
    @Autowired(required = false) private AttendanceEmploymentFit employmentFit;
    @Autowired(required = false) private EmployeeRepository employeeRepository;
    @Autowired(required = false) private PayPeriodCalculator payPeriodCalculator;

    /** Label a run for the decision trail, tolerating a since-deleted run. */
    private String runLabel(UUID runId) {
        return payrollRunRepository.findById(runId)
                .map(r -> r.getPeriodLabel() != null ? r.getPeriodLabel()
                        : (r.getMonth() + " " + r.getYear()))
                .orElse("deleted run");
    }

    /**
     * HR's own attendance-review decisions, newest first.
     *
     * <p>Read from {@code approval_history}. This used to reconstruct the trail by
     * scanning FSM transitions out of ATTENDANCE_REVIEW in {@code payroll_audit_log},
     * where {@code performed_by} holds the actor's ROLE rather than their name (the
     * transition is written with a null actorId) and the person plus any rejection reason
     * were only recoverable by reading the free-text note. The ledger records the named
     * approver and the reason as first-class fields.
     *
     * @param actor when non-null, only this person's decisions
     */
    public List<java.util.Map<String, Object>> getReviewDecisionHistory(String actor, int limit) {
        return approvalHistoryService.feed(
                        List.of(com.ofps.model.ApprovalHistory.Domain.ATTENDANCE_REVIEW), actor, limit)
                .stream().map(r -> {
                    java.util.Map<String, Object> m = new java.util.LinkedHashMap<>(r);
                    // Wire shape the HR panel already renders.
                    m.put("runId", r.get("entityId"));
                    m.put("period", r.get("entityLabel"));
                    m.put("notes", r.get("detail"));
                    return m;
                }).toList();
    }


    // ── Update a single attendance record ─────────────────────────────────────
    @Transactional
    public PayrollAttendanceRecord updateAttendanceRecord(
            UUID runId, Long recordId, AttendanceUpdateDTO dto, String actorName) {

        PayrollRun run = payrollRunService.getActiveRun(runId);
        if (run.getStatus() != PayrollRunStatus.DRAFT
                && run.getStatus() != PayrollRunStatus.ATTENDANCE_REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Cannot edit records for run in status: " + run.getStatus()
                + ". Attendance can only be edited while the run is in DRAFT.");
        }

        PayrollAttendanceRecord rec = attendanceRepo.findById(recordId)
            .filter(r -> r.getRunId().equals(runId))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                "Attendance record not found: " + recordId));

        if (rec.isDeleted()) {
            throw new ResponseStatusException(HttpStatus.GONE,
                "Cannot edit a deleted record. Restore it first.");
        }

        // Day counts can never be negative (CALC-UI-001) — reject before touching the
        // record so nothing is persisted and no audit rows are written.
        if (dto.getLopDays() != null && dto.getLopDays() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "LOP days cannot be negative.");
        }
        if (dto.getPresentDays() != null && dto.getPresentDays() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Present days cannot be negative.");
        }
        if (dto.getAbsentDays() != null && dto.getAbsentDays() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Paid leave days cannot be negative.");
        }
        if (dto.getWeekOffDays() != null && dto.getWeekOffDays() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Week off days cannot be negative.");
        }
        if (dto.getPublicHolidayDays() != null && dto.getPublicHolidayDays() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Public holiday days cannot be negative.");
        }

        // Interns and people in probation have no paid leave, so it cannot be typed in by hand either.
        if (dto.getAbsentDays() != null && dto.getAbsentDays() > 0 && employeeRepository != null) {
            employeeRepository.findByEmployeeId(rec.getEmployeeId()).ifPresent(emp -> {
                double allowed = PaidLeaveRule.paidLeaveAllowed(emp, run.getCycleStart(), run.getCycleEnd(),
                        day -> payPeriodCalculator != null ? payPeriodCalculator.isWorkingDay(day)
                                : day.getDayOfWeek().getValue() < 6);
                if (dto.getAbsentDays() > allowed) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        emp.getName() + " is " + PaidLeaveRule.reason(emp, run.getCycleStart())
                        + ", so paid leave is not allowed" + (allowed > 0 ? " beyond " + (int) allowed + " day(s)" : "")
                        + ". Enter the leave as LOP.");
                }
            });
        }

        Double origPresent = rec.getPresentDays();
        Double  origAbsent  = rec.getAbsentDays();
        Double origLop     = rec.getLopDays();
        Integer origWeekOff = rec.getWeekOffDays();
        Integer origHoliday = rec.getPublicHolidayDays();

        if (dto.getPresentDays() != null) rec.setPresentDays(dto.getPresentDays());
        if (dto.getAbsentDays()  != null) rec.setAbsentDays(dto.getAbsentDays());
        if (dto.getLopDays()     != null) rec.setLopDays(dto.getLopDays());
        if (dto.getWeekOffDays() != null) rec.setWeekOffDays(dto.getWeekOffDays());
        if (dto.getPublicHolidayDays() != null) rec.setPublicHolidayDays(dto.getPublicHolidayDays());

        double present = rec.getPresentDays() != null ? rec.getPresentDays() : 0;
        double lop     = rec.getLopDays()     != null ? rec.getLopDays()     : 0;
        int working = rec.getTotalWorkingDays() != null ? rec.getTotalWorkingDays() : 26;

        if ((present + lop) > working) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "presentDays(" + present + ") + lopDays(" + lop + ") = " + (present + lop)
                + " exceeds workingDaysInCycle(" + working + ")");
        }

        // Re-evaluate anomaly
        rec.setAnomaly(false);
        rec.setAnomalyReason(null);

        rec.setEdited(true);
        rec.setEditedBy(actorName);
        rec.setEditedAt(LocalDateTime.now());

        PayrollAttendanceRecord saved = attendanceRepo.save(rec);

        // Write audit log per changed field
        if (!Objects.equals(origPresent, dto.getPresentDays()) && dto.getPresentDays() != null) {
            writeAudit(runId, recordId, "presentDays",
                str(origPresent), str(dto.getPresentDays()), actorName, "UPDATE");
        }
        if (!Objects.equals(origAbsent, dto.getAbsentDays()) && dto.getAbsentDays() != null) {
            writeAudit(runId, recordId, "absentDays",
                str(origAbsent), str(dto.getAbsentDays()), actorName, "UPDATE");
        }
        if (!Objects.equals(origLop, dto.getLopDays()) && dto.getLopDays() != null) {
            writeAudit(runId, recordId, "lopDays",
                str(origLop), str(dto.getLopDays()), actorName, "UPDATE");
        }
        if (!Objects.equals(origWeekOff, dto.getWeekOffDays()) && dto.getWeekOffDays() != null) {
            writeAudit(runId, recordId, "weekOffDays",
                str(origWeekOff), str(dto.getWeekOffDays()), actorName, "UPDATE");
        }
        if (!Objects.equals(origHoliday, dto.getPublicHolidayDays()) && dto.getPublicHolidayDays() != null) {
            writeAudit(runId, recordId, "publicHolidayDays",
                str(origHoliday), str(dto.getPublicHolidayDays()), actorName, "UPDATE");
        }

        // General audit trail (history requirement: attendance edits) → live audit_log,
        // in addition to the per-field attendance_audit_log rows above.
        auditLogService.log(actorName, "ATTENDANCE_EDIT", "ATTENDANCE",
                "Edited attendance for " + saved.getEmployeeId() + " (record " + recordId
                        + "): present " + str(origPresent) + "→" + str(saved.getPresentDays())
                        + ", lop " + str(origLop) + "→" + str(saved.getLopDays()));

        return saved;
    }

    // ── Soft-delete a record ──────────────────────────────────────────────────
    @Transactional
    public void deleteAttendanceRecord(UUID runId, Long recordId, String actorName) {
        PayrollRun run = payrollRunService.getActiveRun(runId);
        if (run.getStatus() != PayrollRunStatus.DRAFT
                && run.getStatus() != PayrollRunStatus.ATTENDANCE_REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Cannot delete records for run in status: " + run.getStatus());
        }

        PayrollAttendanceRecord rec = attendanceRepo.findById(recordId)
            .filter(r -> r.getRunId().equals(runId))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                "Attendance record not found: " + recordId));

        rec.setDeleted(true);
        rec.setDeletedBy(actorName);
        rec.setDeletedAt(LocalDateTime.now());
        attendanceRepo.save(rec);

        writeAudit(runId, recordId, null, null, null, actorName, "SOFT_DELETE");
    }

    // ── Bulk-set LOP days across multiple records ─────────────────────────────
    @Transactional
    public int bulkUpdateLopDays(UUID runId, List<Long> recordIds, double lopDays, String actorName) {
        PayrollRun run = payrollRunService.getActiveRun(runId);
        if (run.getStatus() != PayrollRunStatus.DRAFT
                && run.getStatus() != PayrollRunStatus.ATTENDANCE_REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Cannot bulk-edit records for run in status: " + run.getStatus());
        }

        // Fail the whole request up front — per-record errors below are swallowed,
        // so without this a negative value would silently update nothing (CALC-UI-001).
        if (lopDays < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "LOP days cannot be negative.");
        }

        int updatedCount = 0;
        for (Long rid : recordIds) {
            try {
                AttendanceUpdateDTO dto = new AttendanceUpdateDTO();
                dto.setLopDays(lopDays);
                updateAttendanceRecord(runId, rid, dto, actorName);
                updatedCount++;
            } catch (ResponseStatusException e) {
                // Skip individual errors — report the count of successes
            }
        }
        return updatedCount;
    }

    // ── Submit synced attendance for review: DRAFT → ATTENDANCE_REVIEW ────────
    @Transactional
    public PayrollRun submitForReview(UUID runId, String actorName, String actorRole) {
        PayrollRun run = payrollRunService.getActiveRunForUpdate(runId);
        if (run.getStatus() != PayrollRunStatus.DRAFT) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Cannot submit for review from status: " + run.getStatus()
                + ". Only DRAFT runs can be submitted for review.");
        }
        boolean hasRecords = attendanceRepo.findByRunId(runId).stream()
                .anyMatch(r -> !r.isDeleted());
        if (!hasRecords) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Cannot submit for review — no attendance records exist for this run. Sync attendance first.");
        }
        PayrollRun updated = payrollRunService.transitionStatus(runId, PayrollRunStatus.ATTENDANCE_REVIEW,
                null, actorRole, "Attendance submitted for review by " + actorName);
        notifyHrForAttendanceReview(updated);
        return updated;
    }

    // ── Approve the review + lock: ATTENDANCE_REVIEW → ATTENDANCE_LOCKED ───────
    // Final validation sweep: present + lop must not exceed working days.
    @Transactional
    public PayrollRun approveAndLock(UUID runId, String actorName, String actorRole) {
        return approveAndLock(runId, actorName, actorRole, null);
    }

    /** @param remarks optional note from HR on the sign-off; recorded permanently. */
    @Transactional
    public PayrollRun approveAndLock(UUID runId, String actorName, String actorRole, String remarks) {
        // Row-locked: two decisions arriving together are taken one after the other, so the second finds the run already
        // decided and is refused, instead of both passing the status check and both being recorded.
        PayrollRun run = payrollRunService.getActiveRunForUpdate(runId);
        if (run.getStatus() != PayrollRunStatus.ATTENDANCE_REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, noLongerInReview(run, "approved and locked"));
        }

        // This is the actual gateway into Calculate → Verify → Approve → Pay, so it's
        // the right chokepoint to stop a period from being finalized before its own
        // cycle is even over — found 2026-09-04: SEP 2026 (cycle Aug 21 - Sep 20) had
        // been locked and carried all the way to PAID on Sep 4, 16 days before its
        // cycle ended, which is what let the wizard's suggestion logic advance into
        // OCT 2026 before OCT's cycle had even started. Attendance may still be synced
        // incrementally while a cycle is in progress (that's the whole point of early
        // sync); it just can't be LOCKED — and therefore can't reach PAID — until the
        // cycle genuinely finishes. Product decision 2026-09-04: explicit, not implied
        // by the pay-date check elsewhere, and enforced here regardless of caller.
        LocalDate today = LocalDate.now();
        if (run.getCycleEnd() != null && today.isBefore(run.getCycleEnd())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Cannot lock " + run.getPeriodLabel() + " yet — its attendance cycle doesn't end until "
                + run.getCycleEnd() + ". Future/in-progress-cycle payroll can't be locked or processed "
                + "until the cycle it covers has actually finished.");
        }

        // nothing is locked with week offs from before someone joined or after they left
        if (employmentFit != null) employmentFit.fit(runId);

        List<String> violatingEmpIds = attendanceRepo.findByRunId(runId).stream()
            .filter(r -> !r.isDeleted())
            .filter(r -> {
                double p = r.getPresentDays() != null ? r.getPresentDays() : 0;
                double l = r.getLopDays()     != null ? r.getLopDays()     : 0;
                int w = r.getTotalWorkingDays() != null ? r.getTotalWorkingDays() : 26;
                return (p + l) > w;
            })
            .map(PayrollAttendanceRecord::getEmployeeId)
            .toList();

        if (!violatingEmpIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Cannot lock review — attendance violations for: " + violatingEmpIds);
        }

        // Record the decision against the person, not just the FSM edge. The transition in
        // payroll_audit_log stores the actor's ROLE in performed_by (actorId is null), so
        // on its own it cannot say WHO approved — only that "an HR" did.
        approvalHistoryService.record(
                com.ofps.model.ApprovalHistory.Domain.ATTENDANCE_REVIEW,
                runId.toString(), runLabel(runId),
                com.ofps.model.ApprovalHistory.Decision.APPROVED,
                remarks, "Attendance reviewed and locked",
                actorName, actorRole);

        return payrollRunService.transitionStatus(runId, PayrollRunStatus.ATTENDANCE_LOCKED,
                null, actorRole, "Attendance reviewed and locked by " + actorName
                        + (remarks == null || remarks.isBlank() ? "" : ": " + remarks));
    }

    // ── Reject the review: ATTENDANCE_REVIEW → DRAFT (reason required) ─────────
    @Transactional
    public PayrollRun rejectReview(UUID runId, String reason, String actorName, String actorRole) {
        // Row-locked, as in approveAndLock: a double submit (or two tabs) cannot reject the same review twice.
        PayrollRun run = payrollRunService.getActiveRunForUpdate(runId);
        if (run.getStatus() != PayrollRunStatus.ATTENDANCE_REVIEW) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, noLongerInReview(run, "sent back"));
        }
        if (reason == null || reason.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "A non-blank reason is required to reject an attendance review.");
        }

        approvalHistoryService.record(
                com.ofps.model.ApprovalHistory.Domain.ATTENDANCE_REVIEW,
                runId.toString(), runLabel(runId),
                com.ofps.model.ApprovalHistory.Decision.REJECTED,
                reason, "Attendance review sent back to DRAFT",
                actorName, actorRole);

        PayrollRun updated = payrollRunService.transitionStatus(runId, PayrollRunStatus.DRAFT,
                null, actorRole, "Attendance review rejected by " + actorName + ": " + reason);
        notifyAdminReviewRejected(updated, actorName, reason);
        return updated;
    }

    /**
     * The 409 text for a decision on a run that is no longer waiting for HR's review. It says which period and what it is
     * now, and why that usually is: the page HR is looking at was loaded before someone (the same person in another tab or
     * after a lost reply, another HR user, an Admin's revert) had already decided it. Found 2026-12-07: a reject whose
     * reason "iehsub" was already on record came back as "Cannot reject review from status: DRAFT" and left the page
     * showing ATTENDANCE_REVIEW with the dialog still open. Package-private so the test can pin it.
     */
    static String noLongerInReview(PayrollRun run, String what) {
        String period = run.getPeriodLabel() != null && !run.getPeriodLabel().isBlank() ? run.getPeriodLabel() : "This payroll run";
        return period + " is no longer waiting for attendance review (status now " + run.getStatus() + "), so it cannot be "
                + what + ". It was most likely already decided - sent back or locked by someone else, or reverted by an Admin."
                + " Refresh the page to see where it stands.";
    }

    // ── Runs currently awaiting HR review (status == ATTENDANCE_REVIEW) ────────
    public List<PayrollRun> findRunsAwaitingReview() {
        return payrollRunService.findAllRuns().stream()
                .filter(r -> r.getStatus() == PayrollRunStatus.ATTENDANCE_REVIEW)
                .toList();
    }

    // ── Summary for the review page header ───────────────────────────────────
    public AttendanceReviewSummaryDTO getReviewSummary(UUID runId) {
        List<PayrollAttendanceRecord> all = attendanceRepo.findByRunId(runId);

        int total   = all.size();
        int deleted = (int) all.stream().filter(PayrollAttendanceRecord::isDeleted).count();
        int edited  = (int) all.stream().filter(r -> !r.isDeleted() && r.isEdited()).count();
        int flagged = (int) all.stream().filter(r -> !r.isDeleted() && r.isAnomaly()).count();
        int clean   = (int) all.stream().filter(r -> !r.isDeleted() && !r.isEdited() && !r.isAnomaly()).count();

        boolean readyToLock = all.stream()
            .filter(r -> !r.isDeleted())
            .noneMatch(r -> {
                double p = r.getPresentDays() != null ? r.getPresentDays() : 0;
                double l = r.getLopDays()     != null ? r.getLopDays()     : 0;
                int w = r.getTotalWorkingDays() != null ? r.getTotalWorkingDays() : 26;
                return (p + l) > w;
            });

        AttendanceReviewSummaryDTO dto = new AttendanceReviewSummaryDTO();
        dto.setTotalRecords(total);
        dto.setCleanCount(clean);
        dto.setEditedCount(edited);
        dto.setFlaggedCount(flagged);
        dto.setDeletedCount(deleted);
        dto.setReadyToLock(readyToLock);
        return dto;
    }

    // ── Internal helpers ──────────────────────────────────────────────────────
    private void writeAudit(UUID runId, Long recordId, String field,
                            String origVal, String newVal, String actor, String action) {
        AttendanceAuditLog log = new AttendanceAuditLog();
        log.setRunId(runId);
        log.setRecordId(recordId);
        log.setFieldChanged(field);
        log.setOriginalValue(origVal);
        log.setNewValue(newVal);
        log.setActorName(actor);
        log.setAction(action);
        auditLogRepo.save(log);
    }

    private String str(Object o) {
        return o == null ? "null" : o.toString();
    }

    private void notifyHrForAttendanceReview(PayrollRun run) {
        if (notificationService == null) return;
        String periodLabel = run.getPeriodLabel() != null ? run.getPeriodLabel()
                : (run.getMonth() + " " + run.getYear());
        String cycleStart = run.getCycleStart() != null ? run.getCycleStart().toString() : "—";
        String cycleEnd   = run.getCycleEnd() != null ? run.getCycleEnd().toString() : "—";
        String hrAlertEmail = "hr@oryfolks.com";
        if (companySettingsRepository != null) {
            hrAlertEmail = companySettingsRepository.findFirstByOrderByIdDesc()
                    .map(CompanySettings::getHrAlertEmail)
                    .filter(e -> !e.isBlank())
                    .orElse("hr@oryfolks.com");
        }

        Set<String> hrEmails = new LinkedHashSet<>();
        hrEmails.add(hrAlertEmail.trim().toLowerCase());
        if (userRepository != null) {
            for (User u : userRepository.findByRole(Role.HR)) {
                if (u.getEmail() != null && !u.getEmail().isBlank()) {
                    hrEmails.add(u.getEmail().trim().toLowerCase());
                }
            }
        }

        for (String email : hrEmails) {
            notificationService.notifyByEmail(email,
                    NotificationPreference.Category.APPROVAL_REQUESTS,
                    "Attendance Review Required",
                    "Attendance for " + periodLabel + " (cycle " + cycleStart + " to " + cycleEnd
                            + ") has been submitted and is awaiting your review and approval.",
                    "warning", run.getId().toString());

            if (emailService != null) {
                try {
                    emailService.sendAttendanceReviewRequest(email, "HR Team", periodLabel,
                            cycleStart, cycleEnd, emailService.getFrontendUrl() + "/hr/approvals");
                } catch (Exception ex) {
                    // best-effort email, do not block the transition
                }
            }
        }
    }

    private void notifyAdminReviewRejected(PayrollRun run, String actorName, String reason) {
        if (notificationService == null) return;
        String periodLabel = run.getPeriodLabel() != null ? run.getPeriodLabel()
                : (run.getMonth() + " " + run.getYear());
        String adminAlertEmail = "admin@oryfolks.com";
        if (companySettingsRepository != null) {
            adminAlertEmail = companySettingsRepository.findFirstByOrderByIdDesc()
                    .map(CompanySettings::getAdminAlertEmail)
                    .filter(e -> !e.isBlank())
                    .orElse("admin@oryfolks.com");
        }

        Set<String> adminEmails = new LinkedHashSet<>();
        adminEmails.add(adminAlertEmail.trim().toLowerCase());
        if (userRepository != null) {
            for (User u : userRepository.findByRole(Role.ADMIN)) {
                if (u.getEmail() != null && !u.getEmail().isBlank()) {
                    adminEmails.add(u.getEmail().trim().toLowerCase());
                }
            }
        }

        for (String email : adminEmails) {
            notificationService.notifyByEmail(email,
                    NotificationPreference.Category.APPROVAL_REQUESTS,
                    "Attendance Review Rejected — " + periodLabel,
                    "Attendance review for " + periodLabel + " was rejected by " + actorName + ": " + reason,
                    "error", run.getId().toString());
        }
    }
}
