package com.ofps.service;

import java.time.LocalDate;

/**
 * HR decided a probation review in the person's favour or gave them more time. {@link ScenarioNotices} e-mails them (when that notice
 * is switched on in Settings) once the decision is saved. A termination has its own event ({@link EmploymentEndedEvent}).
 */
public record ProbationOutcomeEvent(Outcome outcome, String employeeId, LocalDate decidedOn, Integer extendMonths,
                                    LocalDate newProbationEnd) {

    public enum Outcome { CONFIRMED, EXTENDED }
}
