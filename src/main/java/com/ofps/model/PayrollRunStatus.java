package com.ofps.model;

/**
 * Payroll run FSM — 9 states (docs/REDESIGN.md §2, authoritative). A previous version of
 * this docstring said "exactly 8 states" and omitted ATTENDANCE_REVIEW from the diagram —
 * that was documentation drift (see REDESIGN.md §2's own note about this), corrected here
 * 2026-08-21 to match the enum below, which was always correct.
 *
 * <pre>
 * DRAFT ─► ATTENDANCE_REVIEW ─► ATTENDANCE_LOCKED ─► PROCESSING ─► COMPUTED ─► MANAGER_REVIEW ─► APPROVED
 *                                                                       ▲            │                │
 *                                                                       └── (reject) ┘                ▼
 *                                                                                   PAYMENT_INITIATED ─► PAID
 * </pre>
 *
 * PAID is terminal and immutable. Old 11-state values are remapped by migration V23.
 */
public enum PayrollRunStatus {
    DRAFT,
    ATTENDANCE_REVIEW,
    ATTENDANCE_LOCKED,
    PROCESSING,
    COMPUTED,
    MANAGER_REVIEW,
    APPROVED,
    PAYMENT_INITIATED,
    PAID
}
