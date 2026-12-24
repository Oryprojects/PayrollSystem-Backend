package com.ofps.controller;

import com.ofps.model.PayrollRecord;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * @deprecated Stub controller returning hardcoded fake data (e.g. {"records_processed": 30}).
 * The real payroll path is AdminPayrollController + PayrollComputationService. Guarded with
 * denyAll() so nothing can reach it; scheduled for deletion in Fix-Plan Phase 4.
 */
@Deprecated
@RestController
@RequestMapping("/api/payroll")
@PreAuthorize("denyAll()")
public class PayrollController {

    // Mock API for creating a run
    @PostMapping("/run")
    public ResponseEntity<?> createRun(@RequestBody Map<String, Object> payload) {
        // Logic to fetch all approved attendance records for the cycle
        // and auto-generate PayrollRecord entries calculating all fields
        return ResponseEntity.ok(Map.of("message", "Payroll run created", "records_processed", 30));
    }

    // Mock API for fetching records for UI Table
    @GetMapping("/records/{cycleId}")
    public ResponseEntity<?> getRecords(@PathVariable Long cycleId) {
        // Fetch from DB: repository.findByCycleId(cycleId);
        return ResponseEntity.ok(List.of()); 
    }

    // API to update individual records (Admin modifying var fields)
    @PutMapping("/records/{id}")
    public ResponseEntity<?> updateRecord(@PathVariable Long id, @RequestBody PayrollRecord updatedRecord, @RequestParam String adminUser) {
        // In reality, load from DB
        updatedRecord.setStatus("Modified");
        updatedRecord.setModifiedBy(adminUser);
        updatedRecord.setModifiedAt(LocalDateTime.now());
        
        // repository.save(updatedRecord);
        return ResponseEntity.ok(updatedRecord);
    }
}
