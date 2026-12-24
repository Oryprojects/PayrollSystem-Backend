package com.ofps.dto.payroll;

import jakarta.validation.constraints.Min;
import lombok.Data;

@Data
public class AttendanceUpdateDTO {
    @Min(value = 0, message = "Present days cannot be negative.")
    private Double presentDays;
    // Paid leave (HRMS "A" = allocated paid leave). Fractional: a paid half-day (HP) contributes 0.5.
    @Min(value = 0, message = "Paid leave days cannot be negative.")
    private Double absentDays;
    // Fractional — a half-day LOP is exactly 0.5 days; HR must be able to enter that
    // directly (e.g. correcting a review row) without it rounding to a whole day.
    @Min(value = 0, message = "LOP days cannot be negative.")
    private Double lopDays;
    @Min(value = 0, message = "Week off days cannot be negative.")
    private Integer weekOffDays;
    @Min(value = 0, message = "Public holiday days cannot be negative.")
    private Integer publicHolidayDays;
}
