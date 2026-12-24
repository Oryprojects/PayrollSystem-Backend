package com.ofps.service;

import com.ofps.model.CompanySettings;
import com.ofps.model.CompensationPayType;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.CompensationPayTypeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The pay structure: what each kind of pay may be (the least, the most, times a year), how an amount or a raise is checked against it,
 * and how Admin changes it. A change is never silent and never without a reason: HR is told, with the reason, the moment it is made,
 * because nothing waits for HR to confirm it.
 */
class CompensationStructureTest {

    private List<CompensationPayType> rows;
    private CompensationPayTypeRepository repo;
    private CompanySettingsRepository settings;
    private AuditLogService audit;
    private ApplicationEventPublisher events;
    private CompensationStructure structure;
    private CompanySettings settingsRow;

    @BeforeEach
    void setUp() {
        rows = PayStructureFixture.seed();
        repo = PayStructureFixture.repository(rows);
        settings = mock(CompanySettingsRepository.class);
        settingsRow = new CompanySettings();
        settingsRow.setCompanyName("Ory Folks");
        when(settings.findFirstByOrderByIdDesc()).thenReturn(Optional.of(settingsRow));
        audit = mock(AuditLogService.class);
        events = mock(ApplicationEventPublisher.class);
        structure = PayStructureFixture.structure(repo, settings, audit, events);
    }

    private static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    private ResponseStatusException refusal(Runnable call) {
        try {
            call.run();
        } catch (ResponseStatusException e) {
            return e;
        }
        throw new AssertionError("expected a refusal, but the call went through");
    }

    // ═══ reading ═════════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("reading the structure")
    class Reading {

        @Test
        @DisplayName("the types come back in their order, and it is the starting structure until Admin has changed it once")
        void startingStructure() {
            CompensationStructure.Snapshot s = structure.current();

            assertThat(s.types()).extracting(CompensationStructure.PayType::code).containsExactly(
                    "ANNUAL_INCREMENT", "PROMOTION_INCREMENT", "INTERN_CONVERSION", "PERFORMANCE_BONUS", "FESTIVAL_BONUS", "SPOT_AWARD", "REFERRAL_BONUS",
                    "RETENTION_BONUS", "QUARTERLY_PERFORMANCE_ALLOWANCE", "ARREARS_INCREMENT", "ARREARS_SKIPPED_SALARY");
            assertThat(s.reviewed()).as("nobody has changed it: it is still the starting structure").isFalse();
            assertThat(s.lastChange()).isNull();
        }

        @Test
        @DisplayName("once changed, it says who, when and why")
        void reviewed() {
            settingsRow.setCompensationPolicyChangedBy("admin");
            settingsRow.setCompensationPolicyChangedAt(LocalDateTime.of(2026, 11, 3, 10, 0));
            settingsRow.setCompensationPolicyChangeReason("Board decision");

            CompensationStructure.Snapshot s = structure.current();

            assertThat(s.reviewed()).isTrue();
            assertThat(s.lastChange()).isEqualTo(new CompensationStructure.Change("admin", LocalDateTime.of(2026, 11, 3, 10, 0), "Board decision"));
        }

        @Test
        @DisplayName("with no settings row at all it is simply the starting structure")
        void noSettingsRow() {
            when(settings.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());

            assertThat(structure.current().reviewed()).isFalse();
        }

        @Test
        @DisplayName("a pay type is found by its code; an unknown or blank one is a 400 that says what to do")
        void getByCode() {
            assertThat(structure.get("SPOT_AWARD").label()).isEqualTo("Spot award (recognition)");
            assertThat(structure.get(" SPOT_AWARD ").code()).as("spaces around it do not matter").isEqualTo("SPOT_AWARD");
            ResponseStatusException unknown = refusal(() -> structure.get("TIP"));
            assertThat(unknown.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(unknown.getReason()).contains("\"TIP\" is not a pay type");
            assertThat(refusal(() -> structure.get(null)).getReason()).contains("Choose what the request is for");
            assertThat(refusal(() -> structure.get("  ")).getReason()).contains("Choose what the request is for");
        }

        @Test
        @DisplayName("a raise form takes a raise type, a payment form a payment type, and nobody asks for what the system makes")
        void whichTypeForWhichForm() {
            assertThat(structure.forRequest(Kind.INCREMENT, null).code()).as("none named: the kind's default").isEqualTo("ANNUAL_INCREMENT");
            assertThat(structure.forRequest(Kind.BONUS, "").code()).isEqualTo("PERFORMANCE_BONUS");
            assertThat(structure.forRequest(Kind.PERFORMANCE_ALLOWANCE, null).code()).isEqualTo("QUARTERLY_PERFORMANCE_ALLOWANCE");
            assertThat(structure.forRequest(Kind.ARREARS, null).code()).isEqualTo("ARREARS_SKIPPED_SALARY");
            assertThat(structure.forRequest(Kind.INCREMENT, "PROMOTION_INCREMENT").code()).isEqualTo("PROMOTION_INCREMENT");

            assertThat(refusal(() -> structure.forRequest(Kind.INCREMENT, "SPOT_AWARD")).getReason()).contains("is not a raise");
            assertThat(refusal(() -> structure.forRequest(Kind.BONUS, "ANNUAL_INCREMENT")).getReason()).contains("is not a bonus");
            assertThat(refusal(() -> structure.forRequest(Kind.ARREARS, "ARREARS_INCREMENT")).getReason()).contains("worked out by the system");

            assertThat(structure.forAdjustment("SPOT_AWARD").code()).isEqualTo("SPOT_AWARD");
            assertThat(refusal(() -> structure.forAdjustment("ANNUAL_INCREMENT")).getReason()).contains("is a raise");
            assertThat(refusal(() -> structure.forAdjustment("ARREARS_INCREMENT")).getReason()).contains("worked out by the system");
        }

        @Test
        @DisplayName("a pay type is named by its label; one that is gone, or none, falls back to the kind's own name")
        void labels() {
            assertThat(structure.labelOf("FESTIVAL_BONUS", Kind.BONUS)).isEqualTo("Festival bonus (Diwali)");
            assertThat(structure.labelOf("GONE", Kind.BONUS)).isEqualTo("Bonus");
            assertThat(structure.labelOf(null, Kind.PERFORMANCE_ALLOWANCE)).isEqualTo(Kind.PERFORMANCE_ALLOWANCE.label());
            assertThat(structure.labels()).containsEntry("SPOT_AWARD", "Spot award (recognition)").hasSize(11);
        }

        @Test
        @DisplayName("a request's pay type is its own, else the one its kind and source fall back to (rows from before V106)")
        void codeOf() {
            CompensationRequest r = new CompensationRequest();
            r.setKind(Kind.BONUS);
            assertThat(CompensationStructure.codeOf(r)).isEqualTo("PERFORMANCE_BONUS");
            r.setPayType("SPOT_AWARD");
            assertThat(CompensationStructure.codeOf(r)).isEqualTo("SPOT_AWARD");
            r.setPayType("  ");
            assertThat(CompensationStructure.codeOf(r)).as("blank is none").isEqualTo("PERFORMANCE_BONUS");
            r.setKind(Kind.ARREARS);
            r.setSource(CompensationRequest.SOURCE_INCREMENT);
            assertThat(CompensationStructure.codeOf(r)).isEqualTo("ARREARS_INCREMENT");
        }
    }

    // ═══ is this inside the range? ═══════════════════════════════════════════════════════════

    @Nested
    @DisplayName("checking an amount against a pay type")
    class Checking {

        private CompensationStructure.PayType type(String code) {
            return structure.get(code);
        }

        @Test
        @DisplayName("the range of each basis in rupees: as it is, as a share of the CTC, as months of the monthly pay")
        void rangeFor() {
            CompensationStructure.Range rupees = CompensationStructure.rangeFor(type("SPOT_AWARD"), d("720000"));
            assertThat(rupees.low()).isEqualByComparingTo("1000");
            assertThat(rupees.high()).isEqualByComparingTo("10000");

            CompensationStructure.Range percent = CompensationStructure.rangeFor(type("PERFORMANCE_BONUS"), d("720000"));
            assertThat(percent.low()).as("5% of 7,20,000").isEqualByComparingTo("36000");
            assertThat(percent.high()).as("20% of 7,20,000").isEqualByComparingTo("144000");

            CompensationStructure.Range months = CompensationStructure.rangeFor(type("ARREARS_SKIPPED_SALARY"), d("720000"));
            assertThat(months.low()).as("a quarter of 60,000").isEqualByComparingTo("15000");
            assertThat(months.high()).as("a whole month").isEqualByComparingTo("60000");

            assertThat(CompensationStructure.rangeFor(type("PERFORMANCE_BONUS"), null).high()).as("no CTC: nothing to take a share of").isEqualByComparingTo("0");
        }

        @Test
        @DisplayName("an amount inside the range passes; the least and the most pass; a paisa outside does not")
        void amountProblem() {
            CompensationStructure.PayType spot = type("SPOT_AWARD");
            assertThat(CompensationStructure.amountProblem(spot, d("1000"), d("720000"), "Priya")).isNull();
            assertThat(CompensationStructure.amountProblem(spot, d("10000"), d("720000"), "Priya")).isNull();
            assertThat(CompensationStructure.amountProblem(spot, d("999.99"), d("720000"), "Priya")).contains("below the least").contains("₹999.99");
            assertThat(CompensationStructure.amountProblem(spot, d("10000.01"), d("720000"), "Priya")).contains("above the most");
        }

        @Test
        @DisplayName("the message names the pay type and the range, and for a share of CTC or months of pay also what that is for this person")
        void messagesNameTheRange() {
            assertThat(CompensationStructure.amountProblem(type("FESTIVAL_BONUS"), d("30000"), d("720000"), "Priya"))
                    .isEqualTo("₹30,000 is above the most for a festival bonus (diwali) (₹2,000 to ₹25,000).");
            assertThat(CompensationStructure.amountProblem(type("PERFORMANCE_BONUS"), d("1000"), d("720000"), "Priya"))
                    .isEqualTo("₹1,000 is below the least for an annual performance bonus (variable pay) "
                            + "(5% to 20% of annual CTC, which is ₹36,000 to ₹1,44,000 for Priya).");
            assertThat(CompensationStructure.amountProblem(type("ARREARS_SKIPPED_SALARY"), d("70000"), d("720000"), "Priya"))
                    .isEqualTo("₹70,000 is above the most for an arrears: salary of a skipped month "
                            + "(0.25 to 1 month of pay, which is ₹15,000 to ₹60,000 for Priya).");
        }

        @Test
        @DisplayName("a range measured against CTC cannot be checked for someone with none on record, and says so; a rupee range still can")
        void noCtc() {
            assertThat(CompensationStructure.amountProblem(type("PERFORMANCE_BONUS"), d("40000"), BigDecimal.ZERO, "Priya"))
                    .contains("Priya has no CTC on record").contains("annual performance bonus");
            assertThat(CompensationStructure.amountProblem(type("ARREARS_SKIPPED_SALARY"), d("40000"), null, "Priya")).contains("no CTC on record");
            assertThat(CompensationStructure.amountProblem(type("SPOT_AWARD"), d("5000"), null, "Priya")).isNull();
        }

        @Test
        @DisplayName("a raise takes any percentage when uncapped (0 to 0), and enforces configured min/max bounds when Admin sets them")
        void percentProblem() {
            CompensationStructure.PayType uncapped = type("ANNUAL_INCREMENT");
            assertThat(CompensationStructure.percentProblem(uncapped, d("300000"), d("303000"))).as("1%").isNull();
            assertThat(CompensationStructure.percentProblem(uncapped, d("300000"), d("420000"))).as("40%").isNull();
            assertThat(CompensationStructure.percentProblem(uncapped, d("300000"), d("900000"))).as("200%").isNull();

            // When Admin configures explicit min/max bounds (3% to 20%), they are enforced
            row("ANNUAL_INCREMENT").setMinValue(d("3"));
            row("ANNUAL_INCREMENT").setMaxValue(d("20"));
            CompensationStructure.PayType annual = type("ANNUAL_INCREMENT");
            assertThat(CompensationStructure.percentProblem(annual, d("720000"), d("741600"))).as("exactly 3%").isNull();
            assertThat(CompensationStructure.percentProblem(annual, d("720000"), d("864000"))).as("exactly 20%").isNull();
            assertThat(CompensationStructure.percentProblem(annual, d("720000"), d("741599")))
                    .isEqualTo("A raise of 2.9999% is below the least for an annual increment (appraisal) (3% to 20% rise).");
            assertThat(CompensationStructure.percentProblem(annual, d("720000"), d("900000")))
                    .isEqualTo("A raise of 25% is above the most for an annual increment (appraisal) (3% to 20% rise).");
        }

        @Test
        @DisplayName("the range and the times a year in words: rupees, percent of CTC or of the rise, months of pay; once, a number, or no limit")
        void words() {
            assertThat(CompensationStructure.rangeText(type("SPOT_AWARD"))).isEqualTo("₹1,000 to ₹10,000");
            assertThat(CompensationStructure.rangeText(type("PERFORMANCE_BONUS"))).isEqualTo("5% to 20% of annual CTC");
            assertThat(CompensationStructure.rangeText(type("ANNUAL_INCREMENT"))).isEqualTo("any percentage rise");
            row("ANNUAL_INCREMENT").setMinValue(d("3"));
            assertThat(CompensationStructure.rangeText(type("ANNUAL_INCREMENT"))).isEqualTo("at least 3% rise");
            row("ANNUAL_INCREMENT").setMaxValue(d("20"));
            assertThat(CompensationStructure.rangeText(type("ANNUAL_INCREMENT"))).isEqualTo("3% to 20% rise");
            assertThat(CompensationStructure.rangeText(type("ARREARS_SKIPPED_SALARY"))).isEqualTo("0.25 to 1 month of pay");
            row("ARREARS_SKIPPED_SALARY").setMaxValue(d("2.00"));
            assertThat(CompensationStructure.rangeText(type("ARREARS_SKIPPED_SALARY"))).isEqualTo("0.25 to 2 months of pay");

            assertThat(CompensationStructure.limitText(type("ANNUAL_INCREMENT"))).isEqualTo("once a year");
            assertThat(CompensationStructure.limitText(type("SPOT_AWARD"))).isEqualTo("4 a year");
            assertThat(CompensationStructure.limitText(type("ARREARS_INCREMENT"))).isEqualTo("no yearly limit");
        }
    }

    /**
     * The figures the Business Requirements Document gives as a worked example (§13.10), for someone on a CTC of 7,20,000 (60,000 a
     * month). If one of these changes, the document's example is wrong or the rule changed: say which, and change the other.
     */
    @Test
    @DisplayName("BRD §13.10: the range of each pay type for a CTC of 7,20,000, and what is refused just outside it")
    void brdWorkedExample1310() {
        BigDecimal ctc = d("720000");
        java.util.function.Function<String, CompensationStructure.Range> range = code -> CompensationStructure.rangeFor(structure.get(code), ctc);
        assertThat(range.apply("SPOT_AWARD").low()).isEqualByComparingTo("1000");
        assertThat(range.apply("SPOT_AWARD").high()).isEqualByComparingTo("10000");
        assertThat(range.apply("PERFORMANCE_BONUS").low()).isEqualByComparingTo("36000");
        assertThat(range.apply("PERFORMANCE_BONUS").high()).isEqualByComparingTo("144000");
        assertThat(range.apply("ARREARS_SKIPPED_SALARY").low()).isEqualByComparingTo("15000");
        assertThat(range.apply("ARREARS_SKIPPED_SALARY").high()).isEqualByComparingTo("60000");

        assertThat(CompensationStructure.amountProblem(structure.get("SPOT_AWARD"), d("999"), ctc, "Priya")).contains("below the least");
        assertThat(CompensationStructure.amountProblem(structure.get("SPOT_AWARD"), d("10001"), ctc, "Priya")).contains("above the most");
        assertThat(CompensationStructure.amountProblem(structure.get("PERFORMANCE_BONUS"), d("35999"), ctc, "Priya")).contains("below the least");
        assertThat(CompensationStructure.amountProblem(structure.get("PERFORMANCE_BONUS"), d("144001"), ctc, "Priya")).contains("above the most");
        assertThat(CompensationStructure.amountProblem(structure.get("FESTIVAL_BONUS"), d("25001"), ctc, "Priya")).contains("above the most");

        // raises have no percentage cap by default (0 to 0): any positive percentage passes
        assertThat(CompensationStructure.percentProblem(structure.get("ANNUAL_INCREMENT"), ctc, d("727200"))).isNull();
        assertThat(CompensationStructure.percentProblem(structure.get("ANNUAL_INCREMENT"), ctc, d("1008000"))).isNull();
        assertThat(CompensationStructure.percentProblem(structure.get("PROMOTION_INCREMENT"), ctc, d("1440000"))).isNull();

        // times a year, as the screens say them
        assertThat(CompensationStructure.limitText(structure.get("FESTIVAL_BONUS"))).isEqualTo("once a year");
        assertThat(CompensationStructure.limitText(structure.get("SPOT_AWARD"))).isEqualTo("4 a year");
        assertThat(CompensationStructure.limitText(structure.get("REFERRAL_BONUS"))).isEqualTo("6 a year");
        assertThat(CompensationStructure.limitText(structure.get("QUARTERLY_PERFORMANCE_ALLOWANCE"))).isEqualTo("4 a year");
    }

    private CompensationPayType row(String code) {
        return PayStructureFixture.find(rows, code).orElseThrow();
    }

    // ═══ changing it ═════════════════════════════════════════════════════════════════════════

    @Nested
    @DisplayName("Admin changing the structure")
    class Changing {

        private CompensationStructure.Edit edit(String min, String max, Integer perYear) {
            return new CompensationStructure.Edit(min == null ? null : d(min), max == null ? null : d(max), perYear);
        }

        @Test
        @DisplayName("a change is saved with its reason, who and when are kept, it is audited, and HR and the other Admins are told after the commit")
        void aChangeIsGuarded() {
            CompensationStructure.Snapshot after = structure.update("admin",
                    Map.of("SPOT_AWARD", edit("1000", "12000", 6)), "  Board decision, 3 Nov  ");

            assertThat(row("SPOT_AWARD").getMaxValue()).isEqualByComparingTo("12000");
            assertThat(row("SPOT_AWARD").getMaxPerYear()).isEqualTo(6);
            assertThat(row("SPOT_AWARD").getMinValue()).as("a part left as it was").isEqualByComparingTo("1000");
            verify(repo).save(row("SPOT_AWARD"));
            verify(repo, org.mockito.Mockito.times(1)).save(any());

            assertThat(settingsRow.getCompensationPolicyChangedBy()).isEqualTo("admin");
            assertThat(settingsRow.getCompensationPolicyChangedAt()).isNotNull();
            assertThat(settingsRow.getCompensationPolicyChangeReason()).isEqualTo("Board decision, 3 Nov");
            verify(settings).save(settingsRow);
            assertThat(after.reviewed()).isTrue();
            assertThat(after.lastChange().reason()).isEqualTo("Board decision, 3 Nov");

            verify(audit).log(eq("admin"), eq("COMPENSATION_STRUCTURE_CHANGED"), eq("PAYROLL"),
                    contains("Spot award (recognition): ₹1,000 to ₹10,000, 4 a year -> ₹1,000 to ₹12,000, 6 a year. Reason: Board decision, 3 Nov"));
            ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
            verify(events).publishEvent(event.capture());
            assertThat(event.getValue()).isEqualTo(new CompensationStructureChange("admin",
                    "Spot award (recognition): ₹1,000 to ₹10,000, 4 a year -> ₹1,000 to ₹12,000, 6 a year", "Board decision, 3 Nov"));
        }

        @Test
        @DisplayName("only what is different is written: a type sent with the figures it already has is left alone, and named nowhere")
        void onlyTheDifferenceIsWritten() {
            structure.update("admin", Map.of(
                    "SPOT_AWARD", edit("1000", "10000", 4),                 // as it is
                    "REFERRAL_BONUS", edit(null, "60000", null)),           // changed
                    "Referrals are worth more now");

            verify(repo, org.mockito.Mockito.times(1)).save(any());
            verify(audit).log(anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.argThat(
                    (String t) -> t.contains("Referral bonus") && !t.contains("Spot award")));
        }

        @Test
        @DisplayName("a reason is required when something changes, and nothing is saved, audited or announced without one")
        void aReasonIsRequired() {
            for (String reason : new String[]{null, "", "   "}) {
                ResponseStatusException e = refusal(() -> structure.update("admin", Map.of("SPOT_AWARD", edit(null, "12000", null)), reason));
                assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                assertThat(e.getReason()).contains("Say why").contains("HR is told");
            }
            assertThat(row("SPOT_AWARD").getMaxValue()).isEqualByComparingTo("10000");
            verify(repo, never()).save(any());
            verify(settings, never()).save(any());
            verify(audit, never()).log(anyString(), anyString(), anyString(), anyString());
            verify(events, never()).publishEvent(any(Object.class));
        }

        @Test
        @DisplayName("a save that changes nothing needs no reason, and changes, audits and announces nothing")
        void aSaveThatChangesNothing() {
            CompensationStructure.Snapshot after = structure.update("admin", Map.of("SPOT_AWARD", edit("1000", "10000", 4)), null);

            assertThat(after.reviewed()).as("not a review: nothing was decided").isFalse();
            verify(repo, never()).save(any());
            verify(settings, never()).save(any());
            verify(events, never()).publishEvent(any(Object.class));
        }

        @Test
        @DisplayName("the reason is cut off at what a note can hold, as for every other reason in the system")
        void aLongReasonIsRefused() {
            ResponseStatusException e = refusal(() -> structure.update("admin", Map.of("SPOT_AWARD", edit(null, "12000", null)), "x".repeat(501)));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            verify(repo, never()).save(any());
        }

        @Test
        @DisplayName("nothing to change, an unknown type, or a type the system makes itself is a 400")
        void whichTypesCanBeChanged() {
            assertThat(refusal(() -> structure.update("admin", Map.of(), "why")).getReason()).contains("Send the pay types");
            assertThat(refusal(() -> structure.update("admin", null, "why")).getReason()).contains("Send the pay types");
            assertThat(refusal(() -> structure.update("admin", Map.of("TIP", edit(null, "1", null)), "why")).getReason()).contains("\"TIP\" is not a pay type");
            assertThat(refusal(() -> structure.update("admin", Map.of("ARREARS_INCREMENT", edit(null, "1", null)), "why")).getReason())
                    .contains("worked out by the system");
            verify(repo, never()).save(any());
        }

        @Test
        @DisplayName("nothing is saved if one of several changes is not allowed")
        void allOrNothing() {
            java.util.LinkedHashMap<String, CompensationStructure.Edit> edits = new java.util.LinkedHashMap<>();
            edits.put("REFERRAL_BONUS", edit(null, "60000", null));
            edits.put("SPOT_AWARD", edit("5000", "1000", null));              // most below least

            assertThat(refusal(() -> structure.update("admin", edits, "why")).getReason()).contains("the most cannot be less than the least");

            assertThat(row("REFERRAL_BONUS").getMaxValue()).isEqualByComparingTo("50000");
            verify(repo, never()).save(any());
        }

        @Test
        @DisplayName("without a settings row there is nowhere to keep who changed it, so it is refused (409) and nothing is saved")
        void noSettingsRow() {
            when(settings.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());

            ResponseStatusException e = refusal(() -> structure.update("admin", Map.of("SPOT_AWARD", edit(null, "12000", null)), "why"));

            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
            verify(repo, never()).save(any());
        }

        @Test
        @DisplayName("a change is seen by the very next read: the structure is not cached")
        void notCached() {
            assertThat(structure.get("SPOT_AWARD").max()).isEqualByComparingTo("10000");

            structure.update("admin", Map.of("SPOT_AWARD", edit(null, "12000", null)), "why");

            assertThat(structure.get("SPOT_AWARD").max()).isEqualByComparingTo("12000");
        }

        // ── the figures an Admin may set ────────────────────────────────────

        private String refusedWith(String code, String min, String max, Integer perYear) {
            return refusal(() -> structure.update("admin", Map.of(code, edit(min, max, perYear)), "why")).getReason();
        }

        @Test
        @DisplayName("the least cannot be negative, the most must be more than zero and not less than the least")
        void leastAndMost() {
            assertThat(refusedWith("SPOT_AWARD", "-1", null, null)).contains("Spot award (recognition): the least cannot be negative");
            assertThat(refusedWith("SPOT_AWARD", null, "0", null)).contains("the most must be more than 0");
            assertThat(refusedWith("SPOT_AWARD", "20000", null, null)).as("the least above the most that stays").contains("the most cannot be less than the least");
            structure.update("admin", Map.of("SPOT_AWARD", edit("0", "10000", null)), "A spot award can be any amount up to 10,000");
            assertThat(row("SPOT_AWARD").getMinValue()).as("a least of 0 is allowed").isEqualByComparingTo("0");
        }

        @Test
        @DisplayName("at most two decimal places")
        void decimals() {
            assertThat(refusedWith("SPOT_AWARD", null, "10000.005", null)).contains("at most 2 decimal places");
            assertThat(refusedWith("ARREARS_SKIPPED_SALARY", "0.125", null, null)).contains("at most 2 decimal places");
        }

        @Test
        @DisplayName("the most is capped for bonuses/months/rupees, while raises allow 0 (no limit) or any percentage")
        void topsByBasis() {
            assertThat(refusedWith("PERFORMANCE_BONUS", null, "100.01", null)).contains("cannot be more than 100%");
            assertThat(refusedWith("ARREARS_SKIPPED_SALARY", null, "12.5", null)).contains("cannot be more than 12 months");
            assertThat(refusedWith("SPOT_AWARD", null, "10000001", null)).contains("cannot be more than ₹1,00,00,000");
            structure.update("admin", Map.of("PERFORMANCE_BONUS", edit(null, "100", null)), "Everything as variable pay in the first year");
            assertThat(row("PERFORMANCE_BONUS").getMaxValue()).isEqualByComparingTo("100");
            structure.update("admin", Map.of("ANNUAL_INCREMENT", edit("5", "200", null)), "Up to 200% or 0 for unlimited");
            assertThat(row("ANNUAL_INCREMENT").getMaxValue()).isEqualByComparingTo("200");
            structure.update("admin", Map.of("ANNUAL_INCREMENT", edit("5", "0", null)), "No upper limit");
            assertThat(row("ANNUAL_INCREMENT").getMaxValue()).isEqualByComparingTo("0");
        }

        @Test
        @DisplayName("times a year is a whole number from 0 (no limit) to 12")
        void timesAYear() {
            assertThat(refusedWith("SPOT_AWARD", null, null, -1)).contains("times a year must be a whole number from 0 to 12");
            assertThat(refusedWith("SPOT_AWARD", null, null, 13)).contains("0 means no yearly limit");
            structure.update("admin", Map.of("SPOT_AWARD", edit(null, null, 12)), "One in every pay month");
            structure.update("admin", Map.of("SPOT_AWARD", edit(null, null, 0)), "No limit on spot awards");
            assertThat(row("SPOT_AWARD").getMaxPerYear()).isZero();
            assertThat(structure.get("SPOT_AWARD").limited()).isFalse();
        }
    }

    // ═══ adopting the starting structure as it is ════════════════════════════════════════════

    @Nested
    @DisplayName("Admin confirming the structure as it is")
    class Confirming {

        @Test
        @DisplayName("it records who, when and why, changes no figure, is audited, and tells HR and the other Admins like a change does")
        void aConfirmationIsRecordedAndAnnounced() {
            CompensationStructure.Snapshot after = structure.confirm("admin", "  Reviewed with finance, the starting figures are right  ");

            assertThat(after.reviewed()).isTrue();
            assertThat(after.lastChange().by()).isEqualTo("admin");
            assertThat(after.lastChange().reason()).isEqualTo("Reviewed with finance, the starting figures are right");
            assertThat(settingsRow.getCompensationPolicyChangedBy()).isEqualTo("admin");
            verify(settings).save(settingsRow);
            verify(repo, never()).save(any());
            assertThat(row("SPOT_AWARD").getMaxValue()).isEqualByComparingTo("10000");
            verify(audit).log(eq("admin"), eq("COMPENSATION_STRUCTURE_CONFIRMED"), eq("PAYROLL"),
                    contains("confirmed as it is. Reason: Reviewed with finance"));
            ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
            verify(events).publishEvent(event.capture());
            assertThat(event.getValue()).isEqualTo(new CompensationStructureChange("admin",
                    "no figure changed: the pay structure was confirmed as it is", "Reviewed with finance, the starting figures are right"));
        }

        @Test
        @DisplayName("a confirmation needs a reason too, and nothing is recorded without one")
        void aReasonIsRequired() {
            for (String reason : new String[]{null, "", "   "}) {
                assertThat(refusal(() -> structure.confirm("admin", reason)).getReason()).contains("Say why").contains("confirming");
            }
            verify(settings, never()).save(any());
            verify(events, never()).publishEvent(any(Object.class));
            assertThat(structure.current().reviewed()).isFalse();
        }

        @Test
        @DisplayName("without a settings row there is nowhere to record it: 409")
        void noSettingsRow() {
            when(settings.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());

            assertThat(refusal(() -> structure.confirm("admin", "why")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        }

        @Test
        @DisplayName("it can be done again later: a later review is recorded as the last one")
        void aSecondConfirmationReplacesTheFirst() {
            structure.confirm("admin", "First review");
            structure.confirm("owner", "Second review");

            assertThat(structure.current().lastChange().by()).isEqualTo("owner");
            assertThat(structure.current().lastChange().reason()).isEqualTo("Second review");
        }
    }
}
