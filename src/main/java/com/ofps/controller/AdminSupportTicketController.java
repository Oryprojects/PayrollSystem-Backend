package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.Map;

/**
 * Admin side of ticketing — Admin-owned. Base path is /api/admin/support-tickets.
 * SecurityConfig restricts /api/admin/** to ROLE_ADMIN, and the class-level @PreAuthorize
 * below reinforces it.
 */
@RestController
@RequestMapping("/api/admin/support-tickets")
@PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
public class AdminSupportTicketController extends BaseSupportTicketController {

    @Override
    @GetMapping
    public ResponseEntity<ApiResponse<List<Map<String, Object>>>> queue(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String category,
            org.springframework.security.core.Authentication auth) {
        return super.queue(status, category, auth);
    }

    public ResponseEntity<ApiResponse<?>> getThread(Long id) {
        return getThread(id, null);
    }

    @Override
    @GetMapping("/{id}")
    public ResponseEntity<ApiResponse<?>> getThread(@PathVariable Long id, Principal principal) {
        return super.getThread(id, principal);
    }

    @Override
    @PostMapping("/{id}/reply")
    public ResponseEntity<ApiResponse<?>> reply(@PathVariable Long id, @RequestBody ReplyRequest req, Principal principal) {
        return super.reply(id, req, principal);
    }

    @Override
    @PutMapping("/{id}/status")
    public ResponseEntity<ApiResponse<?>> updateStatus(@PathVariable Long id, @RequestBody StatusRequest req, Principal principal) {
        return super.updateStatus(id, req, principal);
    }

    @Override
    protected String getQueueRole(org.springframework.security.core.Authentication auth) {
        return "ADMIN";
    }
}
