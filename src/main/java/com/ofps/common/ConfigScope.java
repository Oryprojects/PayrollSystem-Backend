package com.ofps.common;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Per-request memo for CONFIGURATION reads (company settings, salary-component percentages, tax slabs and
 * limits, PT ladder, payroll cut-off day, ...).
 *
 * <p>These rows are global and rarely change, but the payroll engine re-read them for every employee and
 * several times per employee: the admin dashboard's payroll forecast issued 279 SQL statements for 12 people.
 * Each statement is a network round trip to the database (about a quarter of a second to Neon from India),
 * so one dashboard call took over a minute.
 *
 * <p>The memo lives on the current thread only for the duration of a scope and is dropped afterwards, so a
 * setting saved by an admin is picked up by the very next request. Outside a scope {@link #memo} simply calls
 * the loader, which keeps scheduled jobs and tests behaving exactly as before.
 *
 * <p>Scopes are opened for read-only (GET) requests by {@code ConfigScopeFilter} and explicitly around
 * payroll computation. They are NOT opened for requests that write configuration, so a handler that saves a
 * setting and then reads it back never sees its own stale value.
 */
public final class ConfigScope {

    private static final ThreadLocal<Map<String, Object>> MEMO = new ThreadLocal<>();
    private static final Object NULL = new Object();

    private ConfigScope() {
    }

    /** True while the current thread is inside a scope. */
    public static boolean active() {
        return MEMO.get() != null;
    }

    /**
     * Open a scope unless one is already open. Pass the result to {@link #close(boolean)} in a finally block;
     * only the call that actually opened the scope closes it.
     */
    public static boolean open() {
        if (MEMO.get() != null) return false;
        MEMO.set(new HashMap<>());
        return true;
    }

    public static void close(boolean opened) {
        if (opened) MEMO.remove();
    }

    /** Run {@code body} inside a scope (reusing the enclosing one if there is one). */
    public static <T> T run(Supplier<T> body) {
        boolean opened = open();
        try {
            return body.get();
        } finally {
            close(opened);
        }
    }

    public static void run(Runnable body) {
        run(() -> {
            body.run();
            return null;
        });
    }

    /**
     * The value for {@code key}, loading it once per scope. A {@code null} result is remembered too.
     * Outside a scope the loader runs every time.
     */
    @SuppressWarnings("unchecked")
    public static <T> T memo(String key, Supplier<T> loader) {
        Map<String, Object> memo = MEMO.get();
        if (memo == null) return loader.get();
        Object hit = memo.get(key);
        if (hit != null) return hit == NULL ? null : (T) hit;
        T value = loader.get();
        memo.put(key, value == null ? NULL : value);
        return value;
    }
}
