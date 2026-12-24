package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.ProbationReview;
import com.ofps.model.ProbationReview.Status;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.ProbationReviewRepository;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ProbationReviewServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 13);

    private final ProbationReviewRepository reviews = mock(ProbationReviewRepository.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final CompanySettingsRepository settings = mock(CompanySettingsRepository.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final EmailService email = mock(EmailService.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ProbationReviewService service = new ProbationReviewService();
    private final org.springframework.context.ApplicationEventPublisher events =
            mock(org.springframework.context.ApplicationEventPublisher.class);

    @BeforeEach
    void wire() {
        ReflectionTestUtils.setField(service, "reviews", reviews);
        ReflectionTestUtils.setField(service, "employeeRepository", employees);
        ReflectionTestUtils.setField(service, "settings", settings);
        ReflectionTestUtils.setField(service, "userRepository", users);
        ReflectionTestUtils.setField(service, "notifications", notifications);
        ReflectionTestUtils.setField(service, "emailService", email);
        ReflectionTestUtils.setField(service, "auditLogService", mock(AuditLogService.class));
        ReflectionTestUtils.setField(service, "events", events);
        when(reviews.saveAndFlush(any(ProbationReview.class))).thenAnswer(i -> i.getArgument(0));
        when(reviews.save(any(ProbationReview.class))).thenAnswer(i -> i.getArgument(0));
        User manager = new User();
        manager.setUsername("manager");
        manager.setEmail("manager@example.test");
        manager.setRole(Role.MANAGER);
        when(users.findByRole(Role.MANAGER)).thenReturn(List.of(manager));
    }

    private Employee onProbation(long id, LocalDate end) {
        Employee e = new Employee();
        e.setId(id);
        e.setEmployeeId("EMP-2026-00" + id);
        e.setName("Person " + id);
        e.setEmail("person" + id + "@example.test");
        e.setStatus("Probation");
        e.setProbationPending(true);
        e.setJoinDate(LocalDate.of(2026, 7, 1));
        e.setProbationEndDate(end);
        e.setReportingManager("manager@example.test");
        return e;
    }

    private ProbationReview waiting(Employee e) {
        ProbationReview r = new ProbationReview();
        r.setId(7L);
        r.setEmployeeRef(e.getId());
        r.setProbationEnd(e.getProbationEndDate());
        r.setStatus(Status.WITH_HR);
        when(reviews.lockById(7L)).thenReturn(Optional.of(r));
        when(employees.findById(e.getId())).thenReturn(Optional.of(e));
        return r;
    }

    private ProbationReviewService.Evaluation form(Integer quality, String comments, String recommendation, Integer months) {
        return new ProbationReviewService.Evaluation(quality, 4, 4, comments, recommendation, months);
    }

    private void decide(String recommendation, Integer months, LocalDate lastWorkingDay) {
        service.decide(7L, form(3, "Steady.", recommendation, months), lastWorkingDay,
                ProbationReviewService.Ending.AS_SAVED, "hr", TODAY);
    }

    @Test
    @DisplayName("the form opens 15 days before the end date with the Reporting Manager, who is told once, and nobody's status moves")
    void opensFifteenDaysAhead() {
        Employee due = onProbation(1, TODAY.plusDays(15));
        Employee later = onProbation(2, TODAY.plusDays(16));
        Employee gone = onProbation(3, TODAY);
        gone.setStatus("Absconded");
        when(employees.findAll()).thenReturn(List.of(due, later, gone));
        when(notifications.hrTeamEmails()).thenReturn(java.util.Set.of("hr@example.test"));

        assertThat(service.openDue(TODAY)).isEqualTo(1);

        ArgumentCaptor<ProbationReview> opened = ArgumentCaptor.forClass(ProbationReview.class);
        verify(reviews).saveAndFlush(opened.capture());
        assertThat(opened.getValue().getStatus()).isEqualTo(Status.WITH_MANAGER);
        assertThat(due.getStatus()).isEqualTo("Probation");
        verify(email).sendPeopleAlert(eq("manager@example.test"), anyString(), contains("Person 1"));
        verify(email, never()).sendPeopleAlert(eq("hr@example.test"), anyString(), anyString());
    }

    @Test
    @DisplayName("with no Manager login above them the form opens with HR, who are told instead")
    void opensWithHrWhenNobodyCanFillItIn() {
        Employee nobody = onProbation(1, TODAY.plusDays(3));
        nobody.setReportingManager("someone-who-left@example.test");
        Employee noOne = onProbation(2, TODAY.plusDays(3));
        noOne.setReportingManager(null);
        Employee ownManager = onProbation(4, TODAY.plusDays(3));   // a manager who reports to themselves
        ownManager.setEmail("manager@example.test");
        when(employees.findAll()).thenReturn(List.of(nobody, noOne, ownManager));
        when(notifications.hrTeamEmails()).thenReturn(java.util.Set.of("hr@example.test"));

        assertThat(service.openDue(TODAY)).isEqualTo(3);

        ArgumentCaptor<ProbationReview> opened = ArgumentCaptor.forClass(ProbationReview.class);
        verify(reviews, org.mockito.Mockito.times(3)).saveAndFlush(opened.capture());
        assertThat(opened.getAllValues()).extracting(ProbationReview::getStatus).containsOnly(Status.WITH_HR);
        verify(email).sendPeopleAlert(eq("hr@example.test"), anyString(), contains("Person 2"));
        verify(email, never()).sendPeopleAlert(eq("manager@example.test"), anyString(), anyString());
    }

    private ProbationReview withManager(Employee e) {
        ProbationReview r = waiting(e);
        r.setStatus(Status.WITH_MANAGER);
        return r;
    }

    private ProbationReview submitted(Employee e, String recommendation, Integer months) {
        ProbationReview r = withManager(e);
        service.submit(7L, form(4, "Good start.", recommendation, months), "manager");
        return r;
    }

    @Test
    @DisplayName("the manager's form goes to HR, tells HR once, and does not change the person")
    void managerSendsToHr() {
        Employee e = onProbation(1, TODAY.plusDays(5));
        ProbationReview r = submitted(e, "EXTEND", 2);

        assertThat(r.getStatus()).isEqualTo(Status.WITH_HR);
        assertThat(r.getRecommendation()).isEqualTo(ProbationReview.Recommendation.EXTEND);
        assertThat(r.getExtendMonths()).isEqualTo(2);
        assertThat(r.getSubmittedBy()).isEqualTo("manager");
        assertThat(r.getDecidedBy()).isNull();
        assertThat(e.getStatus()).isEqualTo("Probation");
        assertThat(e.isProbationPending()).isTrue();
        assertThat(e.getProbationEndDate()).isEqualTo(TODAY.plusDays(5));
        verify(notifications).notifyHrTeam(eq(com.ofps.model.NotificationPreference.Category.APPROVAL_REQUESTS),
                contains("Probation review to decide"), contains("extending probation by 2 months"), anyString(), anyString());
        verify(events, never()).publishEvent(any(ProbationOutcomeEvent.class));
        assertThatThrownBy(() -> service.submit(7L, form(4, "Again.", "CONFIRM", null), "manager"))
                .hasMessageContaining("not waiting for the manager");
    }

    @Test
    @DisplayName("the manager's form is checked like HR's: ratings 1 to 5, a comment, a recommendation")
    void managerFormIsValidated() {
        Employee e = onProbation(1, TODAY.plusDays(5));
        ProbationReview r = withManager(e);

        assertThatThrownBy(() -> service.submit(7L, form(0, "ok", "CONFIRM", null), "manager")).hasMessageContaining("1 to 5");
        assertThatThrownBy(() -> service.submit(7L, form(3, " ", "CONFIRM", null), "manager")).hasMessageContaining("comment");
        assertThatThrownBy(() -> service.submit(7L, form(3, "ok", "EXTEND", null), "manager")).hasMessageContaining("1, 2 or 3");
        assertThat(r.getStatus()).isEqualTo(Status.WITH_MANAGER);
        verify(notifications, never()).notifyHrTeam(any(), anyString(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("HR approving what the manager recommended is what changes the person, in one step")
    void hrApprovesTheManagersRecommendation() {
        Employee e = onProbation(1, TODAY.plusDays(2));
        ProbationReview r = submitted(e, "CONFIRM", null);

        service.approve(7L, "  Welcome aboard. ", null, ProbationReviewService.Ending.AS_SAVED, "hr", TODAY);

        assertThat(e.getStatus()).isEqualTo("Active");
        assertThat(e.isProbationPending()).isFalse();
        assertThat(r.getStatus()).isEqualTo(Status.CONFIRMED);
        assertThat(r.getDecidedBy()).isEqualTo("hr");
        assertThat(r.getSubmittedBy()).isEqualTo("manager");   // the manager's form is still the manager's
        assertThat(r.getHrNote()).isEqualTo("Welcome aboard.");
        verify(events).publishEvent(new ProbationOutcomeEvent(ProbationOutcomeEvent.Outcome.CONFIRMED, e.getEmployeeId(), TODAY, null, null));
        assertThatThrownBy(() -> service.approve(7L, null, null, ProbationReviewService.Ending.AS_SAVED, "hr", TODAY))
                .hasMessageContaining("already been decided");
    }

    @Test
    @DisplayName("HR cannot approve a form the manager has not sent, and ending employment still needs a last working day")
    void approveNeedsTheManagersForm() {
        Employee e = onProbation(1, TODAY.plusDays(2));
        ProbationReview r = withManager(e);
        assertThatThrownBy(() -> service.approve(7L, null, null, ProbationReviewService.Ending.AS_SAVED, "hr", TODAY))
                .hasMessageContaining("not in yet");

        r.setStatus(Status.WITH_HR);   // opened straight with HR: nobody filled it in
        assertThatThrownBy(() -> service.approve(7L, null, null, ProbationReviewService.Ending.AS_SAVED, "hr", TODAY))
                .hasMessageContaining("not in yet");

        assertThatThrownBy(() -> service.submit(7L, form(2, "Not a fit.", "TERMINATE", null), "manager"))
                .hasMessageContaining("not waiting for the manager");   // opened with HR: the manager has no form to send
        r.setStatus(Status.WITH_MANAGER);
        service.submit(7L, form(2, "Not a fit.", "TERMINATE", null), "manager");
        assertThatThrownBy(() -> service.approve(7L, null, null, ProbationReviewService.Ending.AS_SAVED, "hr", TODAY))
                .hasMessageContaining("last working day");
        assertThat(e.getStatus()).isEqualTo("Probation");

        service.approve(7L, null, TODAY.plusDays(30), ProbationReviewService.Ending.AS_SAVED, "hr", TODAY);
        assertThat(e.getStatus()).isEqualTo("Notice Period");
        assertThat(r.getStatus()).isEqualTo(Status.TERMINATED);
        verify(events).publishEvent(new EmploymentEndedEvent(e.getEmail(), null, e.getName(), TODAY.plusDays(30), null, null));
    }

    @Test
    @DisplayName("HR sending it back needs a note, returns the form to the manager, tells them, and the person stays on probation")
    void hrSendsItBack() {
        Employee e = onProbation(1, TODAY.plusDays(2));
        ProbationReview r = submitted(e, "TERMINATE", null);

        assertThatThrownBy(() -> service.sendBack(7L, "  ", "hr")).hasMessageContaining("look at again");
        assertThat(r.getStatus()).isEqualTo(Status.WITH_HR);

        service.sendBack(7L, "Please add examples from October.", "hr");

        assertThat(r.getStatus()).isEqualTo(Status.WITH_MANAGER);
        assertThat(r.getHrNote()).isEqualTo("Please add examples from October.");
        assertThat(e.getStatus()).isEqualTo("Probation");
        verify(notifications).notifyByEmail(eq("manager@example.test"), any(), contains("sent back"), contains("October"), anyString(), anyString());
        assertThatThrownBy(() -> service.sendBack(7L, "Again.", "hr")).hasMessageContaining("no manager's form");
    }

    @Test
    @DisplayName("HR cannot send a form back when no Manager login is named above the person any more: they decide it themselves")
    void cannotSendBackToNobody() {
        Employee e = onProbation(1, TODAY.plusDays(2));
        ProbationReview r = submitted(e, "CONFIRM", null);
        e.setReportingManager("someone-who-left@example.test");

        assertThatThrownBy(() -> service.sendBack(7L, "Look again.", "hr")).hasMessageContaining("decide the review yourself");
        assertThat(r.getStatus()).isEqualTo(Status.WITH_HR);
    }

    @Test
    @DisplayName("HR has the final word: deciding differently from the manager is allowed and says what the manager had recommended")
    void hrDecidesDifferently() {
        Employee e = onProbation(1, TODAY.plusDays(2));
        ProbationReview r = submitted(e, "EXTEND", 2);

        decide("CONFIRM", null, null);

        assertThat(r.getStatus()).isEqualTo(Status.CONFIRMED);
        assertThat(e.getStatus()).isEqualTo("Active");
        assertThat(r.getDecidedBy()).isEqualTo("hr");
        assertThat(r.getHrNote()).contains("HR decided differently").contains("extending probation by 2 months");
    }

    @Test
    @DisplayName("HR can fill a form in themselves while it is still with the manager, and agreeing with the manager adds no note")
    void hrFillsItInThemselves() {
        Employee e = onProbation(1, TODAY.plusDays(2));
        ProbationReview r = withManager(e);

        decide("CONFIRM", null, null);

        assertThat(r.getStatus()).isEqualTo(Status.CONFIRMED);
        assertThat(r.getHrNote()).isNull();

        Employee agreed = onProbation(5, TODAY.plusDays(2));
        ProbationReview same = submitted(agreed, "CONFIRM", null);
        decide("CONFIRM", null, null);
        assertThat(same.getHrNote()).isNull();
        assertThat(same.getStatus()).isEqualTo(Status.CONFIRMED);
    }

    @Test
    @DisplayName("a probation that ran out stays open until decided; a decided end date is not reopened")
    void oneReviewPerEndDate() {
        Employee overdue = onProbation(1, TODAY.minusDays(40));
        when(employees.findAll()).thenReturn(List.of(overdue));
        ProbationReview decided = new ProbationReview();
        decided.setProbationEnd(overdue.getProbationEndDate());
        decided.setStatus(Status.CONFIRMED);
        when(reviews.findByEmployeeRef(1L)).thenReturn(List.of(decided));

        assertThat(service.openDue(TODAY)).isZero();
        verifyNoInteractions(email);
    }

    @Test
    @DisplayName("HR's form needs ratings from 1 to 5, a comment, a decision and a length for an extension")
    void formIsValidated() {
        Employee e = onProbation(1, TODAY.plusDays(5));
        ProbationReview r = waiting(e);

        assertThatThrownBy(() -> service.decide(7L, form(6, "ok", "CONFIRM", null), null, ProbationReviewService.Ending.AS_SAVED, "hr", TODAY))
                .hasMessageContaining("1 to 5");
        assertThatThrownBy(() -> service.decide(7L, form(3, " ", "CONFIRM", null), null, ProbationReviewService.Ending.AS_SAVED, "hr", TODAY))
                .hasMessageContaining("comment");
        assertThatThrownBy(() -> decide("EXTEND", 4, null)).hasMessageContaining("1, 2 or 3");
        assertThatThrownBy(() -> decide("PROMOTE", null, null)).hasMessageContaining("recommendation");
        assertThat(r.getStatus()).isEqualTo(Status.WITH_HR);
        assertThat(e.getStatus()).isEqualTo("Probation");
    }

    @Test
    @DisplayName("HR confirming is what makes them Active, in one step, and it cannot be decided twice")
    void confirm() {
        Employee e = onProbation(1, TODAY.plusDays(2));
        ProbationReview r = waiting(e);

        decide("CONFIRM", null, null);

        assertThat(e.getStatus()).isEqualTo("Active");
        assertThat(e.isProbationPending()).isFalse();
        assertThat(r.getStatus()).isEqualTo(Status.CONFIRMED);
        assertThat(r.getDecidedBy()).isEqualTo("hr");
        assertThatThrownBy(() -> decide("CONFIRM", null, null)).hasMessageContaining("already been decided");
        // the e-mail in Settings is told once, after the decision is saved (and only if it is switched on there)
        verify(events, org.mockito.Mockito.times(1)).publishEvent(
                new ProbationOutcomeEvent(ProbationOutcomeEvent.Outcome.CONFIRMED, e.getEmployeeId(), TODAY, null, null));
    }

    @Test
    @DisplayName("an extension decided late runs from today, not from a date already past")
    void extendAfterTheEndDate() {
        Employee e = onProbation(1, TODAY.minusDays(90));
        ProbationReview r = waiting(e);

        decide("EXTEND", 1, null);

        assertThat(e.getProbationEndDate()).isEqualTo(TODAY.plusMonths(1));
        assertThat(e.getStatus()).isEqualTo("Probation");
        assertThat(r.getStatus()).isEqualTo(Status.EXTENDED);
        verify(events).publishEvent(new ProbationOutcomeEvent(ProbationOutcomeEvent.Outcome.EXTENDED, e.getEmployeeId(), TODAY, 1,
                TODAY.plusMonths(1)));
    }

    @Test
    @DisplayName("ending employment needs a last working day, puts them on notice and has them e-mailed that date")
    void terminate() {
        Employee e = onProbation(1, TODAY.plusDays(2));
        ProbationReview r = waiting(e);

        assertThatThrownBy(() -> decide("TERMINATE", null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("last working day");

        decide("TERMINATE", null, TODAY.plusDays(30));

        assertThat(e.getStatus()).isEqualTo("Notice Period");
        assertThat(e.getLastWorkingDay()).isEqualTo(TODAY.plusDays(30));
        verify(notifications, never()).notifyByEmail(eq(e.getEmail()), any(), anyString(), anyString(), anyString(), any());
        verify(events).publishEvent(new EmploymentEndedEvent(e.getEmail(), null, e.getName(), TODAY.plusDays(30), null, null));
        verify(events, never()).publishEvent(org.mockito.ArgumentMatchers.any(ProbationOutcomeEvent.class));

        when(reviews.findAll()).thenReturn(List.of(r));
        service.closeLeavers(TODAY.plusDays(30));
        assertThat(e.getStatus()).isEqualTo("Notice Period");
        service.closeLeavers(TODAY.plusDays(31));
        assertThat(e.getStatus()).isEqualTo("Terminated");
    }
}
