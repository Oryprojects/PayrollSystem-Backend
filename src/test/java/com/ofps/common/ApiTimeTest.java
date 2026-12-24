package com.ofps.common;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;

class ApiTimeTest {

    private TimeZone saved;

    @BeforeEach
    void keepZone() { saved = TimeZone.getDefault(); }

    @AfterEach
    void restoreZone() { TimeZone.setDefault(saved); }

    @Test
    @DisplayName("a server-local time leaves as the instant it was, whatever zone the server runs in")
    void attachesTheServersOwnZone() {
        LocalDateTime written = LocalDateTime.of(2026, 10, 20, 16, 30, 0);   // what LocalDateTime.now() said on the server

        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"));
        assertThat(ApiTime.instant(written)).isEqualTo("2026-10-20T11:00:00Z");

        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        assertThat(ApiTime.instant(written)).isEqualTo("2026-10-20T16:30:00Z");
    }

    @Test
    @DisplayName("it always carries a zone, which a bare toString() does not - a browser would read that one in its own zone")
    void alwaysCarriesAZone() {
        LocalDateTime t = LocalDateTime.of(2026, 10, 20, 16, 30, 0);
        assertThat(t.toString()).doesNotEndWith("Z");
        assertThat(ApiTime.instant(t)).endsWith("Z");
    }

    @Test
    @DisplayName("nothing in, nothing out")
    void nullStaysNull() {
        assertThat(ApiTime.instant(null)).isNull();
    }
}
