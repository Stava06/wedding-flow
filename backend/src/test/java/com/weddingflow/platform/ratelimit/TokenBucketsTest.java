package com.weddingflow.platform.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import com.weddingflow.support.MutableClock;

/**
 * API.md §A8: capacity, refill, Retry-After, peek without consuming, per-key expiry and the
 * bounded key map that evicts the least recently used key instead of resetting everybody.
 */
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
    void retryAfterIsTheWaitForOneToken() {
        TokenBuckets buckets = new TokenBuckets("W1", 1, Duration.ofMinutes(72), clock);
        buckets.tryConsume("w");
        assertThat(buckets.tryConsume("w").retryAfterSeconds()).isBetween(72L * 60 - 1, 72L * 60);
        clock.advance(Duration.ofMinutes(70));
        assertThat(buckets.tryConsume("w").retryAfterSeconds()).as("real time passes too").isBetween(119L, 121L);
    }

    @Test
    void peekOnAnUnknownKeyCreatesNothing() {
        TokenBuckets buckets = new TokenBuckets("P2", 1, Duration.ofSeconds(1), clock);
        assertThat(buckets.peek("x").allowed()).isTrue();
        assertThat(buckets.size()).isZero();
    }

    @Test
    void aKeyExpiresOnItsOwnOnceItWouldBeFullAgain() {
        TokenBuckets buckets = new TokenBuckets("P1", 5, Duration.ofSeconds(1), clock);
        buckets.tryConsume("old");
        clock.advance(Duration.ofSeconds(3));
        buckets.tryConsume("young");
        assertThat(buckets.size()).isEqualTo(2);
        clock.advance(Duration.ofSeconds(2));   // "old" untouched for 5 s = capacity × refill
        buckets.peek("anything");
        assertThat(buckets.size()).as("only the expired key is dropped").isEqualTo(1);
        assertThat(buckets.peek("young").allowed()).isTrue();
        clock.advance(Duration.ofSeconds(5));
        buckets.peek("anything");
        assertThat(buckets.size()).isZero();
    }

    @Test
    void anEmptyBucketIsNotDroppedBeforeItRefills() {
        TokenBuckets buckets = new TokenBuckets("P2", 2, Duration.ofMinutes(1), clock);
        buckets.tryConsume("a");
        buckets.tryConsume("a");
        clock.advance(Duration.ofSeconds(119));
        assertThat(buckets.tryConsume("a").allowed()).as("one token back, not a fresh bucket").isTrue();
        assertThat(buckets.tryConsume("a").allowed()).isFalse();
    }

    @Test
    void atTheBoundOnlyTheLeastRecentlyUsedKeyIsEvicted() {
        TokenBuckets buckets = new TokenBuckets("P2", 1, Duration.ofMinutes(1), clock, 3);
        buckets.tryConsume("a");
        buckets.tryConsume("b");
        buckets.tryConsume("c");
        buckets.peek("a");                       // "a" used again: "b" is now the eldest
        buckets.tryConsume("d");
        assertThat(buckets.size()).isEqualTo(3);
        assertThat(buckets.peek("a").allowed()).as("a kept, still empty").isFalse();
        assertThat(buckets.peek("c").allowed()).as("c kept, still empty").isFalse();
        assertThat(buckets.peek("b").allowed()).as("b evicted, so unknown").isTrue();
    }

    @Test
    void aFloodOfNewKeysNeverResetsEveryone() {
        TokenBuckets buckets = new TokenBuckets("P2", 1, Duration.ofMinutes(1), clock, 100);
        buckets.tryConsume("victim");
        for (int i = 0; i < 1000; i++) {
            buckets.tryConsume("rotating-" + i);
            if (i % 10 == 0) {
                buckets.tryConsume("victim");   // an active client stays recently used
            }
        }
        assertThat(buckets.size()).isLessThanOrEqualTo(100);
        assertThat(buckets.peek("victim").allowed()).as("the active client's empty bucket survived").isFalse();
    }

    @Test
    void aForgottenKeyStartsFull() {
        TokenBuckets buckets = new TokenBuckets("L1", 1, Duration.ofSeconds(6), clock);
        buckets.tryConsume("127.0.0.1");
        assertThat(buckets.peek("127.0.0.1").allowed()).isFalse();
        buckets.forget("127.0.0.1");
        assertThat(buckets.tryConsume("127.0.0.1").allowed()).isTrue();
    }
}
