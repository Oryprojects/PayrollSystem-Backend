package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.common.NoteText;
import com.ofps.model.CompanySettings;
import com.ofps.model.CompensationPayType;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.CompensationPayTypeRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The company's pay structure for compensation: what kinds of raise, bonus, allowance and arrears exist, the least and most each can
 * be, and how many times a year one person can have each (table {@code compensation_pay_types}, V106).
 *
 * <p>Every request names one of these pay types. {@link CompensationRequestService} asks here whether the amount is inside the type's
 * range and counts the person's year against the type's limit. What the table is seeded with is a STARTING structure for an IT
 * company: nothing in it is the company's own decision until Admin has reviewed it in Settings, and the screens say so until then.
 *
 * <p>Read on every use, not cached: a structure Admin has just saved is the one the next request is held to, on any node.
 *
 * <p>Changing it is guarded because it decides what managers can ask for: a reason is required and kept, HR and the other Admins are
 * told ({@link CompensationStructureChange}), and who last changed it, when and why is kept and shown. Every request still needs HR's
 * approval whatever the structure says, so the structure is a set of sensible limits on what is asked, not a way around HR.
 */
@Service
public class CompensationStructure {

    /** What a pay type's least and most are measured in. */
    public enum Basis {
        /** Rupees. */
        RUPEES,
        /** Percent of the person's annual CTC; for an increment, the percentage rise on the current CTC. */
        PERCENT_OF_CTC,
        /** Months of the person's Monthly Gross (see {@code CompensationResolver.rangeBase}): the salary of a skipped month. */
        MONTHS_OF_PAY
    }

    /** What the most a type can be is capped at, by basis: a typing mistake, not a business limit. */
    public static final BigDecimal TOP_PERCENT = new BigDecimal("100");
    public static final BigDecimal TOP_MONTHS = new BigDecimal("12");
    public static final BigDecimal TOP_RUPEES = new BigDecimal("10000000");
    /** The most times a year a type can be limited to: one in each pay month. */
    public static final int MAX_PER_YEAR = 12;

    /** The code of the pay type each kind falls back to when a caller names only the kind (the in-run API, older clients). */
    public static final Map<Kind, String> DEFAULT_TYPE = Map.of(
            Kind.INCREMENT, "ANNUAL_INCREMENT",
            Kind.BONUS, "PERFORMANCE_BONUS",
            Kind.PERFORMANCE_ALLOWANCE, "QUARTERLY_PERFORMANCE_ALLOWANCE",
            Kind.ARREARS, "ARREARS_SKIPPED_SALARY");
    public static final String ARREARS_FROM_RAISE = "ARREARS_INCREMENT";
    public static final String PERFORMANCE_BONUS = "PERFORMANCE_BONUS";
    public static final String ARREARS_SKIPPED_SALARY = "ARREARS_SKIPPED_SALARY";
    /** An intern moved to Full-Time (V110): an increment with its own pay type, no percentage range and no yearly limit. */
    public static final String INTERN_CONVERSION = "INTERN_CONVERSION";

    @Autowired private CompensationPayTypeRepository payTypes;
    @Autowired private CompanySettingsRepository settings;
    @Autowired private AuditLogService auditLogService;
    @Autowired(required = false) private ApplicationEventPublisher events;

    /** One pay type as the rest of the system reads it. */
    public record PayType(String code, Kind kind, String label, Basis basis, BigDecimal min, BigDecimal max, int maxPerYear,
                          boolean manual, String note) {
        /** True when one person can only have this a limited number of times a year. */
        public boolean limited() {
            return maxPerYear > 0;
        }
    }

    /** Who last changed the structure, when, and the reason they gave. */
    public record Change(String by, LocalDateTime at, String reason) {
    }

    /** The structure as it is now. {@code reviewed} is false until Admin has changed it once from Settings: it is still the starting structure. */
    public record Snapshot(List<PayType> types, Change lastChange) {
        public boolean reviewed() {
            return lastChange != null;
        }

        public PayType get(String code) {
            return types.stream().filter(t -> t.code().equals(code)).findFirst().orElse(null);
        }
    }

    /** A change to one pay type: any part left null stays as it is. */
    public record Edit(BigDecimal min, BigDecimal max, Integer maxPerYear) {
    }

    /** The least and most a request can be in rupees for one person. */
    public record Range(BigDecimal low, BigDecimal high) {
    }

    // ── Reading ───────────────────────────────────────────────────────────────

    public Snapshot current() {
        List<PayType> all = payTypes.findAllByOrderBySortOrderAsc().stream().map(CompensationStructure::of).toList();
        CompanySettings row = settings.findFirstByOrderByIdDesc().orElse(null);
        Change last = row == null || row.getCompensationPolicyChangedAt() == null ? null
                : new Change(row.getCompensationPolicyChangedBy(), row.getCompensationPolicyChangedAt(), row.getCompensationPolicyChangeReason());
        return new Snapshot(all, last);
    }

    public List<PayType> all() {
        return current().types();
    }

    /** The pay type with this code. 400 when there is none. */
    public PayType get(String code) {
        if (code != null && !code.isBlank()) {
            return payTypes.findById(code.trim()).map(CompensationStructure::of)
                    .orElseThrow(() -> bad("\"" + code + "\" is not a pay type. Choose one from the list."));
        }
        throw bad("Choose what the request is for.");
    }

    /**
     * The pay type for a request of this kind: the one named, or the kind's default when none is named. A person can only propose a
     * type that is {@code manual}, and it must be of the kind they are making (a raise cannot be filed as a bonus).
     */
    public PayType forRequest(Kind kind, String code) {
        PayType t = code == null || code.isBlank() ? get(DEFAULT_TYPE.get(kind)) : get(code);
        if (t.kind() != kind) {
            throw bad(t.label() + " is not " + (kind == Kind.INCREMENT ? "a raise" : "a " + kind.label().toLowerCase())
                    + ". Choose one from the list for this form.");
        }
        if (!t.manual()) {
            throw bad(t.label() + " is worked out by the system when a raise is approved; it cannot be requested.");
        }
        return t;
    }

    /** The pay type for a one-off payment: it must be a payment (not a raise) that a person may propose. */
    public PayType forAdjustment(String code) {
        PayType t = get(code);
        if (!t.kind().isAdjustment()) {
            throw bad(t.label() + " is a raise. Use the raise form for it.");
        }
        if (!t.manual()) {
            throw bad(t.label() + " is worked out by the system when a raise is approved; it cannot be requested.");
        }
        return t;
    }

    /** What a pay type is called, by code; the kind's own name for a code that is not in the structure (an old row). */
    public String labelOf(String code, Kind fallback) {
        if (code != null && !code.isBlank()) {
            java.util.Optional<CompensationPayType> t = payTypes.findById(code.trim());
            if (t.isPresent()) return t.get().getLabel();
        }
        return fallback.label();
    }

    /** Every pay type's name by code, read once, for a list of requests. */
    public Map<String, String> labels() {
        Map<String, String> out = new LinkedHashMap<>();
        payTypes.findAllByOrderBySortOrderAsc().forEach(t -> out.put(t.getCode(), t.getLabel()));
        return out;
    }

    /** The pay type a request is for: its own, or the one its kind falls back to (a row older than V106 that was not backfilled). */
    public static String codeOf(com.ofps.model.CompensationRequest r) {
        if (r.getPayType() != null && !r.getPayType().isBlank()) return r.getPayType();
        if (r.getKind() == Kind.ARREARS && com.ofps.model.CompensationRequest.SOURCE_INCREMENT.equals(r.getSource())) return ARREARS_FROM_RAISE;
        return DEFAULT_TYPE.get(r.getKind());
    }

    private static PayType of(CompensationPayType t) {
        return new PayType(t.getCode(), t.getKind(), t.getLabel(), Basis.valueOf(t.getBasis()), t.getMinValue(), t.getMaxValue(),
                t.getMaxPerYear(), t.isManual(), t.getNote());
    }

    // ── Is this amount inside the range? ──────────────────────────────────────

    /**
     * The least and most, in rupees, one person can be paid under this type, given their annual CTC (the CTC of the month for an
     * arrears type). For a type measured in rupees it is the type's own range.
     */
    public static Range rangeFor(PayType t, BigDecimal annualCtc) {
        BigDecimal ctc = annualCtc == null ? BigDecimal.ZERO : annualCtc;
        return switch (t.basis()) {
            case RUPEES -> new Range(Money.of(t.min()), Money.of(t.max()));
            case PERCENT_OF_CTC -> new Range(Money.of(ctc.multiply(t.min()).divide(BigDecimal.valueOf(100), Money.MC)),
                    Money.of(ctc.multiply(t.max()).divide(BigDecimal.valueOf(100), Money.MC)));
            case MONTHS_OF_PAY -> {
                BigDecimal monthly = ctc.divide(BigDecimal.valueOf(12), Money.MC);
                yield new Range(Money.of(monthly.multiply(t.min())), Money.of(monthly.multiply(t.max())));
            }
        };
    }

    /**
     * Why {@code amount} is not allowed for this pay type, in a sentence, or null when it is. Only for one-off payments; a raise is
     * judged by {@link #percentProblem}.
     *
     * @param annualCtc the person's annual CTC, needed when the range is a share of it
     * @param who       the person's name, for the message
     */
    public static String amountProblem(PayType t, BigDecimal amount, BigDecimal annualCtc, String who) {
        if (t.basis() != Basis.RUPEES && (annualCtc == null || annualCtc.signum() <= 0)) {
            return who + " has no CTC on record, so the range for a " + t.label().toLowerCase()
                    + " cannot be worked out. Ask HR to set it first.";
        }
        Range r = rangeFor(t, annualCtc);
        if (amount.compareTo(r.low()) < 0) {
            return "₹" + Money.inr(amount) + " is below the least for " + article(t) + " (" + describeRange(t, r, who) + ").";
        }
        if (amount.compareTo(r.high()) > 0) {
            return "₹" + Money.inr(amount) + " is above the most for " + article(t) + " (" + describeRange(t, r, who) + ").";
        }
        return null;
    }

    /** Why a rise from {@code oldCtc} to {@code newCtc} is not allowed for this increment type, or null when it is. A 0 bound means no limit. */
    public static String percentProblem(PayType t, BigDecimal oldCtc, BigDecimal newCtc) {
        BigDecimal rise = newCtc.subtract(oldCtc).multiply(BigDecimal.valueOf(100)).divide(oldCtc, 4, RoundingMode.HALF_UP);
        String shown = rise.stripTrailingZeros().toPlainString() + "%";      // as exact as it was measured: 2.9999% is not "3.00%"
        if (t.min().signum() > 0 && rise.compareTo(t.min()) < 0) {
            return "A raise of " + shown + " is below the least for " + article(t) + " (" + rangeText(t) + ").";
        }
        if (t.max().signum() > 0 && rise.compareTo(t.max()) > 0) {
            return "A raise of " + shown + " is above the most for " + article(t) + " (" + rangeText(t) + ").";
        }
        return null;
    }

    private static String article(PayType t) {
        String l = t.label().toLowerCase();
        return (l.startsWith("a") || l.startsWith("e") || l.startsWith("i") || l.startsWith("o") || l.startsWith("u") ? "an " : "a ") + l;
    }

    private static String describeRange(PayType t, Range r, String who) {
        String rupees = "₹" + Money.inr(r.low()) + " to ₹" + Money.inr(r.high());
        return switch (t.basis()) {
            case RUPEES -> rupees;
            case PERCENT_OF_CTC -> rangeText(t) + ", which is " + rupees + " for " + who;
            case MONTHS_OF_PAY -> rangeText(t) + ", which is " + rupees + " for " + who;
        };
    }

    /** "₹2,000 to ₹25,000", "5% to 20% of annual CTC", "3% to 20% rise" / "any percentage rise", "0.25 to 1 month of pay". */
    public static String rangeText(PayType t) {
        return switch (t.basis()) {
            case RUPEES -> "₹" + Money.inr(t.min()) + " to ₹" + Money.inr(t.max());
            case PERCENT_OF_CTC -> {
                if (t.kind() == Kind.INCREMENT) {
                    boolean hasMin = t.min().signum() > 0;
                    boolean hasMax = t.max().signum() > 0;
                    if (!hasMin && !hasMax) yield "any percentage rise";
                    if (hasMin && !hasMax) yield "at least " + plain(t.min()) + "% rise";
                    if (!hasMin) yield "up to " + plain(t.max()) + "% rise";
                    yield plain(t.min()) + "% to " + plain(t.max()) + "% rise";
                }
                yield plain(t.min()) + "% to " + plain(t.max()) + "% of annual CTC";
            }
            case MONTHS_OF_PAY -> plain(t.min()) + " to " + plain(t.max()) + (t.max().compareTo(BigDecimal.ONE) <= 0 ? " month" : " months") + " of pay";
        };
    }

    /** "once a year", "4 a year" or "no yearly limit". */
    public static String limitText(PayType t) {
        return t.maxPerYear() == 0 ? "no yearly limit" : t.maxPerYear() == 1 ? "once a year" : t.maxPerYear() + " a year";
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    // ── Changing it ───────────────────────────────────────────────────────────

    /**
     * Saves changes to some pay types. Only what is different is written; nothing is written, audited or announced, and no reason is
     * needed, when nothing is. A change needs a reason, which is kept with it, written to the audit log, and sent to HR and the other
     * Admins after the commit.
     *
     * @param edits  by pay type code; a part left null stays as it is
     * @param reason why the structure is being changed: required when something changes
     * @throws ResponseStatusException 400 for an unknown or system-made type, a figure out of range or a missing reason; 409 when the
     *                                 company settings do not exist yet
     */
    @Transactional
    public Snapshot update(String actor, Map<String, Edit> edits, String reason) {
        if (edits == null || edits.isEmpty()) throw bad("Send the pay types to change.");
        Map<String, CompensationPayType> rows = new LinkedHashMap<>();
        payTypes.findAllByOrderBySortOrderAsc().forEach(t -> rows.put(t.getCode(), t));

        Map<CompensationPayType, Edit> changes = new LinkedHashMap<>();
        for (Map.Entry<String, Edit> e : edits.entrySet()) {
            CompensationPayType row = rows.get(e.getKey());
            if (row == null) throw bad("\"" + e.getKey() + "\" is not a pay type.");
            if (!row.isManual()) throw bad(row.getLabel() + " is worked out by the system, so it has no figures to change.");
            Edit edit = e.getValue() == null ? new Edit(null, null, null) : e.getValue();
            BigDecimal min = edit.min() != null ? edit.min() : row.getMinValue();
            BigDecimal max = edit.max() != null ? edit.max() : row.getMaxValue();
            int perYear = edit.maxPerYear() != null ? edit.maxPerYear() : row.getMaxPerYear();
            validate(row, min, max, perYear);
            boolean differs = min.compareTo(row.getMinValue()) != 0 || max.compareTo(row.getMaxValue()) != 0 || perYear != row.getMaxPerYear();
            if (differs) changes.put(row, new Edit(Money.of(min), Money.of(max), perYear));
        }
        CompanySettings settingsRow = settings.findFirstByOrderByIdDesc().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                "The company settings have not been created yet. Open Settings > General and save the company profile first."));
        if (changes.isEmpty()) return current();

        String why = NoteText.limit(reason, "The reason");
        if (why == null || why.isEmpty()) {
            throw bad("Say why: a change to the pay structure needs a reason, and HR is told it with the change.");
        }

        List<String> parts = new ArrayList<>();
        for (Map.Entry<CompensationPayType, Edit> c : changes.entrySet()) {
            CompensationPayType row = c.getKey();
            PayType before = of(row);
            row.setMinValue(c.getValue().min());
            row.setMaxValue(c.getValue().max());
            row.setMaxPerYear(c.getValue().maxPerYear());
            payTypes.save(row);
            parts.add(row.getLabel() + ": " + rangeText(before) + ", " + limitText(before) + " -> " + rangeText(of(row)) + ", " + limitText(of(row)));
        }
        settingsRow.setCompensationPolicyChangedBy(actor);
        settingsRow.setCompensationPolicyChangedAt(LocalDateTime.now());
        settingsRow.setCompensationPolicyChangeReason(why);
        settings.save(settingsRow);

        String summary = String.join("; ", parts);
        auditLogService.log(actor, "COMPENSATION_STRUCTURE_CHANGED", "PAYROLL", "Compensation pay structure changed: " + summary + ". Reason: " + why);
        if (events != null) events.publishEvent(new CompensationStructureChange(actor, summary, why));
        return current();
    }

    /**
     * Admin adopts the structure exactly as it is, as the company's own: the starting structure is a set of assumptions, and until
     * somebody says it is right it is shown as "not reviewed". Nothing about the figures changes. It is a decision all the same, so it
     * needs a reason, is kept (who, when, why), is audited, and tells HR and the other Admins like any change does.
     *
     * @throws ResponseStatusException 400 without a reason; 409 when the company settings do not exist yet
     */
    @Transactional
    public Snapshot confirm(String actor, String reason) {
        CompanySettings settingsRow = settings.findFirstByOrderByIdDesc().orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                "The company settings have not been created yet. Open Settings > General and save the company profile first."));
        String why = NoteText.limit(reason, "The reason");
        if (why == null || why.isEmpty()) {
            throw bad("Say why: confirming the pay structure needs a reason, and HR is told it with the confirmation.");
        }
        settingsRow.setCompensationPolicyChangedBy(actor);
        settingsRow.setCompensationPolicyChangedAt(LocalDateTime.now());
        settingsRow.setCompensationPolicyChangeReason(why);
        settings.save(settingsRow);

        String summary = "no figure changed: the pay structure was confirmed as it is";
        auditLogService.log(actor, "COMPENSATION_STRUCTURE_CONFIRMED", "PAYROLL", "Compensation pay structure confirmed as it is. Reason: " + why);
        if (events != null) events.publishEvent(new CompensationStructureChange(actor, summary, why));
        return current();
    }

    /** The rules the figures of a pay type must meet; the screen checks the same ones before it sends, and the server decides. */
    static void validate(CompensationPayType t, BigDecimal min, BigDecimal max, int perYear) {
        String name = t.getLabel() + ": ";
        boolean isIncrement = t.getKind() == Kind.INCREMENT;
        if (min.signum() < 0) throw bad(name + "the least cannot be negative.");
        if (isIncrement) {
            if (max.signum() < 0) throw bad(name + "the most cannot be negative.");
            if (max.signum() > 0 && max.compareTo(min) < 0) throw bad(name + "the most cannot be less than the least.");
        } else {
            if (max.signum() <= 0) throw bad(name + "the most must be more than 0.");
            if (max.compareTo(min) < 0) throw bad(name + "the most cannot be less than the least.");
        }
        if (min.stripTrailingZeros().scale() > Money.SCALE || max.stripTrailingZeros().scale() > Money.SCALE) {
            throw bad(name + "the figures can have at most 2 decimal places.");
        }
        Basis basis = Basis.valueOf(t.getBasis());
        if (!isIncrement || basis != Basis.PERCENT_OF_CTC) {
            BigDecimal top = basis == Basis.PERCENT_OF_CTC ? TOP_PERCENT : basis == Basis.MONTHS_OF_PAY ? TOP_MONTHS : TOP_RUPEES;
            if (max.compareTo(top) > 0) {
                throw bad(name + "the most cannot be more than " + (basis == Basis.RUPEES ? "₹" + Money.inr(top) : plain(top)
                        + (basis == Basis.PERCENT_OF_CTC ? "%" : " months")) + ".");
            }
        }
        if (perYear < 0 || perYear > MAX_PER_YEAR) {
            throw bad(name + limitRule());
        }
    }

    /** What times a year must be, in words; also what a figure that is not a whole number is told. */
    public static String limitRule() {
        return "times a year must be a whole number from 0 to " + MAX_PER_YEAR + " (0 means no yearly limit).";
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
