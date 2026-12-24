package com.ofps.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ofps.config.DataSeeder;
import com.ofps.model.Employee;
import com.ofps.model.Role;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.SalaryRevisionService;
import jakarta.persistence.EntityManager;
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
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * A manager may save their own My Profile page, but only the harmless personal fields on it.
 * Everything that decides pay, standing, authority or where the salary is paid stays out of
 * reach of {@code PUT /api/employees/{id}} for a non-Admin caller. Bank details have a path of
 * their own: a change request that an Admin approves (the Compliance &amp; Banking tab of
 * {@code ProfilePage.jsx} submits it; {@code ApprovalsController.applyFieldChange} applies it).
 *
 * <p>Runs the real HTTP path (security, controller, service, H2 rows) rather than the service
 * alone, because the hole was in how the pieces fit: the guard let a manager through, and the
 * service then applied every field in the body.
 *
 * <p>{@code @Transactional}: each test's rows are rolled back, so nothing leaks into the other
 * H2-backed suites that share this context.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@DisplayName("PUT /api/employees/{id}: a manager's own record")
class EmployeeControllerManagerSelfEditTest {

    private static final String MANAGER_EMAIL = "mgr.selfedit@oryfolks.com";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private EmployeeRepository employees;
    @Autowired private UserRepository users;
    @Autowired private SalaryRevisionService salaryRevisions;
    @Autowired private EntityManager em;

    /** Keep context startup deterministic — no seeded users or payslips (mirrors RbacMatrixTest). */
    @MockBean private DataSeeder dataSeeder;

    private Employee manager;
    private Employee colleague;

    @BeforeEach
    void seed() {
        User login = new User();
        login.setUsername("mgr.selfedit");
        login.setEmail(MANAGER_EMAIL);
        login.setPassword("not-a-real-hash");
        login.setRole(Role.MANAGER);
        users.save(login);

        manager = employees.save(employee("EMP-T-001", MANAGER_EMAIL, "Meera Manager", "ABCDE1234F"));
        colleague = employees.save(employee("EMP-T-002", "colleague@oryfolks.com", "Chandra Colleague", "PQRST6789K"));
    }

    private Employee employee(String code, String email, String name, String pan) {
        Employee e = new Employee();
        e.setEmployeeId(code);
        e.setName(name);
        e.setEmail(email);
        e.setRole("Engineering Manager");
        e.setDesignation("Engineering Manager");
        e.setDepartment("Engineering");
        e.setJoinDate(LocalDate.of(2022, 4, 1));
        e.setStatus("Active");
        e.setSalary(new BigDecimal("100000.00"));
        e.setAnnualCtc(new BigDecimal("1200000.00"));
        e.setReportingManager("admin@oryfolks.com");
        e.setEmploymentType("Full-time");
        e.setWorkLocation("Hyderabad");
        e.setWorkState("Telangana");
        e.setNationality("Indian");
        e.setTaxRegime("NEW_REGIME");
        e.setPhone("9876500001");
        e.setAddress("10 Old Road");
        e.setGender("Female");
        e.setDateOfBirth(LocalDate.of(1985, 6, 15));
        e.setMaritalStatus("Married");
        e.setBloodGroup("O+");
        e.setEmergencyContactName("Ravi Kumar");
        e.setEmergencyContactPhone("9876500002");
        e.setRelationship("Spouse");
        e.setBankName("State Bank");
        e.setBankAccountNumber("604820931756");
        e.setIfscCode("SBIN0001234");
        e.setAccountType("Savings");
        e.setPanNumber(pan);   // PAN is unique per person; the duplicate check looks it up
        e.setIsDeleted(false);
        return e;
    }

    private static RequestPostProcessor as(String username, String role) {
        return user(username).authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    private RequestPostProcessor asManager() { return as("mgr.selfedit", "MANAGER"); }

    private MockHttpServletResponse putAs(RequestPostProcessor who, Long id, Map<String, Object> body) throws Exception {
        return mvc.perform(put("/api/employees/" + id).with(who)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andReturn().getResponse();
    }

    /** Status check that prints the response body on failure, so a 400 says which rule fired. */
    private static void assertStatus(MockHttpServletResponse res, int expected) throws Exception {
        assertThat(res.getStatus())
                .as("HTTP status (response body: %s)", res.getContentAsString())
                .isEqualTo(expected);
    }

    private Employee reload(Employee e) {
        em.flush();
        em.clear();
        return employees.findById(e.getId()).orElseThrow();
    }

    /** What a manager would send to lift their own pay, rank and payout details. Every value is
     *  one the old code accepted as valid, so a pass here means the field was ignored, not rejected. */
    private Map<String, Object> grabForPayAndRank() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("salary", 200000.0);
        body.put("annualCtc", 2400000.0);
        body.put("variablePayPct", 40.0);
        body.put("department", "Human Resources");
        body.put("designation", "Director");
        body.put("role", "Director");
        body.put("status", "Inactive");
        body.put("reportingManager", "someone.else@oryfolks.com");
        body.put("employmentType", "Contract");
        body.put("workLocation", "Mumbai");
        body.put("workState", "Maharashtra");
        body.put("taxRegime", "OLD_REGIME");
        body.put("probationEndDate", "2030-01-01");
        body.put("joinDate", "2020-01-01");
        body.put("email", "renamed.manager@oryfolks.com");
        body.put("bankName", "Other Bank");
        body.put("bankAccountNumber", "999988887777");
        body.put("ifscCode", "HDFC0000001");
        body.put("accountType", "Current");
        body.put("panNumber", "ZZZZZ9999Z");
        body.put("uan", "100200300400");
        return body;
    }

    @Test
    @DisplayName("pay, rank, status, reporting line and employment terms cannot be changed")
    void manager_cannotChangePayRankOrStanding() throws Exception {
        assertStatus(putAs(asManager(), manager.getId(), grabForPayAndRank()), 200);

        Employee after = reload(manager);
        assertThat(after.getSalary()).isEqualByComparingTo("100000");
        assertThat(after.getAnnualCtc()).isEqualByComparingTo("1200000");
        assertThat(after.getVariablePayPct()).isNull();
        assertThat(after.getDepartment()).isEqualTo("Engineering");
        assertThat(after.getDesignation()).isEqualTo("Engineering Manager");
        assertThat(after.getRole()).isEqualTo("Engineering Manager");
        assertThat(after.getStatus()).isEqualTo("Active");
        assertThat(after.getReportingManager()).isEqualTo("admin@oryfolks.com");
        assertThat(after.getEmploymentType()).isEqualTo("Full-time");
        assertThat(after.getWorkLocation()).isEqualTo("Hyderabad");
        assertThat(after.getWorkState()).isEqualTo("Telangana");
        assertThat(after.getTaxRegime()).isEqualTo("NEW_REGIME");
        assertThat(after.getProbationEndDate()).isNull();
        assertThat(after.getJoinDate()).isEqualTo(LocalDate.of(2022, 4, 1));
        assertThat(after.getEmail()).isEqualTo(MANAGER_EMAIL);
    }

    @Test
    @DisplayName("bank details and statutory ids cannot be changed directly (they go through a request)")
    void manager_cannotChangeBankDetailsOrStatutoryIds() throws Exception {
        assertStatus(putAs(asManager(), manager.getId(), grabForPayAndRank()), 200);

        Employee after = reload(manager);
        assertThat(after.getBankName()).isEqualTo("State Bank");
        assertThat(after.getBankAccountNumber()).isEqualTo("604820931756");
        assertThat(after.getIfscCode()).isEqualTo("SBIN0001234");
        assertThat(after.getAccountType()).isEqualTo("Savings");
        assertThat(after.getPanNumber()).isEqualTo("ABCDE1234F");
        assertThat(after.getUan()).isNull();
    }

    @Test
    @DisplayName("no salary revision is recorded for a manager's own save")
    void manager_ownSave_recordsNoSalaryRevision() throws Exception {
        assertStatus(putAs(asManager(), manager.getId(), grabForPayAndRank()), 200);

        assertThat(salaryRevisions.listForEmployee("EMP-T-001")).isEmpty();
    }

    @Test
    @DisplayName("the response shows what is stored, not what was asked for")
    void manager_responseReflectsStoredValues() throws Exception {
        Map<String, Object> body = grabForPayAndRank();
        body.put("phone", "9123456780");

        MockHttpServletResponse res = putAs(asManager(), manager.getId(), body);
        assertStatus(res, 200);
        JsonNode shown = json.readTree(res.getContentAsString());
        assertThat(shown.get("annualCtc").asDouble()).isEqualTo(1200000.0);
        assertThat(shown.get("department").asText()).isEqualTo("Engineering");
        assertThat(shown.get("bankAccountNumber").asText()).isEqualTo("604820931756");
        assertThat(shown.get("phone").asText()).isEqualTo("9123456780");
    }

    @Test
    @DisplayName("the personal fields on My Profile still save")
    void manager_canStillSaveThePersonalFields() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "Meera M Manager");
        body.put("gender", "Other");
        body.put("dateOfBirth", "1986-07-20");
        body.put("phone", "9123456780");
        body.put("maritalStatus", "Single");
        body.put("bloodGroup", "A+");
        body.put("address", "22 New Street");
        body.put("emergencyContactName", "Sita Devi");
        body.put("emergencyContactPhone", "9123456781");
        body.put("relationship", "Mother");

        assertStatus(putAs(asManager(), manager.getId(), body), 200);

        Employee after = reload(manager);
        assertThat(after.getName()).isEqualTo("Meera M Manager");
        assertThat(after.getGender()).isEqualTo("Other");
        assertThat(after.getDateOfBirth()).isEqualTo(LocalDate.of(1986, 7, 20));
        assertThat(after.getPhone()).isEqualTo("9123456780");
        assertThat(after.getMaritalStatus()).isEqualTo("Single");
        assertThat(after.getBloodGroup()).isEqualTo("A+");
        assertThat(after.getAddress()).isEqualTo("22 New Street");
        assertThat(after.getEmergencyContactName()).isEqualTo("Sita Devi");
        assertThat(after.getEmergencyContactPhone()).isEqualTo("9123456781");
        assertThat(after.getRelationship()).isEqualTo("Mother");
    }

    @Test
    @DisplayName("a full-profile save that echoes unchanged protected values still works")
    void manager_fullProfileEcho_savesAndChangesOnlyThePersonalFields() throws Exception {
        // The My Profile page sends the whole profile it loaded, edited fields included.
        Map<String, Object> echo = new LinkedHashMap<>();
        echo.put("id", manager.getId());
        echo.put("employeeId", "EMP-T-001");
        echo.put("name", "Meera Manager");
        echo.put("email", MANAGER_EMAIL);
        echo.put("department", "Engineering");
        echo.put("designation", "Engineering Manager");
        echo.put("status", "Active");
        echo.put("salary", 100000.0);
        echo.put("annualCtc", 1200000.0);
        echo.put("reportingManager", "admin@oryfolks.com");
        echo.put("bankName", "State Bank");
        echo.put("bankAccountNumber", "604820931756");
        echo.put("ifscCode", "SBIN0001234");
        echo.put("panNumber", "ABCDE1234F");
        echo.put("phone", "9123456780");

        assertStatus(putAs(asManager(), manager.getId(), echo), 200);

        Employee after = reload(manager);
        assertThat(after.getPhone()).isEqualTo("9123456780");
        assertThat(after.getAnnualCtc()).isEqualByComparingTo("1200000");
        assertThat(after.getBankAccountNumber()).isEqualTo("604820931756");
    }

    @Test
    @DisplayName("a manager still cannot touch anyone else's record")
    void manager_cannotEditAColleague() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("phone", "9000000000");

        assertStatus(putAs(asManager(), colleague.getId(), body), 403);

        assertThat(reload(colleague).getPhone()).isEqualTo("9876500001");
    }

    @Test
    @DisplayName("Admin still edits department and bank details; pay on record changes only as a correction with a reason")
    void admin_stillEditsEverything() throws Exception {
        // a new Reporting Manager has to be a real manager login
        User otherManager = new User();
        otherManager.setUsername("mgr.other");
        otherManager.setEmail("other.manager@oryfolks.com");
        otherManager.setPassword("not-a-real-hash");
        otherManager.setRole(Role.MANAGER);
        users.save(otherManager);

        Map<String, Object> body = grabForPayAndRank();
        body.put("reportingManager", "other.manager@oryfolks.com");
        body.remove("taxRegime");   // regime switching has its own history and rules; not under test here
        body.remove("email");

        BigDecimal salary = reload(manager).getSalary();
        BigDecimal ctc = reload(manager).getAnnualCtc();
        assertStatus(putAs(as("admin.user", "ADMIN"), manager.getId(), body), 400);   // a correction needs its reason
        assertThat(reload(manager).getSalary()).isEqualByComparingTo(salary);

        body.remove("salary");
        body.remove("annualCtc");
        assertStatus(putAs(as("admin.user", "ADMIN"), manager.getId(), body), 200);

        Employee after = reload(manager);
        assertThat(after.getReportingManager()).isEqualTo("other.manager@oryfolks.com");
        assertThat(after.getSalary()).isEqualByComparingTo(salary);
        assertThat(after.getAnnualCtc()).isEqualByComparingTo(ctc);
        assertThat(after.getDepartment()).isEqualTo("Human Resources");
        assertThat(after.getDesignation()).isEqualTo("Director");
        assertThat(after.getBankAccountNumber()).isEqualTo("999988887777");
    }
}
