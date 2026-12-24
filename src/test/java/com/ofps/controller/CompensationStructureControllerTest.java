package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.CompanySettings;
import com.ofps.model.CompensationPayType;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.service.AuditLogService;
import com.ofps.service.CompensationStructure;
import com.ofps.service.PayStructureFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The pay structure endpoint (Settings > Payroll). HR reads it, Admin saves it (the role rules are in {@code RbacMatrixTest}); what
 * this owns is what a body may say: nothing it does not know, and nothing that is not a number where a number is wanted.
 */
class CompensationStructureControllerTest {

    private CompensationStructureController ctrl;
    private List<CompensationPayType> rows;
    private CompanySettings settingsRow;
    private com.ofps.repository.CompensationPayTypeRepository repo;
    private final Authentication admin = new UsernamePasswordAuthenticationToken("admin", "pw", List.of());

    @BeforeEach
    void setUp() {
        rows = PayStructureFixture.seed();
        repo = PayStructureFixture.repository(rows);
        CompanySettingsRepository settings = mock(CompanySettingsRepository.class);
        settingsRow = new CompanySettings();
        settingsRow.setCompanyName("Ory Folks");
        when(settings.findFirstByOrderByIdDesc()).thenReturn(Optional.of(settingsRow));
        ctrl = new CompensationStructureController();
        ReflectionTestUtils.setField(ctrl, "structure", PayStructureFixture.structure(repo, settings, mock(AuditLogService.class), null));
    }

    private ResponseStatusException refusal(Map<String, Object> body) {
        try {
            ctrl.save(body, admin);
        } catch (ResponseStatusException e) {
            return e;
        }
        throw new AssertionError("expected a refusal, but the save went through");
    }

    private static Map<String, Object> change(String code, Map<String, Object> figures, Object reason) {
        return Map.of("types", Map.of(code, figures), "reason", reason);
    }

    // ── GET ───────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("HR and Admin are shown every pay type, with its range and times a year in words, the bounds a figure must stay within, and that it is still the starting structure")
    @SuppressWarnings("unchecked")
    void get() {
        Map<String, Object> data = ctrl.get().getBody().getData();

        List<Map<String, Object>> types = (List<Map<String, Object>>) data.get("types");
        assertThat(types).hasSize(11).extracting(t -> t.get("code")).contains("ARREARS_INCREMENT", "ANNUAL_INCREMENT", "INTERN_CONVERSION");
        Map<String, Object> spot = types.stream().filter(t -> "SPOT_AWARD".equals(t.get("code"))).findFirst().orElseThrow();
        assertThat(spot).containsEntry("label", "Spot award (recognition)").containsEntry("maxPerYear", 4).containsEntry("manual", true)
                .containsEntry("rangeText", "₹1,000 to ₹10,000").containsEntry("limitText", "4 a year");
        assertThat((BigDecimal) spot.get("min")).isEqualByComparingTo("1000");
        assertThat((BigDecimal) spot.get("max")).isEqualByComparingTo("10000");
        Map<String, Object> system = types.stream().filter(t -> "ARREARS_INCREMENT".equals(t.get("code"))).findFirst().orElseThrow();
        assertThat(system).as("what the system makes is shown, and not editable").containsEntry("manual", false);

        assertThat(data).containsEntry("reviewed", false).containsEntry("lastChange", null);
        Map<String, Object> bounds = (Map<String, Object>) data.get("bounds");
        assertThat(bounds).containsEntry("maxPerYear", 12);
        assertThat((BigDecimal) bounds.get("maxPercent")).isEqualByComparingTo("100");
        assertThat((BigDecimal) bounds.get("maxMonths")).isEqualByComparingTo("12");
        assertThat((BigDecimal) bounds.get("maxRupees")).isEqualByComparingTo("10000000");
    }

    @Test
    @DisplayName("once changed, it says who last changed it, when and why")
    @SuppressWarnings("unchecked")
    void getAfterAChange() {
        settingsRow.setCompensationPolicyChangedBy("admin");
        settingsRow.setCompensationPolicyChangedAt(LocalDateTime.of(2026, 11, 3, 10, 0));
        settingsRow.setCompensationPolicyChangeReason("Board decision");

        Map<String, Object> data = ctrl.get().getBody().getData();

        assertThat(data).containsEntry("reviewed", true);
        assertThat((Map<String, Object>) data.get("lastChange")).containsEntry("by", "admin").containsEntry("reason", "Board decision")
                .containsEntry("at", LocalDateTime.of(2026, 11, 3, 10, 0));
    }

    // ── PUT ───────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("saving a change says HR has been told, what happens to requests already made, and returns the structure as it now is")
    @SuppressWarnings("unchecked")
    void save() {
        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.save(
                change("SPOT_AWARD", Map.of("min", 1000, "max", 12000, "maxPerYear", 6), "Board decision, 3 Nov"), admin);

        assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(resp.getBody().getMessage()).startsWith("Saved, and HR has been told.").contains("already approved are not changed")
                .contains("yearly count is checked again when HR decides it");
        List<Map<String, Object>> types = (List<Map<String, Object>>) resp.getBody().getData().get("types");
        Map<String, Object> spot = types.stream().filter(t -> "SPOT_AWARD".equals(t.get("code"))).findFirst().orElseThrow();
        assertThat(spot).containsEntry("maxPerYear", 6).containsEntry("rangeText", "₹1,000 to ₹12,000");
        assertThat(resp.getBody().getData()).containsEntry("reviewed", true);
        assertThat(settingsRow.getCompensationPolicyChangedBy()).isEqualTo("admin");
        assertThat(settingsRow.getCompensationPolicyChangeReason()).isEqualTo("Board decision, 3 Nov");
    }

    @Test
    @DisplayName("figures may come as numbers or as text, and a part left out stays as it is")
    void numbersAndText() {
        ctrl.save(change("REFERRAL_BONUS", Map.of("max", "60000.50", "maxPerYear", "3"), "Referrals are worth more now"), admin);

        CompensationPayType referral = PayStructureFixture.find(rows, "REFERRAL_BONUS").orElseThrow();
        assertThat(referral.getMaxValue()).isEqualByComparingTo("60000.50");
        assertThat(referral.getMaxPerYear()).isEqualTo(3);
        assertThat(referral.getMinValue()).as("not sent: not changed").isEqualByComparingTo("5000");
    }

    @Test
    @DisplayName("a save that changes nothing says so, needs no reason and records no review")
    void nothingChanged() {
        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.save(
                Map.of("types", Map.of("SPOT_AWARD", Map.of("min", 1000, "max", 10000, "maxPerYear", 4))), admin);

        assertThat(resp.getBody().getMessage()).isEqualTo("Nothing changed: these figures are already the ones in force.");
        assertThat(resp.getBody().getData()).containsEntry("reviewed", false);
        verify(repo, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("a change without a reason is a 400 that says why one is needed, and changes nothing")
    void aReasonIsNeeded() {
        ResponseStatusException e = refusal(Map.of("types", Map.of("SPOT_AWARD", Map.of("max", 12000))));

        assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(e.getReason()).contains("Say why");
        assertThat(PayStructureFixture.find(rows, "SPOT_AWARD").orElseThrow().getMaxValue()).isEqualByComparingTo("10000");
    }

    @Test
    @DisplayName("a field this endpoint does not know, at the top or inside a type, is refused rather than guessed at")
    void unknownFields() {
        assertThat(refusal(Map.of("types", Map.of("SPOT_AWARD", Map.of("max", 1)), "reason", "r", "approvalThreshold", 1)).getReason())
                .contains("Unknown field \"approvalThreshold\"");
        assertThat(refusal(change("SPOT_AWARD", Map.of("maximum", 12000), "r")).getReason())
                .contains("\"SPOT_AWARD\": unknown field \"maximum\"").contains("min, max and maxPerYear");
    }

    @Test
    @DisplayName("the pay types to change must be sent, as an object of objects")
    void typesMustBeSent() {
        assertThat(refusal(Map.of("reason", "r")).getReason()).contains("Send the pay types to change");
        assertThat(refusal(Map.of("types", Map.of(), "reason", "r")).getReason()).contains("Send the pay types to change");
        assertThat(refusal(Map.of("types", List.of("SPOT_AWARD"), "reason", "r")).getReason()).contains("Send the pay types to change");
        assertThat(refusal(Map.of("types", Map.of("SPOT_AWARD", 12000), "reason", "r")).getReason())
                .contains("\"SPOT_AWARD\": send its figures as an object");
    }

    @Test
    @DisplayName("a figure that is not a number, a times-a-year that is not a whole number, or a reason that is not text, is a 400 that names it")
    void badFigures() {
        assertThat(refusal(change("SPOT_AWARD", Map.of("max", "lots"), "r")).getReason()).contains("\"SPOT_AWARD\": the most must be a number");
        assertThat(refusal(change("SPOT_AWARD", Map.of("min", true), "r")).getReason()).contains("the least must be a number");
        assertThat(refusal(change("SPOT_AWARD", Map.of("maxPerYear", 2.5), "r")).getReason())
                .contains("\"SPOT_AWARD\": times a year must be a whole number from 0 to 12");
        assertThat(refusal(change("SPOT_AWARD", Map.of("maxPerYear", "many"), "r")).getReason()).contains("whole number");
        assertThat(refusal(change("SPOT_AWARD", Map.of("max", 12000), 42)).getReason()).contains("The reason must be text");
        verify(repo, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("what the service refuses (a figure out of range, an unknown or system-made type) reaches the caller as the service said it")
    void theServicesRefusalsPassThrough() {
        assertThat(refusal(change("SPOT_AWARD", Map.of("min", 20000), "r")).getReason()).contains("the most cannot be less than the least");
        assertThat(refusal(change("PERFORMANCE_BONUS", Map.of("max", 150), "r")).getReason()).contains("cannot be more than 100%");
        assertThat(refusal(change("TIP", Map.of("max", 1), "r")).getReason()).contains("is not a pay type");
        assertThat(refusal(change("ARREARS_INCREMENT", Map.of("max", 1), "r")).getReason()).contains("worked out by the system");
        assertThat(refusal(change("SPOT_AWARD", Map.of("maxPerYear", 13), "r")).getReason()).contains("0 means no yearly limit");
    }

    // ── confirming the structure as it is ─────────────────────────────────────

    @Test
    @DisplayName("Admin can adopt the structure exactly as it is, with a reason: no figure changes, and it is then shown as reviewed")
    void confirm() {
        ResponseEntity<ApiResponse<Map<String, Object>>> resp = ctrl.save(Map.of("confirm", true, "reason", "Reviewed with finance"), admin);

        assertThat(resp.getBody().getMessage()).startsWith("Confirmed: this is now your company's pay structure").contains("HR has been told");
        assertThat(resp.getBody().getData()).containsEntry("reviewed", true);
        assertThat(settingsRow.getCompensationPolicyChangeReason()).isEqualTo("Reviewed with finance");
        assertThat(PayStructureFixture.find(rows, "SPOT_AWARD").orElseThrow().getMaxValue()).isEqualByComparingTo("10000");
        verify(repo, never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("confirming needs a reason, cannot be mixed with figures to change, and means only true")
    void confirmRules() {
        assertThat(refusal(Map.of("confirm", true)).getReason()).contains("Say why");
        assertThat(refusal(Map.of("confirm", true, "reason", "r", "types", Map.of("SPOT_AWARD", Map.of("max", 1)))).getReason())
                .contains("not both");
        assertThat(refusal(Map.of("confirm", false, "reason", "r", "types", Map.of("SPOT_AWARD", Map.of("max", 12000)))).getReason())
                .contains("\"confirm\" can only be true");
        assertThat(settingsRow.getCompensationPolicyChangedAt()).isNull();
    }
}
