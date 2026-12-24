package com.ofps.controller;

import com.ofps.model.*;
import com.ofps.repository.*;
import com.ofps.service.BankDetailsNotice;
import com.ofps.service.EmailService;
import com.ofps.service.ProfileChangeRequests;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/admin/approvals")
@CrossOrigin(origins = "*", maxAge = 3600)
@PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
public class ApprovalsController {

    @Autowired private ProfileUpdateRequestRepository profileRepo;
    @Autowired private PayslipRepository payslipRepo;
    @Autowired private EmployeeRepository employeeRepo;
    @Autowired private EmailService emailService;
    @Autowired private com.ofps.service.AuditLogService auditLogService;
    @Autowired private com.ofps.service.ApprovalHistoryService approvalHistoryService;
    @Autowired private com.ofps.service.NotificationService notificationService;
    @Autowired private com.ofps.service.EmployeeService employeeService;
    @Autowired private ProfileChangeRequests changeRequests;

    /** Every endpoint on this controller is ADMIN-gated at the class level, so the
     *  capacity a decision is made in is always ADMIN. */
    private static final String DECIDER_ROLE = "ADMIN";

    /** Read the approver's note off a request body, accepting either key. The panels
     *  send "reason"; older callers sent "remarks". */
    private static String noteFrom(Map<String, String> body) {
        if (body == null) return null;
        String note = body.get("reason");
        if (note == null || note.isBlank()) note = body.get("remarks");
        return com.ofps.common.NoteText.limit(note, "The note");
    }

    // ══════════════════════════════════════════════════════════════════════════
    // BADGE COUNT
    // GET /api/admin/approvals/count
    // ══════════════════════════════════════════════════════════════════════════

    @GetMapping("/count")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<Map<String, Long>> getPendingCount() {
        // Admin's own queue only: profile updates. Payroll runs awaiting
        // MANAGER_REVIEW used to be counted here and folded into the total, which made
        // "Total Pending" show work admin has no tab for — and admin signing off its own
        // payroll run was self-approval anyway. Attendance sign-off belongs to HR and the
        // salary-calculation sign-off to the manager, each on their own panel.
        // A bank change is one decision however many fields it has.
        long profileCount = ProfileChangeRequests.countWaiting(profileRepo);

        Map<String, Long> result = new LinkedHashMap<>();
        result.put("profileUpdates", profileCount);
        result.put("total", profileCount);
        return ResponseEntity.ok(result);
    }

    // ══════════════════════════════════════════════════════════════════════════
    // PROFILE UPDATE REQUESTS
    // ══════════════════════════════════════════════════════════════════════════

    /** GET /api/admin/approvals/profile-updates?status=Pending */
    @GetMapping("/profile-updates")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<List<Map<String, Object>>> getProfileUpdates(
            @RequestParam(defaultValue = "Pending") String status) {

        // Plain findAll() has no defined order, so the "all" view (behind the "Show
        // reviewed" checkbox) came back in whatever order the DB felt like — pending and
        // reviewed requests scattered together with no discernible pattern, which read as
        // "pending items showing up where they shouldn't". Explicit ordering fixes that.
        List<ProfileUpdateRequest> requests = "all".equalsIgnoreCase(status)
                ? profileRepo.findAllByOrderByRequestedAtDesc()
                : profileRepo.findByStatusOrderByRequestedAtDesc(status);

        // Batch-resolve the employees in one query (names for rows with no stored snapshot, and the value on record now for
        // waiting rows), instead of one findByEmployeeId round-trip per row — that N+1 pattern was
        // measured taking ~9s on this page's "Refresh" button (34 of 41 rows had no
        // employeeName, each paying a full network round-trip to the DB).
        Set<String> idsNeeded = requests.stream()
                .filter(r -> r.getEmployeeName() == null || "Pending".equalsIgnoreCase(r.getStatus()))
                .map(ProfileUpdateRequest::getEmployeeId)
                .collect(Collectors.toSet());
        Map<String, Employee> byId = idsNeeded.isEmpty() ? Map.of()
                : employeeRepo.findByEmployeeIdIn(idsNeeded).stream()
                    .collect(Collectors.toMap(Employee::getEmployeeId, e -> e));

        // Another person with the same account number is something Admin must see before approving.
        Set<String> accounts = requests.stream()
                .filter(r -> "Pending".equalsIgnoreCase(r.getStatus()) && "bankAccountNumber".equalsIgnoreCase(r.getFieldName()))
                .map(r -> r.getRequestedValue().trim())
                .collect(Collectors.toSet());
        List<Employee> holders = accounts.isEmpty() ? List.of() : employeeRepo.findByBankAccountNumberIn(accounts);

        List<Map<String, Object>> enriched = requests.stream().map(r -> {
            boolean pending = "Pending".equalsIgnoreCase(r.getStatus());
            Employee employee = byId.get(r.getEmployeeId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("employeeId", r.getEmployeeId());
            m.put("employeeName", r.getEmployeeName() != null ? r.getEmployeeName()
                    : employee != null ? employee.getName() : r.getEmployeeId());
            m.put("fieldName", r.getFieldName());
            m.put("fieldDisplayName", r.getFieldDisplayName() != null
                    ? r.getFieldDisplayName() : toDisplayName(r.getFieldName()));
            // Waiting: what the record holds now. Decided: what it held when it was decided.
            m.put("currentValue", pending && employee != null
                    ? ProfileChangeRequests.onRecord(employee, r.getFieldName()) : r.getCurrentValue());
            m.put("requestedValue", r.getRequestedValue());
            if (pending && "bankAccountNumber".equalsIgnoreCase(r.getFieldName())) {
                List<Map<String, String>> others = holders.stream()
                        .filter(e -> e.getDeletedAt() == null && !Objects.equals(e.getEmployeeId(), r.getEmployeeId())
                                && r.getRequestedValue().trim().equals(e.getBankAccountNumber()))
                        .map(e -> Map.of("employeeId", nzs(e.getEmployeeId()), "name", nzs(e.getName())))
                        .toList();
                if (!others.isEmpty()) m.put("sharedWith", others);
            }
            m.put("reason", r.getReason());
            m.put("status", r.getStatus());
            m.put("requestedAt", r.getRequestedAt());
            m.put("reviewedBy", r.getReviewedBy());
            m.put("reviewedAt", r.getReviewedAt());
            m.put("remarks", r.getRemarks());
            return m;
        }).collect(Collectors.toList());

        return ResponseEntity.ok(enriched);
    }

    /** PUT /api/admin/approvals/profile-updates/{id}/approve — for a bank change, the whole waiting change. */
    @PutMapping("/profile-updates/{id}/approve")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    @Transactional
    public ResponseEntity<?> approveProfileUpdate(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, String> body,
            Principal principal) {

        takeTurn(id);
        Optional<ProfileUpdateRequest> opt = profileRepo.findById(id);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();

        ProfileUpdateRequest req = opt.get();
        if (!"Pending".equalsIgnoreCase(req.getStatus())) {
            return alreadyDecided(req);
        }

        boolean bank = ProfileChangeRequests.isBankField(req.getFieldName());
        List<ProfileUpdateRequest> waiting = waitingWith(req);
        List<ProfileUpdateRequest> change;
        if (bank) {
            // Bank name, account number and IFSC are decided together: an IFSC applied beside the old account bounces.
            change = new ArrayList<>(ProfileChangeRequests.newestPerField(waiting));
            change.sort(Comparator.comparingInt(r -> bankOrder(r.getFieldName())));
        } else {
            if (!Objects.equals(waiting.get(0).getId(), req.getId())) {
                return ResponseEntity.status(409).body(Map.of("error",
                        "A newer request for this field is waiting. Decide that one."));
            }
            change = List.of(req);
        }
        String sharedWith = bank ? sharedAccountNote(req.getEmployeeId(), change) : "";

        // Apply the change to the employee record FIRST — QA bug found 2026-08-21: this
        // used to run AFTER the request was already marked "Approved" (and the employee
        // already told "approved and applied"), so a field that couldn't be applied
        // (unknown field, invalid format, duplicate PAN/UAN) left the request permanently
        // stuck in a lying "Approved" state that nobody — not the admin, not the employee —
        // could see was actually wrong (Approvals.jsx never read the response's `warning`
        // field). Now: if it can't be applied, the approve action itself fails with a real
        // error, before anything is written, so the admin can retry or reject instead.
        String applyError = applyFieldChanges(req.getEmployeeId(), change);
        if (applyError != null) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "Could not apply this change: " + applyError));
        }

        String actor  = (principal != null) ? principal.getName() : "admin";
        String note   = noteFrom(body);        // optional on an approval, but recorded
        LocalDateTime now = LocalDateTime.now();
        for (ProfileUpdateRequest r : change) {
            r.setStatus("Approved");
            r.setReviewedBy(actor);
            r.setReviewedAt(now);
            if (note != null && !note.isBlank()) r.setRemarks(note);
            profileRepo.save(r);
        }
        // Anything older still waiting for the same thing is overtaken, so it can never be approved over this one.
        List<ProfileUpdateRequest> overtaken = waiting.stream().filter(r -> !change.contains(r)).toList();
        if (!overtaken.isEmpty()) changeRequests.replace(overtaken);

        String title  = bank ? "Bank details" : toDisplayName(req.getFieldName());
        String detail = change.stream().map(this::fromTo).collect(Collectors.joining("; "));

        // Permanent decision row. `remarks` above is the live snapshot and gets overwritten
        // by whatever happens to this request next; this one never changes.
        approvalHistoryService.record(
                com.ofps.model.ApprovalHistory.Domain.PROFILE_UPDATE,
                String.valueOf(req.getId()), title,
                req.getEmployeeId(), req.getEmployeeName(),
                com.ofps.model.ApprovalHistory.Decision.APPROVED,
                note, detail, actor, DECIDER_ROLE);

        // General audit trail (history requirement: self-update approvals) → live audit_log.
        // Captures salary changes too — salary edits flow through this approval path.
        auditLogService.log(actor, "PROFILE_UPDATE_APPROVED", "EMPLOYEE", bank
                ? "Approved bank details change for " + req.getEmployeeId() + ": "
                        + change.stream().map(this::fromToForAudit).collect(Collectors.joining("; ")) + sharedWith
                : "Approved " + req.getFieldName() + " change for " + req.getEmployeeId()
                        + ": '" + req.getCurrentValue() + "' → '" + req.getRequestedValue() + "'");

        notificationService.notify(req.getEmployeeId(),
                com.ofps.model.NotificationPreference.Category.APPROVAL_REQUESTS,
                "Profile Update Approved",
                "Your request to update " + (bank ? "your bank details" : toDisplayName(req.getFieldName()))
                        + " has been approved and applied.",
                // "PROFILE" (here and at the sibling call site below) doesn't match
                // any key in the frontend's type→icon/color style maps (Header.jsx,
                // UserNotifications.jsx — both only recognize success/info/warning/error,
                // plus payroll/sync on the full page), so these silently degraded to the
                // generic info icon regardless of approve/reject. Found 2026-08-21; fixed to
                // the same success/warning convention HrRegimeChangeRequestController uses.
                "success", String.valueOf(req.getId()));

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("success", true);
        resp.put("message", "Profile update approved and applied.");
        resp.put("id", id);
        return ResponseEntity.ok(resp);
    }

    /** PUT /api/admin/approvals/profile-updates/{id}/reject */
    @PutMapping("/profile-updates/{id}/reject")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    @Transactional
    public ResponseEntity<?> rejectProfileUpdate(
            @PathVariable Long id,
            @RequestBody(required = false) Map<String, String> body,
            Principal principal) {

        takeTurn(id);
        Optional<ProfileUpdateRequest> opt = profileRepo.findById(id);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();

        ProfileUpdateRequest req = opt.get();
        if (!"Pending".equalsIgnoreCase(req.getStatus())) {
            return alreadyDecided(req);
        }

        // A rejection must say why — the employee is being told no, and "no" without a
        // reason is what sends them back to HR to ask. Previously accepted blank.
        String reason = noteFrom(body);
        if (reason == null || reason.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "A rejection reason is required — say why this was rejected."));
        }

        String actor = principal != null ? principal.getName() : "admin";
        boolean bank = ProfileChangeRequests.isBankField(req.getFieldName());
        List<ProfileUpdateRequest> change = new ArrayList<>(bank ? waitingWith(req) : List.of(req));
        if (bank) change.sort(Comparator.comparingInt(r -> bankOrder(r.getFieldName())));
        LocalDateTime now = LocalDateTime.now();
        for (ProfileUpdateRequest r : change) {
            r.setStatus("Rejected");
            r.setReviewedBy(actor);
            r.setReviewedAt(now);
            r.setRemarks(reason);
            profileRepo.save(r);
        }

        String title = bank ? "Bank details" : toDisplayName(req.getFieldName());
        approvalHistoryService.record(
                com.ofps.model.ApprovalHistory.Domain.PROFILE_UPDATE,
                String.valueOf(req.getId()), title,
                req.getEmployeeId(), req.getEmployeeName(),
                com.ofps.model.ApprovalHistory.Decision.REJECTED,
                reason,
                change.stream().map(this::fromTo).collect(Collectors.joining("; ")),
                actor, DECIDER_ROLE);

        auditLogService.log(actor,
                "PROFILE_UPDATE_REJECTED", "EMPLOYEE",
                "Rejected " + (bank ? "bank details" : req.getFieldName()) + " change for " + req.getEmployeeId()
                        + " — reason: " + reason);

        notificationService.notify(req.getEmployeeId(),
                com.ofps.model.NotificationPreference.Category.APPROVAL_REQUESTS,
                "Profile Update Rejected",
                "Your request to update " + (bank ? "your bank details" : toDisplayName(req.getFieldName()))
                        + " was not approved. Reason: " + reason,
                "warning", String.valueOf(req.getId()));

        return ResponseEntity.ok(Map.of("success", true, "message", "Request rejected.", "id", id));
    }

    // ══════════════════════════════════════════════════════════════════════════
    // APPROVAL HISTORY
    // GET /api/admin/approvals/history — the decisions ADMIN makes, in one
    // reverse-chronological feed, so they stay reviewable after leaving the pending
    // queue. Scoped to admin's own remit: profile updates.
    //
    // Department-level payroll sign-offs are deliberately NOT here. Those are the
    // MANAGER's decision (REDESIGN.md §2 gates MANAGER_REVIEW → APPROVED on them) and
    // belong in the manager's own approval history — pooling all three types into this
    // one admin feed made every panel show everyone else's decisions. The payroll
    // approval audit is unchanged and still visible per department in the payroll
    // wizard's Manager Approval stage ("Approved by X on <date>") and via
    // GET /api/v1/payroll/approvals/history.
    // ══════════════════════════════════════════════════════════════════════════

    @GetMapping("/history")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<List<Map<String, Object>>> getApprovalHistory(
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "false") boolean mine,
            Principal principal) {

        // Read straight off the append-only ledger. This used to re-derive the past by
        // scanning live profile rows, which meant a decision was only visible while
        // the row still carried its trace of it — a re-decided request or an edited
        // remark quietly rewrote history. Ledger rows never change.
        String actor = (mine && principal != null) ? principal.getName() : null;

        // NOTE: payroll-run department sign-offs are intentionally excluded — see the
        // comment above this method. They are served by the manager-scoped
        // GET /api/v1/payroll/approvals/history instead.
        return ResponseEntity.ok(approvalHistoryService.feed(
                List.of(com.ofps.model.ApprovalHistory.Domain.PROFILE_UPDATE),
                actor, limit));
    }

    private static String nzs(Object s) { return s == null ? "" : s.toString(); }

    // ══════════════════════════════════════════════════════════════════════════
    // HELPERS
    // ══════════════════════════════════════════════════════════════════════════

    /** A decision and a new request from the employee take turns: both hold the employee's row while they work. */
    private void takeTurn(Long requestId) {
        profileRepo.findEmployeeIdById(requestId).ifPresent(employeeRepo::lockByEmployeeId);
    }

    /** A request a newer one took the place of is a 409: the page reloads and shows what is waiting now. */
    private static ResponseEntity<?> alreadyDecided(ProfileUpdateRequest req) {
        return ProfileChangeRequests.REPLACED.equals(req.getStatus())
                ? ResponseEntity.status(409).body(Map.of("error",
                        "The employee has sent a newer request. Check the details again before deciding."))
                : ResponseEntity.badRequest().body(Map.of("error", "Request is already " + req.getStatus()));
    }

    /** The waiting rows that `req` is decided with, or that would overtake it: newest first, `req` among them. */
    private List<ProfileUpdateRequest> waitingWith(ProfileUpdateRequest req) {
        java.util.function.Predicate<String> sameThing = ProfileChangeRequests.isBankField(req.getFieldName())
                ? ProfileChangeRequests::isBankField
                : f -> f.equalsIgnoreCase(req.getFieldName());
        List<ProfileUpdateRequest> rows = new ArrayList<>(changeRequests.waiting(req.getEmployeeId(), sameThing));
        if (rows.stream().noneMatch(r -> Objects.equals(r.getId(), req.getId()))) {
            rows.add(req);
            rows.sort(ProfileChangeRequests.newestFirst());
        }
        return rows;
    }

    private static int bankOrder(String field) {
        for (int i = 0; i < ProfileChangeRequests.BANK_FIELDS.size(); i++) {
            if (ProfileChangeRequests.BANK_FIELDS.get(i).equalsIgnoreCase(field)) return i;
        }
        return ProfileChangeRequests.BANK_FIELDS.size();
    }

    private String fromTo(ProfileUpdateRequest r) {
        return toDisplayName(r.getFieldName()) + ": '" + nzs(r.getCurrentValue()) + "' → '" + nzs(r.getRequestedValue()) + "'";
    }

    /** As {@link #fromTo}, but the audit log never holds a whole account number. */
    private String fromToForAudit(ProfileUpdateRequest r) {
        if (!"bankAccountNumber".equalsIgnoreCase(r.getFieldName())) return fromTo(r);
        return toDisplayName(r.getFieldName()) + ": " + BankDetailsNotice.masked(nzs(r.getCurrentValue()))
                + " → " + BankDetailsNotice.masked(nzs(r.getRequestedValue()));
    }

    private String sharedAccountNote(String employeeId, List<ProfileUpdateRequest> change) {
        return change.stream()
                .filter(r -> "bankAccountNumber".equalsIgnoreCase(r.getFieldName()))
                .flatMap(r -> ProfileChangeRequests.othersWithAccount(employeeRepo, r.getRequestedValue(), employeeId).stream())
                .map(Employee::getEmployeeId)
                .reduce((a, b) -> a + ", " + b)
                .map(ids -> ". The account number is also on the record of " + ids)
                .orElse("");
    }

    /**
     * Puts the requested values on the employee record, all or none: every value is checked before any is written. Each row
     * then holds what was really on the record before it.
     */
    private String applyFieldChanges(String employeeId, List<ProfileUpdateRequest> change) {
        try {
            Optional<Employee> opt = employeeRepo.findByEmployeeId(employeeId);
            if (opt.isEmpty()) return "Employee not found — change not applied.";
            Employee emp = opt.get();

            // QA bug found 2026-08-21: this switch wrote straight to the entity via
            // employeeRepo.save(emp) with NO validation at all — unlike every direct HR/Admin
            // edit, which goes through EmployeeService's format/duplicate checks. Reusing
            // that same validator here (single source of truth, not a second copy) so an
            // approved request can't write an invalid phone/PAN/IFSC/bank-account/UAN/DOB to
            // a payroll-critical record.
            for (ProfileUpdateRequest r : change) {
                try {
                    employeeService.validateSelfServiceFieldUpdate(
                            r.getFieldName().toLowerCase(), r.getRequestedValue(), emp.getId());
                } catch (org.springframework.web.server.ResponseStatusException e) {
                    return e.getReason() != null ? e.getReason() : "Invalid value — change not applied.";
                }
            }

            // the bank and the IFSC as they would be after this change must belong together
            String bankAfter = emp.getBankName();
            String ifscAfter = emp.getIfscCode();
            boolean touchesBank = false;
            for (ProfileUpdateRequest r : change) {
                if ("bankName".equalsIgnoreCase(r.getFieldName())) { bankAfter = r.getRequestedValue(); touchesBank = true; }
                if ("ifscCode".equalsIgnoreCase(r.getFieldName())) { ifscAfter = r.getRequestedValue(); touchesBank = true; }
            }
            String mismatch = touchesBank ? com.ofps.common.BankIfsc.problem(bankAfter, ifscAfter) : null;
            if (mismatch != null) return mismatch + ".";

            Map<ProfileUpdateRequest, String> before = new IdentityHashMap<>();
            for (ProfileUpdateRequest r : change) {
                before.put(r, ProfileChangeRequests.onRecord(emp, r.getFieldName()));
                String newValue = r.getRequestedValue();
                // QA bug found 2026-08-21 (Employee Profile sub-area): 6 of the 10 fields the
                // employee self-service form can actually submit (name, gender, dateOfBirth,
                // maritalStatus, relationship, emergencyContactPhone) fell through to the
                // `default` branch — the request was still marked "Approved", the employee was
                // still told "approved and applied", but the Employee row was never touched.
                switch (r.getFieldName().toLowerCase()) {
                    case "name"               -> emp.setName(newValue);
                    case "firstname", "lastname" -> {
                        boolean isFirst = "firstname".equalsIgnoreCase(r.getFieldName());
                        String first = isFirst ? newValue
                                : emp.getFirstName() != null ? emp.getFirstName() : emp.getName();
                        String last = isFirst ? emp.getLastName() : newValue;
                        emp.setFirstName(com.ofps.common.PersonName.clean(first));
                        emp.setLastName(com.ofps.common.PersonName.clean(last).isEmpty() ? null : com.ofps.common.PersonName.clean(last));
                        emp.setName(com.ofps.common.PersonName.full(first, last));
                    }
                    case "gender"             -> emp.setGender(newValue);
                    case "maritalstatus"      -> emp.setMaritalStatus(newValue);
                    case "relationship"       -> emp.setRelationship(newValue);
                    case "phone"              -> emp.setPhone(newValue);
                    case "address"            -> emp.setAddress(newValue);
                    case "bankname"           -> emp.setBankName(newValue);
                    case "bankaccountnumber"  -> emp.setBankAccountNumber(newValue);
                    case "ifsccode"           -> emp.setIfscCode(newValue);
                    case "bloodgroup"         -> emp.setBloodGroup(newValue);
                    case "emergencycontact"   -> emp.setEmergencyContact(newValue);
                    case "emergencycontactname" -> emp.setEmergencyContactName(newValue);
                    case "emergencycontactphone" -> emp.setEmergencyContactPhone(newValue);
                    case "pannumber", "pan"   -> emp.setPanNumber(newValue);
                    case "uan"                -> emp.setUan(newValue);
                    case "pfnumber"           -> emp.setPfNumber(newValue);
                    case "dateofbirth" -> {
                        if (newValue == null || newValue.isBlank()) {
                            emp.setDateOfBirth(null);
                        } else {
                            emp.setDateOfBirth(java.time.LocalDate.parse(newValue));
                        }
                    }
                    default -> { return "Unknown field '" + r.getFieldName() + "' — change not applied."; }
                }
            }
            employeeRepo.save(emp);
            before.forEach(ProfileUpdateRequest::setCurrentValue);
            return null; // success
        } catch (Exception e) {
            return "Failed to apply field change: " + e.getMessage();
        }
    }

    /** Convert camelCase field name to a readable label. */
    private String toDisplayName(String fieldName) {
        return ProfileChangeRequests.label(fieldName);
    }

}
