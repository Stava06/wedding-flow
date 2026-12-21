package com.weddingflow.platform.ratelimit;

import java.time.Clock;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One named limit of API.md §A8 (for example P2 "failed lookups per IP"): a token bucket per key
 * with {@code capacity} tokens, refilled by one every {@code refillEvery}. Keys are opaque strings
 * chosen by the caller (an IP or /64 prefix, a user or wedding id), never a token or PII.
 *
 * <p>The key map is bounded per entry, never reset as a whole (PR #60 review):
 * <ul>
 *   <li><b>Per-key expiry.</b> A key untouched for {@code capacity × refillEvery} is refilled to
 *       full, so it is indistinguishable from a new one and is dropped. The map is kept in access
 *       order, every key of one limit has the same time to live, so the expired keys are always the
 *       eldest: each call drops them from the head, in time proportional to what it drops.</li>
 *   <li><b>Bounded size.</b> At {@code maxKeys} (API.md §A8: 100k) a new key evicts the least
 *       recently used one. Only that client's limit resets (fails open), not everybody's; a client
 *       rotating addresses only evicts its own oldest buckets first, and could get fresh ones by
 *       rotating anyway.</li>
 * </ul>
 * Thread-safe: one lock per limit. Each call is a map lookup and a little arithmetic, so the lock is
 * held for well under a microsecond; fine for the single instance (D-41, HLD §9.2).
 */
public final class TokenBuckets {

    private static final Logger log = LoggerFactory.getLogger(TokenBuckets.class);

    static final int DEFAULT_MAX_KEYS = 100_000;
    private static final long EVICTION_LOG_EVERY = 1_000;

    private final String name;
    private final int capacity;
    private final long refillMillis;
    private final long ttlMillis;
    private final Clock clock;
    private final int maxKeys;
    private final LinkedHashMap<String, Bucket> buckets = new LinkedHashMap<>(16, 0.75f, true);
    private long evictions;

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
        this.ttlMillis = Math.multiplyExact(refillMillis, (long) capacity);
        this.clock = Objects.requireNonNull(clock, "clock");
        this.maxKeys = maxKeys;
    }

    /** The outcome of a check: allowed, or refused with the seconds until one token is back. */
    public record Decision(boolean allowed, long retryAfterSeconds) {

        static final Decision ALLOWED = new Decision(true, 0);
    }

    /** Takes one token when there is one. */
    public Decision tryConsume(String key) {
        Objects.requireNonNull(key, "key");
        long now = clock.millis();
        synchronized (this) {
            expire(now);
            Bucket bucket = buckets.get(key);
            if (bucket == null) {
                bucket = new Bucket(capacity, now);
                buckets.put(key, bucket);
                evictOverBound();
            }
            return bucket.take(now, true);
        }
    }

    /**
     * Takes one token from every key's bucket, or from none: all-or-nothing under the limit's one
     * lock, so concurrent callers can never take more than the buckets hold (U2's user and address
     * buckets). Refused → the longest wait among the empty buckets.
     *
     * @param keys distinct keys: a repeated key would pass the availability check with one token
     *     and then be charged only once (PR #75 review)
     */
    public Decision tryConsumeAll(List<String> keys) {
        if (keys.stream().distinct().count() != keys.size()) {
            throw new IllegalArgumentException("duplicate keys for " + name);
        }
        long now = clock.millis();
        synchronized (this) {
            expire(now);
            long wait = 0;
            for (String key : keys) {
                Bucket bucket = buckets.get(Objects.requireNonNull(key, "key"));
                if (bucket != null) {
                    Decision available = bucket.take(now, false);
                    if (!available.allowed()) {
                        wait = Math.max(wait, available.retryAfterSeconds());
                    }
                }
            }
            if (wait > 0) {
                return new Decision(false, wait);
            }
            for (String key : keys) {
                Bucket bucket = buckets.get(key);
                if (bucket == null) {
                    bucket = new Bucket(capacity, now);
                    buckets.put(key, bucket);
                }
                bucket.take(now, true);
            }
            evictOverBound();
            return Decision.ALLOWED;
        }
    }

    /**
     * Gives back a token taken by {@link #tryConsume} or {@link #tryConsumeAll} (a reservation
     * that wasn't needed), never above capacity. A key that expired or was evicted meanwhile is
     * already full, so there is nothing to give back.
     */
    public void refund(String key) {
        long now = clock.millis();
        synchronized (this) {
            expire(now);
            Bucket bucket = buckets.get(Objects.requireNonNull(key, "key"));
            if (bucket != null) {
                bucket.refund(now);
            }
        }
    }

    /** Whether a token is available, without taking it (U2: "while empty, every attempt gets 429"). */
    public Decision peek(String key) {
        Objects.requireNonNull(key, "key");
        long now = clock.millis();
        synchronized (this) {
            expire(now);
            Bucket bucket = buckets.get(key);
            return bucket == null ? Decision.ALLOWED : bucket.take(now, false);
        }
    }

    /** Drops {@code key}'s bucket, so its next request starts full. */
    public synchronized void forget(String key) {
        buckets.remove(key);
    }

    synchronized int size() {
        return buckets.size();
    }

    /** Drops the expired keys, which are the eldest in access order (one time to live per limit). */
    private void expire(long now) {
        Iterator<Bucket> eldest = buckets.values().iterator();
        while (eldest.hasNext()) {
            if (now - eldest.next().touched < ttlMillis) {
                return;
            }
            eldest.remove();
        }
    }

    private void evictOverBound() {
        Iterator<Map.Entry<String, Bucket>> eldest = buckets.entrySet().iterator();
        while (buckets.size() > maxKeys && eldest.hasNext()) {
            eldest.next();
            eldest.remove();
            if (evictions++ % EVICTION_LOG_EVERY == 0) {
                log.warn("rate_limit={} keys={} at its bound; evicting the least recently used keys (evictions={})",
                        name, maxKeys, evictions);
            }
        }
    }

    /** Guarded by the enclosing instance's lock. */
    private final class Bucket {

        private double tokens;
        private long updated;
        private long touched;

        Bucket(int tokens, long now) {
            this.tokens = tokens;
            this.updated = now;
            this.touched = now;
        }

        Decision take(long now, boolean consume) {
            touched = Math.max(touched, now);
            refill(now);
            if (tokens >= 1) {
                if (consume) {
                    tokens -= 1;
                }
                return Decision.ALLOWED;
            }
            long waitMillis = (long) Math.ceil((1 - tokens) * refillMillis);
            return new Decision(false, Math.max(1, (waitMillis + 999) / 1000));
        }

        void refund(long now) {
            refill(now);
            tokens = Math.min(capacity, tokens + 1);
        }

        private void refill(long now) {
            if (now > updated) {
                tokens = Math.min(capacity, tokens + (double) (now - updated) / refillMillis);
                updated = now;
            }
        }
    }
}
