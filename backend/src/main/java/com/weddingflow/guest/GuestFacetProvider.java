package com.weddingflow.guest;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;

/**
 * SPI (LLD §3.3, dependency inversion 1 of HLD §5.1): facets of the guest list that other modules
 * own. {@code invitation} provides {@link Facet#RSVP_STATUS} and {@link Facet#MEAL} (slice 7.5) and {@code seating}
 * {@link Facet#SEATING} (slice 7.8). With no provider registered, the guest list treats every
 * guest as {@code NO_ANSWER} and {@code UNSEATED}. Implementations join the caller's read
 * transaction and are scoped to {@code wedding}.
 */
public interface GuestFacetProvider {

    Facet facet();

    /** The guests that have {@code value} (for example {@code DECLINED} or {@code UNSEATED}). */
    FacetMatch match(WeddingId wedding, String value);

    /** The facet value of each listed guest; guests without an entry get the facet's default. */
    Map<GuestId, FacetBadge> badges(WeddingId wedding, Set<GuestId> pageIds);

    /**
     * {@code MEAL} (G-1, slice 7.5): {@code match} with a meal option id = the attending guests
     * whose answer has it; its badges are not used ({@code mealOptionId} comes with the
     * {@code RSVP_STATUS} badge).
     */
    enum Facet { RSVP_STATUS, MEAL, SEATING }

    /**
     * {@code Include}: exactly these guests have the value. {@code Exclude}: every guest except
     * these has it (no answer = not answered; unseated = not seated), so a provider never has to
     * know every guest id.
     */
    sealed interface FacetMatch {

        record Include(Set<GuestId> ids) implements FacetMatch {
            public Include {
                ids = Set.copyOf(ids);
            }
        }

        record Exclude(Set<GuestId> ids) implements FacetMatch {
            public Exclude {
                ids = Set.copyOf(ids);
            }
        }
    }

    /**
     * A listed guest's facet value and the object it refers to, if any (G-1, G-8): for
     * {@code RSVP_STATUS} the answer's meal option (id only), for {@code SEATING} the table (id,
     * effective name and number, D-97, D-98).
     */
    record FacetBadge(String value, Optional<UUID> refId, Optional<String> refName, Optional<Integer> refNumber) {

        public FacetBadge(String value, Optional<UUID> refId, Optional<String> refName) {
            this(value, refId, refName, Optional.empty());
        }
    }
}
