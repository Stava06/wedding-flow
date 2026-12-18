package com.weddingflow.guest;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;

/**
 * SPI (LLD §3.3, UX gap G-1): the current RSVP answer of each household member, for
 * {@code getHousehold}. Implemented by {@code invitation} in slice 7.5; until then members carry
 * {@code rsvp: null}.
 */
public interface GuestAnswerProvider {

    /**
     * {@code includeDietaryNotes} is {@code false} for a {@code VIEWER} caller (D-57): the notes
     * are then not selected from the database at all.
     */
    Map<GuestId, GuestAnswer> answers(WeddingId wedding, Set<GuestId> guests, boolean includeDietaryNotes);

    record GuestAnswer(boolean attending, Optional<UUID> mealOptionId, Optional<String> dietaryNotes,
                       Instant answeredAt) {
    }
}
