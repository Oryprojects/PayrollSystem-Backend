package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.Employee;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.ApprovalHistoryService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * Self-service view of the approval ledger: the decisions made about the caller's OWN
 * requests, reason included.
 *
 * <p>Lives under {@code /api/employee/**} rather than {@code /api/v1/**} on purpose —
 * SecurityConfig gates the v1 tree to HR/MANAGER/ADMIN at the URL level, so an employee
 * endpoint placed there would 403 before its method-level rule was consulted.
 *
 * <p>The employee is resolved from the JWT principal. A path or query {@code employeeId}
 * is never trusted for ownership (CLAUDE.md §15).
 */
@RestController
@RequestMapping("/api/employee/approvals")
@CrossOrigin(origins = {
        "http://localhost:5173", "http://localhost:5174",
        "http://127.0.0.1:5173", "http://127.0.0.1:5174"
})
public class EmployeeApprovalHistoryController {

    @Autowired private ApprovalHistoryService approvalHistoryService;
    @Autowired private UserRepository userRepository;
    @Autowired private EmployeeRepository employeeRepository;

    /**
     * GET /api/employee/approvals/history
     *
     * <p>Every decision on this employee's own requests, newest
     * first — so they can see WHY something was turned down instead of asking HR.
     */
    @GetMapping("/history")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> myDecisions(Authentication auth) {
        try {
            if (auth == null) return ResponseEntity.ok(ApiResponse.ok(List.of()));

            Employee employee = userRepository.findByUsername(auth.getName())
                    .map(User::getEmail)
                    .flatMap(employeeRepository::findByEmail)
                    .orElse(null);
            // No linked employee profile is not an error — there is simply nothing to show.
            if (employee == null) return ResponseEntity.ok(ApiResponse.ok(List.of()));

            return ResponseEntity.ok(ApiResponse.ok(
                    approvalHistoryService.trailForEmployee(employee.getEmployeeId())));
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(ApiResponse.error("Failed to load your approval history: " + e.getMessage()));
        }
    }
}
