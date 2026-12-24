package com.ofps.common;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Which four letters each bank's IFSC codes start with (Bug-012), so that the IFSC entered can be checked against the bank
 * entered and every message shows that bank's own code. A bank that is not listed is checked for the IFSC's shape only.
 * Keep the list in step with {@code frontend/src/utils/bankIfsc.js}.
 */
public final class BankIfsc {

    private static final Map<String, String> CODES = new HashMap<>();

    private static void bank(String code, String... names) {
        for (String name : names) CODES.put(name, code);
    }

    static {
        bank("HDFC", "hdfc", "hdfc bank");
        bank("ICIC", "icici", "icici bank");
        bank("UTIB", "axis", "axis bank");
        bank("SBIN", "sbi", "state bank of india");
        bank("KKBK", "kotak", "kotak bank", "kotak mahindra", "kotak mahindra bank");
        bank("PUNB", "pnb", "punjab national bank");
        bank("BARB", "bank of baroda");
        bank("CNRB", "canara", "canara bank");
        bank("UBIN", "union bank", "union bank of india");
        bank("BKID", "bank of india");
        bank("IDIB", "indian bank");
        bank("IOBA", "indian overseas bank");
        bank("CBIN", "central bank of india");
        bank("MAHB", "bank of maharashtra");
        bank("UCBA", "uco bank");
        bank("PSIB", "punjab and sind bank");
        bank("IBKL", "idbi", "idbi bank");
        bank("IDFB", "idfc bank", "idfc first", "idfc first bank");
        bank("INDB", "indusind", "indusind bank");
        bank("YESB", "yes bank");
        bank("FDRL", "federal bank");
        bank("RATN", "rbl", "rbl bank");
        bank("BDBL", "bandhan bank");
        bank("AUBL", "au bank", "au small finance bank");
        bank("SIBL", "south indian bank");
        bank("KVBL", "karur vysya bank");
        bank("KARB", "karnataka bank");
        bank("CIUB", "city union bank");
        bank("TMBL", "tamilnad mercantile bank");
    }

    private BankIfsc() {
    }

    /** The first four letters of this bank's IFSC codes, or null when the bank is not one of those listed. */
    public static String codeFor(String bankName) {
        if (bankName == null) return null;
        String name = bankName.toLowerCase(Locale.ROOT)
                .replace("&", " and ")
                .replaceAll("[^a-z0-9]+", " ")
                .replaceAll("\\b(the|ltd|limited)\\b", " ")
                .replaceAll("\\s+", " ")
                .trim();
        return CODES.get(name);
    }

    /** An IFSC of the right shape to show as the example for this bank. */
    public static String example(String bankName) {
        String code = codeFor(bankName);
        return (code != null ? code : "HDFC") + "0001234";
    }

    /** Why this IFSC cannot be this bank's, or null when it can be (or the bank is not listed, or either is blank). */
    public static String problem(String bankName, String ifsc) {
        String code = codeFor(bankName);
        if (code == null || ifsc == null || ifsc.isBlank()) return null;
        String entered = ifsc.trim().toUpperCase(Locale.ROOT);
        if (entered.startsWith(code)) return null;
        return "IFSC Code '" + entered + "' does not belong to " + bankName.trim() + ", whose codes start with " + code
                + " (for example " + code + "0001234)";
    }
}
