package com.ofps.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Turns a failed {@code @Valid @RequestBody} (Bean Validation) into a clean 400 with a
 * field-level message, instead of the raw Spring stack trace it produces by default.
 * Before this, no DTO in the codebase used {@code @Valid} at all, so bad input either
 * silently persisted or surfaced as an opaque, unrelated failure downstream.
 */
@RestControllerAdvice
public class GlobalValidationExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        ex.getBindingResult().getFieldErrors().forEach(fe ->
                fieldErrors.put(fe.getField(), fe.getDefaultMessage()));

        String message = fieldErrors.isEmpty()
                ? "Validation failed."
                : String.join("; ", fieldErrors.values());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("message", message);
        body.put("fieldErrors", fieldErrors);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    /**
     * {@code ResponseStatusException} reasons thrown by our own services (duplicate
     * email, negative CTC, missing payroll-critical fields, etc.) are always
     * developer-authored, safe-to-show text — never a raw exception message. Without
     * this handler, the response body is built by Spring's default error attributes,
     * which are gated by {@code server.error.include-message}; that flag is correctly
     * {@code never} in prod (§12 — don't leak internals from unexpected 500s), but it
     * was blanket-suppressing these intentional validation messages too, so EMP-UI-006's
     * fix (see EmployeeService#validateEmailNotDuplicate) degraded to a generic
     * "Failed to add employee" in prod even though the duplicate-email check itself
     * ran correctly. Handling it explicitly here always surfaces the reason, in every
     * profile, without touching the global include-message setting.
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleResponseStatus(ResponseStatusException ex) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("message", ex.getReason() != null ? ex.getReason() : ex.getMessage());
        return ResponseEntity.status(ex.getStatusCode()).body(body);
    }
}
