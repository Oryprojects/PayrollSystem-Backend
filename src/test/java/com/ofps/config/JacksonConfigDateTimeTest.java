package com.ofps.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * One rule for every LocalDateTime in the API (BUG-003 / BUG-006 and the rest of that class):
 * serialise as a zoned instant, read zoned values back into the server's zone. The mapper is built
 * the way Spring Boot builds it (well-known modules first, then our Module bean), so this also
 * proves our module wins over JavaTimeModule's own LocalDateTime handling.
 */
class JacksonConfigDateTimeTest {

    private TimeZone original;
    private ObjectMapper mapper;

    public static class Holder {
        public LocalDateTime at;
    }

    @BeforeEach
    void setUp() {
        original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Kolkata"));   // server in IST for these tests
        mapper = Jackson2ObjectMapperBuilder.json()
                .modulesToInstall(new JacksonConfig().localDateTimeAsZonedInstantModule())
                .build();
    }

    @AfterEach
    void tearDown() {
        TimeZone.setDefault(original);
    }

    @Test
    @DisplayName("a LocalDateTime field is written as a zoned instant")
    void serialisesFieldAsInstant() throws Exception {
        Holder h = new Holder();
        h.at = LocalDateTime.of(2026, 9, 24, 10, 5, 0);

        assertThat(mapper.writeValueAsString(h)).isEqualTo("{\"at\":\"2026-09-24T04:35:00Z\"}");
    }

    @Test
    @DisplayName("a LocalDateTime inside a Map response is written the same way")
    void serialisesInsideAMap() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sentAt", LocalDateTime.of(2026, 9, 24, 10, 5, 0));

        assertThat(mapper.writeValueAsString(body)).isEqualTo("{\"sentAt\":\"2026-09-24T04:35:00Z\"}");
    }

    @Test
    @DisplayName("a zoned value read back lands on the same instant in the server zone (no silent shift)")
    void deserialisesZonedValuesToTheServerZone() throws Exception {
        assertThat(mapper.readValue("{\"at\":\"2026-09-24T04:35:00Z\"}", Holder.class).at)
                .isEqualTo(LocalDateTime.of(2026, 9, 24, 10, 5, 0));
        assertThat(mapper.readValue("{\"at\":\"2026-09-24T10:05:00+05:30\"}", Holder.class).at)
                .isEqualTo(LocalDateTime.of(2026, 9, 24, 10, 5, 0));
    }

    @Test
    @DisplayName("a bare local value is accepted as-is, and the round trip is stable")
    void deserialisesBareValuesAndRoundTrips() throws Exception {
        Holder h = mapper.readValue("{\"at\":\"2026-09-24T10:05:00\"}", Holder.class);
        assertThat(h.at).isEqualTo(LocalDateTime.of(2026, 9, 24, 10, 5, 0));

        Holder again = mapper.readValue(mapper.writeValueAsString(h), Holder.class);
        assertThat(again.at).isEqualTo(h.at);
    }

    @Test
    @DisplayName("null stays null; garbage is rejected, not guessed")
    void nullAndGarbage() throws Exception {
        assertThat(mapper.readValue("{\"at\":null}", Holder.class).at).isNull();
        org.junit.jupiter.api.Assertions.assertThrows(Exception.class,
                () -> mapper.readValue("{\"at\":\"yesterday\"}", Holder.class));
    }
}
