package com.ofps.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ofps.config.DataSeeder;
import com.ofps.model.SalaryRevision;
import com.ofps.repository.PayCycleChangeRepository;
import com.ofps.repository.SalaryRevisionRepository;
import com.ofps.service.PayCycleSchedule;
import com.ofps.service.PayCycleService;
import com.ofps.service.PayPeriodCalculator;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** Choosing the pay cycle in Settings (owner, 2026-12-15). Real HTTP path, and committed, as the choice is published on commit. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DisplayName("Choosing the pay cycle")
class PayCycleIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private PayCycleService service;
    @Autowired private PayCycleChangeRepository changes;
    @Autowired private SalaryRevisionRepository revisions;

    @MockBean private DataSeeder dataSeeder;

    private final ObjectMapper json = new ObjectMapper();
    private final List<Long> made = new ArrayList<>();

    @AfterEach
    void clean() {
        changes.deleteAll();
        revisions.deleteAllById(made);
        PayPeriodCalculator.useSchedule(PayCycleSchedule.DEFAULT);
    }

    private static RequestPostProcessor as(String role) {
        return user(role.toLowerCase()).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private MockHttpServletResponse choose(String role, String rule) throws Exception {
        return mvc.perform(put("/api/settings/pay-cycle").with(as(role)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"rule\":\"" + rule + "\"}")).andReturn().getResponse();
    }

    private Long revisionFrom(LocalDate effectiveFrom) {
        SalaryRevision r = new SalaryRevision();
        r.setEmployeeId("EMP-CYCLE-1");
        r.setNewSalary(new BigDecimal("600000"));
        r.setEffectiveFrom(effectiveFrom);
        r.setChangedBy("admin");
        Long id = revisions.save(r).getId();
        made.add(id);
        return id;
    }

    private LocalDate effectiveFrom(Long id) {
        return revisions.findById(id).orElseThrow().getEffectiveFrom();
    }

    @Test
    @DisplayName("Starts from the next untouched pay month, and dates waiting on later months move with it - and back")
    void chooseAndUndo() throws Exception {
        YearMonth from = service.firstChangeableMonth(LocalDate.now());
        LocalDate past = from.minusMonths(3).atDay(21);
        Long old = revisionFrom(past);
        Long first = revisionFrom(from.minusMonths(1).atDay(21));       // the first month under the new rule
        Long second = revisionFrom(from.atDay(21));                     // the one after it

        MockHttpServletResponse res = choose("ADMIN", "DAY_25");

        assertThat(res.getStatus()).isEqualTo(200);
        JsonNode body = json.readTree(res.getContentAsString());
        assertThat(body.get("rule").asText()).isEqualTo("DAY_25");
        assertThat(body.get("pending").get("end").asText()).isEqualTo(from.atDay(25).toString());
        assertThat(PayPeriodCalculator.cycleStartOf(from.getMonthValue(), from.getYear())).isEqualTo(from.minusMonths(1).atDay(21));
        assertThat(PayPeriodCalculator.cycleEndOf(from.getMonthValue(), from.getYear())).isEqualTo(from.atDay(25));
        assertThat(effectiveFrom(old)).isEqualTo(past);
        assertThat(effectiveFrom(first)).isEqualTo(from.minusMonths(1).atDay(21));
        assertThat(effectiveFrom(second)).isEqualTo(from.atDay(26));

        res = choose("ADMIN", "DAY_20");

        body = json.readTree(res.getContentAsString());
        assertThat(body.get("pending").isNull()).isTrue();
        assertThat(changes.count()).isZero();
        assertThat(effectiveFrom(second)).isEqualTo(from.atDay(21));
    }

    @Test
    @DisplayName("Only an Admin changes it; HR can read it; an unknown choice is refused")
    void whoMay() throws Exception {
        assertThat(choose("HR", "DAY_25").getStatus()).isEqualTo(403);
        assertThat(choose("ADMIN", "DAY_18").getStatus()).isEqualTo(400);
        assertThat(changes.count()).isZero();

        MockHttpServletResponse res = mvc.perform(get("/api/settings/pay-cycle").with(as("HR"))).andReturn().getResponse();
        assertThat(res.getStatus()).isEqualTo(200);
        JsonNode body = json.readTree(res.getContentAsString());
        assertThat(body.get("rule").asText()).isEqualTo("DAY_20");
        assertThat(body.get("options")).hasSize(3);
    }

    private MockHttpServletResponse monthOf(String role, String month, String year) throws Exception {
        return mvc.perform(get("/api/settings/pay-cycle/month").with(as(role)).param("month", month).param("year", year))
                .andReturn().getResponse();
    }

    @Test
    @DisplayName("The days of one pay month: the 21st-to-20th span today, and the changed span for a month after an Admin changes the cycle")
    void daysOfOnePayMonth() throws Exception {
        // the default cycle: DEC 2026 = 21 Nov - 20 Dec, 30 days; AUG 2026 = 21 Jul - 20 Aug, 31 days (calendar days, whatever the weekdays)
        JsonNode dec = json.readTree(monthOf("ADMIN", "12", "2026").getContentAsString());
        assertThat(dec.get("start").asText()).isEqualTo("2026-11-21");
        assertThat(dec.get("end").asText()).isEqualTo("2026-12-20");
        assertThat(dec.get("days").asInt()).isEqualTo(30);
        assertThat(json.readTree(monthOf("ADMIN", "8", "2026").getContentAsString()).get("days").asInt()).isEqualTo(31);

        YearMonth from = service.firstChangeableMonth(LocalDate.now());
        assertThat(choose("ADMIN", "DAY_25").getStatus()).isEqualTo(200);

        // the first month under the new rule runs from the old cycle's start to the new end: longer by the 5 extra days
        JsonNode first = json.readTree(monthOf("HR", String.valueOf(from.getMonthValue()), String.valueOf(from.getYear())).getContentAsString());
        assertThat(first.get("start").asText()).isEqualTo(from.minusMonths(1).atDay(21).toString());
        assertThat(first.get("end").asText()).isEqualTo(from.atDay(25).toString());
        assertThat(first.get("days").asInt()).isEqualTo(
                (int) java.time.temporal.ChronoUnit.DAYS.between(from.minusMonths(1).atDay(21), from.atDay(25)) + 1);
        // a month before the change is untouched
        YearMonth before = from.minusMonths(1);
        JsonNode old = json.readTree(monthOf("MANAGER", String.valueOf(before.getMonthValue()), String.valueOf(before.getYear())).getContentAsString());
        assertThat(old.get("end").asText()).isEqualTo(before.atDay(20).toString());
    }

    @Test
    @DisplayName("A pay month outside 1-12 or an absurd year is refused; an ordinary employee cannot ask")
    void daysOfOnePayMonth_refusals() throws Exception {
        assertThat(monthOf("ADMIN", "0", "2026").getStatus()).isEqualTo(400);
        assertThat(monthOf("ADMIN", "13", "2026").getStatus()).isEqualTo(400);
        assertThat(monthOf("ADMIN", "5", "1850").getStatus()).isEqualTo(400);
        assertThat(monthOf("EMPLOYEE", "5", "2026").getStatus()).isEqualTo(403);
    }
}
