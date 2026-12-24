package com.ofps.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The {{Placeholder}} mechanics every editable e-mail shares. */
public final class EmailWording {

    private static final Pattern TOKEN = Pattern.compile("\\{\\{\\s*([^{}]*?)\\s*\\}\\}");

    private EmailWording() {
    }

    /** One pass, so a placeholder typed inside a value stays as typed. A name nobody supplies stays as typed too. */
    public static String fill(String wording, Map<String, String> values) {
        Matcher m = TOKEN.matcher(wording);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String value = values.get(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(value != null ? value : m.group()));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Every placeholder name used, in order, without repeats. */
    public static List<String> names(String wording) {
        List<String> out = new ArrayList<>();
        Matcher m = TOKEN.matcher(wording);
        while (m.find()) {
            if (!out.contains(m.group(1))) out.add(m.group(1));
        }
        return out;
    }

    public static boolean uses(String wording, String placeholder) {
        return names(wording).contains(placeholder);
    }

    /** The text as paragraphs (split at blank lines), each as its lines, for the HTML part of a reworded e-mail. */
    public static List<List<String>> paragraphs(String text) {
        List<List<String>> out = new ArrayList<>();
        for (String block : text.replace("\r\n", "\n").split("\n\\s*\n")) {
            if (block.isBlank()) continue;
            out.add(List.of(block.strip().split("\n", -1)));
        }
        return out;
    }
}
