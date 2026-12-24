package com.ofps.controller;

import com.ofps.dto.EmployeeDTO;
import com.ofps.service.EmployeeService;
import org.apache.poi.xssf.usermodel.XSSFRow;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.ByteArrayInputStream;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EmployeeControllerExportTest {

    @Test
    @DisplayName("exportEmployees: formats emergency contact with name and phone, ignoring contaminated IFSC codes")
    void exportEmployees_formatsEmergencyContactCorrectly() throws Exception {
        EmployeeService employeeService = mock(EmployeeService.class);
        EmployeeController controller = new EmployeeController();
        ReflectionTestUtils.setField(controller, "employeeService", employeeService);

        EmployeeDTO emp1 = new EmployeeDTO();
        emp1.setEmployeeId("EMP-2026-001");
        emp1.setName("Manisha Bathala");
        emp1.setIfscCode("HDFC0001234");
        emp1.setEmergencyContact("HDFC0001234"); // contaminated IFSC
        emp1.setEmergencyContactName("Lakshmi Bathala");
        emp1.setEmergencyContactPhone("9701099006");

        EmployeeDTO emp2 = new EmployeeDTO();
        emp2.setEmployeeId("EMP-2024-001");
        emp2.setName("Siva Chundru");
        emp2.setIfscCode("HDFC0001234");
        emp2.setEmergencyContact(null);
        emp2.setEmergencyContactName("Sita Ramana");
        emp2.setEmergencyContactPhone("9849099001");

        EmployeeDTO emp3 = new EmployeeDTO();
        emp3.setEmployeeId("EMP-TEST-003");
        emp3.setName("Phone Only");
        emp3.setIfscCode("SBIN0001234");
        emp3.setEmergencyContact("SBIN0001234"); // contaminated IFSC
        emp3.setEmergencyContactPhone("9000099003");

        EmployeeDTO emp4 = new EmployeeDTO();
        emp4.setEmployeeId("EMP-TEST-004");
        emp4.setName("No Contact");

        when(employeeService.getAllEmployees()).thenReturn(Arrays.asList(emp1, emp2, emp3, emp4));

        ResponseEntity<byte[]> response = controller.exportEmployees();
        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(response.getBody()).isNotNull();

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(response.getBody()))) {
            XSSFSheet ws = wb.getSheet("Employees");
            assertThat(ws).isNotNull();

            // Data rows start at row 4 (index 4)
            // Emergency Contact is column 29
            XSSFRow row1 = ws.getRow(4);
            assertThat(row1.getCell(29).getStringCellValue()).isEqualTo("Lakshmi Bathala (9701099006)");

            XSSFRow row2 = ws.getRow(5);
            assertThat(row2.getCell(29).getStringCellValue()).isEqualTo("Sita Ramana (9849099001)");

            XSSFRow row3 = ws.getRow(6);
            assertThat(row3.getCell(29).getStringCellValue()).isEqualTo("9000099003");

            XSSFRow row4 = ws.getRow(7);
            assertThat(row4.getCell(29).getStringCellValue()).isEqualTo("-");
        }
    }

    private XSSFSheet export(EmployeeDTO... employees) throws Exception {
        EmployeeService employeeService = mock(EmployeeService.class);
        EmployeeController controller = new EmployeeController();
        ReflectionTestUtils.setField(controller, "employeeService", employeeService);
        when(employeeService.getAllEmployees()).thenReturn(Arrays.asList(employees));
        ResponseEntity<byte[]> response = controller.exportEmployees();
        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(response.getBody()));
        return wb.getSheet("Employees");
    }

    private static String cell(XSSFSheet ws, int row, int col) {
        return ws.getRow(row).getCell(col).getStringCellValue();
    }

    @Test
    @DisplayName("BUG-006: a record entered in the correct format is exported exactly as it was submitted")
    void exportEmployees_keepsEverySubmittedValueExactly() throws Exception {
        EmployeeDTO e = new EmployeeDTO();
        e.setEmployeeId("EMP-2026-001");
        e.setName("Manisha Bathala");
        e.setPhone("9876500000");
        e.setSalary(46296.25);
        e.setAadhaarNumber("786789012346");
        e.setPanNumber("GHRPB7890G");
        e.setPfNumber("AP/NLR/0011228/006");
        e.setUan("100200300406");
        e.setBankName("HDFC Bank");
        e.setBankAccountNumber("50100234567806");
        e.setIfscCode("HDFC0001234");
        e.setAccountType("Savings");

        e.setFirstName("Manisha");
        e.setLastName("Bathala");
        e.setRelationship("Parent");

        XSSFSheet ws = export(e);

        assertThat(cell(ws, 3, 1)).isEqualTo("First Name");
        assertThat(cell(ws, 4, 1)).isEqualTo("Manisha");
        assertThat(cell(ws, 3, 2)).isEqualTo("Last Name");
        assertThat(cell(ws, 4, 2)).isEqualTo("Bathala");
        assertThat(cell(ws, 3, 30)).isEqualTo("Relationship");
        assertThat(cell(ws, 4, 30)).isEqualTo("Parent");
        assertThat(cell(ws, 4, 4)).isEqualTo("9876500000");           // Phone
        assertThat(cell(ws, 4, 15)).isEqualTo("₹46,296.25");          // Salary: paise are not rounded away
        assertThat(cell(ws, 4, 21)).isEqualTo("786789012346");        // Aadhar Number
        assertThat(cell(ws, 4, 22)).isEqualTo("GHRPB7890G");          // PAN Number
        assertThat(cell(ws, 4, 23)).isEqualTo("AP/NLR/0011228/006");  // PF Number
        assertThat(cell(ws, 4, 24)).isEqualTo("100200300406");        // UAN Number
        assertThat(cell(ws, 4, 25)).isEqualTo("HDFC Bank");           // Bank Name
        assertThat(cell(ws, 4, 26)).isEqualTo("50100234567806");      // Account Number: in full, not XXXXXXX7806
        assertThat(cell(ws, 4, 27)).isEqualTo("HDFC0001234");         // IFSC Code
        assertThat(cell(ws, 4, 28)).isEqualTo("Savings");             // Account Type
    }

    @Test
    @DisplayName("BuG-002: the salary total is written under the Salary heading, not under Status")
    void exportEmployees_salaryTotalSitsUnderTheSalaryColumn() throws Exception {
        EmployeeDTO a = new EmployeeDTO();
        a.setEmployeeId("EMP-1"); a.setName("A"); a.setSalary(46296.25);
        EmployeeDTO b = new EmployeeDTO();
        b.setEmployeeId("EMP-2"); b.setName("B"); b.setSalary(15000.0);

        XSSFSheet ws = export(a, b);

        assertThat(cell(ws, 3, 15)).isEqualTo("Salary (₹)");                     // the heading the total belongs under
        int totals = 4 + 2;
        assertThat(cell(ws, totals, 15)).isEqualTo("₹61,296.25");                // not rounded, and in the Salary column
        assertThat(cell(ws, 3, 14)).isEqualTo("Status");
        assertThat(ws.getRow(totals).getCell(14).getStringCellValue()).isEmpty(); // Status holds no total
        assertThat(cell(ws, totals, 0)).isEqualTo("TOTAL: 2 Active Employees");
    }

    @Test
    @DisplayName("BuG-002: a whole-rupee salary has no decimals, and a value that belongs to another field is never printed under the wrong heading")
    void exportEmployees_neverPrintsAValueUnderTheWrongHeading() throws Exception {
        EmployeeDTO shifted = new EmployeeDTO();
        shifted.setEmployeeId("EMP-OLD-009");
        shifted.setName("Shifted Record");
        shifted.setSalary(15000.0);
        // what the old misaligned bulk upload left behind: every value one column to the right of its heading
        shifted.setAadhaarNumber("GHRPB7890G");          // PAN under Aadhaar
        shifted.setPanNumber("AP/NLR/0011228/006");      // PF number under PAN
        shifted.setPfNumber("100200300406");             // UAN under PF number (fits the lenient PF shape)
        shifted.setUan("HDFC Bank");                     // bank name under UAN
        shifted.setBankName("50100234567806");           // account number under Bank Name
        shifted.setBankAccountNumber("HDFC0001234");     // IFSC under Account Number
        shifted.setIfscCode("Savings");                  // account type under IFSC
        shifted.setAccountType("9701099006");            // phone under Account Type
        shifted.setEmergencyContact("HDFC0001234");      // IFSC under Emergency Contact

        XSSFSheet ws = export(shifted);

        assertThat(cell(ws, 4, 15)).isEqualTo("₹15,000");
        assertThat(cell(ws, 4, 21)).isEqualTo("-");      // Aadhar Number
        assertThat(cell(ws, 4, 22)).isEqualTo("-");      // PAN Number
        assertThat(cell(ws, 4, 24)).isEqualTo("-");      // UAN Number
        assertThat(cell(ws, 4, 25)).isEqualTo("-");      // Bank Name
        assertThat(cell(ws, 4, 26)).isEqualTo("-");      // Account Number
        assertThat(cell(ws, 4, 27)).isEqualTo("-");      // IFSC Code
        assertThat(cell(ws, 4, 28)).isEqualTo("-");      // Account Type
        assertThat(cell(ws, 4, 29)).isEqualTo("-");      // Emergency Contact
    }

    @Test
    @DisplayName("downloadTemplate: formats columns and data entry rows with text (@) format to prevent scientific notation")
    void downloadTemplate_formatsColumnsAndDataRowsAsText() throws Exception {
        EmployeeController controller = new EmployeeController();
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "reportingManagers",
                com.ofps.service.ReportingManagerFixture.directory());
        ResponseEntity<byte[]> response = controller.downloadTemplate();
        assertThat(response.getStatusCode().is2xxSuccessful()).isTrue();
        assertThat(response.getBody()).isNotNull();

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(response.getBody()))) {
            XSSFSheet ws = wb.getSheet("Employees");
            assertThat(ws).isNotNull();

            // Column style is text "@"
            assertThat(ws.getColumnStyle(15).getDataFormatString()).isEqualTo("@"); // Aadhaar
            assertThat(ws.getColumnStyle(18).getDataFormatString()).isEqualTo("@"); // UAN
            assertThat(ws.getColumnStyle(20).getDataFormatString()).isEqualTo("@"); // Account

            // Initial pre-created data row (row 5) is text "@"
            XSSFRow row5 = ws.getRow(5);
            assertThat((Object) row5).isNotNull();
            assertThat(row5.getCell(15).getCellStyle().getDataFormatString()).isEqualTo("@");
            assertThat(row5.getCell(18).getCellStyle().getDataFormatString()).isEqualTo("@");
            assertThat(row5.getCell(20).getCellStyle().getDataFormatString()).isEqualTo("@");
        }
    }
}
