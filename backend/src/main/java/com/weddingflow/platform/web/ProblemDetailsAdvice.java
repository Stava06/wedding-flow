package com.weddingflow.platform.web;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import tools.jackson.core.JacksonException;

import com.weddingflow.platform.ratelimit.RateLimitExceeded;
import com.weddingflow.platform.tx.ConcurrentMoveDetected;
import com.weddingflow.platform.tx.SqlStates;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.ProblemType;

/**
 * Global exception → Problem mapping (LLD §10, PROBLEM_TYPES §4). Every error body of
 * {@code /api/**} is a catalog Problem; nothing from the exception (messages, SQL, constraint
 * names, class names) reaches the client. Unexpected errors are logged with the trace id.
 */
@RestControllerAdvice
class ProblemDetailsAdvice extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemDetailsAdvice.class);

    private final Problems problems;
    private final Map<String, ConstraintProblemMap.ConstraintProblem> constraintProblems;

    ProblemDetailsAdvice(Problems problems, List<ConstraintProblemMap> constraintMaps) {
        this.problems = problems;
        Map<String, ConstraintProblemMap.ConstraintProblem> all = new HashMap<>();
        constraintMaps.forEach(map -> map.problems().forEach((name, problem) -> {
            if (all.putIfAbsent(name, problem) != null) {
                throw new IllegalStateException("Constraint " + name + " is mapped twice");
            }
        }));
        this.constraintProblems = Map.copyOf(all);
    }

    @ExceptionHandler(DomainProblem.class)
    ResponseEntity<Object> domainProblem(DomainProblem problem, HttpServletRequest request) {
        return respond(problems.of(problem.type(), problem.safeDetail(), request.getRequestURI(),
                problem.extensions()), HttpHeaders.EMPTY);
    }

    /** API.md §A8: 429 {@code rate-limited} with {@code Retry-After} in seconds. */
    @ExceptionHandler(RateLimitExceeded.class)
    ResponseEntity<Object> rateLimited(RateLimitExceeded problem, HttpServletRequest request) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(problem.retryAfterSeconds()));
        return respond(problems.of(problem.type(), problem.safeDetail(), request.getRequestURI(),
                problem.extensions()), headers);
    }

    /** Spring Security handles these in its filters; never turn them into a 500 here. */
    @ExceptionHandler({AccessDeniedException.class, AuthenticationException.class})
    void securityException(RuntimeException exception) {
        throw exception;
    }

    /**
     * A flush-time optimistic-lock failure (a race after the explicit version check, CONC §10).
     * The current version isn't known here, so {@code currentVersion} is absent.
     */
    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    ResponseEntity<Object> optimisticLock(ObjectOptimisticLockingFailureException exception,
            HttpServletRequest request) {
        return respond(problems.of(ProblemType.STALE_VERSION, "The resource was changed by someone else.",
                request.getRequestURI()), HttpHeaders.EMPTY);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Object> unexpected(Exception exception, HttpServletRequest request) {
        Optional<String> sqlState = SqlStates.sqlState(exception);
        String path = request.getRequestURI();
        if (sqlState.isEmpty() && isConcurrentMove(exception)) {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.RETRY_AFTER, "1");
            return respond(problems.of(ProblemType.TEMPORARILY_UNAVAILABLE,
                    "The request could not be completed in time. Please try again.", path), headers);
        }
        if (sqlState.isPresent()) {
            switch (sqlState.get()) {
                case "55P03", "57014", "40P01", "40001" -> {
                    HttpHeaders headers = new HttpHeaders();
                    headers.set(HttpHeaders.RETRY_AFTER, "1");
                    return respond(problems.of(ProblemType.TEMPORARILY_UNAVAILABLE,
                            "The request could not be completed in time. Please try again.", path), headers);
                }
                case "23505" -> {
                    Optional<ConstraintProblemMap.ConstraintProblem> mapped = SqlStates.constraintName(exception)
                            .map(constraintProblems::get);
                    if (mapped.isPresent()) {
                        return respond(problems.of(mapped.get().type(), mapped.get().detail(), path,
                                mapped.get().extensions()), HttpHeaders.EMPTY);
                    }
                    log.error("Unmapped unique violation (bug: register its constraint name)", exception);
                    return respond(problems.of(ProblemType.CONFLICT,
                            "The request conflicts with the current state.", path), HttpHeaders.EMPTY);
                }
                case "23503" -> {
                    // CONCURRENCY §0.3: on the public RSVP a deferred FK failing at commit (the D-32
                    // household FK, a meal option) means the household changed under the form; the
                    // same on the couple's recordRsvp (D-125, PUT …/invitations/{id}/rsvp).
                    if (path.startsWith("/api/v1/public/") || (path.startsWith("/api/v1/weddings/")
                            && path.endsWith("/rsvp"))) {
                        return respond(problems.of(ProblemType.STALE_RSVP,
                                "The answers changed since the form was loaded. Please reload.", path), HttpHeaders.EMPTY);
                    }
                    return respond(problems.of(ProblemType.NOT_FOUND, "Not found.", path), HttpHeaders.EMPTY);
                }
                case "23514" -> {
                    log.error("CHECK violation that validation missed (bug)", exception);
                    return respond(problems.of(ProblemType.VALIDATION_FAILED, "The request is invalid.", path),
                            HttpHeaders.EMPTY);
                }
                case "42501" -> {
                    log.warn("security_event=DB_PRIVILEGE_DENIED path={}", path);
                    return respond(problems.of(ProblemType.NOT_FOUND, "Not found.", path), HttpHeaders.EMPTY);
                }
                default -> { }
            }
        }
        log.error("Unhandled exception", exception);
        return respond(problems.of(ProblemType.INTERNAL_ERROR,
                "Something went wrong. Quote the trace id when reporting it.", path), HttpHeaders.EMPTY);
    }

    @Override
    protected ResponseEntity<Object> handleNoResourceFoundException(NoResourceFoundException ex, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        return respond(problems.of(ProblemType.NOT_FOUND, "Not found.", path(request)), headers);
    }

    /** {@code @Valid} bodies: constraints mapped onto the closed codes of PROBLEM_TYPES §5. */
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, Object>> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(ProblemDetailsAdvice::fieldError)
                .toList();
        return respond(problems.of(ProblemType.VALIDATION_FAILED, "The request is invalid.", path(request),
                Map.of("errors", errors)), headers);
    }

    /**
     * An unreadable body: unknown property, wrong type, unknown enum value or broken JSON, mapped
     * by {@link FieldErrorMapping} (PROBLEM_TYPES §5); Jackson's own message never reaches the client.
     */
    @Override
    protected ResponseEntity<Object> handleHttpMessageNotReadable(HttpMessageNotReadableException ex,
            HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        List<Map<String, Object>> errors = jacksonCause(ex).map(FieldErrorMapping::items)
                .orElseGet(() -> List.of(FieldErrors.item("", FieldErrorCode.MALFORMED_BODY,
                        "The body is not valid JSON.")));
        return respond(problems.of(ProblemType.VALIDATION_FAILED, "The request is invalid.", path(request),
                Map.of("errors", errors)), headers);
    }

    private static Map<String, Object> fieldError(FieldError error) {
        String pointer = "/" + error.getField().replace('.', '/');
        if (error.contains(ConstraintViolation.class)) {
            ConstraintViolation<?> violation = error.unwrap(ConstraintViolation.class);
            return FieldErrors.item(pointer, FieldErrorMapping.ofConstraint(
                    violation.getConstraintDescriptor().getAnnotation().annotationType().getSimpleName(),
                    violation.getInvalidValue(), violation.getConstraintDescriptor().getAttributes()),
                    "Invalid value.");
        }
        // A binding failure (type mismatch) rather than a constraint.
        return FieldErrors.item(pointer, FieldErrorCode.INVALID_FORMAT, "Invalid value.");
    }

    private static Optional<JacksonException> jacksonCause(Throwable throwable) {
        for (Throwable t = throwable; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof JacksonException jackson) {
                return Optional.of(jackson);
            }
        }
        return Optional.empty();
    }

    /** Spring's standard exceptions: map by status onto the catalog (PROBLEM_TYPES §2.1, §4). */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
            HttpStatusCode statusCode, WebRequest request) {
        String path = path(request);
        if (ex instanceof MethodArgumentTypeMismatchException mismatch && isPathVariable(mismatch.getParameter())) {
            return respond(problems.of(ProblemType.NOT_FOUND, "Not found.", path), headers);
        }
        if (ex instanceof MethodArgumentTypeMismatchException mismatch) {
            return respond(problems.of(ProblemType.VALIDATION_FAILED, "The request is invalid.", path,
                    Map.of("errors", List.of(FieldErrors.item("#/query/" + mismatch.getName(),
                            FieldErrorCode.INVALID_FORMAT, "Invalid value.")))), headers);
        }
        if (ex instanceof MissingServletRequestParameterException missing) {
            return respond(problems.of(ProblemType.VALIDATION_FAILED, "The request is invalid.", path,
                    Map.of("errors", List.of(FieldErrors.item("#/query/" + missing.getParameterName(),
                            FieldErrorCode.REQUIRED, "Required.")))), headers);
        }
        if (ex instanceof MissingRequestHeaderException missing) {
            return respond(problems.of(ProblemType.VALIDATION_FAILED, "A required header is missing.", path,
                    Map.of("errors", List.of(Map.of("pointer", "#/header/" + missing.getHeaderName(),
                            "code", "REQUIRED", "detail", "Required header.")))), headers);
        }
        ProblemType type = switch (statusCode.value()) {
            case 404 -> ProblemType.NOT_FOUND;
            case 405 -> ProblemType.METHOD_NOT_ALLOWED;
            case 406 -> ProblemType.NOT_ACCEPTABLE;
            case 413 -> ProblemType.PAYLOAD_TOO_LARGE;
            case 415 -> ProblemType.UNSUPPORTED_MEDIA_TYPE;
            case 503 -> ProblemType.TEMPORARILY_UNAVAILABLE;
            default -> statusCode.is4xxClientError() ? ProblemType.VALIDATION_FAILED : ProblemType.INTERNAL_ERROR;
        };
        if (type == ProblemType.INTERNAL_ERROR) {
            log.error("Unhandled MVC exception", ex);
        }
        return respond(problems.of(type, type.title() + ".", path), headers);
    }

    private static boolean isConcurrentMove(Throwable throwable) {
        for (Throwable t = throwable; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof ConcurrentMoveDetected) {
                return true;
            }
        }
        return false;
    }

    private static boolean isPathVariable(MethodParameter parameter) {
        return parameter.hasParameterAnnotation(PathVariable.class);
    }

    private static String path(WebRequest request) {
        return request instanceof ServletWebRequest servlet ? servlet.getRequest().getRequestURI() : "";
    }

    private static ResponseEntity<Object> respond(ProblemDetail problem, HttpHeaders headers) {
        HttpHeaders out = new HttpHeaders();
        out.putAll(headers);
        out.setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        out.setCacheControl("no-store");
        // The same members in the same order as ProblemResponseWriter (filters, entry points), so a
        // Problem is byte-identical whichever path wrote it (PROBLEM_TYPES §3, AT-03).
        return ResponseEntity.status(problem.getStatus()).headers(out).body(Problems.members(problem));
    }
}
