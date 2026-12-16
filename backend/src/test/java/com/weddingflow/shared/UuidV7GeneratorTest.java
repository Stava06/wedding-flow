package com.weddingflow.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

/** RFC 9562 §5.7 layout and the monotonicity LLD §2.2 relies on (B-tree locality, ordering). */
class UuidV7GeneratorTest {

    @Test
    void hasVersion7VariantRfcAndTheClockTimestamp() {
        Instant now = Instant.parse("2026-12-16T10:15:30.123Z");
        UUID id = new UuidV7Generator(Clock.fixed(now, ZoneOffset.UTC)).next();

        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
        assertThat(UuidV7Generator.timestampMillis(id)).isEqualTo(now.toEpochMilli());
    }

    @Test
    void idsFromOneGeneratorAreStrictlyIncreasingEvenWithinOneMillisecond() {
        UuidV7Generator generator = new UuidV7Generator(Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 10_000; i++) {   // more than the 12-bit counter: forces the overflow path
            ids.add(generator.next());
        }
        for (int i = 1; i < ids.size(); i++) {
            assertThat(compareUnsigned(ids.get(i - 1), ids.get(i))).as("index %d", i).isNegative();
        }
        assertThat(Set.copyOf(ids)).hasSize(ids.size());
    }

    @Test
    void aClockGoingBackwardsNeverProducesASmallerId() {
        SteppingClock clock = new SteppingClock(Instant.parse("2026-06-01T12:00:00Z"));
        UuidV7Generator generator = new UuidV7Generator(clock);
        UUID before = generator.next();
        clock.now = clock.now.minusSeconds(5);
        UUID after = generator.next();

        assertThat(compareUnsigned(before, after)).isNegative();
        assertThat(UuidV7Generator.timestampMillis(after)).isGreaterThanOrEqualTo(UuidV7Generator.timestampMillis(before));
    }

    @Test
    void idsAreUniqueAcrossThreads() throws InterruptedException {
        Set<UUID> ids = java.util.concurrent.ConcurrentHashMap.newKeySet();
        List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            threads.add(Thread.ofPlatform().start(() -> {
                for (int i = 0; i < 5_000; i++) {
                    ids.add(Ids.newId());
                }
            }));
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertThat(ids).hasSize(40_000);
    }

    @Test
    void idsAreRandomBeyondTheTimestamp() {
        UuidV7Generator a = new UuidV7Generator(Clock.fixed(Instant.EPOCH.plusSeconds(1), ZoneOffset.UTC));
        UuidV7Generator b = new UuidV7Generator(Clock.fixed(Instant.EPOCH.plusSeconds(1), ZoneOffset.UTC));
        Set<Long> low = new HashSet<>();
        for (int i = 0; i < 100; i++) {
            low.add(a.next().getLeastSignificantBits());
            low.add(b.next().getLeastSignificantBits());
        }
        assertThat(low).hasSize(200);
    }

    private static int compareUnsigned(UUID x, UUID y) {
        int high = Long.compareUnsigned(x.getMostSignificantBits(), y.getMostSignificantBits());
        return high != 0 ? high : Long.compareUnsigned(x.getLeastSignificantBits(), y.getLeastSignificantBits());
    }

    private static final class SteppingClock extends Clock {
        Instant now;

        SteppingClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
