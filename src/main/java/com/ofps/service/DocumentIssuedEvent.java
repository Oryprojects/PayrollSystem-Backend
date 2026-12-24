package com.ofps.service;

/** HR added a document to a person's profile ({@code documentType} as stored, for example SETTLEMENT_LETTER). */
public record DocumentIssuedEvent(String employeeId, String documentType) {
}
