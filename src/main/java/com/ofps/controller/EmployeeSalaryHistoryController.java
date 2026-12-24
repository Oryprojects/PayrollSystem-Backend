package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.dto.EmployeePayUpdateView;
import com.ofps.dto.EmployeeSalaryRevisionView;
import com.ofps.model.Employee;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.EmployeePayUpdatesService;
import com.ofps.service.SalaryRevisionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

// Self-service read of the calling employee's own salary revision history, and of their Pay Updates (salary changes plus the
// bonus, performance allowance and arrears HR has approved for them).
// Lives under /api/employee/** (never /api/v1/**, which SecurityConfig gates to
// HR/MANAGER/ADMIN at the URL level) and resolves identity from the JWT principal,
// same pattern as PayslipController.resolveEmployee.
@RestController
@RequestMapping("/api/employee")
@CrossOrigin(origins = { "http://localhost:5173", "http://localhost:5174", "http://127.0.0.1:5173", "http://127.0.0.1:5174" })
public class EmployeeSalaryHistoryController {

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private SalaryRevisionService salaryRevisionService;
    @Autowired private EmployeePayUpdatesService payUpdatesService;
    @Autowired private com.ofps.service.EmployeePayNews payNews;

    private Employee resolveEmployee(Principal principal) {
        if (principal == null) return null;
        User user = userRepository.findByUsername(principal.getName()).orElse(null);
        if (user == null) return null;
        return employeeRepository.findByEmail(user.getEmail()).orElse(null);
    }

    // Views, not the stored rows: the row holds the reason a manager gave HR for a raise and who proposed it, which are not the
    // employee's to read (see EmployeeSalaryRevisionView).
    @GetMapping("/salary-revisions")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<EmployeeSalaryRevisionView>>> myHistory(Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.ok(ApiResponse.ok(List.of()));
        // a raise is shown with the payslip that brings it, not when HR approves it (2026-12-10)
        List<com.ofps.model.SalaryRevision> revs = salaryRevisionService.listForEmployee(employee.getEmployeeId());
        java.util.Set<java.time.LocalDate> released = payNews.releasedCycles(employee.getEmployeeId());
        java.util.Map<Long, List<com.ofps.model.CompensationRequest>> arrears = payNews.arrearsByRaise(revs);
        return ResponseEntity.ok(ApiResponse.ok(revs.stream().filter(rev -> rev.shownToEmployee() && payNews.isOut(rev, arrears, released))
                .map(EmployeeSalaryRevisionView::of).toList()));
    }

    // Views again, for the same reason: a one-off payment's request holds the manager's reason and who proposed and decided it.
    @GetMapping("/pay-updates")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<EmployeePayUpdateView>>> myPayUpdates(Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.ok(ApiResponse.ok(List.of()));
        return ResponseEntity.ok(ApiResponse.ok(payUpdatesService.forEmployee(employee.getEmployeeId())));
    }
}
