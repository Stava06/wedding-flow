package com.weddingflow.platform.web;

import java.util.HexFormat;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.MDC;

/**
 * Request trace ids (API.md §A9). Micrometer tracing is not an approved dependency, so a random
 * 128-bit id is generated per request; it is in the MDC ({@code traceId}), the {@code X-Trace-Id}
 * response header and every Problem's {@code traceId} member.
 */
public final class TraceIds {

    public static final String MDC_KEY = "traceId";
    public static final String HEADER = "X-Trace-Id";

    private TraceIds() {
    }

    public static Optional<String> current() {
        return Optional.ofNullable(MDC.get(MDC_KEY));
    }

    static String newTraceId() {
        byte[] bytes = new byte[16];
        ThreadLocalRandom.current().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}
