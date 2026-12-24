package com.ofps.controller;

import com.ofps.common.EmployeeStatuses;
import com.ofps.common.NoteText;
import com.ofps.dto.ApiResponse;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import com.ofps.service.AuditLogService;
import com.ofps.service.RaiseEligibility;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HR's exception for a special case: let one person on probation be given a raise. It needs a reason, is audited, and is used
 * up by the raise it allowed. The raise itself still goes through the usual proposal and HR approval.
 */
@RestController
@RequestMapping("/api/hr/probation-exceptions")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR')")
public class HrProbationExceptionController {

    public record Grant(String reason) {
    }

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private AuditLogService auditLogService;

    /** Everyone on probation today, with any exception already given. */
    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> list() {
        List<Map<String, Object>> rows = employeeRepository.findAll().stream()
                .filter(e -> !Boolean.TRUE.equals(e.getIsDeleted()) && RaiseEligibility.onProbation(e))
                .sorted(Comparator.comparing(e -> e.getName() == null ? "" : e.getName(), String.CASE_INSENSITIVE_ORDER))
                .map(HrProbationExceptionController::row)
                .toList();
        return ResponseEntity.ok(ApiResponse.ok(rows));
    }

    @PutMapping("/{employeeId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> allow(@PathVariable String employeeId, @RequestBody Grant grant,
                                                                  Authentication auth) {
        String why = NoteText.limit(grant == null ? null : grant.reason(), "The reason");
        if (why == null || why.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Say why this person may be given a raise during probation.");
        }
        Employee e = onProbation(employeeId);
        e.setRaiseExceptionReason(why);
        e.setRaiseExceptionBy(auth.getName());
        e.setRaiseExceptionAt(LocalDateTime.now());
        employeeRepository.save(e);
        auditLogService.log(auth.getName(), "PROBATION_RAISE_ALLOWED", "PAYROLL",
                "Allowed a raise during probation for " + e.getName() + " (" + e.getEmployeeId() + "). Reason: " + why);
        return ResponseEntity.ok(ApiResponse.ok("Their manager can now propose a raise.", row(e)));
    }

    @DeleteMapping("/{employeeId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> withdraw(@PathVariable String employeeId, Authentication auth) {
        Employee e = onProbation(employeeId);
        if (e.getRaiseExceptionReason() != null) {
            e.setRaiseExceptionReason(null);
            e.setRaiseExceptionBy(null);
            e.setRaiseExceptionAt(null);
            employeeRepository.save(e);
            auditLogService.log(auth.getName(), "PROBATION_RAISE_WITHDRAWN", "PAYROLL",
                    "Withdrew the raise exception for " + e.getName() + " (" + e.getEmployeeId() + ")");
        }
        return ResponseEntity.ok(ApiResponse.ok("Exception removed.", row(e)));
    }

    private Employee onProbation(String employeeId) {
        Employee e = employeeRepository.findByEmployeeId(employeeId)
                .filter(x -> !Boolean.TRUE.equals(x.getIsDeleted()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee not found."));
        if (!RaiseEligibility.onProbation(e) || !EmployeeStatuses.CURRENTLY_EMPLOYED.contains(e.getStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, e.getName() + " is not on probation, so no exception is needed.");
        }
        return e;
    }

    private static Map<String, Object> row(Employee e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("employeeId", e.getEmployeeId());
        m.put("name", e.getName());
        m.put("department", e.getDepartment());
        m.put("probationEndDate", e.getProbationEndDate());
        m.put("exceptionReason", e.getRaiseExceptionReason());
        m.put("exceptionBy", e.getRaiseExceptionBy());
        return m;
    }
}
