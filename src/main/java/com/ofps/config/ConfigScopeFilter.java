package com.ofps.config;

import com.ofps.common.ConfigScope;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Opens a {@link ConfigScope} around every read-only (GET) request, so configuration rows (company settings,
 * tax slabs, PT ladder, salary components, cut-off day) are read from the database once per request instead of
 * once per employee or per call. The scope ends with the request, so a saved setting applies to the very next
 * one. Requests that write (POST/PUT/PATCH/DELETE) get no scope: a handler that saves a setting and reads it
 * back must see its own write.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 10)
public class ConfigScopeFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean opened = "GET".equalsIgnoreCase(request.getMethod()) && ConfigScope.open();
        try {
            chain.doFilter(request, response);
        } finally {
            ConfigScope.close(opened);
        }
    }
}
