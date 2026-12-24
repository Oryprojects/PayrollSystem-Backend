package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.service.CompensationStructure;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The pay structure for compensation (Settings > Payroll): each kind of raise, bonus, allowance and arrears, the least and most it can
 * be, and how many times a year one person can have it. HR reads it (the queue says what a request is checked against); only Admin
 * saves it. It has an endpoint of its own, not a place in the settings payload, so saving the rest of Settings can neither carry a
 * stale copy of it nor change it.
 *
 * <p>Saving does not wait for HR to confirm it: HR approves every request anyway, so the structure only sets sensible limits on what
 * is ASKED. What guards it is that a reason is required and HR is told, with the reason, the moment it changes.
 */
@RestController
@RequestMapping("/api/settings/compensation-structure")
public class CompensationStructureController {

    private static final String REASON = "reason";
    private static final String TYPES = "types";
    private static final String CONFIRM = "confirm";
    private static final Set<String> KNOWN = Set.of(TYPES, REASON, CONFIRM);
    private static final Set<String> PART_FIELDS = Set.of("min", "max", "maxPerYear");

    @Autowired private CompensationStructure structure;

    // ── GET ───────────────────────────────────────────────────────────────────
    @GetMapping
    @PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> get() {
        return ResponseEntity.ok(ApiResponse.ok(CompensationStructureView.of(structure.current(), true, false)));
    }

    // ── PUT ───────────────────────────────────────────────────────────────────
    // Body: { "types": { "SPOT_AWARD": { "min": 1000, "max": 12000, "maxPerYear": 4 }, ... }, "reason": "why" }
    // Only the pay types named are looked at, and only the parts of them that are given; a field this endpoint does not know is
    // refused rather than guessed at. A reason is required when something changes (HR is told it with the change); a save that
    // changes nothing needs none.
    // Or { "confirm": true, "reason": "why" } to adopt the structure exactly as it is (no figure changes; the reason is still required).
    @PutMapping
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, Object>>> save(@RequestBody Map<String, Object> body, Authentication auth) {
        for (String key : body.keySet()) {
            if (!KNOWN.contains(key)) throw bad("Unknown field \"" + key + "\".");
        }
        if (Boolean.TRUE.equals(body.get(CONFIRM))) {
            if (body.containsKey(TYPES)) throw bad("Either confirm the structure as it is, or send the pay types to change, not both.");
            CompensationStructure.Snapshot confirmed = structure.confirm(auth.getName(), reason(body.get(REASON)));
            return ResponseEntity.ok(ApiResponse.ok("Confirmed: this is now your company's pay structure, and HR has been told.",
                    CompensationStructureView.of(confirmed, true, false)));
        }
        if (body.containsKey(CONFIRM)) throw bad("\"confirm\" can only be true.");
        if (!(body.get(TYPES) instanceof Map<?, ?> raw) || raw.isEmpty()) {
            throw bad("Send the pay types to change, as { \"types\": { \"<code>\": { \"min\": .., \"max\": .., \"maxPerYear\": .. } } }.");
        }
        Map<String, CompensationStructure.Edit> edits = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : raw.entrySet()) {
            String code = String.valueOf(e.getKey());
            if (!(e.getValue() instanceof Map<?, ?> part)) throw bad("\"" + code + "\": send its figures as an object.");
            for (Object field : part.keySet()) {
                if (!PART_FIELDS.contains(String.valueOf(field))) {
                    throw bad("\"" + code + "\": unknown field \"" + field + "\". Use min, max and maxPerYear.");
                }
            }
            edits.put(code, new CompensationStructure.Edit(
                    amount(part.get("min"), code, "least"), amount(part.get("max"), code, "most"), whole(part.get("maxPerYear"), code)));
        }
        String reason = reason(body.get(REASON));

        CompensationStructure.Snapshot before = structure.current();
        CompensationStructure.Snapshot after = structure.update(auth.getName(), edits, reason);
        String message = before.types().equals(after.types())
                ? "Nothing changed: these figures are already the ones in force."
                : "Saved, and HR has been told. New requests are held to this structure straight away. Payments and raises already "
                        + "approved are not changed; a request still waiting keeps the range it was made under, but its yearly count "
                        + "is checked again when HR decides it.";
        return ResponseEntity.ok(ApiResponse.ok(message, CompensationStructureView.of(after, true, false)));
    }

    // ── parsing: what the body can say, no more ───────────────────────────────

    private static BigDecimal amount(Object v, String code, String what) {
        if (v == null) return null;
        if (v instanceof Number || v instanceof String) {
            try {
                return new BigDecimal(v.toString().trim());
            } catch (NumberFormatException ignored) {
                // falls through to the message below
            }
        }
        throw bad("\"" + code + "\": the " + what + " must be a number.");
    }

    private static Integer whole(Object v, String code) {
        if (v == null) return null;
        if (v instanceof Number || v instanceof String) {
            try {
                return new BigDecimal(v.toString().trim()).intValueExact();   // 2.5 and 99999999999 are not whole numbers we accept
            } catch (NumberFormatException | ArithmeticException ignored) {
                // falls through to the message below
            }
        }
        throw bad("\"" + code + "\": " + CompensationStructure.limitRule());
    }

    private static String reason(Object v) {
        if (v == null) return null;
        if (v instanceof String s) return s;
        throw bad("The reason must be text.");
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
