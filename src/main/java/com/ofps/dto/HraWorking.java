package com.ofps.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * How the Old Regime HRA exemption was worked out, so the screen can show it (BUG-007).
 *
 * <p>The exemption is the LEAST of three yearly amounts: the HRA received, the rent paid minus 10% of basic, and
 * 50% (metro) / 40% (non-metro) of basic. The metro setting only moves the third amount, so it changes the exemption
 * - and the Monthly TDS - only when that third amount is the smallest. Without the working a tester who flips the
 * toggle at a low rent sees nothing change and reads it as a bug.
 *
 * <p>All amounts are per year, whole rupees. Only present for the Old Regime with rent declared.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class HraWorking {

    /** The employee's setting this working was done for. */
    private boolean metro;

    /** Limit 1: the HRA actually received. */
    private BigDecimal hraReceived;

    /** Limit 2: rent paid minus 10% of basic (never below zero). */
    private BigDecimal rentMinus10PctBasic;

    /** Limit 3 for the setting above: 50% (metro) or 40% (non-metro) of basic. */
    private int pctOfBasic;
    private BigDecimal pctOfBasicLimit;

    /** The smallest of the three, i.e. the exemption. */
    private BigDecimal exemption;

    /** Which one it is: {@code HRA_RECEIVED}, {@code RENT_MINUS_10_PCT_BASIC} or {@code PCT_OF_BASIC}. */
    private String limitingFactor;

    /** What the exemption would be under each setting for the same rent. Equal means the toggle changes nothing. */
    private BigDecimal exemptionIfMetro;
    private BigDecimal exemptionIfNonMetro;

    /**
     * The Monthly TDS under each setting for the same declaration. A different exemption does not always move the TDS (a
     * §87A rebate can make it zero either way, or the change can stay inside one slab), so the screen shows the real
     * figures instead of promising that they differ.
     */
    private BigDecimal monthlyTdsIfMetro;
    private BigDecimal monthlyTdsIfNonMetro;

    /**
     * The monthly rent above which the metro setting starts to change the exemption, or {@code null} when it never
     * does (the HRA received is already at or below the non-metro limit).
     */
    private BigDecimal metroMattersAboveMonthlyRent;

    public static final String HRA_RECEIVED = "HRA_RECEIVED";
    public static final String RENT_MINUS_10_PCT_BASIC = "RENT_MINUS_10_PCT_BASIC";
    public static final String PCT_OF_BASIC = "PCT_OF_BASIC";
}
