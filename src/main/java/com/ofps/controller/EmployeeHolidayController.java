package com.ofps.controller;

import com.ofps.model.CompanyHoliday;
import com.ofps.repository.CompanyHolidayRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

// Self-service read of the company holiday calendar. Lives under /api/employee/**
// (never /api/settings/**, which SecurityConfig gates to HR/ADMIN at the URL level)
// so every authenticated role can see published holidays without touching the
// Admin-only settings surface. Same pattern as EmployeeSalaryHistoryController.
@RestController
@RequestMapping("/api/employee/holidays")
public class EmployeeHolidayController {

    @Autowired
    private CompanyHolidayRepository holidayRepository;

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<List<CompanyHoliday>> getHolidays(
            @RequestParam(required = false) Integer year) {
        int resolvedYear = year != null ? year : LocalDate.now().getYear();
        return ResponseEntity.ok(holidayRepository.findByYearAndDeletedAtIsNullOrderByDateAsc(resolvedYear));
    }
}
