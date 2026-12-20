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
 * {@link SeatingAttendance} until the RSVP answers exist (slice 7.5, V9): nobody has answered, so
 * nobody can be newly seated (SEAT-7) and nothing is flagged (D-15). Replaced by the adapter onto
 * {@code invitation}'s {@code RsvpQueries} when 7.5 has merged; until then no lock is needed,
 * because there is no answer a concurrent RSVP could change.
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
