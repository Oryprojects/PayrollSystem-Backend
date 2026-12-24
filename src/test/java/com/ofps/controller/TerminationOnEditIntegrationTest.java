package com.ofps.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ofps.config.DataSeeder;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import com.ofps.service.EmailService;
import com.ofps.service.EmploymentEndedEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Marking someone Terminated on the edit screen: the preview, the last working day and the e-mail (owner, 2026-12-14). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@RecordApplicationEvents
class TerminationOnEditIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private EmployeeRepository employees;
    @Autowired private ApplicationEvents events;
    @MockBean private EmailService email;
    @MockBean private DataSeeder dataSeeder;

    private final ObjectMapper json = new ObjectMapper();

    private Long person(String employeeId, String status) {
        Employee e = new Employee();
        e.setEmployeeId(employeeId);
        e.setName("Asha " + employeeId);
        e.setEmail(employeeId.toLowerCase() + "@oryfolks.com");
        e.setDepartment("Engineering");
        e.setJoinDate(LocalDate.of(2022, 4, 1));
        e.setStatus(status);
        e.setIsDeleted(false);
        return employees.save(e).getId();
    }

    private MockHttpServletResponse update(Long id, Map<String, Object> patch) throws Exception {
        return mvc.perform(put("/api/employees/" + id)
                .with(user("admin.t").authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(patch)))
                .andReturn().getResponse();
    }

    private void setStatus(Long id, String status) throws Exception {
        Map<String, Object> patch = new LinkedHashMap<>(Map.of("status", status));
        if ("Terminated".equals(status) || "Absconded".equals(status)) patch.put("lastWorkingDay", "2027-01-31");
        MockHttpServletResponse res = update(id, patch);
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(200);
    }

    private long told() {
        return events.stream(EmploymentEndedEvent.class).count();
    }

    @Test
    @DisplayName("Active to Terminated raises the e-mail once; saving again, or a status that is not Terminated, does not")
    void onlyTheMomentTheyAreLetGo() throws Exception {
        Long asha = person("EMP-T-101", "Active");
        setStatus(asha, "Notice Period");
        assertThat(told()).isZero();

        setStatus(asha, "Terminated");
        assertThat(told()).isEqualTo(1);
        setStatus(asha, "Terminated");
        setStatus(person("EMP-T-102", "Active"), "Absconded");
        setStatus(person("EMP-T-103", "Deceased"), "Terminated");
        assertThat(told()).isEqualTo(1);
        assertThat(employees.findById(asha).orElseThrow().getLastWorkingDay()).isEqualTo(LocalDate.of(2027, 1, 31));
    }

    @Test
    @DisplayName("a termination needs a last working day, and putting them back to work removes it")
    void theLastWorkingDay() throws Exception {
        Long asha = person("EMP-T-104", "Active");

        MockHttpServletResponse refused = update(asha, Map.of("status", "Terminated"));
        assertThat(refused.getStatus()).isEqualTo(400);
        assertThat(refused.getContentAsString()).contains("last working day");

        setStatus(asha, "Terminated");
        setStatus(asha, "Active");
        assertThat(employees.findById(asha).orElseThrow().getLastWorkingDay()).isNull();
    }

    @Test
    @DisplayName("the preview shows the filled e-mail and both addresses, and sends nothing")
    void preview() throws Exception {
        person("EMP-T-105", "Active");

        MockHttpServletResponse res = mvc.perform(post("/api/termination-email/preview")
                .with(user("hr.t").authorities(new SimpleGrantedAuthority("ROLE_HR")))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("employeeId", "EMP-T-105", "lastWorkingDay", "2027-01-31",
                        "personalEmail", "asha.home@example.com", "fnfTimeline", "Within 30 days."))))
                .andReturn().getResponse();

        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(200);
        assertThat(res.getContentAsString()).contains("emp-t-105@oryfolks.com", "asha.home@example.com",
                "Asha EMP-T-105", "31 January 2027", "Within 30 days.");
        assertThat(told()).isZero();
    }
}
