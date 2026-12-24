package com.ofps.common;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * Single source of truth for money arithmetic in OFPS (CLAUDE.md §6.4).
 *
 * <p>Every monetary value is a {@link BigDecimal} scaled to 2 decimal places using
 * {@link RoundingMode#HALF_UP}. All intermediate arithmetic goes through a
 * {@link MathContext} of 15 significant digits — wide enough that no payroll figure
 * (capped at {@code NUMERIC(15,2)} in the DB) ever loses precision — and every result
 * is re-scaled to 2dp so callers can compare with {@code isEqualByComparingTo}.
 *
 * <p>There is deliberately no {@code of(double)} factory: converting a binary {@code double}
 * to {@code BigDecimal} re-introduces exactly the float drift this class exists to remove.
 * Construct from a {@code String} or {@code long}, or read from a {@code NUMERIC} column.
 *
 * <p>Stateless and final — never instantiate.
 */
public final class Money {

    /** 15 significant digits, half-up — matches the {@code NUMERIC(15,2)} DB columns. */
    public static final MathContext MC = new MathContext(15, RoundingMode.HALF_UP);

    /** Canonical scale for every stored/returned money value. */
    public static final int SCALE = 2;

    private Money() {
    }

    /** Parse a decimal string (e.g. {@code "45000.00"}) into a 2dp money value. */
    public static BigDecimal of(String v) {
        return v == null ? null : new BigDecimal(v).setScale(SCALE, RoundingMode.HALF_UP);
    }

    /** Whole-rupee amount (e.g. {@code of(45000)}) as a 2dp money value. */
    public static BigDecimal of(long v) {
        return BigDecimal.valueOf(v).setScale(SCALE, RoundingMode.HALF_UP);
    }

    /** Normalise an existing {@code BigDecimal} (e.g. straight off a JPA read) to 2dp. */
    public static BigDecimal of(BigDecimal v) {
        return v == null ? null : v.setScale(SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal zero() {
        return of("0");
    }

    /**
     * An amount the way it is written in India: the last three digits, then pairs ({@code 150000} is {@code "1,50,000"}).
     * Whole rupees carry no decimals; anything else shows two. No currency sign.
     */
    public static String inr(BigDecimal v) {
        if (v == null) return "0";
        BigDecimal r = of(v);
        boolean whole = r.stripTrailingZeros().scale() <= 0;
        String plain = r.abs().setScale(whole ? 0 : SCALE, RoundingMode.HALF_UP).toPlainString();
        int dot = plain.indexOf('.');
        String digits = dot < 0 ? plain : plain.substring(0, dot);
        String fraction = dot < 0 ? "" : plain.substring(dot);
        StringBuilder grouped = new StringBuilder();
        if (digits.length() <= 3) {
            grouped.append(digits);
        } else {
            String head = digits.substring(0, digits.length() - 3);
            for (int i = 0; i < head.length(); i++) {
                if (i > 0 && (head.length() - i) % 2 == 0) grouped.append(',');
                grouped.append(head.charAt(i));
            }
            grouped.append(',').append(digits.substring(digits.length() - 3));
        }
        return (r.signum() < 0 ? "-" : "") + grouped + fraction;
    }

    /** Treats {@code null} as zero so callers can chain reads off nullable columns. */
    public static BigDecimal nz(BigDecimal v) {
        return v == null ? zero() : of(v);
    }

    public static BigDecimal add(BigDecimal a, BigDecimal b) {
        return nz(a).add(nz(b), MC).setScale(SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal sub(BigDecimal a, BigDecimal b) {
        return nz(a).subtract(nz(b), MC).setScale(SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal mul(BigDecimal a, BigDecimal b) {
        return nz(a).multiply(nz(b), MC).setScale(SCALE, RoundingMode.HALF_UP);
    }

    public static BigDecimal div(BigDecimal a, BigDecimal b) {
        return nz(a).divide(nz(b), MC).setScale(SCALE, RoundingMode.HALF_UP);
    }

    /**
     * {@code v × (pct / 100)} — e.g. {@code pct(basic, of(12))} for a 12% contribution. Rounded once, at the end: the
     * factor is not first cut to two decimals, which turned 8.33% into 8%.
     */
    public static BigDecimal pct(BigDecimal v, BigDecimal pct) {
        return nz(v).multiply(nz(pct), MC).divide(BigDecimal.valueOf(100), MC).setScale(SCALE, RoundingMode.HALF_UP);
    }

    public static boolean isZero(BigDecimal v) {
        return v == null || v.compareTo(BigDecimal.ZERO) == 0;
    }

    /** Round to whole rupees (HALF_UP) for display and "amount in words". */
    public static long toRupees(BigDecimal v) {
        return nz(v).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    // ─── Single rounding policy for the payroll engine (CLAUDE.md §6.4) ─────────
    // Every payslip line (earnings, LOP, PF, PT, TDS, net) is a whole rupee: .01–.50 down, .51–.99 up.
    // Statutory deductions keep their OWN whole-rupee rounding, then stored at x.00:
    //   PF, TDS → nearest rupee (HALF_UP);  ESI → round UP (CEILING);  PT → slab (whole).
    // Net = gross − totalDeductions at scale 2 (no independent whole-rupee round).

    /**
     * Whole-rupee rounding for every payslip line: paise .01–.50 round DOWN, .51–.99 round UP
     * (HALF_DOWN), stored at scale 2 as x.00.
     */
    public static BigDecimal wholeRupee(BigDecimal v) {
        return nz(v).setScale(0, RoundingMode.HALF_DOWN).setScale(SCALE, RoundingMode.HALF_UP);
    }

    /** Nearest whole rupee (same rule as {@link #wholeRupee}), stored at scale 2 — used for PF and TDS. */
    public static BigDecimal nearestRupee(BigDecimal v) {
        return wholeRupee(v);
    }

    /** Round UP to the next whole rupee (CEILING), stored at scale 2 — used for ESI. */
    public static BigDecimal ceilRupee(BigDecimal v) {
        return nz(v).setScale(0, RoundingMode.CEILING).setScale(SCALE, RoundingMode.HALF_UP);
    }

    /**
     * Loss of Pay = gross ÷ calendarDays × lopDays. The whole expression is evaluated at
     * {@link #MC} precision and rounded to 2dp ONCE at the end (HALF_UP), so e.g.
     * {@code 86000 / 30 × 2 = 5733.33}, then to the whole rupee 5733 (not from a pre-rounded per-day rate).
     */
    public static BigDecimal lop(BigDecimal gross, int calendarDays, BigDecimal lopDays) {
        if (gross == null || lopDays == null
                || lopDays.signum() <= 0 || calendarDays <= 0) {
            return zero();
        }
        // The gross is a whole-rupee figure on every payslip, so the per-day basis is too; the LOP
        // line itself is a whole-rupee line like every other.
        BigDecimal raw = wholeRupee(gross).multiply(lopDays, MC)
                .divide(BigDecimal.valueOf(calendarDays), MC);
        return wholeRupee(raw);
    }

    /** Boundary helper: read a money value as a primitive double for legacy double call-sites. */
    public static double dbl(BigDecimal v) {
        return nz(v).doubleValue();
    }
}
