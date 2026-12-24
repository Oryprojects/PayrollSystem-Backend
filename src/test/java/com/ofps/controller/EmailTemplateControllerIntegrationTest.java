package com.ofps.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ofps.config.DataSeeder;
import com.ofps.model.EmailOutbox.MailType;
import com.ofps.model.Employee;
import com.ofps.repository.EmailTemplateRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.service.DocumentIssuedEvent;
import com.ofps.service.EmailService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Settings → E-mails over HTTP (owner, 2026-12-15): the list, saving one e-mail, and that a notice switched on there is really sent
 * through the event bus. Not transactional: a listener that runs after the commit must see the saved switch.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EmailTemplateControllerIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private EmailTemplateRepository templates;
    @Autowired private EmployeeRepository employees;
    @Autowired private ApplicationEventPublisher events;
    @MockBean private EmailService email;
    @MockBean private DataSeeder dataSeeder;

    private final ObjectMapper json = new ObjectMapper();

    @AfterEach
    void clean() {
        templates.deleteAll();
        employees.findByEmployeeId("EMP-ET-1").ifPresent(employees::delete);
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor as(String role) {
        return user("tester." + role).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private MvcResult change(String key, Map<String, Object> body, String role) throws Exception {
        return mvc.perform(put("/api/email-templates/" + key).with(as(role)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body))).andReturn();
    }

    private JsonNode json(MvcResult r) throws Exception {
        return json.readTree(r.getResponse().getContentAsString());
    }

    private JsonNode one(String key) throws Exception {
        for (JsonNode n : json(mvc.perform(get("/api/email-templates").with(as("ADMIN"))).andReturn()).get("data")) {
            if (key.equals(n.get("key").asText())) return n;
        }
        throw new AssertionError("no " + key);
    }

    @Test
    @DisplayName("an Admin sees all eleven e-mails with their placeholders; nobody else does")
    void list() throws Exception {
        MvcResult res = mvc.perform(get("/api/email-templates").with(as("ADMIN"))).andReturn();
        assertThat(res.getResponse().getStatus()).isEqualTo(200);
        JsonNode data = json(res).get("data");
        assertThat(data).hasSize(11);
        assertThat(data.get(0).get("key").asText()).isEqualTo("WELCOME");
        assertThat(data.get(0).get("enabled").asBoolean()).isTrue();
        assertThat(data.get(0).get("optional").asBoolean()).isFalse();
        assertThat(data.get(0).get("customised").asBoolean()).isFalse();
        assertThat(data.get(1).get("key").asText()).isEqualTo("INTERN_CONVERSION");
        assertThat(data.get(1).get("enabled").asBoolean()).isFalse();
        assertThat(data.get(1).get("optional").asBoolean()).isTrue();
        assertThat(data.get(1).get("placeholders").get(0).get("name").asText()).isEqualTo("Employee_Name");
        JsonNode termination = data.get(7);
        assertThat(termination.get("key").asText()).isEqualTo("TERMINATION");
        assertThat(termination.get("assetHandover").asText()).contains("laptop");
        assertThat(termination.get("defaultFnfTimeline").asText()).contains("full and final");
        for (String role : new String[]{"HR", "EMPLOYEE", "MANAGER"}) {
            assertThat(mvc.perform(get("/api/email-templates").with(as(role))).andReturn().getResponse().getStatus())
                    .as(role).isEqualTo(403);
        }
    }

    @Test
    @DisplayName("saving one e-mail keeps it and its switch, and leaves the others as built in")
    void save() throws Exception {
        MvcResult res = change("PAYOUT", Map.of("subject", "A payment for you", "enabled", true,
                "body", "Hi {{Employee_Name}}, your {{Payout_Type}} is coming."), "ADMIN");
        assertThat(res.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(res).get("data").get("subject").asText()).isEqualTo("A payment for you");

        JsonNode payout = one("PAYOUT");
        assertThat(payout.get("enabled").asBoolean()).isTrue();
        assertThat(payout.get("customised").asBoolean()).isTrue();
        assertThat(payout.get("body").asText()).isEqualTo("Hi {{Employee_Name}}, your {{Payout_Type}} is coming.");
        assertThat(payout.get("defaultSubject").asText()).isEqualTo("OryFolks: a payment has been approved for you");
        assertThat(one("WELCOME").get("customised").asBoolean()).isFalse();
        assertThat(one("SALARY_REVISION").get("enabled").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("a bad wording is refused with the reason, an unknown e-mail is not found, and HR cannot change any")
    void refusals() throws Exception {
        MvcResult bad = change("BANK_CHANGED", Map.of("subject", "Hi", "body", "Your pay is {{Salary}}"), "ADMIN");
        assertThat(bad.getResponse().getStatus()).isEqualTo(400);
        assertThat(bad.getResponse().getContentAsString()).contains("{{Salary}}");

        MvcResult missing = change("WELCOME", Map.of("subject", "Hi", "body", "Hello {{Employee_Name}}"), "ADMIN");
        assertThat(missing.getResponse().getStatus()).isEqualTo(400);
        assertThat(missing.getResponse().getContentAsString()).contains("{{Temporary_Password}}");

        MvcResult off = change("WELCOME", Map.of("subject", "Hi", "enabled", false,
                "body", "Hello {{Employee_Name}} {{Temporary_Password}}"), "ADMIN");
        assertThat(off.getResponse().getStatus()).isEqualTo(400);
        assertThat(off.getResponse().getContentAsString()).contains("cannot be switched off");

        assertThat(change("NOPE", Map.of("subject", "Hi", "body", "Hello"), "ADMIN").getResponse().getStatus()).isEqualTo(404);
        assertThat(change("PAYOUT", Map.of("subject", "Hi", "body", "Hello {{Payout_Type}}"), "HR").getResponse().getStatus()).isEqualTo(403);
        assertThat(templates.count()).isZero();
    }

    @Test
    @DisplayName("the termination e-mail is saved here as before, with its two default texts, and its own screen's API agrees")
    void termination() throws Exception {
        MvcResult res = change("TERMINATION", Map.of("subject", "Goodbye", "body", "Hello {{Employee_Name}}, last day {{Last_Working_Day}}.\n{{FnF_Timeline}}",
                "assetHandover", "Return the laptop.", "fnfTimeline", "Within 45 days."), "ADMIN");
        assertThat(res.getResponse().getStatus()).as(res.getResponse().getContentAsString()).isEqualTo(200);

        JsonNode t = one("TERMINATION");
        assertThat(t.get("subject").asText()).isEqualTo("Goodbye");
        assertThat(t.get("assetHandover").asText()).isEqualTo("Return the laptop.");
        assertThat(t.get("customised").asBoolean()).isTrue();
        JsonNode old = json(mvc.perform(get("/api/termination-email/template").with(as("ADMIN"))).andReturn());
        assertThat(old.get("data").get("subject").asText()).isEqualTo("Goodbye");
        assertThat(old.get("data").get("fnfTimeline").asText()).isEqualTo("Within 45 days.");

        MvcResult noDay = change("TERMINATION", Map.of("subject", "Bye", "body", "Hello {{Employee_Name}}"), "ADMIN");
        assertThat(noDay.getResponse().getStatus()).isEqualTo(400);
        MvcResult off = change("TERMINATION", Map.of("subject", "Bye", "enabled", false,
                "body", "Hello {{Employee_Name}} {{Last_Working_Day}}"), "ADMIN");
        assertThat(off.getResponse().getStatus()).isEqualTo(400);
    }

    @Test
    @DisplayName("a notice is sent through the event bus only after an Admin switches it on")
    void sentOnlyWhenOn() throws Exception {
        Employee e = new Employee();
        e.setEmployeeId("EMP-ET-1");
        e.setName("Asha Notice");
        e.setEmail("asha.notice@oryfolks.com");
        e.setDepartment("Engineering");
        e.setStatus("Active");
        e.setIsDeleted(false);
        employees.save(e);

        events.publishEvent(new DocumentIssuedEvent("EMP-ET-1", "FORM_16"));
        verify(email, never()).sendScenarioMail(org.mockito.ArgumentMatchers.any(), anyString(), anyString(), anyString());

        MvcResult res = change("DOCUMENT_ISSUED", Map.of("subject", "A paper for you", "enabled", true,
                "body", "Hi {{Employee_Name}}: {{Document_Type}}"), "ADMIN");
        assertThat(res.getResponse().getStatus()).isEqualTo(200);
        events.publishEvent(new DocumentIssuedEvent("EMP-ET-1", "FORM_16"));

        verify(email).sendScenarioMail(eq(MailType.DOCUMENT_ISSUED), eq("asha.notice@oryfolks.com"), eq("A paper for you"),
                contains("Hi Asha Notice: Form 16"));
    }
}
