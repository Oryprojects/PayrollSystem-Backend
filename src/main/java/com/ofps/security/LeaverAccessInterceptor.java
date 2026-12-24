package com.ofps.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ofps.dto.ApiResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.nio.charset.StandardCharsets;

/** Refuses a leaver everything that is not marked {@link LeaverMayUse}, so a new endpoint is closed to them by default. */
public class LeaverAccessInterceptor implements HandlerInterceptor {

    static final String MESSAGE = "You have left the company, so this sign-in is read-only: it shows your payslips and the "
            + "documents HR issued to you.";

    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        if (!(handler instanceof HandlerMethod method) || request.getDispatcherType() == jakarta.servlet.DispatcherType.ERROR
                || !isLeaver() || allowed(method)) return true;
        response.setStatus(HttpStatus.FORBIDDEN.value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(JSON.writeValueAsString(ApiResponse.error(MESSAGE)));
        return false;
    }

    private static boolean allowed(HandlerMethod method) {
        return method.hasMethodAnnotation(LeaverMayUse.class)
                || AnnotatedElementUtils.hasAnnotation(method.getBeanType(), LeaverMayUse.class);
    }

    private static boolean isLeaver() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> LeaverAccess.AUTHORITY.equals(a.getAuthority()));
    }
}
