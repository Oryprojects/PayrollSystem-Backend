package com.ofps.service;

import com.ofps.model.Employee;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The email hint must describe the password the PDF was ACTUALLY encrypted with —
 * i.e. {@link PdfPasswordService#passwordHint} must take the same branch as
 * {@link PdfPasswordService#resolvePassword} for every input, including the
 * fallbacks. (The old hardcoded PAN wording lied under the EMPID_DOB scheme and
 * whenever the fallback kicked in.)
 */
class PdfPasswordHintTest {

    private final PdfPasswordService svc = new PdfPasswordService();
    private Employee emp;

    @BeforeEach
    void setUp() {
        emp = new Employee();
        emp.setEmployeeId("EMP-2026-001");
        emp.setPanNumber("ABCDE1234F");
        emp.setDateOfBirth(LocalDate.of(1990, 1, 1));
    }

    @Test
    @DisplayName("PAN scheme with a PAN on file → PAN password, PAN hint")
    void panScheme() {
        assertThat(svc.resolvePassword(emp, "PAN")).isEqualTo("ABCDE1234F");
        assertThat(svc.passwordHint(emp, "PAN")).contains("PAN in UPPERCASE");
    }

    @Test
    @DisplayName("EMPID_DOB scheme → id+dob password, id+dob hint")
    void empIdDobScheme() {
        assertThat(svc.resolvePassword(emp, "EMPID_DOB")).isEqualTo("EMP-2026-00101011990");
        assertThat(svc.passwordHint(emp, "EMPID_DOB"))
                .contains("EMP-2026-001")
                .contains("DDMMYYYY");
    }

    @Test
    @DisplayName("PAN scheme but no PAN on file → both fall back to the employee ID")
    void panSchemeWithoutPanFallsBack() {
        emp.setPanNumber(null);
        assertThat(svc.resolvePassword(emp, "PAN")).isEqualTo("EMP-2026-001");
        assertThat(svc.passwordHint(emp, "PAN"))
                .contains("Employee ID in UPPERCASE")
                .contains("EMP-2026-001");
    }

    @Test
    @DisplayName("EMPID_DOB scheme but no DOB on file → both fall back to the employee ID")
    void empIdDobWithoutDobFallsBack() {
        emp.setDateOfBirth(null);
        emp.setPanNumber(null);
        assertThat(svc.resolvePassword(emp, "EMPID_DOB")).isEqualTo("EMP-2026-001");
        assertThat(svc.passwordHint(emp, "EMPID_DOB")).contains("EMP-2026-001");
    }

    @Test
    @DisplayName("unknown/null scheme behaves as PAN (the default)")
    void unknownSchemeDefaultsToPan() {
        assertThat(svc.resolvePassword(emp, null)).isEqualTo("ABCDE1234F");
        assertThat(svc.passwordHint(emp, null)).contains("PAN in UPPERCASE");
        assertThat(svc.resolvePassword(emp, "SOMETHING_ELSE")).isEqualTo("ABCDE1234F");
        assertThat(svc.passwordHint(emp, "SOMETHING_ELSE")).contains("PAN in UPPERCASE");
    }
}
