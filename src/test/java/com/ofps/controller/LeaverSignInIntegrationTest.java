package com.ofps.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ofps.config.DataSeeder;
import com.ofps.model.Employee;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * Someone who has left signs in with their own password and reaches their payslips and the documents HR issued, and nothing
 * else (owner, 2026-12-13). Real sign-in, real token.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@DisplayName("A leaver's read-only sign-in")
class LeaverSignInIntegrationTest {

    private static final String EMAIL = "lata.l@oryfolks.com";
    private static final byte[] PDF = "%PDF-1.4 a test file".getBytes(StandardCharsets.US_ASCII);

    @Autowired private MockMvc mvc;
    @Autowired private EmployeeRepository employees;
    @Autowired private UserRepository users;
    @Autowired private PasswordEncoder passwords;

    @MockBean private DataSeeder dataSeeder;

    private final ObjectMapper json = new ObjectMapper();
    private final String password = "T1!" + UUID.randomUUID();
    private String token;

    @BeforeEach
    void signIn() throws Exception {
        Employee e = new Employee();
        e.setEmployeeId("EMP-L-001");
        e.setName("Lata Left");
        e.setEmail(EMAIL);
        e.setDepartment("Engineering");
        e.setJoinDate(LocalDate.of(2022, 4, 1));
        e.setStatus("Terminated");
        e.setSalary(new BigDecimal("50000.00"));
        e.setIsDeleted(false);
        employees.save(e);
        User u = new User();
        u.setUsername("lata.l");
        u.setEmail(EMAIL);
        u.setPassword(passwords.encode(password));
        u.setRole(Role.EMPLOYEE);
        users.save(u);

        MockHttpServletResponse res = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("usernameOrEmail", EMAIL, "password", password)))).andReturn().getResponse();
        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(200);
        assertThat(json.readTree(res.getContentAsString()).findValue("leaver").asBoolean()).isTrue();
        token = json.readTree(res.getContentAsString()).findValue("accessToken").asText();
    }

    private MockHttpServletResponse as(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + token)).andReturn().getResponse();
    }

    @Test
    @DisplayName("their payslips, documents and security settings open")
    void whatIsTheirs() throws Exception {
        assertThat(as(get("/api/employee/payslips")).getStatus()).isEqualTo(200);
        assertThat(as(get("/api/employee/documents")).getStatus()).isEqualTo(200);
        assertThat(as(get("/api/employee/2fa/status")).getStatus()).isEqualTo(200);
        assertThat(as(get("/api/settings/public")).getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("every company screen and every change is refused")
    void nothingElse() throws Exception {
        for (MockHttpServletRequestBuilder request : new MockHttpServletRequestBuilder[] {
                get("/api/notifications"), get("/api/employee/holidays"), get("/api/employee/pay-updates"),
                get("/api/employees/profile/EMP-L-001"),
                post("/api/employee/documents/submit") }) {
            MockHttpServletResponse res = as(request);
            assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(403);
        }
        assertThat(as(get("/api/employee/holidays")).getContentAsString()).contains("read-only");
        assertThat(as(get("/api/employee/payslips/EMP-L-999").param("month", "OCT").param("year", "2026")).getStatus()).isEqualTo(403);
        assertThat(as(get("/api/employees")).getStatus()).isEqualTo(403);
    }

    @Test
    @DisplayName("a document HR issues can be downloaded by them; only a PDF can be issued")
    void issuedDocuments() throws Exception {
        var hr = user("hr.l").authorities(new SimpleGrantedAuthority("ROLE_HR"));
        var notPdf = new MockMultipartFile("file", "form16.pdf", "application/pdf", "<html>".getBytes(StandardCharsets.US_ASCII));
        assertThat(mvc.perform(multipart("/api/hr/issued-documents/EMP-L-001").file(notPdf).param("documentType", "FORM_16").with(hr))
                .andReturn().getResponse().getStatus()).isEqualTo(400);

        var file = new MockMultipartFile("file", "form16.pdf", "application/pdf", PDF);
        MockHttpServletResponse issued = mvc.perform(multipart("/api/hr/issued-documents/EMP-L-001").file(file)
                .param("documentType", "FORM_16").with(hr)).andReturn().getResponse();
        assertThat(issued.getStatus()).as(issued.getContentAsString()).isEqualTo(200);
        long id = json.readTree(issued.getContentAsString()).path("data").path("id").asLong();

        assertThat(as(get("/api/employee/documents")).getContentAsString()).contains("FORM_16").contains("ISSUED")
                .doesNotContain("\"content\"");
        MockHttpServletResponse file16 = as(get("/api/employee/documents/" + id + "/download"));
        assertThat(file16.getStatus()).isEqualTo(200);
        assertThat(file16.getContentAsByteArray()).isEqualTo(PDF);
        assertThat(as(delete("/api/hr/issued-documents/" + id)).getStatus()).isEqualTo(403);
    }
}
