package com.ofps.controller;

import com.ofps.service.PayrollPredictionService;
import com.ofps.service.SalaryAnomalyService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/ai")
// Case-insensitive role check (matches every other controller). The old
// hasAuthority('ROLE_admin') demanded the lowercase form only, while the seeded
// admin's authority is ROLE_ADMIN — so the real admin got 403 and the dashboard
// AI cards permanently showed "Predictions/Detection unavailable".
@PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
public class AdminAIController {

    @Autowired
    private SalaryAnomalyService anomalyService;

    @Autowired
    private PayrollPredictionService predictionService;

    @GetMapping("/anomalies")
    public ResponseEntity<?> getAnomalies(@RequestParam String month, @RequestParam int year) {
        return ResponseEntity.ok(anomalyService.fetchAnomalies(month, year));
    }

    @GetMapping("/predict-payroll")
    public ResponseEntity<?> predictPayroll(@RequestParam String month, @RequestParam int year) {
        return ResponseEntity.ok(predictionService.predictPayroll(month, year));
    }
}
