package com.ofps.controller;

import com.ofps.common.Money;
import com.ofps.model.CompensationRequest;
import com.ofps.service.CompensationStructure;
import com.ofps.service.PayPeriodCalculator;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The JSON shape of a {@link CompensationRequest} on the manager and HR screens. Money crosses as strings and timestamps as
 * zoned instants (JacksonConfig), so this only has to choose the fields.
 */
final class CompensationRequestView {

    private CompensationRequestView() {}

    static Map<String, Object> of(CompensationRequest r) {
        return of(r, null, null);
    }

    /**
     * @param types the pay structure by code, to name the request's pay type; without it the type is named after its kind
     */
    static Map<String, Object> of(CompensationRequest r, Map<String, CompensationStructure.PayType> types) {
        return of(r, null, types);
    }

    static Map<String, Object> of(CompensationRequest r, java.util.List<CompensationRequest> arrears) {
        return of(r, arrears, null);
    }

    static Map<String, Object> of(CompensationRequest r, java.util.List<CompensationRequest> arrears,
                                  Map<String, CompensationStructure.PayType> types) {
        Map<String, Object> m = base(r, types);
        if (arrears != null && !arrears.isEmpty()) {
            m.put("arrears", arrears.stream().map(a -> {
                Map<String, Object> x = new LinkedHashMap<>();
                x.put("id", a.getId());
                x.put("amount", a.getAmount());
                x.put("payMonth", PayPeriodCalculator.payMonthLabel(a.getEffectiveFrom()));
                x.put("status", a.getStatus());
                return x;
            }).toList());
        }
        return m;
    }

    private static Map<String, Object> base(CompensationRequest r, Map<String, CompensationStructure.PayType> types) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("kind", r.getKind());
        m.put("kindLabel", r.getKind().label());
        String code = CompensationStructure.codeOf(r);
        CompensationStructure.PayType type = types == null ? null : types.get(code);
        m.put("payType", code);
        m.put("payTypeLabel", type != null ? type.label() : r.getKind().label());
        m.put("employeeId", r.getEmployeeId());
        m.put("employeeName", r.getEmployeeName());
        m.put("department", r.getDepartment());
        m.put("effectiveFrom", r.getEffectiveFrom());
        m.put("payMonth", PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom()));
        m.put("reason", r.getReason());
        m.put("source", r.getSource());
        m.put("sourceRequestId", r.getSourceRequestId());
        m.put("status", r.getStatus());
        m.put("requestedBy", r.getCreatedBy());
        m.put("createdAt", r.getCreatedAt());
        // the pay months an arrears request is about (the raise's months, or the one skipped month)
        if (r.getRelatesFrom() != null) m.put("relatesFrom", PayPeriodCalculator.payMonthLabel(r.getRelatesFrom()));
        if (r.getRelatesTo() != null) m.put("relatesTo", PayPeriodCalculator.payMonthLabel(r.getRelatesTo()));
        m.put("reviewedBy", r.getReviewedBy());
        m.put("reviewedAt", r.getReviewedAt());
        m.put("reviewNote", r.getReviewNote());
        m.put("appliedAt", r.getAppliedAt());
        // an approved raise that HR took back: who, when and why (null for everything else)
        m.put("revokedBy", r.getRevokedBy());
        m.put("revokedAt", r.getRevokedAt());
        m.put("revokeReason", r.getRevokeReason());
        if (r.getKind() == CompensationRequest.Kind.INCREMENT) {
            m.put("oldAnnualCtc", r.getOldAnnualCtc());
            m.put("newAnnualCtc", r.getNewAnnualCtc());
            m.put("incrementPct", percentUp(r.getOldAnnualCtc(), r.getNewAnnualCtc()));
            // what the raise adds to one month's gross
            m.put("monthlyIncrease", r.getOldMonthlyGross() != null && r.getNewMonthlyGross() != null
                    ? Money.sub(r.getNewMonthlyGross(), r.getOldMonthlyGross())
                    : Money.of(r.getNewAnnualCtc().subtract(r.getOldAnnualCtc()).divide(BigDecimal.valueOf(12), Money.MC)));
            if (r.isConversion()) {
                m.put("conversion", true);
                m.put("oldDesignation", r.getOldDesignation());
                m.put("newDesignation", r.getNewDesignation());
                m.put("oldMonthlyGross", r.getOldMonthlyGross());
                m.put("newMonthlyGross", r.getNewMonthlyGross());
                m.put("probationMonths", r.getProbationMonths());
            }
        } else {
            m.put("amount", r.getAmount());
            m.put("appliedRunId", r.getAppliedRunId());
        }
        return m;
    }

    /**
     * For an approved payment still waiting for its run: the state of that run, and whether the month has closed without taking
     * it ({@code missed}: the run was signed off without it, or never existed and the month has passed). For a payment still
     * waiting for HR the same flag means nobody decided it in time: HR can no longer approve it, it only holds a place in the year
     * until it is cancelled or rejected. Nothing is added to a request in any other state, nor to a raise (a raise back-dated into
     * a closed month is still approved, and pays the difference as arrears).
     */
    static Map<String, Object> withQueueState(Map<String, Object> view, CompensationRequest r,
                                              com.ofps.model.PayrollRun run, boolean monthStillOpen) {
        if (!r.getKind().isAdjustment()) return view;
        if (r.getStatus() == CompensationRequest.Status.APPROVED) {
            view.put("runStatus", run != null && run.getStatus() != null ? run.getStatus().name() : null);
            view.put("missed", !monthStillOpen);
        } else if (r.getStatus() == CompensationRequest.Status.PENDING) {
            view.put("missed", !monthStillOpen);
        }
        return view;
    }

    /** (new - old) / old as a percentage string with two decimals, "20.00". */
    static String percentUp(BigDecimal old, BigDecimal now) {
        if (old == null || now == null || old.signum() == 0) return null;
        return now.subtract(old).multiply(BigDecimal.valueOf(100)).divide(old, 2, RoundingMode.HALF_UP).toPlainString();
    }
}
