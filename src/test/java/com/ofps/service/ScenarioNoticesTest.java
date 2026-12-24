package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.EmailOutbox.MailType;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The e-mails to a person about their own pay, role and documents: off until switched on, then to the right person, worded as saved. */
class ScenarioNoticesTest {

    private final AutomatedEmailsFixture fx = new AutomatedEmailsFixture();
    private final EmailService mail = mock(EmailService.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final ScenarioNotices notices = new ScenarioNotices();
    private final Employee asha = new Employee();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(notices, "automated", fx.emails);
        ReflectionTestUtils.setField(notices, "emailService", mail);
        ReflectionTestUtils.setField(notices, "employees", employees);
        asha.setEmployeeId("EMP-1");
        asha.setName("Asha");
        asha.setEmail("asha@oryfolks.com");
        asha.setPersonalEmail("asha@home.test");
        asha.setDesignation("Developer");
        when(employees.findByEmployeeId("EMP-1")).thenReturn(Optional.of(asha));
    }

    private void on(EmailScenario s) {
        fx.emails.save(s, s.defaultSubject(), s.defaultBody(), true, "admin");
    }

    private CompensationRequest request(CompensationRequest.Kind kind) {
        CompensationRequest r = new CompensationRequest();
        r.setId(7L);
        r.setKind(kind);
        r.setEmployeeId("EMP-1");
        r.setEmployeeName("Asha");
        r.setEffectiveFrom(LocalDate.of(2026, 12, 21));      // the cycle that pays January 2027
        r.setOldAnnualCtc(new BigDecimal("600000"));
        r.setNewAnnualCtc(new BigDecimal("720000"));
        r.setAmount(new BigDecimal("15000"));
        return r;
    }

    private String[] sentTo(String address, MailType type) {
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(mail).sendScenarioMail(eq(type), eq(address), subject.capture(), body.capture());
        return new String[]{subject.getValue(), body.getValue()};
    }

    @Test
    @DisplayName("nothing is sent while a notice is off, whoever decides")
    void offByDefault() {
        notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, request(CompensationRequest.Kind.INCREMENT)));
        notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, request(CompensationRequest.Kind.BONUS)));
        notices.onProbation(new ProbationOutcomeEvent(ProbationOutcomeEvent.Outcome.CONFIRMED, "EMP-1", LocalDate.of(2026, 12, 15), null, null));
        notices.onDocument(new DocumentIssuedEvent("EMP-1", "FORM_16"));
        notices.onDocument(new DocumentIssuedEvent("EMP-1", "SETTLEMENT_LETTER"));
        verifyNoInteractions(mail);
    }

    @Test
    @DisplayName("a decision other than an approval tells nobody")
    void onlyApprovals() {
        on(EmailScenario.SALARY_REVISION);
        for (CompensationNotice.Type t : new CompensationNotice.Type[]{CompensationNotice.Type.NEEDS_DECISION,
                CompensationNotice.Type.REJECTED, CompensationNotice.Type.WITHDRAWN}) {
            notices.onCompensation(new CompensationNotice(t, request(CompensationRequest.Kind.INCREMENT)));
        }
        verifyNoInteractions(mail);
    }

    @Test
    @DisplayName("an approved raise is e-mailed to the person at their work address, with the pay month it starts and no figures")
    void raise() {
        on(EmailScenario.SALARY_REVISION);
        notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, request(CompensationRequest.Kind.INCREMENT)));

        String[] m = sentTo("asha@oryfolks.com", MailType.SALARY_REVISION);
        assertThat(m[0]).isEqualTo("OryFolks: your salary has been revised");
        assertThat(m[1]).contains("Hello Asha,").contains("starting with your January 2027 pay").contains("Your role: Developer")
                .doesNotContain("720000").doesNotContain("7,20,000").doesNotContain("{{").doesNotContain("null");
        verify(mail, never()).sendScenarioMail(any(), eq("asha@home.test"), anyString(), anyString());
    }

    @Test
    @DisplayName("the figure is in the e-mail only when the wording asks for it")
    void raiseWithFigure() {
        EmailScenario s = EmailScenario.SALARY_REVISION;
        fx.emails.save(s, s.defaultSubject(), s.defaultBody() + "\nNew annual CTC: {{New_Annual_CTC}}", true, "admin");
        notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, request(CompensationRequest.Kind.INCREMENT)));
        assertThat(sentTo("asha@oryfolks.com", MailType.SALARY_REVISION)[1]).contains("New annual CTC: ₹7,20,000");
    }

    @Test
    @DisplayName("an intern's move to Full-Time has its own e-mail, with the new role and probation")
    void conversion() {
        on(EmailScenario.INTERN_CONVERSION);
        on(EmailScenario.SALARY_REVISION);
        CompensationRequest r = request(CompensationRequest.Kind.INCREMENT);
        r.setPayType(CompensationStructure.INTERN_CONVERSION);
        r.setOldDesignation("Intern");
        r.setNewDesignation("Associate Engineer");
        r.setProbationMonths(3);
        notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, r));

        String[] m = sentTo("asha@oryfolks.com", MailType.INTERN_CONVERSION);
        assertThat(m[1]).contains("as Associate Engineer").contains("January 2027 pay").contains("Full-Time role: 3 months.");
        verify(mail, never()).sendScenarioMail(eq(MailType.SALARY_REVISION), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("no probation after the move says none")
    void conversionWithoutProbation() {
        on(EmailScenario.INTERN_CONVERSION);
        CompensationRequest r = request(CompensationRequest.Kind.INCREMENT);
        r.setPayType(CompensationStructure.INTERN_CONVERSION);
        r.setProbationMonths(0);
        notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, r));
        assertThat(sentTo("asha@oryfolks.com", MailType.INTERN_CONVERSION)[1]).contains("Full-Time role: none.");
    }

    @Test
    @DisplayName("a bonus, arrears or allowance is one e-mail that names which, and the month it is paid with")
    void payout() {
        on(EmailScenario.PAYOUT);
        notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, request(CompensationRequest.Kind.PERFORMANCE_ALLOWANCE)));
        String[] m = sentTo("asha@oryfolks.com", MailType.PAYOUT_NOTICE);
        assertThat(m[1]).contains("Type: performance allowance").contains("Paid with: your January 2027 pay").doesNotContain("15,000");
        notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, request(CompensationRequest.Kind.ARREARS)));
        verify(mail, times(2)).sendScenarioMail(eq(MailType.PAYOUT_NOTICE), eq("asha@oryfolks.com"), anyString(), anyString());
    }

    @Test
    @DisplayName("a person with no work e-mail, or one who is not found, is skipped quietly")
    void nobodyToTell() {
        on(EmailScenario.PAYOUT);
        asha.setEmail(" ");
        notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, request(CompensationRequest.Kind.BONUS)));
        CompensationRequest other = request(CompensationRequest.Kind.BONUS);
        other.setEmployeeId("EMP-404");
        notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, other));
        verifyNoInteractions(mail);
    }

    @Test
    @DisplayName("a send that fails never throws back into the decision that caused it")
    void failureIsContained() {
        on(EmailScenario.PAYOUT);
        org.mockito.Mockito.doThrow(new RuntimeException("smtp down")).when(mail).sendScenarioMail(any(), anyString(), anyString(), anyString());
        notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, request(CompensationRequest.Kind.BONUS)));
        verify(mail).sendScenarioMail(any(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("a confirmed probation and an extended one are two different e-mails")
    void probation() {
        on(EmailScenario.PROBATION_CONFIRMED);
        on(EmailScenario.PROBATION_EXTENDED);
        notices.onProbation(new ProbationOutcomeEvent(ProbationOutcomeEvent.Outcome.CONFIRMED, "EMP-1", LocalDate.of(2026, 12, 15), null, null));
        String[] confirmed = sentTo("asha@oryfolks.com", MailType.PROBATION_OUTCOME);
        assertThat(confirmed[0]).isEqualTo("OryFolks: your probation is complete");
        assertThat(confirmed[1]).contains("Your role: Developer").contains("Confirmed on: 15 December 2026").doesNotContain("{{");

        org.mockito.Mockito.clearInvocations(mail);
        notices.onProbation(new ProbationOutcomeEvent(ProbationOutcomeEvent.Outcome.EXTENDED, "EMP-1", LocalDate.of(2026, 12, 15), 2,
                LocalDate.of(2027, 3, 15)));
        String[] extended = sentTo("asha@oryfolks.com", MailType.PROBATION_OUTCOME);
        assertThat(extended[0]).isEqualTo("OryFolks: your probation has been extended");
        assertThat(extended[1]).contains("extended by 2 months").contains("ends on 15 March 2027");
    }

    @Test
    @DisplayName("one month is not 'months'")
    void oneMonth() {
        on(EmailScenario.PROBATION_EXTENDED);
        notices.onProbation(new ProbationOutcomeEvent(ProbationOutcomeEvent.Outcome.EXTENDED, "EMP-1", LocalDate.of(2026, 12, 15), 1,
                LocalDate.of(2027, 1, 15)));
        assertThat(sentTo("asha@oryfolks.com", MailType.PROBATION_OUTCOME)[1]).contains("extended by 1 month.");
    }

    @Test
    @DisplayName("the settlement statement goes to the work and the personal address, since the work mailbox may be closed")
    void settlement() {
        on(EmailScenario.FNF_SETTLEMENT);
        asha.setLastWorkingDay(LocalDate.of(2026, 12, 31));
        notices.onDocument(new DocumentIssuedEvent("EMP-1", "SETTLEMENT_LETTER"));

        assertThat(sentTo("asha@oryfolks.com", MailType.FNF_STATEMENT)[1]).contains("Last working day: 31 December 2026")
                .contains("Documents from HR");
        sentTo("asha@home.test", MailType.FNF_STATEMENT);
    }

    @Test
    @DisplayName("Form 16 goes to the work address only; a relieving letter also to the personal one")
    void documents() {
        on(EmailScenario.DOCUMENT_ISSUED);
        notices.onDocument(new DocumentIssuedEvent("EMP-1", "FORM_16"));
        assertThat(sentTo("asha@oryfolks.com", MailType.DOCUMENT_ISSUED)[1]).contains("a document for you: Form 16.");
        verify(mail, never()).sendScenarioMail(any(), eq("asha@home.test"), anyString(), anyString());

        org.mockito.Mockito.clearInvocations(mail);
        notices.onDocument(new DocumentIssuedEvent("EMP-1", "RELIEVING_LETTER"));
        assertThat(sentTo("asha@home.test", MailType.DOCUMENT_ISSUED)[1]).contains("Relieving letter");
        sentTo("asha@oryfolks.com", MailType.DOCUMENT_ISSUED);
    }

    @Test
    @DisplayName("a settlement letter does not also send the general document e-mail")
    void settlementIsNotAlsoADocument() {
        on(EmailScenario.DOCUMENT_ISSUED);
        notices.onDocument(new DocumentIssuedEvent("EMP-1", "SETTLEMENT_LETTER"));
        verifyNoInteractions(mail);
    }

    @org.junit.jupiter.api.AfterEach
    void backToTheDefaultCycle() {
        PayPeriodCalculator.useSchedule(PayCycleSchedule.DEFAULT);
    }

    @Test
    @DisplayName("the pay month an e-mail names follows the cycle the Admin chose: 26th-to-25th and last-working-day cycles name the month the payroll pays")
    void monthNamedFollowsTheCycleInForce() {
        java.time.format.DateTimeFormatter month = java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", java.util.Locale.ENGLISH);
        java.time.YearMonth jan = java.time.YearMonth.of(2027, 1);
        for (PayCycleRule rule : new PayCycleRule[]{PayCycleRule.DAY_20, PayCycleRule.DAY_25, PayCycleRule.LAST_WORKING_DAY}) {
            PayPeriodCalculator.useSchedule(new PayCycleSchedule(java.util.Map.of(jan, rule)));
            on(EmailScenario.SALARY_REVISION);
            on(EmailScenario.PAYOUT);
            for (java.time.YearMonth m = jan; m.isBefore(jan.plusMonths(24)); m = m.plusMonths(1)) {
                org.mockito.Mockito.reset(mail);
                LocalDate cycleStart = PayPeriodCalculator.cycleStartOf(m.getMonthValue(), m.getYear());
                CompensationRequest raise = request(CompensationRequest.Kind.INCREMENT);
                raise.setEffectiveFrom(cycleStart);
                CompensationRequest bonus = request(CompensationRequest.Kind.BONUS);
                bonus.setEffectiveFrom(cycleStart);

                notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, raise));
                notices.onCompensation(new CompensationNotice(CompensationNotice.Type.APPROVED, bonus));

                String expected = m.format(month);
                assertThat(sentTo("asha@oryfolks.com", MailType.SALARY_REVISION)[1])
                        .as("%s, pay month %s (cycle starts %s)", rule, m, cycleStart)
                        .contains("starting with your " + expected + " pay");
                assertThat(sentTo("asha@oryfolks.com", MailType.PAYOUT_NOTICE)[1])
                        .as("%s, pay month %s (cycle starts %s)", rule, m, cycleStart)
                        .contains("Paid with: your " + expected + " pay");
            }
        }
    }
}
