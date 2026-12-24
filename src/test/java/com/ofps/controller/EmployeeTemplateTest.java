package com.ofps.controller;

import com.ofps.common.EmployeeChoices;
import com.ofps.common.EmployeeTemplate;
import com.ofps.common.EmployeeTemplate.Field;
import com.ofps.service.ReportingManagerFixture;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFDataValidation;
import org.apache.poi.xssf.usermodel.XSSFFormulaEvaluator;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The bulk upload template: the Add Employee form's fields, with the form's dropdowns and its Annual CTC rule. */
class EmployeeTemplateTest {

    private XSSFWorkbook template() throws Exception {
        EmployeeController controller = new EmployeeController();
        ReflectionTestUtils.setField(controller, "reportingManagers", ReportingManagerFixture.directory());
        return new XSSFWorkbook(new ByteArrayInputStream(controller.downloadTemplate().getBody()));
    }

    private static List<String> headings(XSSFSheet sheet) {
        List<String> out = new ArrayList<>();
        sheet.getRow(3).forEach(c -> out.add(c.getStringCellValue()));
        return out;
    }

    /** The choices a column's dropdown offers, read back from the hidden Lists sheet. */
    private static List<String> dropdown(XSSFWorkbook wb, int column) {
        List<XSSFDataValidation> found = wb.getSheetAt(0).getDataValidations().stream()
                .filter(v -> v.getRegions().getCellRangeAddresses()[0].getFirstColumn() == column)
                .toList();
        if (found.isEmpty()) return null;
        assertThat(found).hasSize(1);
        CellRangeAddress rows = found.get(0).getRegions().getCellRangeAddresses()[0];
        assertThat(rows.getFirstRow()).as("from the example row").isEqualTo(4);
        assertThat(rows.getLastRow()).isGreaterThanOrEqualTo(250);
        String formula = found.get(0).getValidationConstraint().getFormula1();   // Lists!$C$1:$C$16
        assertThat(formula).startsWith("Lists!$");
        CellRangeAddress range = CellRangeAddress.valueOf(formula.substring("Lists!".length()));
        List<String> out = new ArrayList<>();
        for (int r = range.getFirstRow(); r <= range.getLastRow(); r++) {
            out.add(wb.getSheet("Lists").getRow(r).getCell(range.getFirstColumn()).getStringCellValue());
        }
        return out;
    }

    @Test
    @DisplayName("the headings are the Add Employee form's fields, in the form's order and under its labels")
    void headingsAreTheAddEmployeeFields() throws Exception {
        try (XSSFWorkbook wb = template()) {
            XSSFSheet sheet = wb.getSheetAt(0);
            assertThat(sheet.getSheetName()).as("the upload reads the first sheet").isEqualTo("Employees");
            assertThat(headings(sheet)).containsExactly(
                    "Employee ID (blank = new joiner)", "First Name *", "Last Name * (surname)", "Email *", "Phone * (10 digits)", "Date of Birth * (DD/MM/YYYY)",
                    "Gender *", "Marital Status", "Nationality *", "Blood Group", "Street Address *", "City *", "State *",
                    "Pincode * (6 digits)",
                    "Department *", "Designation *", "Employment Type *", "Date of Joining * (DD/MM/YYYY)",
                    "Internship Duration (interns only)", "Probation Period", "Status", "Work State *", "Work Location *",
                    "Reporting Manager *", "PF Number", "UAN (12 digits)",
                    "Monthly Gross Salary *", "Annual CTC * (fills itself)", "Tax Regime *", "Variable Pay %",
                    "Aadhaar Number * (12 digits)", "PAN Number * (ABCDE1234F)", "Bank Name *",
                    "Bank Account Number * (9-18 digits)", "IFSC Code * (HDFC0001234)", "Account Type", "ESI Number (10 digits)",
                    "Contact Name *", "Contact Phone * (10 digits)", "Relationship *");
        }
    }

    @Test
    @DisplayName("the coloured bands are the form's steps")
    void sectionBandsAreTheFormsSteps() throws Exception {
        try (XSSFWorkbook wb = template()) {
            XSSFSheet sheet = wb.getSheetAt(0);
            List<String> bands = new ArrayList<>();
            sheet.getMergedRegions().stream().filter(r -> r.getFirstRow() == 2)
                    .sorted(java.util.Comparator.comparingInt(CellRangeAddress::getFirstColumn))
                    .forEach(r -> bands.add(sheet.getRow(2).getCell(r.getFirstColumn()).getStringCellValue()
                            + " " + r.getFirstColumn() + "-" + r.getLastColumn()));
            assertThat(bands).containsExactly("PERSONAL INFO 0-13", "PROFESSIONAL 14-25", "SALARY 26-29",
                    "BANK & ID 30-36", "EMERGENCY 37-39");
        }
    }

    @Test
    @DisplayName("every field the form offers as a list is a dropdown of the same list; Reporting Manager lists the managers")
    void dropdownsAreTheFormsLists() throws Exception {
        try (XSSFWorkbook wb = template()) {
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.GENDER))).isEqualTo(EmployeeChoices.GENDERS);
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.MARITAL_STATUS))).isEqualTo(EmployeeChoices.MARITAL_STATUSES);
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.NATIONALITY))).isEqualTo(EmployeeChoices.NATIONALITIES);
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.BLOOD_GROUP))).isEqualTo(EmployeeChoices.BLOOD_GROUPS);
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.STATE))).isEqualTo(EmployeeChoices.STATES);
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.DEPARTMENT))).isEqualTo(EmployeeChoices.DEPARTMENTS);
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.EMPLOYMENT_TYPE)))
                    .containsExactly("Full-Time", "Part-Time", "Contract", "Intern", "Consultant");
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.INTERNSHIP_DURATION)))
                    .containsExactly("1 month", "2 months", "3 months", "6 months", "9 months", "12 months");
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.PROBATION_PERIOD)))
                    .containsExactly("Not applicable", "1 month", "2 months", "3 months", "6 months", "9 months", "12 months");
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.WORK_STATE))).isEqualTo(EmployeeChoices.STATES);
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.REPORTING_MANAGER)))
                    .containsExactly("manager@oryfolks.com", "manager2@oryfolks.com", "admin@oryfolks.com");
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.TAX_REGIME))).containsExactly("New", "Old");
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.ACCOUNT_TYPE))).containsExactly("Savings", "Current", "Salary");
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.RELATIONSHIP)))
                    .containsExactly("Spouse", "Father", "Mother", "Parent", "Sibling", "Child", "Friend", "Other");
            assertThat(dropdown(wb, EmployeeTemplate.indexOf(Field.MONTHLY_GROSS))).as("typed").isNull();
            assertThat(wb.isSheetHidden(wb.getSheetIndex("Lists"))).isTrue();
        }
    }

    @Test
    @DisplayName("Annual CTC works itself out from the Monthly Gross, as the form does: (gross + employer PF + 1,000) x 12, so 42,000 a month is 5,37,600")
    void annualCtcIsWorkedOutFromTheMonthlyGross() throws Exception {
        try (XSSFWorkbook wb = template()) {
            XSSFSheet sheet = wb.getSheetAt(0);
            int gross = EmployeeTemplate.indexOf(Field.MONTHLY_GROSS);
            int ctc = EmployeeTemplate.indexOf(Field.ANNUAL_CTC);
            assertThat(sheet.getRow(4).getCell(gross).getStringCellValue()).isEqualTo("55000");
            assertThat(sheet.getRow(4).getCell(ctc).getStringCellValue()).as("the example").isEqualTo("693600");
            assertThat(sheet.getRow(250).getCell(ctc).getCellType()).as("every data row").isEqualTo(CellType.FORMULA);
            assertThat(wb.getForceFormulaRecalculation()).as("Excel works it out on opening").isTrue();

            XSSFFormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();
            sheet.getRow(5).getCell(gross).setCellValue("42000");   // typed into a Text cell, as Excel keeps it
            assertThat(evaluator.evaluate(sheet.getRow(5).getCell(ctc)).getNumberValue()).isEqualTo(537600.0);
            sheet.getRow(6).getCell(gross).setCellValue("15000");
            assertThat(evaluator.evaluate(sheet.getRow(6).getCell(ctc)).getNumberValue()).isEqualTo(200640.0);   // PF under the ceiling: 12% of 6,000
            assertThat(evaluator.evaluate(sheet.getRow(7).getCell(ctc)).getStringValue()).as("no gross, no CTC").isEmpty();
            sheet.getRow(8).getCell(gross).setCellValue("abc");
            assertThat(evaluator.evaluate(sheet.getRow(8).getCell(ctc)).getStringValue()).as("not a number").isEmpty();
        }
    }

    @Test
    @DisplayName("the example row fills every column but the ID (made for a new joiner) and the optional ones")
    void theExampleRowShowsEveryField() throws Exception {
        try (XSSFWorkbook wb = template()) {
            XSSFSheet sheet = wb.getSheetAt(0);
            List<String> empty = new ArrayList<>();
            for (EmployeeTemplate.Column col : EmployeeTemplate.COLUMNS) {
                if (sheet.getRow(4).getCell(EmployeeTemplate.indexOf(col.field())).getStringCellValue().isEmpty()) empty.add(col.label());
            }
            assertThat(empty).containsExactly("Employee ID", "Internship Duration", "Variable Pay %", "ESI Number");
        }
    }
}
