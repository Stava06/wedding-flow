package com.weddingflow.wedding.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** API.md §A4 email shape; stored lower-cased (D-26). */
class InviteEmailAddressTest {

    @Test
    void validAddressesAreTrimmedAndLowerCased() {
        assertThat(InviteEmailAddress.normalize("  Noa.Levi+wedding@Example.TEST ")).contains("noa.levi+wedding@example.test");
        assertThat(InviteEmailAddress.normalize("a@b.co")).contains("a@b.co");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "plain", "two@@example.test", "a@b@example.test", "no-dot@example",
            "trailing-dot@example.", "space in@example.test", "a@example.test\u0000", "<a@example.test>",
            "a,b@example.test", "a;b@example.test", "\"a\"@example.test"})
    void malformedAddressesAreRejected(String raw) {
        assertThat(InviteEmailAddress.normalize(raw)).isEmpty();
    }

    @Test
    void nullAndOverlongAreRejected() {
        assertThat(InviteEmailAddress.normalize(null)).isEmpty();
        String local = "a".repeat(64);
        String domain = "b".repeat(250) + ".test";   // 64 + 1 + 255 = 320 chars → ok
        assertThat(InviteEmailAddress.normalize(local + "@" + domain)).isPresent();
        assertThat(InviteEmailAddress.normalize(local + "x@" + domain)).isEmpty();
    }
}
