package com.ofps.common;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * BuG-002 (export values shifted under the wrong column) and BUG-006 (export shows a different value from the one
 * submitted): a value is printed exactly as stored when it has its column's shape, and as a dash when it does not.
 */
class EmployeeExportFormatTest {

    @Test
    void aValidBankAccountNumberIsPrintedInFullNotMasked() {
        // BUG-006: it used to print XXXXXXX7806, a different value from the one submitted.
        assertThat(EmployeeExportFormat.account("50100234567806")).isEqualTo("50100234567806");
        assertThat(EmployeeExportFormat.account("5010 0234 5678 06")).isEqualTo("50100234567806");   // spaces only
        assertThat(EmployeeExportFormat.account("000123456789")).isEqualTo("000123456789");          // leading zeros kept
    }

    @Test
    void validValuesComeBackExactlyAsStored() {
        assertThat(EmployeeExportFormat.aadhaar("786789012346")).isEqualTo("786789012346");
        assertThat(EmployeeExportFormat.uan("100200300406")).isEqualTo("100200300406");
        assertThat(EmployeeExportFormat.pan("GHRPB7890G")).isEqualTo("GHRPB7890G");
        assertThat(EmployeeExportFormat.pan("ghrpb7890g")).isEqualTo("ghrpb7890g");                  // case is not rewritten
        assertThat(EmployeeExportFormat.ifsc("HDFC0001234")).isEqualTo("HDFC0001234");
        assertThat(EmployeeExportFormat.ifsc("hdfc0001234")).isEqualTo("hdfc0001234");
        assertThat(EmployeeExportFormat.pfNumber("AP/NLR/0011228/006")).isEqualTo("AP/NLR/0011228/006");
        assertThat(EmployeeExportFormat.bankName("HDFC Bank")).isEqualTo("HDFC Bank");
        assertThat(EmployeeExportFormat.accountType("Savings")).isEqualTo("Savings");
        assertThat(EmployeeExportFormat.text("  Nellore ")).isEqualTo("Nellore");
    }

    @Test
    void aValueThatIsNotShapedLikeItsColumnIsADashNotAnotherFieldsValue() {
        // BuG-002: each of these is what a shifted record holds under the wrong heading.
        assertThat(EmployeeExportFormat.pan("50100234567806")).isEqualTo("-");      // an account number under PAN
        assertThat(EmployeeExportFormat.ifsc("50100234567806")).isEqualTo("-");     // an account number under IFSC
        assertThat(EmployeeExportFormat.account("HDFC0001234")).isEqualTo("-");     // an IFSC under Account Number
        assertThat(EmployeeExportFormat.account("12345")).isEqualTo("-");           // too short to be one
        assertThat(EmployeeExportFormat.aadhaar("9701099006")).isEqualTo("-");      // a phone under Aadhaar
        assertThat(EmployeeExportFormat.uan("GHRPB7890G")).isEqualTo("-");
        assertThat(EmployeeExportFormat.pfNumber("9701099006 ext")).isEqualTo("-");
        assertThat(EmployeeExportFormat.bankName("50100234567806")).isEqualTo("-"); // digits alone are not a bank
        assertThat(EmployeeExportFormat.accountType("HDFC0001234")).isEqualTo("-");
        assertThat(EmployeeExportFormat.accountType("Savings 2")).isEqualTo("-");
    }

    @Test
    void emptyValuesAreADash() {
        assertThat(EmployeeExportFormat.text(null)).isEqualTo("-");
        assertThat(EmployeeExportFormat.text("   ")).isEqualTo("-");
        assertThat(EmployeeExportFormat.aadhaar(null)).isEqualTo("-");
        assertThat(EmployeeExportFormat.account("")).isEqualTo("-");
        assertThat(EmployeeExportFormat.ifsc(" ")).isEqualTo("-");
        assertThat(EmployeeExportFormat.bankName(null)).isEqualTo("-");
        assertThat(EmployeeExportFormat.emergencyContact(null, null, null)).isEqualTo("-");
    }

    @Test
    void emergencyContactCombinesNameAndMobile() {
        assertThat(EmployeeExportFormat.emergencyContact("Lakshmi Bathala", "9701099006", null))
                .isEqualTo("Lakshmi Bathala (9701099006)");
        assertThat(EmployeeExportFormat.emergencyContact(null, "9000099003", null)).isEqualTo("9000099003");
        assertThat(EmployeeExportFormat.emergencyContact("Sita Ramana", null, null)).isEqualTo("Sita Ramana");
    }

    @Test
    void emergencyContactFallsBackToTheLegacyValueOnlyWhenItIsAMobileNumber() {
        assertThat(EmployeeExportFormat.emergencyContact("Mother", null, "9701099006")).isEqualTo("Mother (9701099006)");
        // the legacy column used to hold IFSC codes after the old misaligned bulk upload
        assertThat(EmployeeExportFormat.emergencyContact("Mother", null, "HDFC0001234")).isEqualTo("Mother");
        assertThat(EmployeeExportFormat.emergencyContact(null, null, "HDFC0001234")).isEqualTo("-");
        assertThat(EmployeeExportFormat.emergencyContact(null, null, "-")).isEqualTo("-");
    }

    @Test
    void emergencyContactDropsValuesThatAreNotAMobileOrANameInsteadOfRewritingThem() {
        // a phone with letters used to be stripped down to its digits, which printed a number nobody submitted
        assertThat(EmployeeExportFormat.emergencyContact(null, "98765abc43210", null)).isEqualTo("-");
        assertThat(EmployeeExportFormat.emergencyContact(null, "1234567890", null)).isEqualTo("-");    // not a 6-9 mobile
        assertThat(EmployeeExportFormat.emergencyContact("50100234567806", "9701099006", null)).isEqualTo("9701099006");
        assertThat(EmployeeExportFormat.emergencyContact("HDFC0001234", null, null)).isEqualTo("-");   // digits: not a name
        assertThat(EmployeeExportFormat.emergencyContact("Lakshmi", " 97010 99006 ", null)).isEqualTo("Lakshmi (9701099006)");
    }
}
