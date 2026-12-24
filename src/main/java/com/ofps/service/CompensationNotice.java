package com.ofps.service;

import com.ofps.model.CompensationRequest;

/**
 * Somebody should be told about a compensation request, once the transaction that caused it has committed. Published by
 * {@link CompensationRequestService}, handled by {@link CompensationNotifier}: a notice for a request that was rolled back is never
 * sent, and a notification that cannot be saved can never undo the decision it is about.
 */
public record CompensationNotice(Type type, CompensationRequest request, String actor) {

    /** A notice that needs no name beside it (who decided is on the request itself). */
    public CompensationNotice(Type type, CompensationRequest request) {
        this(type, request, null);
    }

    public enum Type {
        /** It is waiting for HR/Admin: tell HR. */
        NEEDS_DECISION,
        /** HR/Admin approved it: tell whoever asked. */
        APPROVED,
        /** HR/Admin rejected it: tell whoever asked. */
        REJECTED,
        /** The person who asked took back a payment HR had already approved (or removed its line from the run): tell HR. */
        WITHDRAWN
    }
}
