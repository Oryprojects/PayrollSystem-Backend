package com.ofps.actuator;

import com.ofps.config.DataSeeder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Smoke test: the Actuator health endpoint that backs the docker-compose healthcheck is
 * public and returns UP. Boots the lightweight H2 context (profile {@code test}); the DB
 * health indicator is UP because H2 is up. Also confirms the endpoint is reachable without
 * authentication (it is in the SecurityConfig permit list).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ActuatorHealthSmokeTest {

    @Autowired
    private MockMvc mvc;

    @MockBean
    private DataSeeder dataSeeder; // deterministic context startup

    @Test
    @DisplayName("/actuator/health is public and returns UP")
    void healthIsUp() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }
}
