package com.weddingflow.platform.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.weddingflow.shared.ProblemType;

/** The {@code /error} dispatch's status-to-type mapping (THREAT_MODEL TM-I5). */
class ProblemErrorControllerTest {

    @Test
    void mapsTheStatusToTheCatalogType() {
        assertThat(ProblemErrorController.typeFor(400)).isEqualTo(ProblemType.VALIDATION_FAILED);
        assertThat(ProblemErrorController.typeFor(401)).isEqualTo(ProblemType.UNAUTHENTICATED);
        assertThat(ProblemErrorController.typeFor(403)).isEqualTo(ProblemType.FORBIDDEN);
        assertThat(ProblemErrorController.typeFor(404)).isEqualTo(ProblemType.NOT_FOUND);
        assertThat(ProblemErrorController.typeFor(405)).isEqualTo(ProblemType.METHOD_NOT_ALLOWED);
        assertThat(ProblemErrorController.typeFor(413)).isEqualTo(ProblemType.PAYLOAD_TOO_LARGE);
        assertThat(ProblemErrorController.typeFor(429)).isEqualTo(ProblemType.RATE_LIMITED);
        assertThat(ProblemErrorController.typeFor(503)).isEqualTo(ProblemType.TEMPORARILY_UNAVAILABLE);
        assertThat(ProblemErrorController.typeFor(500)).isEqualTo(ProblemType.INTERNAL_ERROR);
    }

    @Test
    void anotherClientErrorIsA400AndAnythingElseAnInternalError() {
        assertThat(ProblemErrorController.typeFor(431)).isEqualTo(ProblemType.VALIDATION_FAILED);
        assertThat(ProblemErrorController.typeFor(502)).isEqualTo(ProblemType.INTERNAL_ERROR);
        assertThat(ProblemErrorController.typeFor(200)).isEqualTo(ProblemType.INTERNAL_ERROR);
    }
}
