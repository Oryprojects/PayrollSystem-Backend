package com.ofps.common;

import java.math.BigDecimal;

/**
 * Converts a money amount to its Indian-numbering-system words representation
 * (lakh / crore), e.g. {@code 70706 → "Seventy Thousand Seven Hundred Six Rupees Only"}.
 *
 * <p>Single source of truth for the payslip's "amount in words" (CLAUDE.md §6.4). The
 * amount is first rounded to <b>whole rupees</b> ({@code HALF_UP}) and the words are
 * derived from that rounded integer, so the words can never disagree with the displayed
 * net-pay figure — the bug that produced {@code ₹70,705.67} alongside
 * "Seventy Thousand Seven Hundred Six".
 *
 * <p>Replaces the private {@code convertToIndianCurrency} previously inlined in
 * {@code PayslipPdfService}. Stateless and final.
 */
public final class AmountToWords {

    private static final String[] UNITS = {
            "", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten",
            "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen", "Sixteen", "Seventeen",
            "Eighteen", "Nineteen"
    };
    private static final String[] TENS = {
            "", "", "Twenty", "Thirty", "Forty", "Fifty", "Sixty", "Seventy", "Eighty", "Ninety"
    };

    private AmountToWords() {
    }

    /**
     * @param amount any money amount; {@code null} is treated as zero
     * @return e.g. {@code "Forty Five Thousand Rupees Only"} — always ends in
     * "Rupee Only" (for exactly ₹1) or "Rupees Only"
     */
    public static String inRupees(BigDecimal amount) {
        long rupees = Money.toRupees(amount);
        if (rupees == 0) {
            return "Zero Rupees Only";
        }
        String suffix = rupees == 1 ? " Rupee Only" : " Rupees Only";
        return words(rupees) + suffix;
    }

    /** Words for a non-negative integer using the Indian (lakh/crore) grouping. */
    private static String words(long num) {
        StringBuilder res = new StringBuilder();
        if (num / 10_000_000 > 0) {
            res.append(words(num / 10_000_000)).append(" Crore ");
            num %= 10_000_000;
        }
        if (num / 100_000 > 0) {
            res.append(words(num / 100_000)).append(" Lakh ");
            num %= 100_000;
        }
        if (num / 1_000 > 0) {
            res.append(words(num / 1_000)).append(" Thousand ");
            num %= 1_000;
        }
        if (num / 100 > 0) {
            res.append(words(num / 100)).append(" Hundred ");
            num %= 100;
        }
        if (num > 0) {
            if (num < 20) {
                res.append(UNITS[(int) num]);
            } else {
                res.append(TENS[(int) (num / 10)]);
                if (num % 10 > 0) {
                    res.append(' ').append(UNITS[(int) (num % 10)]);
                }
            }
        }
        return res.toString().trim();
    }
}
