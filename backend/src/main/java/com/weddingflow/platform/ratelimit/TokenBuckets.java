package com.weddingflow.platform.ratelimit;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One named limit of API.md §A8 (for example P2 "failed lookups per IP"): a token bucket per key
 * with {@code capacity} tokens, refilled by one every {@code refillEvery}. Keys are opaque strings
 * chosen by the caller (an IP or /64 prefix, a token hash in hex), never a token or PII.
 *
 * <p>The key map is bounded (API.md §A8: ≤ 100k keys, idle keys evicted after 1 h): idle buckets
 * are swept at most once a minute, and when the map is still over its bound after a sweep it is
 * cleared, which only resets limits (fails open) and is logged. Thread-safe; each bucket is
 * updated under its own lock.
 */
public final class TokenBuckets {

    private static final Logger log = LoggerFactory.getLogger(TokenBuckets.class);

    static final int DEFAULT_MAX_KEYS = 100_000;
    static final Duration IDLE = Duration.ofHours(1);
    static final Duration SWEEP_EVERY = Duration.ofMinutes(1);

    private final String name;
    private final int capacity;
    private final long refillMillis;
    private final Clock clock;
    private final int maxKeys;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private volatile long lastSweep;

    public TokenBuckets(String name, int capacity, Duration refillEvery, Clock clock) {
        this(name, capacity, refillEvery, clock, DEFAULT_MAX_KEYS);
    }

    TokenBuckets(String name, int capacity, Duration refillEvery, Clock clock, int maxKeys) {
        if (capacity < 1 || refillEvery.isNegative() || refillEvery.isZero() || maxKeys < 1) {
            throw new IllegalArgumentException("invalid bucket settings for " + name);
        }
        this.name = Objects.requireNonNull(name, "name");
        this.capacity = capacity;
        this.refillMillis = refillEvery.toMillis();
        this.clock = Objects.requireNonNull(clock, "clock");
        this.maxKeys = maxKeys;
        this.lastSweep = clock.millis();
    }

    /** The outcome of a check: allowed, or refused with the seconds until one token is back. */
    public record Decision(boolean allowed, long retryAfterSeconds) {
    }

    /** Takes one token when there is one. */
    public Decision tryConsume(String key) {
        return bucket(key).take(clock.millis(), true);
    }

    /** Whether a token is available, without taking it (P2: "while empty, every request gets 429"). */
    public Decision peek(String key) {
        Bucket bucket = buckets.get(key);
        return bucket == null ? new Decision(true, 0) : bucket.take(clock.millis(), false);
    }

    int size() {
        return buckets.size();
    }

    private Bucket bucket(String key) {
        long now = clock.millis();
        if (now - lastSweep >= SWEEP_EVERY.toMillis() || buckets.size() >= maxKeys) {
            sweep(now);
        }
        return buckets.computeIfAbsent(key, k -> new Bucket(capacity, now));
    }

    private synchronized void sweep(long now) {
        lastSweep = now;
        buckets.values().removeIf(b -> b.idleSince(now) >= IDLE.toMillis());
        if (buckets.size() >= maxKeys) {
            log.warn("rate_limit={} keys={} over the bound after the idle sweep; resetting", name, buckets.size());
            buckets.clear();
        }
    }

    private final class Bucket {

        private double tokens;
        private long updated;

        Bucket(int tokens, long now) {
            this.tokens = tokens;
            this.updated = now;
        }

        synchronized Decision take(long now, boolean consume) {
            if (now > updated) {
                tokens = Math.min(capacity, tokens + (double) (now - updated) / refillMillis);
                updated = now;
            }
            if (tokens >= 1) {
                if (consume) {
                    tokens -= 1;
                }
                return new Decision(true, 0);
            }
            long waitMillis = (long) Math.ceil((1 - tokens) * refillMillis);
            return new Decision(false, Math.max(1, (waitMillis + 999) / 1000));
        }

        /** Untouched this long; a bucket refilled to full is indistinguishable from a new one. */
        synchronized long idleSince(long now) {
            boolean full = tokens + (double) (now - updated) / refillMillis >= capacity;
            return full ? now - updated : 0;
        }
    }
}
