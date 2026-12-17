package com.weddingflow.notification.internal.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;

/** HLD §10: 1 min, 5 min, 30 min, 2 h, 12 h; at most 6 attempts. */
class RetryPolicyTest {

    @Test
    void backoffFollowsTheHldSchedule() {
        assertThat(RetryPolicy.backoffAfter(1)).isEqualTo(Duration.ofMinutes(1));
        assertThat(RetryPolicy.backoffAfter(2)).isEqualTo(Duration.ofMinutes(5));
        assertThat(RetryPolicy.backoffAfter(3)).isEqualTo(Duration.ofMinutes(30));
        assertThat(RetryPolicy.backoffAfter(4)).isEqualTo(Duration.ofHours(2));
        assertThat(RetryPolicy.backoffAfter(5)).isEqualTo(Duration.ofHours(12));
    }

    @Test
    void theSixthAttemptIsTheLast() {
        assertThat(RetryPolicy.attemptsLeft(5)).isTrue();
        assertThat(RetryPolicy.attemptsLeft(6)).isFalse();
        assertThatThrownBy(() -> RetryPolicy.backoffAfter(6)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RetryPolicy.backoffAfter(0)).isInstanceOf(IllegalArgumentException.class);
    }
}
