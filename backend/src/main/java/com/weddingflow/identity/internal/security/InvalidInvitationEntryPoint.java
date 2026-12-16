package com.weddingflow.identity.internal.security;

import java.io.IOException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

import com.weddingflow.platform.web.ProblemResponseWriter;
import com.weddingflow.shared.ProblemType;

/**
 * Public chain: every failure is the generic 404 {@code invalid-invitation}, never 401/403 and
 * never a {@code WWW-Authenticate} (RSVP-7, PROBLEM_TYPES §3). The detail is fixed: the public
 * response must be identical for every cause.
 */
final class InvalidInvitationEntryPoint implements AuthenticationEntryPoint, AccessDeniedHandler {

    static final String DETAIL = "This invitation link is not valid. Please ask the couple for a new link.";

    private final ProblemResponseWriter problems;

    InvalidInvitationEntryPoint(ProblemResponseWriter problems) {
        this.problems = problems;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException {
        problems.write(request, response, ProblemType.INVALID_INVITATION, DETAIL);
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
                       AccessDeniedException accessDeniedException) throws IOException {
        problems.write(request, response, ProblemType.INVALID_INVITATION, DETAIL);
    }
}
