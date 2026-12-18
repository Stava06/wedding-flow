package com.weddingflow.wedding.internal.web;

import java.net.URI;
import java.util.UUID;

import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;

/** Small request helpers shared by the wedding controllers. */
final class Requests {

    private Requests() {
    }

    /** {@code version} is required on every versioned command (API.md §A5). */
    static long version(Long version) {
        if (version == null) {
            throw FieldErrors.named("/version", FieldErrorCode.VERSION_REQUIRED,
                    "The request must contain the version.");
        }
        return version;
    }

    static <T> T required(T value, String pointer) {
        if (value == null) {
            throw FieldErrors.single(pointer, FieldErrorCode.REQUIRED, "Required.");
        }
        return value;
    }

    static URI location(UUID id) {
        return ServletUriComponentsBuilder.fromCurrentRequestUri().path("/{id}").buildAndExpand(id).toUri();
    }
}
