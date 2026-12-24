package com.ofps.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ofps.config.DataSeeder;
import com.ofps.model.Employee;
import com.ofps.model.ProfileUpdateRequest;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.ProfileUpdateRequestRepository;
import com.ofps.service.ApprovalHistoryService;
import com.ofps.service.AuditLogService;
import com.ofps.service.EmailService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/**
 * Bank change requests (2026-12-14). Testing the flow found that approving only the IFSC paired it with the old account,
 * an older request could be approved over a newer one, "current value" was whatever the sender claimed, and another
 * person's account number passed without a word.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class BankChangeRequestIntegrationTest {

    private static final String ME = "EMP-BC-001";

    @Autowired private MockMvc mvc;
    @Autowired private EmployeeRepository employees;
    @Autowired private ProfileUpdateRequestRepository requests;
    @SpyBean private AuditLogService audit;
    @SpyBean private ApprovalHistoryService history;
    @MockBean private EmailService email;
    @MockBean private DataSeeder dataSeeder;

    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach
    void people() {
        person(ME, "Asha Bank", "111122223333", "HDFC0000001", "HDFC Bank");
        person("EMP-BC-002", "Ravi Other", "555566667777", "SBIN0000002", "State Bank");
    }

    private void person(String employeeId, String name, String account, String ifsc, String bank) {
        Employee e = new Employee();
        e.setEmployeeId(employeeId);
        e.setName(name);
        e.setEmail(employeeId.toLowerCase() + "@oryfolks.com");
        e.setDepartment("Engineering");
        e.setStatus("Active");
        e.setPhone("9876500001");
        e.setBankAccountNumber(account);
        e.setIfscCode(ifsc);
        e.setBankName(bank);
        e.setIsDeleted(false);
        employees.save(e);
    }

    private MockHttpServletResponse as(MockHttpServletRequestBuilder request, Object body) throws Exception {
        request.with(user("admin.bc").authorities(new SimpleGrantedAuthority("ROLE_ADMIN")));
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        return mvc.perform(request).andReturn().getResponse();
    }

    private MockHttpServletResponse ask(Map<String, String> bank) throws Exception {
        var body = new java.util.HashMap<>(bank);
        body.put("employeeId", ME);
        return as(post("/api/employee/bank-change-request"), body);
    }

    private MockHttpServletResponse askField(String field, String value, String claimedCurrent) throws Exception {
        return as(post("/api/employee/profile-update-request"), Map.of("employeeId", ME, "fieldName", field,
                "currentValue", claimedCurrent, "requestedValue", value));
    }

    private MockHttpServletResponse approve(Long id) throws Exception {
        return as(put("/api/admin/approvals/profile-updates/" + id + "/approve"), null);
    }

    private List<ProfileUpdateRequest> rows(String status) {
        return requests.findByEmployeeIdOrderByRequestedAtDesc(ME).stream().filter(r -> status.equals(r.getStatus())).toList();
    }

    private ProfileUpdateRequest waiting(String field) {
        return rows("Pending").stream().filter(r -> r.getFieldName().equals(field)).findFirst().orElseThrow();
    }

    private Employee me() {
        return employees.findByEmployeeId(ME).orElseThrow();
    }

    private long waitingForAdmin() throws Exception {
        return json.readTree(as(get("/api/admin/approvals/count"), null).getContentAsString()).get("total").asLong();
    }

    private JsonNode listed(String field) throws Exception {
        for (JsonNode row : json.readTree(as(get("/api/admin/approvals/profile-updates"), null).getContentAsString())) {
            if (ME.equals(row.get("employeeId").asText()) && field.equals(row.get("fieldName").asText())) return row;
        }
        return null;
    }

    private static final Map<String, String> NEW_BANK = Map.of(
            "bankName", "ICICI Bank", "bankAccountNumber", "602301500123", "ifscCode", "icic0006023");

    @Test
    @DisplayName("approving any one field applies the whole bank change: an IFSC never lands beside the old account")
    void oneDecisionForTheWholeChange() throws Exception {
        long before = waitingForAdmin();
        assertThat(ask(NEW_BANK).getStatus()).isEqualTo(201);
        assertThat(waitingForAdmin()).as("three fields, one decision").isEqualTo(before + 1);

        var res = approve(waiting("ifscCode").getId());

        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(200);
        assertThat(me()).extracting(Employee::getBankName, Employee::getBankAccountNumber, Employee::getIfscCode)
                .containsExactly("ICICI Bank", "602301500123", "ICIC0006023");
        assertThat(rows("Approved")).hasSize(3);
        assertThat(rows("Pending")).isEmpty();
        verify(history, times(1)).record(any(), any(), eq("Bank details"), eq(ME), any(), any(), any(),
                argThat(text -> text.contains("Bank Account Number: '111122223333' → '602301500123'")
                        && text.contains("IFSC Code: 'HDFC0000001' → 'ICIC0006023'")), any(), any());
        verify(audit).log(eq("admin.bc"), eq("PROFILE_UPDATE_APPROVED"), eq("EMPLOYEE"),
                argThat(text -> text.contains("ending 3333 → ending 0123") && !text.contains("602301500123")));
    }

    @Test
    @DisplayName("a new request replaces the waiting one, and a field left out keeps what was asked before")
    void newRequestReplaces() throws Exception {
        ask(Map.of("bankAccountNumber", "700000000001", "ifscCode", "HDFC0006023"));
        Long first = waiting("bankAccountNumber").getId();

        assertThat(ask(Map.of("bankAccountNumber", "700000000002")).getStatus()).isEqualTo(201);

        assertThat(rows("Pending")).extracting(ProfileUpdateRequest::getFieldName, ProfileUpdateRequest::getRequestedValue)
                .containsExactlyInAnyOrder(tuple("bankAccountNumber", "700000000002"), tuple("ifscCode", "HDFC0006023"));
        assertThat(rows("Replaced")).hasSize(2);

        var stale = approve(first);
        assertThat(stale.getStatus()).isEqualTo(409);
        assertThat(stale.getContentAsString()).contains("newer request");
        assertThat(me().getBankAccountNumber()).isEqualTo("111122223333");

        approve(waiting("bankAccountNumber").getId());
        assertThat(me()).extracting(Employee::getBankAccountNumber, Employee::getIfscCode)
                .containsExactly("700000000002", "HDFC0006023");
    }

    @Test
    @DisplayName("an IFSC of another bank is refused, whether or not the bank name is sent with it (Bug-012)")
    void anotherBanksIfscIsRefused() throws Exception {
        var alone = ask(Map.of("ifscCode", "ICIC0006023"));                       // HDFC Bank stays on record
        assertThat(alone.getStatus()).isEqualTo(400);
        assertThat(alone.getContentAsString()).contains("does not belong to HDFC Bank").contains("HDFC0001234");

        var both = ask(Map.of("bankName", "Axis Bank", "ifscCode", "ICIC0006023"));
        assertThat(both.getStatus()).isEqualTo(400);
        assertThat(both.getContentAsString()).contains("whose codes start with UTIB");
        assertThat(rows("Pending")).isEmpty();
    }

    @Test
    @DisplayName("the current value comes from the record, whatever the sender claims, and follows the record while waiting")
    void currentValueIsTheRecords() throws Exception {
        assertThat(askField("bankAccountNumber", "700000000001", "000000000000").getStatus()).isEqualTo(201);
        assertThat(waiting("bankAccountNumber").getCurrentValue()).isEqualTo("111122223333");

        me().setBankAccountNumber("222233334444");

        assertThat(listed("bankAccountNumber").get("currentValue").asText()).isEqualTo("222233334444");
        approve(waiting("bankAccountNumber").getId());
        assertThat(rows("Approved")).extracting(ProfileUpdateRequest::getCurrentValue).containsExactly("222233334444");
    }

    @Test
    @DisplayName("another person's account number is flagged to Admin, who may still approve it")
    void sharedAccountWarns() throws Exception {
        ask(Map.of("bankAccountNumber", "555566667777"));

        JsonNode shared = listed("bankAccountNumber").get("sharedWith");
        assertThat(shared).isNotNull();
        assertThat(shared.get(0).get("employeeId").asText()).isEqualTo("EMP-BC-002");

        assertThat(approve(waiting("bankAccountNumber").getId()).getStatus()).isEqualTo(200);
        verify(audit).log(eq("admin.bc"), eq("PROFILE_UPDATE_APPROVED"), eq("EMPLOYEE"),
                argThat(text -> text.contains("also on the record of EMP-BC-002")));
    }

    @Test
    @DisplayName("rejecting one field rejects the whole change and leaves the record alone")
    void rejectionCoversTheWholeChange() throws Exception {
        ask(NEW_BANK);

        var res = as(put("/api/admin/approvals/profile-updates/" + waiting("bankName").getId() + "/reject"),
                Map.of("reason", "Send a cancelled cheque"));

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(rows("Rejected")).hasSize(3).allMatch(r -> "Send a cancelled cheque".equals(r.getRemarks()));
        assertThat(me().getBankAccountNumber()).isEqualTo("111122223333");
    }

    @Test
    @DisplayName("refused at the request: a bad IFSC, the details already on record, the change already waiting")
    void refusedRequests() throws Exception {
        assertThat(askField("ifscCode", "NOTANIFSC", "").getStatus()).isEqualTo(400);
        assertThat(ask(Map.of("bankAccountNumber", "111122223333")).getContentAsString()).contains("already on record");
        ask(NEW_BANK);
        assertThat(ask(NEW_BANK).getContentAsString()).contains("already waiting");
        assertThat(rows("Pending")).hasSize(3);
        assertThat(rows("Replaced")).isEmpty();
    }

    @Test
    @DisplayName("sending the details on record while a change waits withdraws it")
    void withdraws() throws Exception {
        ask(Map.of("bankAccountNumber", "700000000001"));

        var res = ask(Map.of("bankAccountNumber", "111122223333"));

        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(res.getContentAsString()).contains("withdrawn");
        assertThat(rows("Pending")).isEmpty();
    }

    @Test
    @DisplayName("other fields too: the newer request replaces the older, and an older leftover cannot be approved over it")
    void otherFields() throws Exception {
        askField("phone", "9123456780", "");
        Long first = waiting("phone").getId();
        askField("phone", "9123456781", "");
        assertThat(rows("Pending")).extracting(ProfileUpdateRequest::getRequestedValue).containsExactly("9123456781");
        assertThat(approve(first).getStatus()).isEqualTo(409);

        // Two waiting rows for one field, as they were stored before requests replaced each other.
        ProfileUpdateRequest older = requests.save(ProfileUpdateRequest.builder().employeeId(ME).fieldName("phone")
                .requestedValue("9000000000").status("Pending").requestedAt(LocalDateTime.now().minusDays(1)).build());
        var res = approve(older.getId());
        assertThat(res.getStatus()).isEqualTo(409);
        assertThat(me().getPhone()).isEqualTo("9876500001");

        approve(rows("Pending").stream().filter(r -> "9123456781".equals(r.getRequestedValue())).findFirst().orElseThrow().getId());
        assertThat(me().getPhone()).isEqualTo("9123456781");
        assertThat(rows("Pending")).isEmpty();
    }
}
