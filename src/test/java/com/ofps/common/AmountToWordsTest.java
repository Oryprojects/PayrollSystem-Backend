package com.ofps.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Boundary table for {@link AmountToWords} (CLAUDE.md §6.4 / Fix-Plan §2.4).
 * Pins the lakh/crore grouping and the "Rupee(s) Only" suffix, and proves the
 * rounding rule that fixes the {@code ₹70,705.67} vs "…Seven Hundred Six" bug.
 */
class AmountToWordsTest {

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(textBlock = """
            0,        Zero Rupees Only
            1,        One Rupee Only
            99,       Ninety Nine Rupees Only
            100,      One Hundred Rupees Only
            999,      Nine Hundred Ninety Nine Rupees Only
            1000,     One Thousand Rupees Only
            9999,     Nine Thousand Nine Hundred Ninety Nine Rupees Only
            70706,    Seventy Thousand Seven Hundred Six Rupees Only
            100000,   One Lakh Rupees Only
            999999,   Nine Lakh Ninety Nine Thousand Nine Hundred Ninety Nine Rupees Only
            1000000,  Ten Lakh Rupees Only
            10000000, One Crore Rupees Only
            """)
    @DisplayName("whole-rupee boundary table")
    void wholeRupees(long amount, String expected) {
        assertThat(AmountToWords.inRupees(Money.of(amount))).isEqualTo(expected);
    }

    @Test
    @DisplayName("paise are rounded to whole rupees HALF_UP before conversion")
    void paiseRounding() {
        // The §6.4 bug: net pay 70,705.67 must read as the rounded 70,706, never 70,705.
        assertThat(AmountToWords.inRupees(Money.of("70705.67")))
                .isEqualTo("Seventy Thousand Seven Hundred Six Rupees Only");
        assertThat(AmountToWords.inRupees(Money.of("70705.49")))
                .isEqualTo("Seventy Thousand Seven Hundred Five Rupees Only");
        assertThat(AmountToWords.inRupees(Money.of("0.50")))
                .isEqualTo("One Rupee Only");
        assertThat(AmountToWords.inRupees(Money.of("0.49")))
                .isEqualTo("Zero Rupees Only");
    }

    @Test
    @DisplayName("null is treated as zero")
    void nullIsZero() {
        assertThat(AmountToWords.inRupees(null)).isEqualTo("Zero Rupees Only");
    }
}
