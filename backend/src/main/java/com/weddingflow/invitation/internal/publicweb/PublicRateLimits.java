package com.weddingflow.invitation.internal.publicweb;

import java.time.Clock;
import java.time.Duration;

import org.springframework.stereotype.Component;

import com.weddingflow.platform.ratelimit.TokenBuckets;

/** The public chain's buckets of API.md §A8 (P1–P4), in memory on the one instance (D-41). */
@Component
class PublicRateLimits {

    private final TokenBuckets perClient;
    private final TokenBuckets failedLookups;
    private final TokenBuckets perLink;
    private final TokenBuckets writesPerLink;

    PublicRateLimits(Clock clock) {
        this.perClient = new TokenBuckets("P1", 60, Duration.ofSeconds(1), clock);
        this.failedLookups = new TokenBuckets("P2", 10, Duration.ofMinutes(1), clock);
        this.perLink = new TokenBuckets("P3", 30, Duration.ofSeconds(2), clock);
        this.writesPerLink = new TokenBuckets("P4", 10, Duration.ofSeconds(30), clock);
    }

    /** P1: 60, one back per second, per client. */
    TokenBuckets perClient() {
        return perClient;
    }

    /** P2: 10, one back per minute, per client; charged for every cause of {@code invalid-invitation}. */
    TokenBuckets failedLookups() {
        return failedLookups;
    }

    /** P3: 30, one back every 2 s, per link. */
    TokenBuckets perLink() {
        return perLink;
    }

    /** P4: 10, one back every 30 s, per link, {@code PUT} only. */
    TokenBuckets writesPerLink() {
        return writesPerLink;
    }
}
