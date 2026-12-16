package com.weddingflow.platform.web;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code weddingflow.problems.type-base-uri}: the absolute base of every Problem {@code type}
 * (PROBLEM_TYPES §1: {@code https://<app-domain>/problems/<slug>}). The domain waits on Q-01, so
 * the default is a reserved {@code .invalid} host; it needs not resolve (ADR-005 §3).
 */
@ConfigurationProperties("weddingflow.problems")
public record ProblemProperties(URI typeBaseUri) {

    public ProblemProperties {
        if (typeBaseUri == null) {
            typeBaseUri = URI.create("https://weddingflow.invalid/problems/");
        }
    }
}
