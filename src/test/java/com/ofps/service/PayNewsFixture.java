package com.ofps.service;

import com.ofps.model.Payslip;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.PayslipRepository;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A real {@link EmployeePayNews} for tests that build classes by hand: its repositories are the test's own (or fresh mocks). */
public final class PayNewsFixture {

    private PayNewsFixture() {}

    public static EmployeePayNews of(PayslipRepository payslips, CompensationRequestRepository requests) {
        EmployeePayNews news = new EmployeePayNews();
        ReflectionTestUtils.setField(news, "payslips", payslips != null ? payslips : mock(PayslipRepository.class));
        CompensationRequestRepository reqs = requests != null ? requests : mock(CompensationRequestRepository.class);
        ReflectionTestUtils.setField(news, "requests", reqs);
        ReflectionTestUtils.setField(news, "revisions", mock(SalaryRevisionService.class));
        ReflectionTestUtils.setField(news, "structure", mock(CompensationStructure.class));
        ReflectionTestUtils.setField(news, "notifications", mock(NotificationService.class));
        ReflectionTestUtils.setField(news, "resolver", new CompensationResolver(reqs));
        return news;
    }

    /** A Locked (employee-visible) payslip for {@code month} ("November") {@code year}. */
    public static Payslip out(String employeeId, String month, int year) {
        Payslip p = new Payslip();
        p.setEmployeeId(employeeId);
        p.setMonth(month);
        p.setYear(year);
        p.setStatus("Locked");
        return p;
    }

    /** A payslip repository in which {@code employeeId} can see exactly these payslips. */
    public static PayslipRepository showing(String employeeId, Payslip... visible) {
        PayslipRepository repo = mock(PayslipRepository.class);
        when(repo.findByEmployeeIdAndStatusIn(anyString(), any())).thenReturn(List.of());
        when(repo.findByEmployeeIdAndStatusIn(org.mockito.ArgumentMatchers.eq(employeeId), any())).thenReturn(List.of(visible));
        return repo;
    }
}
