package com.ofps.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Who last changed the compensation pay structure, when and why is read and written only by CompensationStructure. It must not be in
 * the general settings JSON: HR and managers read that, and the Settings page sends all of it back when it saves, so a copy of it in
 * there could overwrite what was recorded with an old one, or let a body to PUT /api/settings forge a change.
 */
class CompanySettingsCompensationJsonTest {

    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Test
    @DisplayName("the last-change record is not in the settings JSON, saved or not")
    void notSerialised() throws Exception {
        CompanySettings s = new CompanySettings();
        s.setCompanyName("Ory Folks");
        s.setCompensationPolicyChangedBy("admin");
        s.setCompensationPolicyChangedAt(java.time.LocalDateTime.of(2026, 11, 8, 10, 30));
        s.setCompensationPolicyChangeReason("Board decision");

        String out = json.writeValueAsString(s);

        assertThat(out).contains("\"companyName\":\"Ory Folks\"");
        assertThat(out).doesNotContain("compensation").doesNotContain("Board decision").doesNotContain("PolicyChange");
    }

    @Test
    @DisplayName("a settings body that names them cannot set them")
    void notDeserialised() throws Exception {
        CompanySettings s = json.readValue("{\"companyName\":\"Ory Folks\","
                + "\"compensationPolicyChangedBy\":\"someone\",\"compensationPolicyChangedAt\":\"2026-11-08T10:30:00\","
                + "\"compensationPolicyChangeReason\":\"made up\"}", CompanySettings.class);

        assertThat(s.getCompanyName()).isEqualTo("Ory Folks");
        assertThat(s.getCompensationPolicyChangedBy()).as("who last changed them cannot be set from outside either").isNull();
        assertThat(s.getCompensationPolicyChangedAt()).isNull();
        assertThat(s.getCompensationPolicyChangeReason()).isNull();
    }
}
