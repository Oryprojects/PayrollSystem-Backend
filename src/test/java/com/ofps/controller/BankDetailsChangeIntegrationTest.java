package com.ofps.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ofps.config.DataSeeder;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import com.ofps.service.AuditLogService;
import com.ofps.service.EmailService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.mock.mockito.SpyBean;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

/** A bank change the Admin saves on the edit screen is logged and the person is e-mailed (owner, 2026-12-13, kept 12-14). */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class BankDetailsChangeIntegrationTest {

    @Autowired private MockMvc mvc;
    @Autowired private EmployeeRepository employees;
    @SpyBean private AuditLogService audit;
    @MockBean private EmailService email;
    @MockBean private DataSeeder dataSeeder;

    @Test
    @DisplayName("saving a new account on Edit Employee writes the audit entry and e-mails the person")
    void directEditIsAnnounced() throws Exception {
        Employee e = new Employee();
        e.setEmployeeId("EMP-B-001");
        e.setName("Asha Bank");
        e.setEmail("asha.b@oryfolks.com");
        e.setDepartment("Engineering");
        e.setStatus("Active");
        e.setBankAccountNumber("111122223333");
        e.setIfscCode("HDFC0000001");
        e.setIsDeleted(false);
        Long id = employees.save(e).getId();

        var res = mvc.perform(put("/api/employees/" + id)
                .with(user("admin.b").authorities(new SimpleGrantedAuthority("ROLE_ADMIN")))
                .contentType(MediaType.APPLICATION_JSON)
                .content(new ObjectMapper().writeValueAsString(Map.of("bankAccountNumber", "999988887777"))))
                .andReturn().getResponse();

        assertThat(res.getStatus()).as(res.getContentAsString()).isEqualTo(200);
        verify(audit).log(eq("admin.b"), eq("BANK_DETAILS_CHANGED"), eq("EMPLOYEE"),
                argThat(text -> text.contains("ending 3333 to ending 7777") && !text.contains("999988887777")));
        verify(email).sendBankDetailsChanged(eq("asha.b@oryfolks.com"), contains("bank account details were updated"), contains("updated by Admin"));
    }
}
