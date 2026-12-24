package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.ProbationReview;
import com.ofps.model.ProbationReview.Status;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.ProbationReviewRepository;
import com.ofps.security.AuthorizationService;
import com.ofps.service.ProbationReviewService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Who sees which probation review, and who may file the manager's form (owner, 2026-12-15). */
class ProbationReviewControllerTest {

    private static final LocalDate TODAY = LocalDate.now();

    private final ProbationReviewService service = mock(ProbationReviewService.class);
    private final ProbationReviewRepository reviews = mock(ProbationReviewRepository.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final AuthorizationService authz = mock(AuthorizationService.class);
    private final Authentication auth = mock(Authentication.class);
    private final ProbationReviewController controller = new ProbationReviewController();

    private final Employee mine = person(1, "Mina", "manager@example.test");
    private final Employee theirs = person(2, "Theo", "other.manager@example.test");
    private final Employee noManager = person(3, "Nora", null);
    private final Employee hrSelf = person(4, "Hari", "manager@example.test");

    @BeforeEach
    void wire() {
        ReflectionTestUtils.setField(controller, "service", service);
        ReflectionTestUtils.setField(controller, "reviews", reviews);
        ReflectionTestUtils.setField(controller, "employeeRepository", employees);
        ReflectionTestUtils.setField(controller, "authz", authz);
        when(auth.getName()).thenReturn("caller");
        when(employees.findAll()).thenReturn(List.of(mine, theirs, noManager, hrSelf));
        for (Employee e : List.of(mine, theirs, noManager, hrSelf)) when(employees.findById(e.getId())).thenReturn(Optional.of(e));
    }

    private static Employee person(long id, String name, String manager) {
        Employee e = new Employee();
        e.setId(id);
        e.setEmployeeId("EMP-2026-00" + id);
        e.setName(name);
        e.setStatus("Probation");
        e.setProbationPending(true);
        e.setJoinDate(LocalDate.of(2026, 7, 1));
        e.setProbationEndDate(TODAY.plusDays(5));
        e.setReportingManager(manager);
        return e;
    }

    private static ProbationReview review(long id, Employee e, Status status) {
        ProbationReview r = new ProbationReview();
        r.setId(id);
        r.setEmployeeRef(e.getId());
        r.setProbationEnd(e.getProbationEndDate());
        r.setStatus(status);
        r.setOpenedAt(LocalDateTime.now());
        if (status == Status.WITH_HR && id != 13) {
            r.setRecommendation(ProbationReview.Recommendation.CONFIRM);
            r.setComments("Good.");
        }
        if (status == Status.CONFIRMED) r.setDecidedAt(LocalDateTime.now().minusDays(3));
        return r;
    }

    /** The caller is a Manager login, and only {@link #mine} names them as their Reporting Manager. */
    private void callerIsManager() {
        when(authz.hasAnyRole(auth, "HR")).thenReturn(false);
        Predicate<Employee> isMyReport = e -> e == mine;
        when(authz.reportingManagerTest(auth)).thenReturn(isMyReport);
    }

    private void callerIsHr() {
        when(authz.hasAnyRole(auth, "HR")).thenReturn(true);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> data, String key) {
        return (List<Map<String, Object>>) data.get(key);
    }

    private Map<String, Object> list() {
        return controller.list(auth).getBody().getData();
    }

    @Test
    @DisplayName("a manager sees only their own reports' reviews, split into what to fill in, what waits for HR and what was decided")
    void managerSeesOnlyTheirOwnReports() {
        callerIsManager();
        when(reviews.findAllByOrderByProbationEndAsc()).thenReturn(List.of(
                review(11, mine, Status.WITH_MANAGER), review(12, theirs, Status.WITH_MANAGER),
                review(13, noManager, Status.WITH_HR), review(14, theirs, Status.CONFIRMED),
                review(15, mine, Status.CONFIRMED), review(16, mine, Status.WITH_HR)));

        Map<String, Object> data = list();

        assertThat(data.get("viewer")).isEqualTo("MANAGER");
        assertThat(rows(data, "toFill")).extracting(m -> m.get("id")).containsExactly(11L);
        assertThat(rows(data, "withHr")).extracting(m -> m.get("id")).containsExactly(16L);
        assertThat(rows(data, "decided")).extracting(m -> m.get("id")).containsExactly(15L);
        assertThat(data).doesNotContainKeys("canStart", "toReview", "withManager");   // opening a review early is HR's
    }

    @Test
    @DisplayName("HR sees every open review: manager's form in, still with the manager, their own apart, and who could start one")
    void hrSeesEverything() {
        callerIsHr();
        when(authz.isSelf(auth, hrSelf.getEmployeeId())).thenReturn(true);
        when(reviews.findAllByOrderByProbationEndAsc()).thenReturn(List.of(
                review(11, mine, Status.WITH_MANAGER), review(12, theirs, Status.WITH_HR), review(13, noManager, Status.WITH_HR),
                review(14, hrSelf, Status.WITH_HR)));

        Map<String, Object> data = list();

        assertThat(data.get("viewer")).isEqualTo("HR");
        assertThat(rows(data, "withManager")).extracting(m -> m.get("id")).containsExactly(11L);
        assertThat(rows(data, "toReview")).extracting(m -> m.get("id")).containsExactly(12L, 13L);
        assertThat(rows(data, "forAnotherHr")).extracting(m -> m.get("id")).containsExactly(14L);
        assertThat(rows(data, "canStart")).isEmpty();   // all four already have a review open
        assertThat(data).doesNotContainKeys("toFill", "withHr");
        // the manager's own ratings and comment reach HR
        assertThat(rows(data, "toReview").get(0).get("comments")).isEqualTo("Good.");
    }

    @Test
    @DisplayName("only the person's Reporting Manager files the manager's form; anyone else is refused before anything is saved")
    void evaluateIsForTheReportingManagerOnly() {
        when(reviews.findById(12L)).thenReturn(Optional.of(review(12, theirs, Status.WITH_MANAGER)));
        when(reviews.findById(11L)).thenReturn(Optional.of(review(11, mine, Status.WITH_MANAGER)));
        when(authz.isReportingManagerOf(auth, mine)).thenReturn(true);
        when(authz.isReportingManagerOf(auth, theirs)).thenReturn(false);
        ProbationReviewService.Evaluation form = new ProbationReviewService.Evaluation(4, 4, 4, "Good.", "CONFIRM", null);

        assertThatThrownBy(() -> controller.evaluate(12L, form, auth))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Reporting Manager");
        verify(service, never()).submit(anyLong(), any(), anyString());

        controller.evaluate(11L, form, auth);
        verify(service).submit(11L, form, "caller");
    }

    @Test
    @DisplayName("HR cannot approve, send back or fill in their own probation review")
    void nobodyDecidesTheirOwn() {
        when(reviews.findById(14L)).thenReturn(Optional.of(review(14, hrSelf, Status.WITH_HR)));
        when(authz.isSelf(auth, hrSelf.getEmployeeId())).thenReturn(true);

        assertThatThrownBy(() -> controller.approve(14L, null, auth)).hasMessageContaining("their own");
        assertThatThrownBy(() -> controller.sendBack(14L, new ProbationReviewController.SendBack("Again."), auth))
                .hasMessageContaining("their own");
        assertThatThrownBy(() -> controller.decide(14L,
                new ProbationReviewController.Decision(4, 4, 4, "Fine.", "CONFIRM", null, null, null, null, null), auth))
                .hasMessageContaining("their own");
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("HR approving and sending back reach the service with the caller's name and what HR typed")
    void hrApprovesAndSendsBack() {
        when(reviews.findById(12L)).thenReturn(Optional.of(review(12, theirs, Status.WITH_HR)));
        when(authz.isSelf(auth, theirs.getEmployeeId())).thenReturn(false);

        controller.approve(12L, new ProbationReviewController.Approval(" Welcome. ", null, null, null, null), auth);
        verify(service).approve(org.mockito.ArgumentMatchers.eq(12L), org.mockito.ArgumentMatchers.eq(" Welcome. "),
                org.mockito.ArgumentMatchers.isNull(), any(), org.mockito.ArgumentMatchers.eq("caller"), any());

        controller.sendBack(12L, new ProbationReviewController.SendBack("Add examples."), auth);
        verify(service).sendBack(12L, "Add examples.", "caller");
    }
}
