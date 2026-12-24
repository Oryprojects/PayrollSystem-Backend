package com.ofps.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * BUG-003: payslip download-history timestamps were serialised as offset-less local date-times,
 * so a browser in a different zone than the server showed a different time than the wizard.
 */
class PayslipControllerTimestampTest {

    @Test
    @DisplayName("Server-local time becomes an explicit instant, so a browser in any zone renders the true moment")
    void toInstantStringCarriesTheServerZone() {
        LocalDateTime serverLocal = LocalDateTime.of(2026, 9, 24, 10, 5, 0);

        // Server in UTC: 10:05 UTC == 15:35 IST for an employee's browser.
        String utc = PayslipController.toInstantString(serverLocal, ZoneId.of("UTC"));
        assertThat(utc).isEqualTo("2026-09-24T10:05:00Z");
        assertThat(Instant.parse(utc).atZone(ZoneId.of("Asia/Kolkata")).toLocalTime().toString()).isEqualTo("15:35");

        // Server already in IST: the same wall-clock value is a different, earlier instant.
        String ist = PayslipController.toInstantString(serverLocal, ZoneId.of("Asia/Kolkata"));
        assertThat(ist).isEqualTo("2026-09-24T04:35:00Z");
    }

    @Test
    void toInstantStringPassesNullThrough() {
        assertThat(PayslipController.toInstantString(null, ZoneId.of("UTC"))).isNull();
    }
}
