package com.ofps.service;

/** A wrongly typed salary was corrected: a pay run already calculated for this person must be worked out again. */
public record PayCorrectedEvent(String employeeId, String actor) {}
