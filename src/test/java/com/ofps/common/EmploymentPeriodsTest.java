package com.ofps.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EmploymentPeriodsTest {

    @Test
    @DisplayName("an internship is 1, 2, 3, 6, 9 or 12 months and probation adds not applicable (0): the lists the screens offer")
    void theListsAreTheOnesTheScreensOffer() {
        assertThat(EmploymentPeriods.INTERNSHIP_MONTHS).containsExactly(1, 2, 3, 6, 9, 12);
        assertThat(EmploymentPeriods.PROBATION_MONTHS).containsExactly(0, 1, 2, 3, 6, 9, 12);
        assertThat(EmploymentPeriods.DEFAULT_INTERNSHIP_MONTHS).isEqualTo(3);
        assertThat(EmploymentPeriods.DEFAULT_PROBATION_MONTHS).isEqualTo(6);
    }

    @Test
    @DisplayName("a length on the list passes, nothing given stays nothing, and any other number is a 400")
    void checking() {
        assertThat(EmploymentPeriods.checkInternship(6)).isEqualTo(6);
        assertThat(EmploymentPeriods.checkInternship(null)).isNull();
        assertThat(EmploymentPeriods.checkProbation(0)).isZero();
        assertThat(EmploymentPeriods.checkProbation(null)).isNull();
        assertThatThrownBy(() -> EmploymentPeriods.checkInternship(0)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> EmploymentPeriods.checkInternship(4)).hasMessageContaining("An internship can be 1, 2, 3, 6, 9 or 12 months");
        assertThatThrownBy(() -> EmploymentPeriods.checkProbation(-1)).hasMessageContaining("Probation can be not applicable");
        assertThatThrownBy(() -> EmploymentPeriods.checkProbation(24)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    @DisplayName("the end is the start plus the months; a day that does not exist falls back to the month's last day")
    void ends() {
        assertThat(EmploymentPeriods.endOf(LocalDate.of(2026, 11, 2), 3)).isEqualTo(LocalDate.of(2027, 2, 2));
        assertThat(EmploymentPeriods.endOf(LocalDate.of(2026, 8, 31), 6)).isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(EmploymentPeriods.endOf(null, 3)).isNull();
    }
}
