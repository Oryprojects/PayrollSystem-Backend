package com.ofps.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** Amounts as they are written in India: the last three digits, then pairs. */
class MoneyInrTest {

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "0,0", "7,7", "999,999", "1000,'1,000'", "12345,'12,345'", "99999,'99,999'", "100000,'1,00,000'", "150000,'1,50,000'",
            "200000,'2,00,000'", "1234567,'12,34,567'", "10000000,'1,00,00,000'", "123456789,'12,34,56,789'",
            "-150000,'-1,50,000'", "1234.5,'1,234.50'", "150000.00,'1,50,000'", "150000.01,'1,50,000.01'", "0.5,0.50"
    })
    @DisplayName("grouping: whole rupees without decimals, anything else with two")
    void grouping(String amount, String expected) {
        assertThat(Money.inr(new BigDecimal(amount))).isEqualTo(expected);
    }

    @Test
    @DisplayName("no amount at all reads as 0")
    void nullIsZero() {
        assertThat(Money.inr(null)).isEqualTo("0");
    }
}
