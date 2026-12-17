package com.weddingflow.identity.internal.security;

import java.io.IOException;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.csrf.CsrfException;

import com.weddingflow.platform.web.ProblemResponseWriter;
import com.weddingflow.shared.ProblemType;

/** 403 {@code forbidden}; a missing or wrong CSRF token carries {@code code = CSRF} (API.md §A10). */
final class ProblemAccessDeniedHandler implements AccessDeniedHandler {

    private final ProblemResponseWriter problems;

    ProblemAccessDeniedHandler(ProblemResponseWriter problems) {
        this.problems = problems;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException exception) throws IOException {
        if (exception instanceof CsrfException) {
            problems.write(request, response, ProblemType.FORBIDDEN,
                    "The CSRF token is missing or invalid.", Map.of("code", "CSRF"));
        } else {
            problems.write(request, response, ProblemType.FORBIDDEN, "Not allowed.");
        }
    }
}
