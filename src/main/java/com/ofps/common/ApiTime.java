package com.ofps.common;

import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * A server-local {@link LocalDateTime} as an ISO-8601 instant ("2026-09-24T04:35:00Z") for an API field that has to be
 * a {@code String}.
 *
 * <p>Jackson already writes every {@code LocalDateTime} that way ({@code JacksonConfig}), but a value turned into text with
 * {@code toString()} skips that and leaves the API as "2026-09-24T10:05:00" - which a browser reads as ITS OWN local time, so
 * the time shows shifted by the difference between the server's zone and the viewer's (the department sign-off times on
 * Payroll Approvals were hours out for this reason). The zone attached is the server's, the one {@code LocalDateTime.now()}
 * used when the value was written.
 */
public final class ApiTime {

    private ApiTime() {}

    /** The instant as text, or {@code null} for {@code null}. */
    public static String instant(LocalDateTime t) {
        return t == null ? null : t.atZone(ZoneId.systemDefault()).toInstant().toString();
    }
}
