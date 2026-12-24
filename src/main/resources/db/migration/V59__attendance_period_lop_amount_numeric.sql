-- attendance_periods.total_lop_amount was DOUBLE PRECISION, the last money
-- column on this entity not yet on the CLAUDE.md §6.4 standard (NUMERIC(15,2) /
-- BigDecimal). Same class of precision-drop risk as the Employee.salary /
-- annualCtc fields (already DECIMAL(15,2) since V1, only the Java type lagged).
ALTER TABLE attendance_periods
    ALTER COLUMN total_lop_amount TYPE NUMERIC(15,2);
