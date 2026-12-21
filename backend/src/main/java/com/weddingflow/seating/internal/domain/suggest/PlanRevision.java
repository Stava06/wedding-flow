package com.weddingflow.seating.internal.domain.suggest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.UUID;

/**
 * The seating state a suggestion was built on (D-103, CONCURRENCY §4d): a SHA-256 over every
 * table's id and capacity and every seat (guest, table, takes a seat, flagged), in a canonical
 * order. Apply recomputes it under its locks; a different value means the plan changed since.
 * The plan's {@code version} can't serve: it only changes with the plan's settings.
 */
public final class PlanRevision {

    public record TableState(UUID id, int capacity) {
    }

    public record SeatState(UUID guest, UUID table, boolean takesSeat, boolean needsAttention) {
    }

    private PlanRevision() {
    }

    public static String of(Collection<TableState> tables, Collection<SeatState> seats) {
        StringBuilder text = new StringBuilder();
        tables.stream().sorted(java.util.Comparator.comparing(TableState::id))
                .forEach(t -> text.append("T ").append(t.id()).append(' ').append(t.capacity()).append('\n'));
        seats.stream().sorted(java.util.Comparator.comparing(SeatState::guest))
                .forEach(s -> text.append("S ").append(s.guest()).append(' ').append(s.table()).append(' ')
                        .append(s.takesSeat()).append(' ').append(s.needsAttention()).append('\n'));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
