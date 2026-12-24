package com.ofps.common;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EmployeeStatusesTest {

    @Test
    void employmentTypesAreRecognisedWhateverTheCaseOrSpacing() {
        assertThat(EmployeeStatuses.employmentTypeOf("Intern")).isEqualTo("Intern");
        assertThat(EmployeeStatuses.employmentTypeOf(" intern ")).isEqualTo("Intern");
        assertThat(EmployeeStatuses.employmentTypeOf("full time")).isEqualTo("Full-Time");
        assertThat(EmployeeStatuses.employmentTypeOf("CONSULTANT")).isEqualTo("Consultant");
    }

    @Test
    void anInternTypeAlwaysMakesAnIntern() {
        assertThat(EmployeeStatuses.isIntern("Intern", null)).isTrue();
        assertThat(EmployeeStatuses.isIntern(" intern ", "Software Engineer")).isTrue();
    }

    @Test
    void theDefaultFullTimeTypeOrNoTypeLetsTheDesignationDecide() {
        // BuG-003: the type is what the form or the seeder fills in without anyone choosing it
        assertThat(EmployeeStatuses.isIntern("Full-Time", "Intern")).isTrue();
        assertThat(EmployeeStatuses.isIntern("full time", "Software Intern")).isTrue();
        assertThat(EmployeeStatuses.isIntern(null, "Summer Internship")).isTrue();
        assertThat(EmployeeStatuses.isIntern("", "INTERN - Finance")).isTrue();
        assertThat(EmployeeStatuses.isIntern("Full-Time", "Software Engineer")).isFalse();
        assertThat(EmployeeStatuses.isIntern("Full-Time", null)).isFalse();
        assertThat(EmployeeStatuses.isIntern(null, null)).isFalse();
    }

    @Test
    void aTypeSomeoneChoseBeatsTheDesignation_andInternalIsNotIntern() {
        assertThat(EmployeeStatuses.isIntern("Contract", "Intern")).isFalse();
        assertThat(EmployeeStatuses.isIntern("Part-Time", "Intern")).isFalse();
        assertThat(EmployeeStatuses.isIntern("Consultant", "Intern")).isFalse();
        assertThat(EmployeeStatuses.isIntern("Full-Time", "Internal Auditor")).isFalse();
        assertThat(EmployeeStatuses.isIntern("Full-Time", "International Sales Lead")).isFalse();
    }

    @Test
    void realStatusesAreNotTreatedAsEmploymentTypes() {
        assertThat(EmployeeStatuses.employmentTypeOf("Active")).isNull();
        assertThat(EmployeeStatuses.employmentTypeOf("Probation")).isNull();
        assertThat(EmployeeStatuses.employmentTypeOf("Terminated")).isNull();
        assertThat(EmployeeStatuses.employmentTypeOf(null)).isNull();
    }
}
