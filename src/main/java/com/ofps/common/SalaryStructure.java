package com.ofps.common;

import com.ofps.model.Employee;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.function.Supplier;

/**
 * CTC, Monthly Gross and what the company pays on top, one rule for the whole application (owner's rule, 2026-12-10):
 *
 * <pre>
 *   CTC (a month)   = Monthly Gross + employer PF + health insurance (Rs 1,000)
 *   Annual CTC      = 12 x that
 *   Monthly Gross   = Basic + HRA + Conveyance + Medical + Special allowance   (what payroll pays on; bonus, performance
 *                     allowance and arrears are added in the month they are paid)
 *   Net pay         = Gross - employee PF - professional tax - TDS (- ESI when it applies, - LOP)
 * </pre>
 *
 * Employer PF is the company's 12% of Basic (Basic being 40% of the Monthly Gross), on at most Rs 15,000 of it while the
 * statutory ceiling is switched on in Settings (so at most Rs 1,800), and nothing for someone PF does not apply to (an intern,
 * unless Settings gives interns PF). It is the structure's figure: PF that is not deducted during probation (a Settings choice)
 * does not change the CTC.
 *
 * <p>The CTC is the figure that is kept: Monthly Gross is worked out from it ({@link #monthlyGrossFor}), and a raise, which states a
 * new CTC, gets its new gross the same way. Before 2026-12-10 the Add Employee form made the CTC from the gross and let health
 * insurance float around Rs 1,000 so the year landed on a round Rs 50,000; most staff's CTC was simply 12 x their gross.
 * frontend/src/utils/salaryStructure.js is the same rule, step for step.
 */
public final class SalaryStructure {

    private SalaryStructure() {}

    public static final BigDecimal HEALTH_INSURANCE_MONTHLY = BigDecimal.valueOf(1_000);
    private static final BigDecimal BASIC_PCT = new BigDecimal("0.40");
    private static final BigDecimal EMPLOYER_PF_RATE = new BigDecimal("0.12");
    private static final BigDecimal PF_WAGE_CEILING = BigDecimal.valueOf(15_000);
    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);

    /** The two Settings that change the employer PF: the statutory ceiling, and whether interns get PF. */
    public record Policy(boolean pfCeiling, boolean pfForInterns) {
        public static final Policy DEFAULT = new Policy(true, false);
    }

    private static volatile Supplier<Policy> policySource = () -> Policy.DEFAULT;

    /** Where the current Settings are read from; the application binds it at start-up ({@code SalaryStructurePolicyBinder}). */
    public static void bindPolicy(Supplier<Policy> source) {
        policySource = source == null ? () -> Policy.DEFAULT : source;
    }

    public static Policy policy() {
        try {
            Policy p = policySource.get();
            return p == null ? Policy.DEFAULT : p;
        } catch (RuntimeException e) {
            return Policy.DEFAULT;     // no database at hand (a test, a start-up race): the company default
        }
    }

    /** Whether PF applies to this employee at all (interns only when Settings say so). */
    public static boolean pfApplies(Employee e) {
        if (e == null) return true;
        String designation = e.getDesignation() != null ? e.getDesignation() : e.getRole();
        return !EmployeeStatuses.isIntern(e.getEmploymentType(), designation) || policy().pfForInterns();
    }

    /** The company's PF for a month on {@code monthlyGross}, whole rupees. */
    public static BigDecimal employerPf(BigDecimal monthlyGross, boolean pfApplies) {
        return employerPf(monthlyGross, pfApplies, policy());
    }

    private static BigDecimal employerPf(BigDecimal monthlyGross, boolean pfApplies, Policy p) {
        if (!pfApplies || monthlyGross == null || monthlyGross.signum() <= 0) return BigDecimal.ZERO;
        BigDecimal basic = monthlyGross.setScale(0, RoundingMode.HALF_UP).multiply(BASIC_PCT).setScale(0, RoundingMode.HALF_UP);
        BigDecimal wage = p.pfCeiling() ? basic.min(PF_WAGE_CEILING) : basic;
        return wage.multiply(EMPLOYER_PF_RATE).setScale(0, RoundingMode.HALF_UP);
    }

    /** Health insurance the company pays a month. None where no employer PF applies: an intern, unless Settings give interns PF. */
    public static BigDecimal healthInsurance(boolean pfApplies) {
        return pfApplies ? HEALTH_INSURANCE_MONTHLY : BigDecimal.ZERO;
    }

    /** CTC for a month: gross + employer PF + health insurance. Null for no gross. */
    public static BigDecimal monthlyCtcFor(BigDecimal monthlyGross, boolean pfApplies) {
        if (monthlyGross == null || monthlyGross.signum() <= 0) return null;
        BigDecimal gross = monthlyGross.setScale(0, RoundingMode.HALF_UP);
        return gross.add(employerPf(gross, pfApplies)).add(healthInsurance(pfApplies));
    }

    /** Annual CTC for a Monthly Gross: 12 x (gross + employer PF + health insurance). Null for no gross. */
    public static BigDecimal annualCtcFor(BigDecimal monthlyGross, boolean pfApplies) {
        BigDecimal m = monthlyCtcFor(monthlyGross, pfApplies);
        return m == null ? null : m.multiply(TWELVE);
    }

    /** {@link #annualCtcFor(BigDecimal, boolean)} for someone PF applies to (a new row with no type yet, the template's example). */
    public static BigDecimal annualCtcFor(BigDecimal monthlyGross) {
        return annualCtcFor(monthlyGross, true);
    }

    public static BigDecimal annualCtcFor(Employee e, BigDecimal monthlyGross) {
        return annualCtcFor(monthlyGross, pfApplies(e));
    }

    /**
     * The whole-rupee Monthly Gross that goes with {@code annualCtc}: the one whose gross + employer PF + Rs 1,000 comes closest to
     * the CTC's month without going over it (a CTC that is not a multiple of twelve leaves the paise unpaid, never a rupee too
     * many). Null for no CTC, zero for a CTC below the health insurance alone.
     */
    public static BigDecimal monthlyGrossFor(BigDecimal annualCtc, boolean pfApplies) {
        if (annualCtc == null || annualCtc.signum() <= 0) return null;
        BigDecimal month = annualCtc.divide(TWELVE, 6, RoundingMode.HALF_UP);
        BigDecimal room = month.subtract(healthInsurance(pfApplies));
        if (room.signum() <= 0) return BigDecimal.ZERO;
        Policy p = policy();
        // gross + PF + 1,000 only grows with the gross, so the answer is found by halving the range [0, room]
        long lo = 0, hi = room.setScale(0, RoundingMode.FLOOR).longValueExact();
        while (lo < hi) {
            long mid = lo + (hi - lo + 1) / 2;
            BigDecimal x = BigDecimal.valueOf(mid);
            if (x.add(employerPf(x, pfApplies, p)).add(healthInsurance(pfApplies)).compareTo(month) <= 0) lo = mid;
            else hi = mid - 1;
        }
        return BigDecimal.valueOf(lo);
    }

    public static BigDecimal monthlyGrossFor(Employee e, BigDecimal annualCtc) {
        return monthlyGrossFor(annualCtc, pfApplies(e));
    }

    /**
     * Whether a Monthly Gross and an Annual CTC go together under the rule: the gross is the one the CTC gives, or the CTC is the
     * one the gross gives (a CTC typed as a round figure gives a whole-rupee gross whose own CTC can be a few rupees under it).
     */
    public static boolean agrees(Employee e, BigDecimal monthlyGross, BigDecimal annualCtc) {
        if (monthlyGross == null || annualCtc == null) return false;
        BigDecimal gross = monthlyGross.setScale(0, RoundingMode.HALF_UP);
        BigDecimal fromCtc = monthlyGrossFor(e, annualCtc);
        BigDecimal ctcFromGross = annualCtcFor(e, gross);
        return (fromCtc != null && fromCtc.compareTo(gross) == 0)
                || (ctcFromGross != null && ctcFromGross.compareTo(annualCtc.setScale(0, RoundingMode.HALF_UP)) == 0);
    }

    /** The refusal when they do not: both figures, and what each one gives. */
    public static String disagreement(Employee e, BigDecimal monthlyGross, BigDecimal annualCtc) {
        return "Annual CTC ₹" + Money.inr(annualCtc) + " and Monthly Gross ₹" + Money.inr(monthlyGross)
                + " do not go together. The company's rule is CTC = "
                + (pfApplies(e) ? "(Monthly Gross + employer PF + ₹1,000 health insurance) x 12" : "Monthly Gross x 12 for an intern") + ", so a "
                + "Monthly Gross of ₹" + Money.inr(monthlyGross) + " is a CTC of ₹" + Money.inr(annualCtcFor(e, monthlyGross))
                + ", and a CTC of ₹" + Money.inr(annualCtc) + " is a Monthly Gross of ₹" + Money.inr(monthlyGrossFor(e, annualCtc)) + ".";
    }

    /**
     * The template's Annual CTC as an Excel formula reading the Monthly Gross in {@code grossCell} (e.g. "AA6"): blank when the gross
     * is blank or not a number. VALUE() reads a gross typed into a Text-formatted cell. It assumes PF applies (the sheet cannot know
     * who is an intern) and uses the PF ceiling as Settings have it when the template is downloaded; an intern's row gets the right
     * CTC when it is imported.
     */
    public static String annualCtcFormula(String grossCell) {
        String g = "ROUND(VALUE(" + grossCell + "),0)";
        String basic = "ROUND(" + g + "*0.4,0)";
        String wage = policy().pfCeiling() ? "MIN(" + basic + ",15000)" : basic;
        String pf = "ROUND(" + wage + "*0.12,0)";
        return "IFERROR(IF(OR(TRIM(" + grossCell + ")=\"\"," + g + "<=0),\"\",12*(" + g + "+" + pf + "+1000)),\"\")";
    }
}
