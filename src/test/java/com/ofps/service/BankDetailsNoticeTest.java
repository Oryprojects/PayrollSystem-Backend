package com.ofps.service;

import com.ofps.model.Employee;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BankDetailsNoticeTest {

    private final AuditLogService audit = mock(AuditLogService.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final EmailService email = mock(EmailService.class);
    private final BankDetailsNotice notice = new BankDetailsNotice();

    private Employee person(String account) {
        ReflectionTestUtils.setField(notice, "auditLogService", audit);
        ReflectionTestUtils.setField(notice, "notifications", notifications);
        ReflectionTestUtils.setField(notice, "emailService", email);
        ReflectionTestUtils.setField(notice, "automated", AutomatedEmailsFixture.builtIn());
        Employee e = new Employee();
        e.setEmployeeId("EMP-1");
        e.setName("Asha");
        e.setEmail("asha@example.test");
        e.setBankAccountNumber(account);
        e.setIfscCode("HDFC0000001");
        return e;
    }

    @Test
    @DisplayName("a changed account is logged without the full number, and the person is told in the app and by e-mail")
    void changedAccount() {
        Employee e = person("111122223333");
        BankDetailsNotice.Bank before = BankDetailsNotice.Bank.of(e);
        e.setBankAccountNumber("999988887777");

        notice.changed(before, e, "admin");

        verify(audit).log(eq("admin"), eq("BANK_DETAILS_CHANGED"), eq("EMPLOYEE"),
                argThat(text -> text.contains("7777") && !text.contains("999988887777") && !text.contains("111122223333")));
        verify(notifications).notifyByEmail(eq("asha@example.test"), any(), contains("updated by Admin"), contains("ending 7777"),
                eq("BANK_DETAILS"), any());
        verify(email).sendBankDetailsChanged(eq("asha@example.test"), eq("OryFolks Payroll: your bank account details were updated"),
                eq("Hello Asha,\n\nYour bank account details were updated by Admin.\n"
                        + "Your salary account is now ending 7777 (IFSC HDFC0000001).\n\n"
                        + "If you did not ask for this change, tell HR at once, before the next salary day."));
    }

    @Test
    @DisplayName("saving the same details again says nothing")
    void unchanged() {
        Employee e = person("111122223333");

        notice.changed(BankDetailsNotice.Bank.of(e), e, "admin");

        verifyNoInteractions(audit, notifications, email);
    }
}
