package com.weddingflow.platform.web;

import java.io.IOException;
import java.util.Optional;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import com.weddingflow.shared.ProblemType;

/**
 * The BFF chain's body limits (API.md §A4, THREAT_MODEL TM-D3): a JSON body over 256 KB → 413
 * {@code payload-too-large}, counted on the bytes received ({@link BoundedBodyRequest}), so a chunked
 * body or a false {@code Content-Length} can't get past it. Caddy's {@code request_body max_size}
 * (2 MB) is only the coarse outer limit.
 *
 * <p>Multipart (the CSV import, GST-5: 1 MB) and form bodies are parsed by the container from its
 * own stream, so they are checked on the declared length only ({@value #MAX_MULTIPART} bytes: the
 * 1 MB file plus the multipart envelope); the import's own 1 MB check and Spring's multipart limits
 * cover a body without a length.
 *
 * <p>Registered after authorization and provisioning, so an anonymous or rate-limited caller is
 * refused before a byte of the body is read.
 */
public final class RequestBodyLimitFilter extends OncePerRequestFilter {

    public static final int MAX_JSON = 256 * 1024;
    public static final int MAX_MULTIPART = 1024 * 1024 + 64 * 1024;

    private final ProblemResponseWriter problems;

    public RequestBodyLimitFilter(ProblemResponseWriter problems) {
        this.problems = problems;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!hasBody(request)) {
            chain.doFilter(request, response);
            return;
        }
        if (parsedByTheContainer(request.getContentType())) {
            if (request.getContentLengthLong() > MAX_MULTIPART) {
                tooLarge(request, response);
                return;
            }
            chain.doFilter(request, response);
            return;
        }
        Optional<HttpServletRequest> bounded = BoundedBodyRequest.of(request, MAX_JSON);
        if (bounded.isEmpty()) {
            tooLarge(request, response);
            return;
        }
        chain.doFilter(bounded.get(), response);
    }

    private static boolean hasBody(HttpServletRequest request) {
        return switch (request.getMethod()) {
            case "GET", "HEAD", "OPTIONS", "TRACE" -> false;
            default -> request.getContentLengthLong() != 0;
        };
    }

    private static boolean parsedByTheContainer(String contentType) {
        if (contentType == null) {
            return false;
        }
        try {
            MediaType type = MediaType.parseMediaType(contentType);
            return type.isCompatibleWith(MediaType.MULTIPART_FORM_DATA)
                    || type.isCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED);
        } catch (IllegalArgumentException e) {
            return false;   // an unparseable type is refused later (415); its body is still capped here
        }
    }

    private void tooLarge(HttpServletRequest request, HttpServletResponse response) throws IOException {
        problems.write(request, response, ProblemType.PAYLOAD_TOO_LARGE, "The request is too large.");
    }
}
