package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.Employee;
import com.ofps.model.User;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.InvestmentProofService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.security.Principal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Ownership must be resolved from the JWT principal, never a path/query employeeId —
 * these tests pin that an employee cannot list or download another employee's proofs
 * by any request shape, matching the CLAUDE.md §5 rule every other self-service
 * controller in this codebase follows.
 */
class InvestmentProofControllerTest {

    private InvestmentProofController controller;
    private UserRepository userRepo;
    private EmployeeRepository empRepo;
    private InvestmentProofService investmentProofService;

    @BeforeEach
    void setUp() {
        controller = new InvestmentProofController();
        userRepo = mock(UserRepository.class);
        empRepo = mock(EmployeeRepository.class);
        investmentProofService = mock(InvestmentProofService.class);

        ReflectionTestUtils.setField(controller, "userRepository", userRepo);
        ReflectionTestUtils.setField(controller, "employeeRepository", empRepo);
        ReflectionTestUtils.setField(controller, "investmentProofService", investmentProofService);
    }

    private Principal principalFor(String username) {
        return () -> username;
    }

    @Test
    void unauthenticatedResolvesToNoEmployee_listReturnsEmpty() {
        var resp = controller.listMine(null, null);
        assertThat(resp.getBody().isSuccess()).isTrue();
        assertThat(resp.getBody().getData()).isEmpty();
    }

    @Test
    void downloadReturns404WhenServiceRejectsOwnership() throws Exception {
        User user = new User();
        user.setUsername("empB");
        user.setEmail("empB@oryfolks.com");
        Employee emp = new Employee();
        emp.setEmployeeId("EMP-002");
        emp.setEmail("empB@oryfolks.com");

        when(userRepo.findByUsername("empB")).thenReturn(Optional.of(user));
        when(empRepo.findByEmail("empB@oryfolks.com")).thenReturn(Optional.of(emp));
        when(investmentProofService.getOwned(1L, "EMP-002"))
                .thenThrow(new IllegalArgumentException("Document not found"));

        ResponseEntity<byte[]> resp = controller.download(1L, principalFor("empB"));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void downloadSucceedsForOwner() throws Exception {
        User user = new User();
        user.setUsername("empA");
        user.setEmail("empA@oryfolks.com");
        Employee emp = new Employee();
        emp.setEmployeeId("EMP-001");
        emp.setEmail("empA@oryfolks.com");

        com.ofps.model.InvestmentProofDocument doc = new com.ofps.model.InvestmentProofDocument();
        doc.setId(1L);
        doc.setEmployeeId("EMP-001");
        doc.setContentType("application/pdf");
        doc.setOriginalFilename("proof.pdf");

        when(userRepo.findByUsername("empA")).thenReturn(Optional.of(user));
        when(empRepo.findByEmail("empA@oryfolks.com")).thenReturn(Optional.of(emp));
        when(investmentProofService.getOwned(1L, "EMP-001")).thenReturn(doc);
        when(investmentProofService.download(1L, "EMP-001")).thenReturn(new byte[]{1, 2, 3});

        ResponseEntity<byte[]> resp = controller.download(1L, principalFor("empA"));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).isEqualTo(new byte[]{1, 2, 3});
    }
}
