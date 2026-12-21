package com.weddingflow.platform.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.weddingflow.shared.ProblemType;

/** U1 (API.md §A8): every session operation documents rate-limited; public ones are left alone. */
class SessionRateLimitTypesTest {

    @Test
    void sessionOperationsGetRateLimitedBeforeTemporarilyUnavailable() {
        assertThat(OpenApiConfiguration.withSessionRateLimit(List.of(ProblemType.UNAUTHENTICATED,
                ProblemType.NOT_FOUND, ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR)))
                .containsExactly(ProblemType.UNAUTHENTICATED, ProblemType.NOT_FOUND, ProblemType.RATE_LIMITED,
                        ProblemType.TEMPORARILY_UNAVAILABLE, ProblemType.INTERNAL_ERROR);
        assertThat(OpenApiConfiguration.withSessionRateLimit(List.of(ProblemType.UNAUTHENTICATED)))
                .containsExactly(ProblemType.UNAUTHENTICATED, ProblemType.RATE_LIMITED);
        List<ProblemType> listed = List.of(ProblemType.UNAUTHENTICATED, ProblemType.RATE_LIMITED);
        assertThat(OpenApiConfiguration.withSessionRateLimit(listed)).isSameAs(listed);
        List<ProblemType> publicOperation = List.of(ProblemType.INVALID_INVITATION, ProblemType.INTERNAL_ERROR);
        assertThat(OpenApiConfiguration.withSessionRateLimit(publicOperation)).isSameAs(publicOperation);
    }
}
