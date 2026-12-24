package com.ofps.common;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class BankIfscTest {

    @Test
    void theCodeIsReadFromTheBankNameHoweverItIsTyped() {
        assertThat(BankIfsc.codeFor("Axis Bank")).isEqualTo("UTIB");
        assertThat(BankIfsc.codeFor("  AXIS BANK LTD. ")).isEqualTo("UTIB");
        assertThat(BankIfsc.codeFor("State Bank of India")).isEqualTo("SBIN");
        assertThat(BankIfsc.codeFor("Bank of India")).isEqualTo("BKID");
        assertThat(BankIfsc.codeFor("Indian Bank")).isEqualTo("IDIB");
        assertThat(BankIfsc.codeFor("Punjab & Sind Bank")).isEqualTo("PSIB");
        assertThat(BankIfsc.codeFor("Kotak Mahindra Bank Limited")).isEqualTo("KKBK");
    }

    @Test
    void aBankThatIsNotListedIsNeverRefused() {
        assertThat(BankIfsc.codeFor("Nellore Co-operative Bank")).isNull();
        assertThat(BankIfsc.problem("Nellore Co-operative Bank", "HDFC0001234")).isNull();
        assertThat(BankIfsc.problem(null, "HDFC0001234")).isNull();
        assertThat(BankIfsc.example("Nellore Co-operative Bank")).isEqualTo("HDFC0001234");
    }

    @Test
    void onlyAnotherBanksIfscIsAProblem() {
        assertThat(BankIfsc.problem("Axis Bank", "utib0000007")).isNull();
        assertThat(BankIfsc.problem("Axis Bank", "")).isNull();
        assertThat(BankIfsc.problem("Axis Bank", "HDFC0001234"))
                .isEqualTo("IFSC Code 'HDFC0001234' does not belong to Axis Bank, whose codes start with UTIB"
                        + " (for example UTIB0001234)");
    }
}
