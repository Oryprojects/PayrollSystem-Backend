package com.ofps.service;

import com.ofps.model.Employee;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** Releasing the CTC rule must not change anyone's raise until their record has been re-worked to it. */
class RaisedGrossTest {

    private static Employee fullTime(String gross, String ctc) {
        Employee e = new Employee();
        e.setEmploymentType("Full-Time");
        e.setSalary(new BigDecimal(gross));
        e.setAnnualCtc(new BigDecimal(ctc));
        return e;
    }

    @Test
    void aRecordNotYetOnTheRuleKeepsItsOwnProportion() {
        // CTC = 12 x gross: 3% more CTC is 3% more gross, not a cut to 59,000
        assertThat(CompensationResolver.raisedGross(fullTime("60000", "720000"), new BigDecimal("741600")))
                .isEqualByComparingTo("61800");
    }

    @Test
    void aRecordOnTheRuleFollowsIt() {
        // 57,200 + 1,800 PF + 1,000 insurance = 60,000 a month; 63,000 a month leaves 60,200
        assertThat(CompensationResolver.raisedGross(fullTime("57200", "720000"), new BigDecimal("756000")))
                .isEqualByComparingTo("60200");
    }
}
