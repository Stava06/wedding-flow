package com.weddingflow.platform.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import com.weddingflow.support.MutableClock;

/** API.md §A8: capacity, refill, Retry-After, peek without consuming, and the bounded key map. */
class TokenBucketsTest {

    private final MutableClock clock = new MutableClock();

    @Test
    void aBucketEmptiesAndRefillsOneTokenPerPeriod() {
        TokenBuckets buckets = new TokenBuckets("P2", 3, Duration.ofMinutes(1), clock);
        for (int i = 0; i < 3; i++) {
            assertThat(buckets.tryConsume("10.0.0.1").allowed()).isTrue();
        }
        TokenBuckets.Decision refused = buckets.tryConsume("10.0.0.1");
        assertThat(refused.allowed()).isFalse();
        assertThat(refused.retryAfterSeconds()).isBetween(1L, 60L);
        assertThat(buckets.peek("10.0.0.1").allowed()).isFalse();
        assertThat(buckets.tryConsume("10.0.0.2").allowed()).as("keys are independent").isTrue();

        clock.advance(Duration.ofMinutes(1));
        assertThat(buckets.peek("10.0.0.1").allowed()).isTrue();
        assertThat(buckets.peek("10.0.0.1").allowed()).as("peek takes nothing").isTrue();
        assertThat(buckets.tryConsume("10.0.0.1").allowed()).isTrue();
        assertThat(buckets.tryConsume("10.0.0.1").allowed()).isFalse();
    }

    @Test
    void peekOnAnUnknownKeyCreatesNothing() {
        TokenBuckets buckets = new TokenBuckets("P2", 1, Duration.ofSeconds(1), clock);
        assertThat(buckets.peek("x").allowed()).isTrue();
        assertThat(buckets.size()).isZero();
    }

    @Test
    void theKeyMapStaysBounded() {
        TokenBuckets buckets = new TokenBuckets("P1", 5, Duration.ofSeconds(1), clock, 100);
        for (int i = 0; i < 1000; i++) {
            buckets.tryConsume("k" + i);
        }
        assertThat(buckets.size()).isLessThanOrEqualTo(100);
        clock.advance(Duration.ofHours(2));
        buckets.tryConsume("fresh");
        assertThat(buckets.size()).as("idle keys swept").isEqualTo(1);
    }
}
