package com.ofps.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ofps.config.DataSeeder;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.SalaryRevision;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.SalaryRevisionRepository;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** A wrongly typed salary can be typed over until something has been paid on it (owner, 2026-12-14). Real HTTP path. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@DisplayName("Correcting a mistyped salary")
class PayCorrectionIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private EmployeeRepository employees;
    @Autowired private PayslipRepository payslips;
    @Autowired private SalaryRevisionRepository revisions;
    @Autowired private com.ofps.service.CompensationResolver resolver;

    @MockBean private DataSeeder dataSeeder;

    private final ObjectMapper json = new ObjectMapper();
    private Long id;

    @BeforeEach
    void seed() {
        Employee e = new Employee();
        e.setEmployeeId("EMP-C-001");
        e.setName("Kiran Typo");
        e.setEmail("kiran.c@oryfolks.com");
        e.setDepartment("Engineering");
        e.setJoinDate(LocalDate.of(2026, 12, 1));
        e.setStatus("Active");
        e.setSalary(new BigDecimal("500000.00"));       // one zero too many
        e.setAnnualCtc(new BigDecimal("6033600.00"));
        e.setEmploymentType("Full-Time");
        e.setIsDeleted(false);
        id = employees.save(e).getId();

        SalaryRevision typed = new SalaryRevision();    // as an upload of the wrong figure leaves it
        typed.setEmployeeId("EMP-C-001");
        typed.setNewSalary(e.getSalary());
        typed.setNewAnnualCtc(e.getAnnualCtc());
        typed.setChangedBy("admin");
        revisions.save(typed);

        SalaryRevision reworked = new SalaryRevision();  // the company's re-working of the same wrong figure
        reworked.setEmployeeId("EMP-C-001");
        reworked.setSource(SalaryRevision.SOURCE_STRUCTURE_RULE);
        reworked.setOldSalary(e.getSalary());
        reworked.setNewSalary(e.getSalary());
        reworked.setOldAnnualCtc(e.getAnnualCtc());
        reworked.setNewAnnualCtc(e.getAnnualCtc());
        reworked.setEffectiveFrom(LocalDate.of(2026, 12, 21));
        reworked.setChangedBy("admin");
        revisions.save(reworked);
    }

    private static RequestPostProcessor as(String role) {
        return user(role.toLowerCase() + ".c").authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private MockHttpServletResponse save(Map<String, Object> body) throws Exception {
        return mvc.perform(put("/api/employees/" + id).with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body))).andReturn().getResponse();
    }

    private String rule(String role) throws Exception {
        MockHttpServletResponse res = mvc.perform(get("/api/employees/" + id + "/pay-correction").with(as(role))).andReturn().getResponse();
        return res.getStatus() + " " + res.getContentAsString();
    }

    private Employee stored() {
        return employees.findById(id).orElseThrow();
    }

    @Test
    @DisplayName("before any payslip the Admin corrects it, with a reason; the wrong figure leaves the person's history")
    void correctedBeforeTheFirstPayslip() throws Exception {
        assertThat(rule("ADMIN")).startsWith("200").contains("\"allowed\":true");

        MockHttpServletResponse noReason = save(Map.of("salary", 50000));
        assertThat(noReason.getStatus()).isEqualTo(400);
        assertThat(noReason.getContentAsString()).contains("Say why");

        MockHttpServletResponse fixed = save(Map.of("salary", 50000, "salaryChangeReason", "Typed one zero too many"));
        assertThat(fixed.getStatus()).as(fixed.getContentAsString()).isEqualTo(200);
        assertThat(stored().getSalary()).isEqualByComparingTo("50000");
        assertThat(stored().getAnnualCtc()).isEqualByComparingTo("633600");   // (50,000 + 1,800 PF + 1,000) x 12

        List<SalaryRevision> history = revisions.findByEmployeeIdOrderByChangedAtDesc("EMP-C-001");
        assertThat(history).filteredOn(SalaryRevision::shownToEmployee).isEmpty();
        assertThat(history).filteredOn(r -> SalaryRevision.SOURCE_CORRECTION.equals(r.getSource())).singleElement()
                .satisfies(r -> assertThat(r.getReason()).isEqualTo("Typed one zero too many"));
        // the retired re-working no longer pins the wrong figure on an earlier month
        assertThat(resolver.monthlyGrossFor(stored(), LocalDate.of(2026, 11, 21))).isEqualByComparingTo("50000");
    }

    @Test
    @DisplayName("once there is a payslip it is locked, whatever reason is given")
    void lockedAfterTheFirstPayslip() throws Exception {
        Payslip slip = new Payslip();
        slip.setEmployeeId("EMP-C-001");
        slip.setMonth("December");
        slip.setYear(2026);
        slip.setStatus("Generated");
        payslips.save(slip);

        assertThat(rule("ADMIN")).contains("\"allowed\":false").contains("already have a payslip");
        MockHttpServletResponse res = save(Map.of("salary", 50000, "salaryChangeReason", "Typed wrong"));
        assertThat(res.getStatus()).isEqualTo(409);
        assertThat(stored().getSalary()).isEqualByComparingTo("500000");
    }

    @Test
    @DisplayName("only the Admin is told whether it can be corrected")
    void adminOnly() throws Exception {
        assertThat(rule("HR")).startsWith("403");
        assertThat(rule("MANAGER")).startsWith("403");
    }
}
