package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.AttendanceFlag;
import com.ofps.repository.AttendanceFlagRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HR's queue of attendance anomalies flagged by managers (MGR-ATT-003). Before this existed, a manager's flag was only a
 * notification: nothing was stored, so HR had nothing to open and the manager's confirmation was untrue.
 */
@RestController
@RequestMapping("/api/hr/attendance-flags")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
public class HrAttendanceFlagController {

    @Autowired private AttendanceFlagRepository flagRepository;

    public static class ResolveRequest {
        public String note;
    }

    static Map<String, Object> toSummary(AttendanceFlag f) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", f.getId());
        m.put("employeeId", f.getEmployeeId());
        m.put("employeeName", f.getEmployeeName());
        m.put("department", f.getDepartment());
        m.put("period", f.getPeriodLabel());
        m.put("managerEmail", f.getManagerEmail());
        m.put("managerNote", f.getManagerNote());
        m.put("status", f.getStatus());
        m.put("flaggedAt", f.getCreatedAt());
        m.put("resolvedBy", f.getResolvedBy());
        m.put("resolvedAt", f.getResolvedAt());
        m.put("resolutionNote", f.getResolutionNote());
        return m;
    }

    /** GET /api/hr/attendance-flags?status=OPEN|RESOLVED|all (default OPEN), newest first. */
    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> list(@RequestParam(defaultValue = "OPEN") String status) {
        List<AttendanceFlag> flags = "all".equalsIgnoreCase(status)
                ? flagRepository.findByDeletedAtIsNullOrderByCreatedAtDesc()
                : flagRepository.findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(status.toUpperCase());
        return ResponseEntity.ok(ApiResponse.ok(flags.stream().map(HrAttendanceFlagController::toSummary).toList()));
    }

    /** POST /api/hr/attendance-flags/{id}/resolve  body: { note } - records who closed it, when, and why. */
    @PostMapping("/{id}/resolve")
    public ResponseEntity<ApiResponse<?>> resolve(@PathVariable Long id,
                                                  @RequestBody(required = false) ResolveRequest body,
                                                  Principal principal) {
        AttendanceFlag f = flagRepository.findById(id).filter(x -> x.getDeletedAt() == null).orElse(null);
        if (f == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("Flag not found"));
        if (!AttendanceFlag.OPEN.equals(f.getStatus())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiResponse.error("This flag is already resolved."));
        }
        f.setStatus(AttendanceFlag.RESOLVED);
        f.setResolvedBy(principal != null ? principal.getName() : "hr");
        f.setResolvedAt(LocalDateTime.now());
        f.setResolutionNote(body != null && body.note != null && !body.note.isBlank() ? com.ofps.common.NoteText.limit(body.note, "The note") : null);
        f.setUpdatedBy(f.getResolvedBy());
        flagRepository.save(f);
        return ResponseEntity.ok(ApiResponse.ok(toSummary(f)));
    }
}
