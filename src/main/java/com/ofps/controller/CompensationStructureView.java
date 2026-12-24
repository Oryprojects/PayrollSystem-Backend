package com.ofps.controller;

import com.ofps.common.Money;
import com.ofps.service.CompensationStructure;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The pay structure as the screens read it: each pay type with its least, most and times a year already written out in words (so no
 * screen words them differently), and the bounds a figure must stay within (so a form checks what it sends against the same
 * numbers the server does).
 */
final class CompensationStructureView {

    private CompensationStructureView() {}

    static Map<String, Object> type(CompensationStructure.PayType t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", t.code());
        m.put("kind", t.kind());
        m.put("kindLabel", t.kind().label());
        m.put("label", t.label());
        m.put("basis", t.basis());
        m.put("min", Money.of(t.min()));
        m.put("max", Money.of(t.max()));
        m.put("maxPerYear", t.maxPerYear());
        m.put("manual", t.manual());
        m.put("note", t.note());
        m.put("rangeText", CompensationStructure.rangeText(t));
        m.put("limitText", CompensationStructure.limitText(t));
        return m;
    }

    /**
     * @param snapshot   the structure as it is now
     * @param withAuthor whether to say who last changed it and why: HR and Admin see that, a manager only sees whether the structure
     *                   has been reviewed
     * @param onlyManual keep only the types a person can ask for (what a manager's forms offer)
     */
    static Map<String, Object> of(CompensationStructure.Snapshot snapshot, boolean withAuthor, boolean onlyManual) {
        List<Map<String, Object>> types = snapshot.types().stream()
                .filter(t -> !onlyManual || t.manual())
                .map(CompensationStructureView::type)
                .toList();
        Map<String, Object> bounds = new LinkedHashMap<>();
        bounds.put("maxPerYear", CompensationStructure.MAX_PER_YEAR);
        bounds.put("maxPercent", Money.of(CompensationStructure.TOP_PERCENT));
        bounds.put("maxMonths", Money.of(CompensationStructure.TOP_MONTHS));
        bounds.put("maxRupees", Money.of(CompensationStructure.TOP_RUPEES));

        Map<String, Object> last = null;
        if (withAuthor && snapshot.lastChange() != null) {
            last = new LinkedHashMap<>();
            last.put("by", snapshot.lastChange().by());
            last.put("at", snapshot.lastChange().at());
            last.put("reason", snapshot.lastChange().reason());
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("types", types);
        // false until Admin has changed the structure once: what is in force is still the starting structure for an IT company
        m.put("reviewed", snapshot.reviewed());
        m.put("lastChange", last);
        m.put("bounds", bounds);
        return m;
    }
}
