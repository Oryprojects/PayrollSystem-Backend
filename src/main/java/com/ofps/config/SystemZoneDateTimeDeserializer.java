package com.ofps.config;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

/**
 * Counterpart of {@link SystemZoneDateTimeSerializer}: reads a {@link LocalDateTime} from either a
 * zoned instant ("2026-09-24T04:35:00Z" / "...+05:30") — converted to the server's own zone, the
 * same zone every stored value was created in — or a bare local value ("2026-09-24T10:05:00"),
 * which is taken as-is. Without it, a screen that echoes a timestamp it received back to the API
 * would have its "Z" silently dropped and the time shifted by the zone offset.
 */
public class SystemZoneDateTimeDeserializer extends StdDeserializer<LocalDateTime> {

    public SystemZoneDateTimeDeserializer() {
        super(LocalDateTime.class);
    }

    @Override
    public LocalDateTime deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
        String text = p.getValueAsString();
        if (text == null || text.isBlank()) return null;
        text = text.trim();
        try {
            if (text.endsWith("Z") || hasOffset(text)) {
                return OffsetDateTime.parse(text).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
            }
            return LocalDateTime.parse(text);
        } catch (DateTimeParseException e) {
            return (LocalDateTime) ctxt.handleWeirdStringValue(LocalDateTime.class, text, "not an ISO-8601 date-time: %s", e.getMessage());
        }
    }

    /** "…T10:05:00+05:30" / "…-04:00" — an offset after the time part. */
    private static boolean hasOffset(String s) {
        int t = s.indexOf('T');
        if (t < 0) return false;
        String tail = s.substring(t + 1);
        return tail.contains("+") || tail.lastIndexOf('-') > 0;
    }
}
