package com.ofps.config;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * Serialises a server-local {@link LocalDateTime} as an ISO-8601 instant ("2026-09-24T04:35:00Z").
 *
 * <p>Our timestamp columns have no zone, and a bare "2026-09-24T10:05:00" is read by the browser
 * as ITS OWN local time, so every value shows shifted by the server/browser offset (found in
 * BUG-003 on the payslip download history and BUG-006 on the tax declaration "Last saved").
 * The value was created with {@code LocalDateTime.now()} in the server's default zone, so that
 * zone is the correct one to attach. Opt in per field with {@code @JsonSerialize(using = ...)};
 * it is deliberately NOT registered globally, because other screens format these strings
 * themselves.
 */
public class SystemZoneDateTimeSerializer extends StdSerializer<LocalDateTime> {

    public SystemZoneDateTimeSerializer() {
        super(LocalDateTime.class);
    }

    @Override
    public void serialize(LocalDateTime value, JsonGenerator gen, SerializerProvider provider) throws IOException {
        gen.writeString(value.atZone(ZoneId.systemDefault()).toInstant().toString());
    }
}
