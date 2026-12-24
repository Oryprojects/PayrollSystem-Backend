package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.Employee;
import com.ofps.model.TaxRegimeChangeRequest;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.TaxRegimeChangeRequestService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

// Employee-facing side of the tax regime change workflow. The employee can no
// longer flip their own regime directly (TaxDeclarationController blocks that) —
// this is where they file a request instead, for HR to approve or reject.
@RestController
@RequestMapping("/api/employee/regime-change-requests")
@CrossOrigin(origins = { "http://localhost:5173", "http://localhost:5174", "http://127.0.0.1:5173", "http://127.0.0.1:5174" })
public class RegimeChangeRequestController {

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TaxRegimeChangeRequestService service;

    public static class CreateRequest {
        public String requestedRegime;
        public String reason;
    }

    private Employee resolveEmployee(Principal principal) {
        if (principal == null) return null;
        User user = userRepository.findByUsername(principal.getName()).orElse(null);
        if (user == null) return null;
        return employeeRepository.findByEmail(user.getEmail()).orElse(null);
    }

    private Map<String, Object> toSummary(TaxRegimeChangeRequest r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("financialYear", r.getFinancialYear());
        m.put("currentRegime", r.getCurrentRegime());
        m.put("requestedRegime", r.getRequestedRegime());
        m.put("reason", r.getReason());
        m.put("status", r.getStatus());
        m.put("reviewedBy", r.getReviewedBy());
        m.put("reviewedAt", r.getReviewedAt());
        m.put("reviewNote", r.getReviewNote());
        m.put("createdAt", r.getCreatedAt());
        m.put("updatedAt", r.getUpdatedAt());   // when a cancelled request was cancelled
        return m;
    }

    @PostMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> create(@RequestBody(required = false) CreateRequest body, Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("Employee profile not found"));
        }
        try {
            TaxRegimeChangeRequest saved = service.request(
                    employee.getEmployeeId(),
                    body != null ? body.requestedRegime : null,
                    body != null ? body.reason : null,
                    principal.getName());
            return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(toSummary(saved)));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiResponse.error(e.getMessage()));
        }
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> listMine(Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.ok(ApiResponse.ok(List.of()));
        List<Map<String, Object>> reqs = service.listMine(employee.getEmployeeId())
                .stream().map(this::toSummary).collect(Collectors.toList());
        return ResponseEntity.ok(ApiResponse.ok(reqs));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> cancel(@PathVariable Long id, Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("Employee profile not found"));
        }
        try {
            service.cancelMine(id, employee.getEmployeeId());
            return ResponseEntity.ok(ApiResponse.ok("Cancelled", null));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }
}
