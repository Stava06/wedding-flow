package com.weddingflow.wedding.internal.web;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;

/** Small request helpers shared by the wedding controllers. */
final class Requests {

    private Requests() {
    }

    /** {@code version} is required on every versioned command (API.md §A5). */
    static long version(Long version) {
        if (version == null) {
            throw new DomainProblem(ProblemType.VALIDATION_FAILED, "The request must contain the version.",
                    Map.of("code", "VERSION_REQUIRED", "errors", List.of(Map.of(
                            "pointer", "/version", "code", "VERSION_REQUIRED", "detail", "Required."))));
        }
        return version;
    }

    static <T> T required(T value, String pointer) {
        if (value == null) {
            throw new DomainProblem(ProblemType.VALIDATION_FAILED, "The request is invalid.", Map.of("errors",
                    List.of(Map.of("pointer", pointer, "code", "REQUIRED", "detail", "Required."))));
        }
        return value;
    }

    static URI location(UUID id) {
        return ServletUriComponentsBuilder.fromCurrentRequestUri().path("/{id}").buildAndExpand(id).toUri();
    }
}
