package com.ofps.controller;

import com.ofps.model.CompanySettings;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA bugs SET-UI-001 (a blank Company Name saved successfully), SET-UI-005
 * (an invalid Official Email saved successfully) and SET-UI-010 (an invalid
 * Integrations "From Email" saved successfully).
 * <p>
 * The frontend blocks these too, but the server is the authority — a direct
 * PUT /api/settings must reject them and leave the stored values untouched.
 * <p>
 * Patch semantics are the subtle part and are pinned here explicitly: a null
 * field means "not supplied — leave it alone" (so the partial PUT /company and
 * PUT /tax payloads keep working), while "" means "the user cleared this box".
 * Only the latter is a violation.
 */
class SettingsValidationTest {

    private final SettingsController controller = new SettingsController();

    /** Invoke the private validator; null return == payload accepted. */
    private String violation(CompanySettings req) {
        return ReflectionTestUtils.invokeMethod(controller, "validateSettingsPayload", req);
    }

    private CompanySettings valid() {
        CompanySettings s = new CompanySettings();
        s.setCompanyName("Ory Folks Pvt. Ltd.");
        s.setEmail("info@oryfolks.com");
        s.setFromEmail("noreply@oryfolks.com");
        return s;
    }

    @Test
    @DisplayName("a fully valid payload is accepted")
    void validPayloadPasses() {
        assertThat(violation(valid())).isNull();
    }

    // ── SET-UI-001 — Company Name is required ────────────────────────────────
    @Nested
    class CompanyName {

        @ParameterizedTest(name = "blank company name [{0}] is rejected")
        @ValueSource(strings = { "", "   ", "\t" })
        void blankIsRejected(String blank) {
            CompanySettings req = valid();
            req.setCompanyName(blank);
            assertThat(violation(req)).isEqualTo("Company Name is required.");
        }

        @Test
        @DisplayName("an omitted company name is NOT a violation — null means 'no change'")
        void nullIsLeftAlone() {
            CompanySettings req = new CompanySettings();   // e.g. a tax-only PUT
            req.setCompanyName(null);
            assertThat(violation(req)).isNull();
        }

        @Test
        @DisplayName("a real name is accepted")
        void realNamePasses() {
            CompanySettings req = valid();
            req.setCompanyName("Ory Folks Tech Pvt. Ltd.");
            assertThat(violation(req)).isNull();
        }
    }

    // ── SET-UI-005 / SET-UI-010 — e-mail formats ─────────────────────────────
    @Nested
    class EmailFormats {

        @ParameterizedTest(name = "Official Email [{0}] is rejected")
        @ValueSource(strings = {
                "notanemail",          // the literal QA input for SET-UI-005
                "invalidemail",        // the literal QA input for SET-UI-010
                "no-at-sign.com",
                "missing@domain",      // no dot in the domain
                "two@@ats.com",
                "spaces in@mail.com",
                "@nolocalpart.com",
        })
        void malformedOfficialEmailRejected(String bad) {
            CompanySettings req = valid();
            req.setEmail(bad);
            assertThat(violation(req))
                    .isEqualTo("Please enter a valid email address for Official Email.");
        }

        @Test
        @DisplayName("a malformed From Email is rejected and named separately")
        void malformedFromEmailRejected() {
            CompanySettings req = valid();
            req.setFromEmail("invalidemail");
            assertThat(violation(req))
                    .isEqualTo("Please enter a valid email address for From Email.");
        }

        @ParameterizedTest(name = "well-formed address [{0}] is accepted")
        @ValueSource(strings = {
                "hr@oryfolks.com",
                "Mixed.Case@OryFolks.com",
                "first.last+tag@sub.example.co.in",
        })
        void wellFormedAccepted(String good) {
            CompanySettings req = valid();
            req.setEmail(good);
            assertThat(violation(req)).isNull();
        }

        @Test
        @DisplayName("a cleared e-mail is allowed — the field is optional")
        void clearedEmailAllowed() {
            CompanySettings req = valid();
            req.setEmail("");
            req.setFromEmail("   ");
            assertThat(violation(req)).isNull();
        }

        @Test
        @DisplayName("surrounding whitespace does not make a good address invalid")
        void trimmedBeforeMatching() {
            CompanySettings req = valid();
            req.setEmail("  info@oryfolks.com  ");
            assertThat(violation(req)).isNull();
        }
    }

    // ── SET-002 — the pre-existing identifier rules still apply ──────────────
    @Nested
    class StatutoryIdentifiers {

        @Test
        @DisplayName("a malformed PAN is still rejected")
        void malformedPanRejected() {
            CompanySettings req = valid();
            req.setPanNumber("12ABC3456D");
            assertThat(violation(req)).startsWith("PAN must follow format");
        }

        @Test
        @DisplayName("a valid PAN typed in lowercase is accepted")
        void lowercasePanAccepted() {
            CompanySettings req = valid();
            req.setPanNumber("aacco1234p");
            assertThat(violation(req)).isNull();
        }
    }

    @Test
    @DisplayName("the required-field check is reported before a format problem further down")
    void requiredBeatsFormat() {
        CompanySettings req = valid();
        req.setCompanyName("");
        req.setEmail("notanemail");
        assertThat(violation(req)).isEqualTo("Company Name is required.");
    }

    // ── Found 2026-08-21: attendanceCutoffDay had no bounds check at all ─────────
    @Nested
    class AttendanceCutoffDayBounds {

        @Test
        @DisplayName("a zero cutoff day is rejected, not left to crash LocalDate.withDayOfMonth later")
        void zeroIsRejected() {
            CompanySettings req = valid();
            req.setAttendanceCutoffDay(0);
            assertThat(violation(req)).isEqualTo("Attendance Cutoff Day must be between 1 and 28.");
        }

        @Test
        @DisplayName("a negative cutoff day is rejected")
        void negativeIsRejected() {
            CompanySettings req = valid();
            req.setAttendanceCutoffDay(-5);
            assertThat(violation(req)).isEqualTo("Attendance Cutoff Day must be between 1 and 28.");
        }

        @Test
        @DisplayName("a cutoff day above 28 is rejected (safe against short months)")
        void aboveTwentyEightIsRejected() {
            CompanySettings req = valid();
            req.setAttendanceCutoffDay(30);
            assertThat(violation(req)).isEqualTo("Attendance Cutoff Day must be between 1 and 28.");
        }

        @Test
        @DisplayName("the UI's real 15-20 range is accepted")
        void uiRangeAccepted() {
            CompanySettings req = valid();
            req.setAttendanceCutoffDay(20);
            assertThat(violation(req)).isNull();
        }
    }

    // ── Found 2026-08-21: no ordering check between the two date pickers ────────
    @Nested
    class TaxWindowOrdering {

        @Test
        @DisplayName("a start date after the end date is rejected")
        void startAfterEndIsRejected() {
            CompanySettings req = valid();
            req.setTaxWindowStart(java.time.LocalDate.of(2026, 6, 1));
            req.setTaxWindowEnd(java.time.LocalDate.of(2026, 4, 1));
            assertThat(violation(req))
                    .isEqualTo("Tax declaration window start date must not be after the end date.");
        }

        @Test
        @DisplayName("a valid start-before-end window is accepted")
        void validOrderAccepted() {
            CompanySettings req = valid();
            req.setTaxWindowStart(java.time.LocalDate.of(2026, 4, 1));
            req.setTaxWindowEnd(java.time.LocalDate.of(2026, 6, 30));
            assertThat(violation(req)).isNull();
        }

        @Test
        @DisplayName("only one date supplied (partial PUT) is not flagged")
        void onlyOneDateSuppliedIsFine() {
            CompanySettings req = valid();
            req.setTaxWindowStart(java.time.LocalDate.of(2026, 4, 1));
            assertThat(violation(req)).isNull();
        }
    }

    // ── Found 2026-08-21: workDays/halfDayCutoff crashed the WHOLE settings save ─
    // (Attendance tab sends both in the ONE shared PUT /api/settings payload every tab
    // uses — CompanySettings had no matching fields, so Jackson's default
    // fail-on-unknown-properties threw and the save failed for every tab, not just
    // Attendance.) This test exercises the same JSON deserialization path Spring uses
    // for @RequestBody CompanySettings, not just plain getter/setter round-tripping.
    @Test
    @DisplayName("a JSON payload with workDays + halfDayCutoff deserializes into CompanySettings without error")
    void workDaysAndHalfDayCutoff_deserializeFromJson() throws Exception {
        String json = "{"
                + "\"companyName\":\"Ory Folks Pvt. Ltd.\","
                + "\"workDays\":[\"monday\",\"tuesday\",\"wednesday\",\"thursday\",\"friday\"],"
                + "\"halfDayCutoff\":\"13:00\""
                + "}";

        CompanySettings result = new com.fasterxml.jackson.databind.ObjectMapper()
                .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                .readValue(json, CompanySettings.class);

        assertThat(result.getWorkDays()).containsExactly("monday", "tuesday", "wednesday", "thursday", "friday");
        assertThat(result.getHalfDayCutoff()).isEqualTo("13:00");
        assertThat(violation(result)).isNull();
    }
}
