package com.ofps.service;

import com.ofps.common.EmployeeStatuses;
import com.ofps.common.NoteText;
import com.ofps.model.CompanySettings;
import com.ofps.model.Employee;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.model.ProbationReview;
import com.ofps.model.ProbationReview.Recommendation;
import com.ofps.model.ProbationReview.Status;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.ProbationReviewRepository;
import com.ofps.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Probation is ended by people, not by a date (owner's rules, 2026-12-13, 2026-12-14 and 2026-12-15): a form opens 15 days before
 * the end date for the Reporting Manager, who rates the person and recommends; HR makes the final decision, and until then they
 * stay on Probation. Where no Manager login stands above the person the form opens straight with HR, who fills it in themselves.
 */
@Service
public class ProbationReviewService {

    /** How long before the end date the form opens. */
    public static final int OPENS_DAYS_BEFORE = 15;
    private static final int LAST_DAY_AT_MOST_AHEAD = 90;
    private static final Logger log = LoggerFactory.getLogger(ProbationReviewService.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final String NOTICE_TYPE = "PROBATION_REVIEW";

    public record Evaluation(Integer ratingQuality, Integer ratingPunctuality, Integer ratingTeamwork, String comments,
                             String recommendation, Integer extendMonths) {
    }

    /** What HR saw and typed on the preview of the termination e-mail. All null: the wording saved in Settings. */
    public record Ending(String assetHandover, String fnfTimeline, String personalEmail) {
        public static final Ending AS_SAVED = new Ending(null, null, null);
    }

    @Autowired private ProbationReviewRepository reviews;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private CompanySettingsRepository settings;
    @Autowired private UserRepository userRepository;
    @Autowired private NotificationService notifications;
    @Autowired private EmailService emailService;
    @Autowired private AuditLogService auditLogService;
    @Autowired private org.springframework.context.ApplicationEventPublisher events;

    /** Whether someone still waits to be confirmed and is still here. */
    public static boolean awaitsConfirmation(Employee e) {
        return e != null && !Boolean.TRUE.equals(e.getIsDeleted()) && !EmployeeStatuses.isExited(e.getStatus())
                && (e.isProbationPending() || RaiseEligibility.onProbation(e));
    }

    /**
     * Opens the form for everyone whose probation ends within {@link #OPENS_DAYS_BEFORE} days (or has ended) and tells whoever
     * has to fill it in: their Reporting Manager, or HR where no Manager login stands above them. Safe to call as often as liked,
     * and from both server instances: one review per person and end date.
     */
    public int openDue(LocalDate today) {
        Map<String, List<String>> byManager = new LinkedHashMap<>();
        List<String> forHr = new ArrayList<>();
        Map<String, String> keys = null;
        int opened = 0;
        for (Employee e : employeeRepository.findAll()) {
            if (!awaitsConfirmation(e) || e.getId() == null) continue;
            LocalDate end = endOf(e);
            if (end == null || end.isAfter(today.plusDays(OPENS_DAYS_BEFORE))) continue;
            List<ProbationReview> had = reviews.findByEmployeeRef(e.getId());
            if (had.stream().anyMatch(r -> r.isOpen() || r.getProbationEnd().equals(end))) continue;
            if (keys == null) keys = approverKeys();
            String manager = managerLoginOf(e, keys);
            try {
                open(e, end, manager == null ? Status.WITH_HR : Status.WITH_MANAGER);
            } catch (DataIntegrityViolationException another) {
                continue;   // the other instance opened it first and tells whoever fills it in
            }
            opened++;
            String line = e.getName() + " (" + e.getEmployeeId() + "): probation ends on " + end.format(DAY) + ".";
            if (manager == null) forHr.add(line);
            else byManager.computeIfAbsent(manager, k -> new ArrayList<>()).add(line);
        }
        byManager.forEach(this::tellManager);
        if (!forHr.isEmpty()) tellHr(forHr);
        return opened;
    }

    /** HR opens the form ahead of time, for a probation to be settled early. */
    public ProbationReview start(String employeeId, String actor, LocalDate today) {
        Employee e = employeeRepository.findByEmployeeId(employeeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee not found."));
        if (!awaitsConfirmation(e)) throw conflict(e.getName() + " is not on probation.");
        LocalDate end = endOf(e) != null ? endOf(e) : today;
        List<ProbationReview> had = reviews.findByEmployeeRef(e.getId());
        if (had.stream().anyMatch(ProbationReview::isOpen)) throw conflict("A review is already open for " + e.getName() + ".");
        if (had.stream().anyMatch(r -> r.getProbationEnd().equals(end))) {
            throw conflict(e.getName() + "'s probation ending on " + end.format(DAY) + " has already been decided.");
        }
        String manager = managerLoginOf(e, approverKeys());
        ProbationReview r = open(e, end, manager == null ? Status.WITH_HR : Status.WITH_MANAGER);
        auditLogService.log(actor, "PROBATION_REVIEW_OPENED", "EMPLOYEE",
                "Opened the probation review of " + e.getName() + " (" + e.getEmployeeId() + ")");
        if (manager != null) {
            tellManager(manager, List.of(e.getName() + " (" + e.getEmployeeId() + "): probation ends on " + end.format(DAY) + "."));
        }
        return r;
    }

    private ProbationReview open(Employee e, LocalDate end, Status first) {
        if (e.getProbationEndDate() == null) {   // payroll and the screens read the same date the review is about
            e.setProbationEndDate(end);
            employeeRepository.save(e);
        }
        ProbationReview r = new ProbationReview();
        r.setEmployeeRef(e.getId());
        r.setProbationEnd(end);
        r.setStatus(first);
        r.setOpenedAt(LocalDateTime.now());
        return reviews.saveAndFlush(r);
    }

    /** Reporting Manager value (lower case) to that Manager login's e-mail: the same reading payroll approval and pay proposals use. */
    private Map<String, String> approverKeys() {
        return PayrollApprovalService.approverKeys(userRepository, employeeRepository);
    }

    /**
     * The e-mail of the Manager login that fills in this person's form, or null when none stands above them (no manager named, an
     * Admin or HR login, someone who left, themselves): then HR fills it in.
     */
    private static String managerLoginOf(Employee e, Map<String, String> keys) {
        if (PayrollApprovalService.hasNoManagerAbove(e, keys)) return null;
        return keys.get(e.getReportingManager().trim().toLowerCase(Locale.ROOT));
    }

    /** The end date on record, else the join date plus the company's probation length. */
    private LocalDate endOf(Employee e) {
        if (e.getProbationEndDate() != null) return e.getProbationEndDate();
        if (e.getJoinDate() == null) return null;
        int months = settings.findFirstByOrderByIdDesc().map(CompanySettings::getProbationMonths)
                .filter(m -> m != null && m > 0).orElse(6);
        return e.getJoinDate().plusMonths(months);
    }

    /** Ratings, comment and recommendation, checked and written onto the review. */
    private void fill(ProbationReview r, Evaluation form) {
        r.setRatingQuality(rating(form.ratingQuality(), "Job knowledge and quality of work"));
        r.setRatingPunctuality(rating(form.ratingPunctuality(), "Punctuality and attendance"));
        r.setRatingTeamwork(rating(form.ratingTeamwork(), "Teamwork and communication"));
        String comments = NoteText.limit(form.comments(), "The comments");
        if (comments == null || comments.isEmpty()) throw bad("Write a short comment on their strengths and what to improve.");
        r.setComments(comments);
        Recommendation recommendation = recommendation(form.recommendation());
        r.setRecommendation(recommendation);
        if (recommendation == Recommendation.EXTEND) {
            Integer months = form.extendMonths();
            if (months == null || months < 1 || months > 3) throw bad("Choose how long to extend by: 1, 2 or 3 months.");
            r.setExtendMonths(months);
        } else {
            r.setExtendMonths(null);
        }
    }

    /**
     * The Reporting Manager's form: ratings, a comment and what they recommend. It goes to HR, who decide; nothing changes for
     * the person yet. The caller has checked that this login is that manager.
     */
    @Transactional
    public ProbationReview submit(Long id, Evaluation form, String actor) {
        ProbationReview r = locked(id);
        Employee e = employeeOf(r);
        if (r.getStatus() != Status.WITH_MANAGER) throw conflict("This review is not waiting for the manager's form.");
        if (!awaitsConfirmation(e)) throw conflict(e.getName() + " is no longer on probation.");

        fill(r, form);
        r.setSubmittedBy(actor);
        r.setSubmittedAt(LocalDateTime.now());
        r.setStatus(Status.WITH_HR);
        ProbationReview saved = reviews.save(r);
        auditLogService.log(actor, "PROBATION_REVIEW_SUBMITTED", "EMPLOYEE", "Probation review of " + e.getName() + " ("
                + e.getEmployeeId() + ") sent to HR, recommending " + say(r));
        quietly(() -> notifications.notifyHrTeam(Category.APPROVAL_REQUESTS,
                CompensationNotifier.fit("Probation review to decide: " + e.getName()),
                CompensationNotifier.fit("Their manager recommends " + say(r) + "."), NOTICE_TYPE, String.valueOf(r.getId())));
        return saved;
    }

    /**
     * HR's decision on the manager's form as it stands: what the manager recommends happens, there and then. The caller has
     * checked that this login is HR and not the person's own.
     *
     * @param note optional; kept on the review
     * @param lastWorkingDay needed only to end their employment
     * @param ending what was on the preview of the termination e-mail
     */
    @Transactional
    public ProbationReview approve(Long id, String note, LocalDate lastWorkingDay, Ending ending, String actor, LocalDate today) {
        ProbationReview r = locked(id);
        Employee e = employeeOf(r);
        if (!r.isOpen()) throw conflict("This review has already been decided.");
        if (r.getStatus() != Status.WITH_HR || r.getRecommendation() == null) {
            throw conflict("The manager's form is not in yet: wait for it, or fill the review in yourself.");
        }
        if (!awaitsConfirmation(e)) throw conflict(e.getName() + " is no longer on probation.");
        String why = NoteText.limit(note, "The note");
        r.setHrNote(why == null || why.isEmpty() ? null : why);
        return settle(r, e, lastWorkingDay, ending, actor, today);
    }

    /** HR sends the manager's form back with what to look at again; the person stays on probation. */
    @Transactional
    public ProbationReview sendBack(Long id, String note, String actor) {
        ProbationReview r = locked(id);
        Employee e = employeeOf(r);
        if (r.getStatus() != Status.WITH_HR || r.getRecommendation() == null) throw conflict("This review has no manager's form to send back.");
        if (!awaitsConfirmation(e)) throw conflict(e.getName() + " is no longer on probation.");
        String why = NoteText.limit(note, "The note");
        if (why == null || why.isEmpty()) throw bad("Say what the manager should look at again.");
        String manager = managerLoginOf(e, approverKeys());
        if (manager == null) throw conflict("No Manager login is named as " + e.getName() + "'s Reporting Manager now: decide the review yourself.");

        r.setStatus(Status.WITH_MANAGER);
        r.setHrNote(why);
        ProbationReview saved = reviews.save(r);
        auditLogService.log(actor, "PROBATION_REVIEW_SENT_BACK", "EMPLOYEE",
                "Sent the probation review of " + e.getName() + " (" + e.getEmployeeId() + ") back to their manager: " + why);
        quietly(() -> notifications.notifyByEmail(manager, Category.APPROVAL_REQUESTS,
                CompensationNotifier.fit("Probation review sent back: " + e.getName()), CompensationNotifier.fit("HR: " + why),
                NOTICE_TYPE, String.valueOf(r.getId())));
        return saved;
    }

    /**
     * HR's own form, which settles the review there and then: for a person with no manager to fill it in, a manager who has not,
     * or HR deciding differently from what the manager recommended (the note then says what the manager had recommended). The
     * caller has checked that this login is HR and not the person's own.
     *
     * @param lastWorkingDay needed only to end their employment
     * @param ending what was on the preview of the termination e-mail
     */
    @Transactional
    public ProbationReview decide(Long id, Evaluation form, LocalDate lastWorkingDay, Ending ending, String actor, LocalDate today) {
        ProbationReview r = locked(id);
        Employee e = employeeOf(r);
        if (!r.isOpen()) throw conflict("This review has already been decided.");
        if (!awaitsConfirmation(e)) throw conflict(e.getName() + " is no longer on probation.");

        String managerSaid = r.getRecommendation() == null ? null : say(r);
        Recommendation had = r.getRecommendation();
        Integer hadMonths = r.getExtendMonths();
        fill(r, form);
        boolean differs = had != null && (had != r.getRecommendation() || !java.util.Objects.equals(hadMonths, r.getExtendMonths()));
        r.setHrNote(differs ? NoteText.limit("HR decided differently: the manager had recommended " + managerSaid + ".", "The note") : null);
        r.setSubmittedBy(actor);
        r.setSubmittedAt(LocalDateTime.now());
        return settle(r, e, lastWorkingDay, ending, actor, today);
    }

    /** What the review says now happens to the person, and who is told. Both HR ways of deciding end here. */
    private ProbationReview settle(ProbationReview r, Employee e, LocalDate lastWorkingDay, Ending ending, String actor,
                                   LocalDate today) {
        if (r.getRecommendation() == Recommendation.TERMINATE && ending.personalEmail() != null && !ending.personalEmail().isBlank()) {
            e.setPersonalEmail(com.ofps.common.PersonalEmail.clean(ending.personalEmail(), e.getEmail()));
        }
        r.setDecidedBy(actor);
        r.setDecidedAt(LocalDateTime.now());
        String told = null;
        LocalDate extendedTo = null;
        switch (r.getRecommendation()) {
            case CONFIRM -> {
                e.setProbationPending(false);
                if (RaiseEligibility.onProbation(e)) e.setStatus("Active");
                e.setRaiseExceptionReason(null);
                e.setRaiseExceptionBy(null);
                e.setRaiseExceptionAt(null);
                r.setStatus(Status.CONFIRMED);
                told = "Your employment is confirmed. Your probation is complete.";
            }
            case EXTEND -> {
                LocalDate end = e.getProbationEndDate() != null ? e.getProbationEndDate() : r.getProbationEnd();
                LocalDate extended = end.plusMonths(r.getExtendMonths());
                if (!extended.isAfter(today)) extended = today.plusMonths(r.getExtendMonths());
                e.setProbationEndDate(extended);
                extendedTo = extended;
                r.setStatus(Status.EXTENDED);
                told = "Your probation has been extended to " + extended.format(DAY) + ".";
            }
            case TERMINATE -> {
                if (lastWorkingDay == null) throw bad("Give their last working day.");
                if (e.getJoinDate() != null && lastWorkingDay.isBefore(e.getJoinDate())) {
                    throw bad("The last working day cannot be before they joined.");
                }
                if (lastWorkingDay.isAfter(today.plusDays(LAST_DAY_AT_MOST_AHEAD))) {
                    throw bad("The last working day is more than " + LAST_DAY_AT_MOST_AHEAD + " days away.");
                }
                e.setLastWorkingDay(lastWorkingDay);
                e.setStatus(lastWorkingDay.isBefore(today) ? "Terminated" : "Notice Period");
                r.setLastWorkingDay(lastWorkingDay);
                r.setStatus(Status.TERMINATED);
            }
        }
        employeeRepository.save(e);
        ProbationReview saved = reviews.save(r);
        if (r.getStatus() == Status.TERMINATED) {
            // e-mailed once this is committed (TerminationNotice)
            events.publishEvent(new EmploymentEndedEvent(e.getEmail(), e.getPersonalEmail(), e.getName(), r.getLastWorkingDay(),
                    ending.assetHandover(), ending.fnfTimeline()));
        }
        auditLogService.log(actor, "PROBATION_REVIEW_DECIDED", "EMPLOYEE", "Decided the probation review of " + e.getName()
                + " (" + e.getEmployeeId() + "): " + say(r)
                + (r.getLastWorkingDay() == null ? "" : ", last working day " + r.getLastWorkingDay().format(DAY)));
        if (events != null && (r.getStatus() == Status.CONFIRMED || r.getStatus() == Status.EXTENDED)) {
            // e-mailed once this is committed, when that notice is switched on in Settings (ScenarioNotices)
            events.publishEvent(new ProbationOutcomeEvent(
                    r.getStatus() == Status.CONFIRMED ? ProbationOutcomeEvent.Outcome.CONFIRMED : ProbationOutcomeEvent.Outcome.EXTENDED,
                    e.getEmployeeId(), today, r.getExtendMonths(), extendedTo));
        }
        if (told != null && e.getEmail() != null) {
            String message = told;
            quietly(() -> notifications.notifyByEmail(e.getEmail(), Category.GENERAL, "Probation review", message, NOTICE_TYPE, null));
        }
        return saved;
    }

    /** People let go at a probation review leave once their last working day has passed. */
    public void closeLeavers(LocalDate today) {
        for (ProbationReview r : reviews.findAll()) {
            if (r.getStatus() != Status.TERMINATED || r.getLastWorkingDay() == null || !r.getLastWorkingDay().isBefore(today)) continue;
            employeeRepository.findById(r.getEmployeeRef())
                    .filter(e -> "Notice Period".equalsIgnoreCase(e.getStatus()) && r.getLastWorkingDay().equals(e.getLastWorkingDay()))
                    .ifPresent(e -> {
                        e.setStatus("Terminated");
                        employeeRepository.save(e);
                    });
        }
    }

    public static String say(ProbationReview r) {
        if (r.getRecommendation() == null) return "";
        return switch (r.getRecommendation()) {
            case CONFIRM -> "confirming them";
            case EXTEND -> "extending probation by " + r.getExtendMonths() + " month" + (Integer.valueOf(1).equals(r.getExtendMonths()) ? "" : "s");
            case TERMINATE -> "ending their employment";
        };
    }

    private void tellManager(String managerEmail, List<String> lines) {
        String title = lines.size() == 1 ? "1 probation review to fill in" : lines.size() + " probation reviews to fill in";
        String list = String.join("\n", lines);
        quietly(() -> notifications.notifyByEmail(managerEmail, Category.GENERAL, title, CompensationNotifier.fit(list), NOTICE_TYPE, null));
        quietly(() -> emailService.sendPeopleAlert(managerEmail, "OryFolks Payroll: " + title,
                "Hello,\n\n" + list + "\n\nOpen Probation Reviews in OryFolks Payroll, rate their work and recommend what happens. "
                        + "They stay on probation until HR decides."));
    }

    /** HR is told of forms nobody else can fill in: they rate the person and decide in one step. */
    private void tellHr(List<String> lines) {
        String title = lines.size() == 1 ? "1 probation review to do" : lines.size() + " probation reviews to do";
        String list = String.join("\n", lines);
        quietly(() -> notifications.notifyHrTeam(Category.APPROVAL_REQUESTS, title, CompensationNotifier.fit(list), NOTICE_TYPE, null));
        quietly(() -> notifications.hrTeamEmails().forEach(hr -> emailService.sendPeopleAlert(hr, "OryFolks Payroll: " + title,
                "Hello,\n\n" + list + "\n\nOpen Probation Reviews in OryFolks Payroll, rate their work and decide what happens. "
                        + "They stay on probation until you do.")));
    }

    private void quietly(Runnable tell) {
        try {
            tell.run();
        } catch (RuntimeException ex) {
            log.warn("[ProbationReview] a notice could not be sent: {}", ex.toString());
        }
    }

    private ProbationReview locked(Long id) {
        return reviews.lockById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Review not found."));
    }

    private Employee employeeOf(ProbationReview r) {
        return employeeRepository.findById(r.getEmployeeRef())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee not found."));
    }

    private static int rating(Integer value, String what) {
        if (value == null || value < 1 || value > 5) throw bad("Rate " + what.toLowerCase(Locale.ENGLISH) + " from 1 to 5.");
        return value;
    }

    private static Recommendation recommendation(String value) {
        try {
            return Recommendation.valueOf(value == null ? "" : value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw bad("Choose a recommendation: confirm, extend or end employment.");
        }
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
