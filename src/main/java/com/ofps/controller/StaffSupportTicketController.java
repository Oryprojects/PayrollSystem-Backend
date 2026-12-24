package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.Map;

// Staff side of ticketing — HR-owned. Base path is /api/hr/** — SecurityConfig
// allow-lists that prefix to HR+ADMIN at the URL level (shared with other HR
// endpoints), but the class-level @PreAuthorize below narrows it to HR only:
// support tickets are a single-owner queue, not a shared HR/ADMIN one.
//
// HR works the ATTENDANCE tickets only, and that holds by id as well as in the list: the queue is filtered by role
// (BaseSupportTicketController.queue), but opening, replying to and closing a ticket by its id are not, so without the check
// below an HR user could read, answer and close a PAYROLL ticket by typing its number. A ticket outside HR's categories is
// answered exactly as a ticket that does not exist (SupportTicketService.getInScope). Admin is not restricted this way: an
// Admin triages every category (AdminSupportTicketController).
@RestController
@RequestMapping("/api/hr/support-tickets")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR')")
public class StaffSupportTicketController extends BaseSupportTicketController {

    private static final String ROLE = "HR";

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
        ResponseEntity<ApiResponse<?>> outside = refuseOutsideHrCategories(id, HttpStatus.NOT_FOUND);
        return outside != null ? outside : super.getThread(id, principal);
    }

    @Override
    @PostMapping("/{id}/reply")
    public ResponseEntity<ApiResponse<?>> reply(@PathVariable Long id, @RequestBody ReplyRequest req, Principal principal) {
        ResponseEntity<ApiResponse<?>> outside = refuseOutsideHrCategories(id, HttpStatus.BAD_REQUEST);
        return outside != null ? outside : super.reply(id, req, principal);
    }

    @Override
    @PutMapping("/{id}/status")
    public ResponseEntity<ApiResponse<?>> updateStatus(@PathVariable Long id, @RequestBody StatusRequest req, Principal principal) {
        ResponseEntity<ApiResponse<?>> outside = refuseOutsideHrCategories(id, HttpStatus.BAD_REQUEST);
        return outside != null ? outside : super.updateStatus(id, req, principal);
    }

    /**
     * Null when HR works this ticket; otherwise the answer the same call gives for a ticket that does not exist (404 when opening
     * it, 400 when replying or changing its status), so nothing is done and nothing about the ticket is given away.
     */
    private ResponseEntity<ApiResponse<?>> refuseOutsideHrCategories(Long id, HttpStatus asForAMissingTicket) {
        try {
            supportTicketService.getInScope(id, ROLE);
            return null;
        } catch (IllegalArgumentException e) {
            return ResponseEntity.status(asForAMissingTicket).body(ApiResponse.error(e.getMessage()));
        }
    }

    @Override
    protected String getQueueRole(org.springframework.security.core.Authentication auth) {
        return ROLE;
    }
}
