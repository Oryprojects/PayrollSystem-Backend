package com.ofps.service;

import com.ofps.common.Money;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the statutory deduction rules (REDESIGN.md §3.2) on the single BigDecimal engine:
 *  - PF  = min(12% × Basic, ₹1,800) — implemented as 12% × (Basic + DA) with the
 *          PF-eligible wage capped at the statutory ₹15,000 base; the ceiling flag
 *          defaults to TRUE (company policy). Rounded to the NEAREST rupee, scale 2.
 *  - ESI = ₹0 by company policy (esi_enabled=false default); the ≤₹21,000 threshold
 *          logic (0.75% of gross, rounded UP to the next rupee) is kept for when the
 *          flag is ever enabled.
 *
 * Pure methods on a bare PayrollService instance — no Spring/DB; the settings
 * repository is null, which must behave as ESI-disabled.
 */
class StatutoryDeductionTest {

    private final PayrollService svc = new PayrollService();

    // ── PF: min(12% × Basic, ₹1,800) — ceiling is the policy default ──────────

    @Test
    @DisplayName("PF below the cap: 12% of Basic when Basic ≤ ₹15,000")
    void pf_belowCap() {
        assertThat(svc.calculatePF(Money.of("10000"), Money.zero(), true))
                .isEqualByComparingTo("1200.00");                                 // 12% of 10k
        assertThat(svc.calculatePF(Money.of("15000"), Money.zero(), true))
                .isEqualByComparingTo("1800.00");                                 // exactly at the cap boundary
    }

    @Test
    @DisplayName("PF capped at ₹1,800 when the PF base exceeds ₹15,000 (REDESIGN.md §3.2)")
    void pf_capped() {
        assertThat(svc.calculatePF(Money.of("15001"), Money.zero(), true))
                .isEqualByComparingTo("1800.00");
        assertThat(svc.calculatePF(Money.of("40000"), Money.zero(), true))
                .isEqualByComparingTo("1800.00");                                 // gross 1L → basic 40k → cap
        assertThat(svc.calculatePF(Money.of("45000"), Money.of("5000"), true))
                .isEqualByComparingTo("1800.00");                                 // DA is part of the capped base
    }

    @Test
    @DisplayName("PF uncapped variant (flag off): 12% × full (Basic + DA)")
    void pf_uncappedVariant() {
        assertThat(svc.calculatePF(Money.of("45000"), Money.zero(), false))
                .isEqualByComparingTo("5400.00");                                 // 12% of 45000
        assertThat(svc.calculatePF(Money.of("45000"), Money.of("5000"), false))
                .isEqualByComparingTo("6000.00");                                 // 12% of 50000 (DA in base)
        assertThat(svc.calculatePF(Money.of("45000"), Money.zero(), false).scale()).isEqualTo(2);
    }

    @Test
    @DisplayName("PF rounds to the NEAREST rupee (HALF_UP)")
    void pf_nearestRupee() {
        // 12345 × 12% = 1481.40 → 1481;  12346 × 12% = 1481.52 → 1482
        assertThat(svc.calculatePF(Money.of("12345"), Money.zero(), false)).isEqualByComparingTo("1481.00");
        assertThat(svc.calculatePF(Money.of("12346"), Money.zero(), false)).isEqualByComparingTo("1482.00");
    }

    // ── ESI: zero by policy ───────────────────────────────────────────────────

    @Test
    @DisplayName("ESI disabled (company policy default) → always 0, even under the ₹21,000 threshold")
    void esi_disabledIsZero() {
        assertThat(svc.calculateESI(Money.of("15000"), false)).isEqualByComparingTo("0.00");
        assertThat(svc.calculateESI(Money.of("21000"), false)).isEqualByComparingTo("0.00");
        assertThat(svc.calculateESI(Money.of("50000"), false)).isEqualByComparingTo("0.00");
        // Instance method with no settings repository behaves as disabled
        assertThat(svc.calculateESI(Money.of("15000"))).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("ESI enabled keeps the ≤₹21,000 threshold logic (0.75% of gross)")
    void esi_enabledThresholdLogic() {
        assertThat(svc.calculateESI(Money.of("20000"), true)).isEqualByComparingTo("150.00"); // 0.75% of 20k
        assertThat(svc.calculateESI(Money.of("86000"), true)).isEqualByComparingTo("0.00");   // above ₹21,000
    }

    @Test
    @DisplayName("ESI (enabled) rounds UP to the next rupee (CEILING)")
    void esi_roundsUp() {
        // 21000 × 0.75% = 157.50 → 158 (round UP)
        assertThat(svc.calculateESI(Money.of("21000"), true)).isEqualByComparingTo("158.00");
        // 20001 × 0.75% = 150.0075 → 151 (any fraction rounds up)
        assertThat(svc.calculateESI(Money.of("20001"), true)).isEqualByComparingTo("151.00");
        assertThat(svc.calculateESI(Money.of("21000"), true).scale()).isEqualTo(2);
    }

    // ── Employer ESI: informational only, same policy gate as employee ESI ────

    @Test
    @DisplayName("Employer ESI disabled (company policy default) → always 0")
    void employerEsi_disabledIsZero() {
        assertThat(svc.calculateEmployerEsi(Money.of("15000"), false)).isEqualByComparingTo("0.00");
        assertThat(svc.calculateEmployerEsi(Money.of("21000"), false)).isEqualByComparingTo("0.00");
        assertThat(svc.calculateEmployerEsi(Money.of("15000"))).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("Employer ESI enabled: 3.25% of gross under the ≤₹21,000 threshold, rounded UP")
    void employerEsi_enabledThresholdLogic() {
        assertThat(svc.calculateEmployerEsi(Money.of("20000"), true)).isEqualByComparingTo("650.00"); // 3.25% of 20k
        assertThat(svc.calculateEmployerEsi(Money.of("86000"), true)).isEqualByComparingTo("0.00");   // above ₹21,000
        // 21000 × 3.25% = 682.50 → 683 (round UP)
        assertThat(svc.calculateEmployerEsi(Money.of("21000"), true)).isEqualByComparingTo("683.00");
    }
}
