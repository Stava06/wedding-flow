package com.weddingflow.platform.web;

import java.io.IOException;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.platform.ratelimit.RateLimitExceeded;
import com.weddingflow.shared.ProblemType;

/**
 * Writes a catalog Problem straight to the servlet response, for code that runs outside Spring
 * MVC: security entry points, access-denied handlers and filters (LLD §10).
 */
@Component
public class ProblemResponseWriter {

    private final Problems problems;
    private final JsonMapper jsonMapper;

    ProblemResponseWriter(Problems problems, JsonMapper jsonMapper) {
        this.problems = problems;
        this.jsonMapper = jsonMapper;
    }

    public void write(HttpServletRequest request, HttpServletResponse response, ProblemType type, String detail)
            throws IOException {
        write(request, response, type, detail, Map.of());
    }

    /** API.md §A8: 429 {@code rate-limited} with {@code Retry-After}, for filters. */
    public void writeRateLimited(HttpServletRequest request, HttpServletResponse response, long retryAfterSeconds)
            throws IOException {
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1, retryAfterSeconds)));
        write(request, response, ProblemType.RATE_LIMITED, RateLimitExceeded.DETAIL);
    }

    public void write(HttpServletRequest request, HttpServletResponse response, ProblemType type, String detail,
                      Map<String, Object> extensions) throws IOException {
        write(response, problems.of(type, detail, request.getRequestURI(), extensions), type);
    }

    /** For an error dispatch, where the request's URI is the error page's, not the one that failed. */
    public void writeAt(HttpServletResponse response, ProblemType type, String detail, String instance) throws IOException {
        write(response, problems.of(type, detail, instance), type);
    }

    private void write(HttpServletResponse response, ProblemDetail problem, ProblemType type) throws IOException {
        response.setStatus(type.status());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        jsonMapper.writeValue(response.getOutputStream(), Problems.members(problem));
    }
}
