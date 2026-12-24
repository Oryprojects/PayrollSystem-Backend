package com.ofps.service;

import java.time.LocalDate;

/**
 * A person has just been let go: HR approved ending their probation, or an Admin changed their record to Terminated on the
 * edit screen. {@link TerminationNotice} e-mails them once the change is saved. A bulk upload raises none.
 * {@code assetHandover} and {@code fnfTimeline} are what was on the preview; null means the wording saved in Settings.
 * No reason travels with it.
 */
public record EmploymentEndedEvent(String email, String personalEmail, String name, LocalDate lastWorkingDay,
                                   String assetHandover, String fnfTimeline) {
}
