package com.weddingflow.platform.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import com.weddingflow.shared.ProblemType;
import com.weddingflow.support.MutableClock;

/** API.md §A8: every bucket of the table, with its capacity and refill; limits are independent. */
class RateLimiterTest {

    private final MutableClock clock = new MutableClock();
    private final RateLimiter limiter = new RateLimiter(clock);

    @Test
    void theTableOfApiA8() {
        assertThat(RateLimit.L1.capacity()).isEqualTo(20);
        assertThat(RateLimit.L1.refillEvery()).isEqualTo(Duration.ofSeconds(6));
        assertThat(RateLimit.U1.capacity()).isEqualTo(600);
        assertThat(RateLimit.U1.refillEvery().multipliedBy(10)).as("10 per second").isEqualTo(Duration.ofSeconds(1));
        assertThat(RateLimit.U2.capacity()).isEqualTo(10);
        assertThat(RateLimit.U2.refillEvery()).isEqualTo(Duration.ofMinutes(6));
        // C per period P: C tokens, one back every P / C.
        assertThat(RateLimit.W1.refillEvery().multipliedBy(RateLimit.W1.capacity())).isEqualTo(Duration.ofDays(1));
        assertThat(RateLimit.W2.refillEvery().multipliedBy(RateLimit.W2.capacity())).isEqualTo(Duration.ofHours(1));
        assertThat(RateLimit.W3.refillEvery().multipliedBy(RateLimit.W3.capacity())).isEqualTo(Duration.ofHours(1));
        assertThat(RateLimit.W4.refillEvery().multipliedBy(RateLimit.W4.capacity())).isEqualTo(Duration.ofHours(1));
        assertThat(RateLimit.W5.refillEvery().multipliedBy(RateLimit.W5.capacity())).isEqualTo(Duration.ofHours(1));
        assertThat(RateLimit.W5.capacity()).isEqualTo(300);
        assertThat(RateLimit.W6.refillEvery().multipliedBy(RateLimit.W6.capacity())).isEqualTo(Duration.ofDays(1));
        assertThat(RateLimit.W6.capacity()).isEqualTo(10);
    }

    @Test
    void consumeThrowsA429WithRetryAfterOnceTheBucketIsEmpty() {
        for (int i = 0; i < 20; i++) {
            limiter.consume(RateLimit.W3, "user");
        }
        assertThatThrownBy(() -> limiter.consume(RateLimit.W3, "user"))
                .isInstanceOfSatisfying(RateLimitExceeded.class, e -> {
                    assertThat(e.type()).isEqualTo(ProblemType.RATE_LIMITED);
                    assertThat(e.retryAfterSeconds()).isBetween(179L, 180L);
                });
        limiter.consume(RateLimit.W4, "user");   // another limit, same key: independent
        clock.advance(Duration.ofMinutes(3));
        limiter.consume(RateLimit.W3, "user");
    }
}
