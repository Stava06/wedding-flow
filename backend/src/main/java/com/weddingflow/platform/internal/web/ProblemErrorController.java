package com.weddingflow.platform.internal.web;

import java.io.IOException;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webmvc.error.ErrorController;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;

import com.weddingflow.platform.web.ProblemResponseWriter;
import com.weddingflow.shared.ProblemType;

/**
 * THREAT_MODEL TM-I5, API.md §A7: the container's {@code /error} dispatch as a catalog Problem, for
 * the errors that never reach Spring MVC's exception mapping (a request the security firewall
 * rejects, an exception thrown by a filter). It replaces Boot's {@code BasicErrorController}, whose
 * {@code {timestamp,status,error,path}} JSON leaked nothing but didn't match the Problem contract.
 * Only the status is used, never the exception's message; {@code no-store} comes from
 * {@link ProblemResponseWriter}, and nosniff is set here because an error dispatch may run past the
 * filter that adds the security headers. Requests Tomcat refuses before the servlet stage (a
 * malformed request line or header) still get Tomcat's own empty error page.
 */
@Controller
class ProblemErrorController implements ErrorController {

    private static final Logger log = LoggerFactory.getLogger(ProblemErrorController.class);

    private final ProblemResponseWriter writer;

    ProblemErrorController(ProblemResponseWriter writer) {
        this.writer = writer;
    }

    @RequestMapping("${server.error.path:/error}")
    void error(HttpServletRequest request, HttpServletResponse response) throws IOException {
        int status = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) instanceof Integer code ? code : 500;
        ProblemType type = typeFor(status);
        if (type == ProblemType.INTERNAL_ERROR
                && request.getAttribute(RequestDispatcher.ERROR_EXCEPTION) instanceof Throwable failure) {
            log.error("Unhandled error outside Spring MVC", failure);
        }
        response.setHeader("X-Content-Type-Options", "nosniff");
        String instance = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) instanceof String uri
                ? uri : request.getRequestURI();
        writer.writeAt(response, type, type.title() + ".", instance);
    }

    /**
     * The same status-to-type mapping as {@code ProblemDetailsAdvice} for framework exceptions; the
     * response takes the type's status, so a rare 4xx outside the catalog answers 400.
     */
    static ProblemType typeFor(int status) {
        return switch (status) {
            case 401 -> ProblemType.UNAUTHENTICATED;
            case 403 -> ProblemType.FORBIDDEN;
            case 404 -> ProblemType.NOT_FOUND;
            case 405 -> ProblemType.METHOD_NOT_ALLOWED;
            case 406 -> ProblemType.NOT_ACCEPTABLE;
            case 413 -> ProblemType.PAYLOAD_TOO_LARGE;
            case 415 -> ProblemType.UNSUPPORTED_MEDIA_TYPE;
            case 429 -> ProblemType.RATE_LIMITED;
            case 503 -> ProblemType.TEMPORARILY_UNAVAILABLE;
            default -> status >= 400 && status < 500 ? ProblemType.VALIDATION_FAILED : ProblemType.INTERNAL_ERROR;
        };
    }
}
