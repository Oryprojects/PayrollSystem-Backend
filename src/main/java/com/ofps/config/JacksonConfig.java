package com.ofps.config;

import com.fasterxml.jackson.databind.Module;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Single place that makes every money value cross the API boundary as a STRING
 * (e.g. {@code "45000.00"}), never a JSON float (CLAUDE.md §6.4 / §10). All payroll
 * money is {@link BigDecimal}; serialising it via {@link ToStringSerializer} avoids the
 * JS double drift that "45000.00" would otherwise suffer.
 *
 * <p>Registered as a Jackson {@link Module} bean so Spring Boot installs it ON TOP of the
 * auto-configured modules (JavaTimeModule etc.) rather than replacing them.
 */
@Configuration
public class JacksonConfig {

    @Bean
    public Module bigDecimalAsStringModule() {
        SimpleModule module = new SimpleModule("BigDecimalAsString");
        module.addSerializer(BigDecimal.class, ToStringSerializer.instance);
        return module;
    }

    /**
     * Every {@link LocalDateTime} crosses the API as a zoned instant ("2026-09-24T04:35:00Z"),
     * never a bare local time. The columns carry no zone and a bare "2026-09-24T10:05:00" was read
     * by the browser as ITS OWN local time, so any server/browser zone difference shifted every
     * timestamp (BUG-003, BUG-006, and likely more). The zone attached is the server's own, which
     * is the zone {@code LocalDateTime.now()} used when the value was written — correct by
     * construction, whatever the container's TZ is. The UI then renders everything in IST.
     * Registered as a Module bean, so Spring Boot installs it after JavaTimeModule and it takes
     * precedence for LocalDateTime.
     */
    @Bean
    public Module localDateTimeAsZonedInstantModule() {
        SimpleModule module = new SimpleModule("LocalDateTimeAsZonedInstant");
        module.addSerializer(LocalDateTime.class, new SystemZoneDateTimeSerializer());
        module.addDeserializer(LocalDateTime.class, new SystemZoneDateTimeDeserializer());
        return module;
    }
}
