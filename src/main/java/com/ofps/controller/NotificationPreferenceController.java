package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.Employee;
import com.ofps.model.NotificationPreference;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.NotificationPreferenceRepository;
import com.ofps.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/employee/notification-preferences")
@CrossOrigin(origins = { "http://localhost:5173", "http://localhost:5174", "http://127.0.0.1:5173", "http://127.0.0.1:5174" })
public class NotificationPreferenceController {

    // Categories a NotificationService.notify(employeeId, ...) call actually fires for an
    // employee. The rest of the enum exists for company-wide alerting (PAY_RUN_COMPLETION,
    // SYNC_FAILURE, DAILY_REMINDERS have no employee-facing trigger anywhere in the codebase;
    // PAYROLL_PROCESSED only emails managers; ATTENDANCE_SYNCED/ATTENDANCE_APPROVED are wired
    // into the CompanySettings gate but nothing ever calls notify() with them) or is the
    // internal GENERAL catch-all. Exposing those as togglable was shipping controls with no
    // effect. Update this set only when a new notify() call site is added for an employee.
    private static final Set<Category> EMPLOYEE_FACING_CATEGORIES = EnumSet.of(
            Category.APPROVAL_REQUESTS, Category.TAX_FILING_REMINDERS, Category.PAYSLIP_GENERATED);

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private NotificationPreferenceRepository preferenceRepository;

    private Employee resolveEmployee(Principal principal) {
        if (principal == null) return null;
        User user = userRepository.findByUsername(principal.getName()).orElse(null);
        if (user == null) return null;
        return employeeRepository.findByEmail(user.getEmail()).orElse(null);
    }

    public static class PreferenceUpdate {
        public String category;
        public boolean enabled;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> getMine(Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.ok(ApiResponse.ok(List.of()));

        Map<Category, Boolean> saved = preferenceRepository.findByEmployeeId(employee.getEmployeeId())
                .stream().collect(Collectors.toMap(NotificationPreference::getCategory, NotificationPreference::isEnabled));

        List<Map<String, Object>> result = java.util.Arrays.stream(Category.values())
                .filter(EMPLOYEE_FACING_CATEGORIES::contains)
                .map(c -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("category", c.name());
                    m.put("enabled", saved.getOrDefault(c, true)); // missing row = enabled
                    return m;
                }).collect(Collectors.toList());

        return ResponseEntity.ok(ApiResponse.ok(result));
    }

    @PutMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> updateMine(@RequestBody List<PreferenceUpdate> updates, Principal principal) {
        Employee employee = resolveEmployee(principal);
        if (employee == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("Employee profile not found"));
        if (updates == null) return ResponseEntity.badRequest().body(ApiResponse.error("No updates provided"));

        for (PreferenceUpdate u : updates) {
            Category category;
            try {
                category = Category.valueOf(u.category);
            } catch (Exception e) {
                continue; // ignore unknown categories rather than failing the whole batch
            }
            if (!EMPLOYEE_FACING_CATEGORIES.contains(category)) continue; // not employee-togglable
            NotificationPreference pref = preferenceRepository
                    .findByEmployeeIdAndCategory(employee.getEmployeeId(), category)
                    .orElseGet(() -> {
                        NotificationPreference p = new NotificationPreference();
                        p.setEmployeeId(employee.getEmployeeId());
                        p.setCategory(category);
                        return p;
                    });
            pref.setEnabled(u.enabled);
            pref.setUpdatedBy(principal.getName());
            if (pref.getCreatedBy() == null) pref.setCreatedBy(principal.getName());
            preferenceRepository.save(pref);
        }

        return ResponseEntity.ok(ApiResponse.ok("Preferences saved", null));
    }
}
