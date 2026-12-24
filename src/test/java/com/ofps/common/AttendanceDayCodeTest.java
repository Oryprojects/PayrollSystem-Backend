package com.ofps.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** The codes of the day-wise sheet and what each one is worth in the monthly totals. */
class AttendanceDayCodeTest {

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
            "P,P", "p,P", " p ,P", "A,A", "a,A", "HL,HL", "hl,HL", "HP,HP", "LOP,LOP", "lop,LOP", " Lop ,LOP",
            "WO,WO", "wo,WO", "WH,WO", "PH,PH", "ph,PH", "H,PH", "h,PH"
    })
    @DisplayName("a sheet cell is read case-insensitively, with WH as week off and H as public holiday")
    void fromSheetCell_readsEachCode(String cell, AttendanceDayCode expected) {
        assertThat(AttendanceDayCode.fromSheetCell(cell)).isEqualTo(expected);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "X", "PP", "LWP", "HD", "Present", "1", "L"})
    @DisplayName("a blank cell or a value that is not a code is no code at all (the importer reports it itself)")
    void fromSheetCell_rejectsEverythingElse(String cell) {
        assertThat(AttendanceDayCode.fromSheetCell(cell)).isNull();
    }

    @ParameterizedTest(name = "{0}: present {1}, paid leave {2}, LOP {3}")
    @CsvSource({
            "P,1.0,0.0,0.0", "A,0.0,1.0,0.0", "HL,0.5,0.0,0.5", "HP,0.5,0.5,0.0", "LOP,0.0,0.0,1.0", "WO,0.0,0.0,0.0", "PH,0.0,0.0,0.0"
    })
    @DisplayName("what each code adds to present, paid leave and loss of pay")
    void eachCodeIsWorth(AttendanceDayCode code, double present, double paidLeave, double lop) {
        assertThat(code.presentDays()).isEqualTo(present);
        assertThat(code.paidLeaveDays()).isEqualTo(paidLeave);
        assertThat(code.lopDays()).isEqualTo(lop);
        assertThat(code.hasLop()).isEqualTo(lop > 0);
    }

    @ParameterizedTest
    @EnumSource(AttendanceDayCode.class)
    @DisplayName("a day is never worth more than one day, and never creates days out of nothing: weekend and holiday are worth nothing")
    void noCodeIsWorthMoreThanADay(AttendanceDayCode code) {
        double total = code.presentDays() + code.paidLeaveDays() + code.lopDays();
        assertThat(total).isLessThanOrEqualTo(1.0);
        if (code == AttendanceDayCode.WO || code == AttendanceDayCode.PH) assertThat(total).isZero();
        if (code == AttendanceDayCode.P || code == AttendanceDayCode.A || code == AttendanceDayCode.LOP
                || code == AttendanceDayCode.HL || code == AttendanceDayCode.HP) assertThat(total).isEqualTo(1.0);
    }

    @Test
    @DisplayName("only the codes that cost pay have LOP: LOP and the unpaid half of HL")
    void onlyLopAndHalfLopCostPay() {
        for (AttendanceDayCode code : AttendanceDayCode.values()) {
            boolean expected = code == AttendanceDayCode.LOP || code == AttendanceDayCode.HL;
            assertThat(code.hasLop()).as(code.name()).isEqualTo(expected);
        }
    }

    @Test
    @DisplayName("every code has a label the employee can read")
    void everyCodeHasALabel() {
        for (AttendanceDayCode code : AttendanceDayCode.values()) assertThat(code.label()).isNotBlank();
        assertThat(AttendanceDayCode.LOP.label()).isEqualTo("Loss of pay");
        assertThat(AttendanceDayCode.A.label()).isEqualTo("Paid leave");
    }
}
