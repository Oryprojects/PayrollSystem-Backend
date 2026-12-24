package com.ofps.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the {@link Money} utility (CLAUDE.md §6.4). Pins the contract the whole
 * BigDecimal migration leans on: 2dp scale, HALF_UP rounding, null-as-zero, and exact
 * (not float-drifting) arithmetic.
 */
class MoneyTest {

    @Test
    @DisplayName("of(String) / of(long) normalise to scale 2")
    void factories_scaleTo2dp() {
        assertThat(Money.of("45000")).isEqualByComparingTo("45000.00");
        assertThat(Money.of("45000").scale()).isEqualTo(2);
        assertThat(Money.of(50_000L)).isEqualByComparingTo("50000.00");
        assertThat(Money.of("12.345")).isEqualByComparingTo("12.35");   // HALF_UP
        assertThat(Money.of("12.344")).isEqualByComparingTo("12.34");
        assertThat(Money.of((String) null)).isNull();
    }

    @Test
    @DisplayName("PF on full Basic+DA — the §6.4 golden number ₹6,000")
    void pf_fullBasicPlusDa() {
        BigDecimal base = Money.add(Money.of("45000"), Money.of("5000")); // basic + da
        assertThat(Money.pct(base, Money.of("12"))).isEqualByComparingTo("6000.00");
    }

    @Test
    @DisplayName("a percentage with decimals is applied in full (the EPS share, 8.33%)")
    void pct_keepsTheDecimalsOfTheRate() {
        assertThat(Money.pct(Money.of("15000"), Money.of("8.33"))).isEqualByComparingTo("1249.50");
        assertThat(Money.pct(Money.of("12000"), Money.of("8.33"))).isEqualByComparingTo("999.60");
    }

    @Test
    @DisplayName("arithmetic carries no binary-float drift")
    void arithmetic_noFloatDrift() {
        // 0.1 + 0.2 is the canonical double-drift case (0.30000000000000004)
        assertThat(Money.add(Money.of("0.10"), Money.of("0.20"))).isEqualByComparingTo("0.30");
        assertThat(Money.sub(Money.of("100.00"), Money.of("0.01"))).isEqualByComparingTo("99.99");
        assertThat(Money.mul(Money.of("19.99"), Money.of("3"))).isEqualByComparingTo("59.97");
    }

    @Test
    @DisplayName("LOP per-day: gross / calendar days, rounded HALF_UP at 2dp")
    void div_lopPerDay() {
        assertThat(Money.div(Money.of("900000"), Money.of(31L))).isEqualByComparingTo("29032.26");
        assertThat(Money.div(Money.of("50000"), Money.of(28L))).isEqualByComparingTo("1785.71");
    }

    @Test
    @DisplayName("null is treated as zero everywhere via nz()")
    void nullSafety() {
        assertThat(Money.add(null, Money.of("10"))).isEqualByComparingTo("10.00");
        assertThat(Money.sub(Money.of("10"), null)).isEqualByComparingTo("10.00");
        assertThat(Money.nz(null)).isEqualByComparingTo("0.00");
        assertThat(Money.isZero(null)).isTrue();
        assertThat(Money.isZero(Money.of("0.00"))).isTrue();
        assertThat(Money.isZero(Money.of("0.01"))).isFalse();
    }

    @Test
    @DisplayName("toRupees rounds to whole rupees HALF_UP")
    void toRupees_rounds() {
        assertThat(Money.toRupees(Money.of("70705.67"))).isEqualTo(70_706L);
        assertThat(Money.toRupees(Money.of("70705.49"))).isEqualTo(70_705L);
        assertThat(Money.toRupees(Money.of("0.50"))).isEqualTo(1L);
        assertThat(Money.toRupees(null)).isEqualTo(0L);
    }

    @Test
    @DisplayName("statutory rounding policy: PF/TDS whole rupee (.50 down), ESI rounds UP — all at scale 2")
    void statutoryRoundingHelpers() {
        // nearestRupee (PF, TDS) — whole rupee, .01–.50 down and .51–.99 up, stored at x.00
        assertThat(Money.nearestRupee(Money.of("157.50"))).isEqualByComparingTo("157.00");
        assertThat(Money.nearestRupee(Money.of("157.51"))).isEqualByComparingTo("158.00");
        assertThat(Money.nearestRupee(Money.of("157.49"))).isEqualByComparingTo("157.00");
        assertThat(Money.nearestRupee(Money.of("157.50")).scale()).isEqualTo(2);

        // ceilRupee (ESI) — always rounds UP to the next whole rupee
        assertThat(Money.ceilRupee(Money.of("157.01"))).isEqualByComparingTo("158.00");
        assertThat(Money.ceilRupee(Money.of("157.50"))).isEqualByComparingTo("158.00");
        assertThat(Money.ceilRupee(Money.of("150.00"))).isEqualByComparingTo("150.00");
        assertThat(Money.ceilRupee(Money.of("157.01")).scale()).isEqualTo(2);
    }

    @Test
    @DisplayName("lop() rounds the WHOLE expression once, to the whole rupee: 86000/30×2 = 5733.33 -> 5733")
    void lop_singleEndRounding() {
        assertThat(Money.lop(Money.of("86000"), 30, Money.of("2"))).isEqualByComparingTo("5733.00");
        assertThat(Money.lop(Money.of("86000"), 30, Money.of("2")).scale()).isEqualTo(2);
        // guards → zero
        assertThat(Money.lop(Money.of("86000"), 30, Money.of("0"))).isEqualByComparingTo("0.00");
        assertThat(Money.lop(Money.of("86000"), 0, Money.of("2"))).isEqualByComparingTo("0.00");
        assertThat(Money.lop(null, 30, Money.of("2"))).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("Money is a final utility class with a hidden constructor")
    void utilityShape() throws Exception {
        var ctor = Money.class.getDeclaredConstructor();
        assertThat(java.lang.reflect.Modifier.isPrivate(ctor.getModifiers())).isTrue();
        assertThat(java.lang.reflect.Modifier.isFinal(Money.class.getModifiers())).isTrue();
    }
}
