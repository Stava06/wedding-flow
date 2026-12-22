package com.weddingflow.platform.ratelimit;

import java.time.Clock;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import com.weddingflow.platform.ratelimit.TokenBuckets.Decision;

/**
 * Every bucket of API.md §A8, in memory on the one instance (D-41). Callers pick the key: an IP
 * key from {@link ClientAddress}, a user id or a wedding id, never a token or other PII. A refusal
 * is logged as {@code security_event=RATE_LIMITED} with the limit's name only (TM-R2): the first
 * refusal and then every 1,000th per limit, with the running count, so a flood can't flood the log.
 * Every refusal also counts in the meter {@value #REJECTIONS}{@code {limit}} (the limit's name, never
 * the key; OPERATIONS §7.3).
 */
@Component
public class RateLimiter {

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

    private static final long LOG_EVERY = 1_000;

    /** Refused requests per limit (OPERATIONS §7.3). */
    static final String REJECTIONS = "weddingflow.ratelimit.rejections";

    private final Map<RateLimit, TokenBuckets> buckets = new EnumMap<>(RateLimit.class);
    private final Map<RateLimit, AtomicLong> refusals = new EnumMap<>(RateLimit.class);
    private final Map<RateLimit, Counter> rejections = new EnumMap<>(RateLimit.class);

    RateLimiter(Clock clock, MeterRegistry registry) {
        for (RateLimit limit : RateLimit.values()) {
            buckets.put(limit, new TokenBuckets(limit.name(), limit.capacity(), limit.refillEvery(), clock));
            refusals.put(limit, new AtomicLong());
            rejections.put(limit, Counter.builder(REJECTIONS)
                    .description("Requests refused by an API.md §A8 rate limit")
                    .tag("limit", limit.name())
                    .register(registry));
        }
    }

    /** Takes one token from {@code limit}'s bucket for {@code key} when there is one. */
    public Decision tryConsume(RateLimit limit, String key) {
        return logged(limit, buckets.get(limit).tryConsume(key));
    }

    /** Takes one token from every key's bucket for {@code limit}, or from none (atomic). */
    public Decision tryConsumeAll(RateLimit limit, List<String> keys) {
        return logged(limit, buckets.get(limit).tryConsumeAll(keys));
    }

    /** Gives back a token that was taken as a reservation and turned out not to be needed. */
    public void refund(RateLimit limit, String key) {
        buckets.get(limit).refund(key);
    }

    /** Whether {@code key} has a token left, without taking it. */
    public Decision peek(RateLimit limit, String key) {
        return logged(limit, buckets.get(limit).peek(key));
    }

    /** Takes one token, or throws 429 {@link RateLimitExceeded} with its {@code Retry-After}. */
    public void consume(RateLimit limit, String key) {
        Decision decision = tryConsume(limit, key);
        if (!decision.allowed()) {
            throw new RateLimitExceeded(decision.retryAfterSeconds());
        }
    }

    /**
     * Drops one key's bucket for {@code limit} (it starts full again). For operations and tests:
     * the integration tests' real-HTTP logins all come from the loopback address and would
     * otherwise share one L1/L2 bucket across the whole run.
     */
    public void forget(RateLimit limit, String key) {
        buckets.get(limit).forget(key);
    }

    private Decision logged(RateLimit limit, Decision decision) {
        if (!decision.allowed()) {
            rejections.get(limit).increment();
            long count = refusals.get(limit).incrementAndGet();
            if (count % LOG_EVERY == 1) {
                log.info("security_event=RATE_LIMITED rate_limit={} refusals={}", limit, count);
            }
        }
        return decision;
    }
}
