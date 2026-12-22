package com.weddingflow.platform.ratelimit;

import java.time.Duration;

/**
 * The buckets of API.md §A8 (capacity, one token back every {@code refillEvery}). A token bucket
 * with capacity C refilled by C per period P allows a burst of C and C per P sustained, so the
 * table's "20 / day" is 20 tokens, one back every 72 minutes.
 */
public enum RateLimit {

    /** All {@code /api/v1/public/**}, per IP: 60, one per second. */
    P1(60, Duration.ofSeconds(1)),
    /** Failed invitation lookups (every cause of {@code invalid-invitation}), per IP: 10, one per minute. */
    P2(10, Duration.ofMinutes(1)),
    /** {@code GET}/{@code PUT /public/rsvp}, per link: 30, one every 2 s. */
    P3(30, Duration.ofSeconds(2)),
    /** {@code PUT /public/rsvp}, per link: 10, one every 30 s. */
    P4(10, Duration.ofSeconds(30)),
    /** Login start {@code /oauth2/authorization/**}, per IP: 20, one every 6 s. */
    L1(20, Duration.ofSeconds(6)),
    /** Login callback {@code /login/oauth2/code/**}, per IP: 20, one every 6 s. */
    L2(20, Duration.ofSeconds(6)),
    /** Every authenticated {@code /api/v1/**} request, per user: 600, ten back per second. */
    U1(600, Duration.ofMillis(100)),
    /** {@code acceptMemberInvite} failures, per user and per IP: 10, one every 6 min. */
    U2(10, Duration.ofMinutes(6)),
    /** {@code createMemberInvite}, per wedding: 20 a day. */
    W1(20, Duration.ofMinutes(72)),
    /** {@code sendInvitations}, per wedding: 30 requests an hour. */
    W2(30, Duration.ofMinutes(2)),
    /** {@code createImport}, per user: 20 an hour. */
    W3(20, Duration.ofMinutes(3)),
    /** {@code exportGuests} and {@code exportSeating} (SEAT-10), per user, shared: 20 an hour. */
    W4(20, Duration.ofMinutes(3)),
    /** {@code revealInvitationLink}, per user: 300 an hour. */
    W5(300, Duration.ofSeconds(12)),
    /** {@code createSeatingSuggestion}, per wedding: 10 a day (D-103 cost limit; paid Claude API calls). */
    W6(10, Duration.ofMinutes(144)),
    /** {@code bulkCreateSoloGuests} ("Add from contacts", D-119), per user: 30 requests an hour. */
    W7(30, Duration.ofMinutes(2));

    private final int capacity;
    private final Duration refillEvery;

    RateLimit(int capacity, Duration refillEvery) {
        this.capacity = capacity;
        this.refillEvery = refillEvery;
    }

    public int capacity() {
        return capacity;
    }

    public Duration refillEvery() {
        return refillEvery;
    }
}
