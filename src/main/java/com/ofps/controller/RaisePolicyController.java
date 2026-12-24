package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.service.RaiseEligibility;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

/**
 * The company's raise eligibility policy (V118): whether a raise may be given during probation, and when appraisals fall due.
 * Everyone who proposes or decides pay reads it; only Admin changes it, like the rest of Settings.
 */
@RestController
@RequestMapping("/api/settings/raise-policy")
public class RaisePolicyController {

    public record Change(Boolean raiseDuringProbation, String appraisalModel, Integer appraisalMonth) {
    }

    @Autowired private RaiseEligibility eligibility;

    @GetMapping
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN','MANAGER')")
    public ResponseEntity<ApiResponse<RaiseEligibility.Policy>> get() {
        return ResponseEntity.ok(ApiResponse.ok(eligibility.policy()));
    }

    @PutMapping
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<RaiseEligibility.Policy>> save(@RequestBody Change change, Authentication auth) {
        return ResponseEntity.ok(ApiResponse.ok("Raise policy saved.", eligibility.update(auth.getName(),
                change.raiseDuringProbation(), change.appraisalModel(), change.appraisalMonth())));
    }
}
