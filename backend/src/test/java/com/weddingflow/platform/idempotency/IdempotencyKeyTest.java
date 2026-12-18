package com.weddingflow.platform.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.weddingflow.shared.DomainProblem;

class IdempotencyKeyTest {

    @Test
    void acceptsTheAllowedCharactersAndTheStructuredFieldQuotes() {
        assertThat(IdempotencyKey.parse("a-Z_0.9:x").value()).isEqualTo("a-Z_0.9:x");
        assertThat(IdempotencyKey.parse(" \"8e03978e-40d5-43e8-bc93-6894a57f9324\" ").value())
                .isEqualTo("8e03978e-40d5-43e8-bc93-6894a57f9324");
        assertThat(IdempotencyKey.parse("k".repeat(255)).value()).hasSize(255);
    }

    @Test
    void missingIsRequiredAndMalformedIsInvalid() {
        assertThatThrownBy(() -> IdempotencyKey.parse(null)).isInstanceOfSatisfying(DomainProblem.class,
                p -> assertThat(p.extensions()).containsEntry("code", "IDEMPOTENCY_KEY_REQUIRED"));
        assertThatThrownBy(() -> IdempotencyKey.parse("  ")).isInstanceOf(DomainProblem.class);
        for (String bad : new String[] {"has space", "k".repeat(256), "\"\"", "ünï"}) {
            assertThatThrownBy(() -> IdempotencyKey.parse(bad)).as(bad).isInstanceOfSatisfying(DomainProblem.class,
                    p -> assertThat(p.extensions().toString()).contains("INVALID_FORMAT"));
        }
    }

    @Test
    void theFingerprintCoversMethodRouteAndBody() {
        RequestFingerprint a = RequestFingerprint.of("POST", "/x/{id}", "version=1");
        assertThat(a).isEqualTo(RequestFingerprint.of("POST", "/x/{id}", "version=1"));
        assertThat(a).isNotEqualTo(RequestFingerprint.of("POST", "/x/{id}", "version=2"));
        assertThat(a).isNotEqualTo(RequestFingerprint.of("PUT", "/x/{id}", "version=1"));
        assertThat(a.sha256()).hasSize(32);
    }
}
