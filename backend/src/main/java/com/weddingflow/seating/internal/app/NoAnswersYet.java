package com.weddingflow.seating.internal.app;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * {@link SeatingAttendance} until {@code invitation} exposes {@code RsvpQueries} (LLD §3.4): every
 * guest counts as unanswered, so nobody can be newly seated (SEAT-7) and nothing is flagged (D-15).
 * Replaced by the adapter onto {@code RsvpQueries}, which takes the L2 {@code FOR SHARE}; this
 * placeholder reads no answer, so it has nothing to lock.
 */
@Component
class NoAnswersYet implements SeatingAttendance {

    @Override
    public RsvpStatus lockForSeating(WeddingId wedding, HouseholdId household, GuestId guest) {
        return RsvpStatus.NO_ANSWER;
    }

    @Override
    public Map<GuestId, RsvpStatus> statuses(WeddingId wedding, Collection<GuestId> guests) {
        return guests.stream().distinct().collect(Collectors.toMap(Function.identity(), g -> RsvpStatus.NO_ANSWER));
    }

    @Override
    public Set<GuestId> attendingGuestIds(WeddingId wedding) {
        return Set.of();
    }
}
