package com.weddingflow.platform.web;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;

import com.weddingflow.shared.ProblemType;

/**
 * Builds catalog Problems (PROBLEM_TYPES §1): absolute {@code type}, fixed English
 * {@code title}, {@code status}, a safe {@code detail}, {@code instance} = the request path, and
 * the {@code code} and {@code traceId} extension members on every Problem.
 */
@Component
public class Problems {

    private final URI typeBaseUri;

    Problems(ProblemProperties properties) {
        this.typeBaseUri = properties.typeBaseUri();
    }

    public ProblemDetail of(ProblemType type, String detail, String instance) {
        return of(type, detail, instance, Map.of());
    }

    public ProblemDetail of(ProblemType type, String detail, String instance, Map<String, Object> extensions) {
        ProblemDetail problem = ProblemDetail.forStatus(HttpStatusCode.valueOf(type.status()));
        problem.setType(typeBaseUri.resolve(type.slug()));
        problem.setTitle(type.title());
        problem.setDetail(detail);
        problem.setInstance(URI.create(instance));
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("code", type.code());
        if (type == ProblemType.VALIDATION_FAILED) {
            properties.put("errors", List.of());
        }
        properties.putAll(extensions);
        properties.put("traceId", TraceIds.current().orElse(null));
        problem.setProperties(properties);
        return problem;
    }

    /** The JSON members in RFC 9457 order, then the extensions; used where no MVC converter runs. */
    static Map<String, Object> members(ProblemDetail problem) {
        Map<String, Object> members = new LinkedHashMap<>();
        members.put("type", problem.getType().toString());
        members.put("title", problem.getTitle());
        members.put("status", problem.getStatus());
        members.put("detail", problem.getDetail());
        members.put("instance", problem.getInstance() == null ? null : problem.getInstance().toString());
        if (problem.getProperties() != null) {
            members.putAll(problem.getProperties());
        }
        return members;
    }
}
