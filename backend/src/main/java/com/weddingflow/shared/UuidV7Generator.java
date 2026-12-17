package com.weddingflow.shared;

import java.security.SecureRandom;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/**
 * In-house UUIDv7 generator (RFC 9562 §5.7; D-50, LLD §1.3). JDK 25 has no UUIDv7 factory.
 *
 * <p>Layout: 48-bit Unix epoch milliseconds, version {@code 0111}, a 12-bit {@code rand_a} field
 * used as a sub-millisecond counter (RFC 9562 §6.2 method 1, "fixed bit-length dedicated
 * counter"), variant {@code 10}, then 62 random bits.
 *
 * <p>Monotonic within one generator: in the same millisecond the counter increases; a new
 * millisecond reseeds it to a random value in the lower half of its range (so it can grow);
 * if it overflows, the timestamp is advanced by one millisecond (§6.2 allows this). A clock that
 * moves backwards never makes ids go backwards: the last timestamp is reused.
 */
public final class UuidV7Generator {

    private static final int COUNTER_BITS = 12;
    private static final int COUNTER_MAX = (1 << COUNTER_BITS) - 1;
    private static final int COUNTER_SEED_BOUND = 1 << (COUNTER_BITS - 1);
    private static final long TIMESTAMP_MAX = (1L << 48) - 1;

    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    private long lastMillis = -1;
    private int counter;

    public UuidV7Generator(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public synchronized UUID next() {
        long now = clock.millis();
        if (now > lastMillis) {
            lastMillis = now;
            counter = random.nextInt(COUNTER_SEED_BOUND);
        } else if (counter < COUNTER_MAX) {
            counter++;
        } else {
            lastMillis++;
            counter = random.nextInt(COUNTER_SEED_BOUND);
        }
        if (lastMillis > TIMESTAMP_MAX) {
            throw new IllegalStateException("UUIDv7 timestamp overflow");
        }
        long msb = (lastMillis << 16) | (0x7L << 12) | counter;
        long lsb = (random.nextLong() & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
        return new UUID(msb, lsb);
    }

    /** The Unix epoch milliseconds embedded in a UUIDv7. */
    public static long timestampMillis(UUID uuid) {
        if (uuid.version() != 7) {
            throw new IllegalArgumentException("not a UUIDv7");
        }
        return uuid.getMostSignificantBits() >>> 16;
    }
}
