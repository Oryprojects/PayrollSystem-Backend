package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.Employee;
import com.ofps.model.ProbationReview;
import com.ofps.model.ProbationReview.Status;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.ProbationReviewRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.ProbationReviewService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * Probation reviews (owner, 2026-12-15): the Reporting Manager rates the person and recommends, HR makes the final decision.
 * HR can also fill a review in themselves, for someone with no manager to do it. Nobody decides, or is decided for by, their own
 * login. The ratings and comments are seen by that manager and by HR, never by other managers.
 */
@RestController
@RequestMapping("/api/probation-reviews")
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','MANAGER')")
public class ProbationReviewController {

    /** HR's own form: ratings, comment and what happens. */
    public record Decision(Integer ratingQuality, Integer ratingPunctuality, Integer ratingTeamwork, String comments,
                           String recommendation, Integer extendMonths, LocalDate lastWorkingDay, String assetHandover,
                           String fnfTimeline, String personalEmail) {
    }

    /** HR's decision on the manager's form as it stands. */
    public record Approval(String note, LocalDate lastWorkingDay, String assetHandover, String fnfTimeline, String personalEmail) {
    }

    public record SendBack(String note) {
    }

    private static final Logger log = LoggerFactory.getLogger(ProbationReviewController.class);
    private static final int HISTORY_DAYS = 90;

    @Autowired private ProbationReviewService service;
    @Autowired private ProbationReviewRepository reviews;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private AuthorizationService authz;

    /**
     * For HR: {@code toReview} (manager's form in, or nobody to fill it in: HR decides), {@code withManager} (HR may fill it in
     * instead), {@code forAnotherHr} (the caller's own), {@code canStart} (on probation with no review open yet) and
     * {@code decided} in the last 90 days. For a manager, only their own reports: {@code toFill}, {@code withHr} (sent, waiting)
     * and {@code decided}.
     */
    @GetMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> list(Authentication auth) {
        LocalDate today = LocalDate.now();
        try {
            service.openDue(today);   // so a form is there even before the night's job has run
        } catch (RuntimeException ex) {
            log.warn("[ProbationReview] could not open the due reviews: {}", ex.toString());
        }
        boolean hr = authz.hasAnyRole(auth, "HR");
        Predicate<Employee> mine = hr ? e -> false : authz.reportingManagerTest(auth);

        Map<Long, Employee> people = employeeRepository.findAll().stream()
                .collect(Collectors.toMap(Employee::getId, Function.identity(), (a, b) -> a));
        List<Map<String, Object>> toReview = new ArrayList<>(), withManager = new ArrayList<>(), forAnotherHr = new ArrayList<>(),
                toFill = new ArrayList<>(), withHr = new ArrayList<>(), decided = new ArrayList<>(), canStart = new ArrayList<>();
        Set<Long> reviewing = new HashSet<>();

        for (ProbationReview r : reviews.findAllByOrderByProbationEndAsc()) {
            Employee e = people.get(r.getEmployeeRef());
            if (e == null) continue;
            if (r.isOpen()) {
                reviewing.add(e.getId());
                if (!ProbationReviewService.awaitsConfirmation(e)) continue;
                if (hr) {
                    boolean own = authz.isSelf(auth, e.getEmployeeId());
                    List<Map<String, Object>> into = own ? forAnotherHr : r.getStatus() == Status.WITH_MANAGER ? withManager : toReview;
                    into.add(row(r, e, today));
                } else if (mine.test(e)) {
                    (r.getStatus() == Status.WITH_MANAGER ? toFill : withHr).add(row(r, e, today));
                }
            } else if (r.getDecidedAt() != null && r.getDecidedAt().toLocalDate().isAfter(today.minusDays(HISTORY_DAYS))
                    && (hr || mine.test(e))) {
                decided.add(row(r, e, today));
            }
        }
        if (hr) {
            people.values().stream()
                    .filter(e -> ProbationReviewService.awaitsConfirmation(e) && !reviewing.contains(e.getId()))
                    .sorted(Comparator.comparing(e -> e.getName() == null ? "" : e.getName(), String.CASE_INSENSITIVE_ORDER))
                    .forEach(e -> canStart.add(person(e)));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("viewer", hr ? "HR" : "MANAGER");
        if (hr) {
            out.put("toReview", toReview);
            out.put("withManager", withManager);
            out.put("forAnotherHr", forAnotherHr);
            out.put("canStart", canStart);
        } else {
            out.put("toFill", toFill);
            out.put("withHr", withHr);
        }
        out.put("decided", decided);
        return ResponseEntity.ok(ApiResponse.ok(out));
    }

    /** The Reporting Manager's form. It goes to HR; nothing changes for the person yet. */
    @PutMapping("/{id}/evaluation")
    @PreAuthorize("@authz.hasAnyRole(authentication,'MANAGER')")
    public ResponseEntity<ApiResponse<String>> evaluate(@PathVariable Long id, @RequestBody ProbationReviewService.Evaluation form,
                                                        Authentication auth) {
        if (!authz.isReportingManagerOf(auth, subject(id))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only their Reporting Manager fills in this review.");
        }
        service.submit(id, form, auth.getName());
        return ResponseEntity.ok(ApiResponse.ok("Sent to HR for the decision.", null));
    }

    /** HR decides what the manager recommended. */
    @PostMapping("/{id}/approve")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR')")
    public ResponseEntity<ApiResponse<String>> approve(@PathVariable Long id, @RequestBody(required = false) Approval a,
                                                       Authentication auth) {
        notOwn(auth, id);
        ProbationReviewService.Ending ending = a == null ? ProbationReviewService.Ending.AS_SAVED
                : new ProbationReviewService.Ending(a.assetHandover(), a.fnfTimeline(), a.personalEmail());
        service.approve(id, a == null ? null : a.note(), a == null ? null : a.lastWorkingDay(), ending, auth.getName(), LocalDate.now());
        return ResponseEntity.ok(ApiResponse.ok("Probation review decided.", null));
    }

    /** HR sends the manager's form back, with what to look at again. */
    @PostMapping("/{id}/send-back")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR')")
    public ResponseEntity<ApiResponse<String>> sendBack(@PathVariable Long id, @RequestBody SendBack body, Authentication auth) {
        notOwn(auth, id);
        service.sendBack(id, body == null ? null : body.note(), auth.getName());
        return ResponseEntity.ok(ApiResponse.ok("Sent back to the manager.", null));
    }

    /** HR's own form: for someone with no manager to fill it in, or to decide differently from the manager. */
    @PostMapping("/{id}/decision")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR')")
    public ResponseEntity<ApiResponse<String>> decide(@PathVariable Long id, @RequestBody Decision d, Authentication auth) {
        notOwn(auth, id);
        service.decide(id,
                new ProbationReviewService.Evaluation(d.ratingQuality(), d.ratingPunctuality(), d.ratingTeamwork(), d.comments(),
                        d.recommendation(), d.extendMonths()),
                d.lastWorkingDay(), new ProbationReviewService.Ending(d.assetHandover(), d.fnfTimeline(), d.personalEmail()),
                auth.getName(), LocalDate.now());
        return ResponseEntity.ok(ApiResponse.ok("Probation review saved.", null));
    }

    @PostMapping("/open/{employeeId}")
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR')")
    public ResponseEntity<ApiResponse<String>> open(@PathVariable String employeeId, Authentication auth) {
        service.start(employeeId, auth.getName(), LocalDate.now());
        return ResponseEntity.ok(ApiResponse.ok("The review form is open.", null));
    }

    private void notOwn(Authentication auth, Long reviewId) {
        if (authz.isSelf(auth, subject(reviewId).getEmployeeId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Nobody reviews their own probation: another HR login does it.");
        }
    }

    private Employee subject(Long reviewId) {
        return reviews.findById(reviewId)
                .flatMap(r -> employeeRepository.findById(r.getEmployeeRef()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Review not found."));
    }

    private static Map<String, Object> person(Employee e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("employeeId", e.getEmployeeId());
        m.put("name", e.getName());
        m.put("department", e.getDepartment());
        m.put("designation", e.getDesignation());
        m.put("joinDate", e.getJoinDate());
        m.put("probationEndDate", e.getProbationEndDate());
        m.put("reportingManager", e.getReportingManager());
        return m;
    }

    private static Map<String, Object> row(ProbationReview r, Employee e, LocalDate today) {
        Map<String, Object> m = person(e);
        m.put("id", r.getId());
        m.put("status", r.getStatus().name());
        m.put("probationEndDate", r.getProbationEnd());
        m.put("overdue", r.isOpen() && r.getProbationEnd().isBefore(today));
        m.put("ratingQuality", r.getRatingQuality());
        m.put("ratingPunctuality", r.getRatingPunctuality());
        m.put("ratingTeamwork", r.getRatingTeamwork());
        m.put("comments", r.getComments());
        m.put("recommendation", r.getRecommendation() == null ? null : r.getRecommendation().name());
        m.put("extendMonths", r.getExtendMonths());
        m.put("submittedBy", r.getSubmittedBy());
        m.put("hrNote", r.getHrNote());
        m.put("decidedBy", r.getDecidedBy());
        m.put("lastWorkingDay", r.getLastWorkingDay());
        return m;
    }
}
