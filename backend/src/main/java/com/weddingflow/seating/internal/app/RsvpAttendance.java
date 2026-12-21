package com.weddingflow.seating.internal.app;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.weddingflow.invitation.RsvpQueries;
import com.weddingflow.invitation.RsvpQueries.Attendance;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * {@link SeatingAttendance} onto {@code invitation}'s {@link RsvpQueries} (LLD §3.4, §6.5):
 * {@code lockForSeating} is {@code lockAttendanceForSeating}, so L2 {@code FOR SHARE} on the
 * household's invitation stays the first lock of seating's order (D-29, CONCURRENCY §2 step 2, §6).
 * Every call joins the caller's transaction.
 */
@Component
class RsvpAttendance implements SeatingAttendance {

    private final RsvpQueries rsvp;

    RsvpAttendance(RsvpQueries rsvp) {
        this.rsvp = rsvp;
    }

    @Override
    public RsvpStatus lockForSeating(WeddingId wedding, HouseholdId household, GuestId guest) {
        return status(rsvp.lockAttendanceForSeating(wedding, household, guest));
    }

    @Override
    public Map<GuestId, RsvpStatus> lockForSeating(WeddingId wedding, Collection<HouseholdId> households,
                                                   Collection<GuestId> guests) {
        Map<GuestId, RsvpStatus> statuses = new HashMap<>();
        rsvp.lockAttendanceForSeating(wedding, households, guests).forEach((g, a) -> statuses.put(g, status(a)));
        return statuses;
    }

    @Override
    public Map<GuestId, RsvpStatus> statuses(WeddingId wedding, Collection<GuestId> guests) {
        Map<GuestId, RsvpStatus> statuses = new HashMap<>();
        rsvp.attendance(wedding, guests).forEach((g, a) -> statuses.put(g, status(a)));
        return statuses;
    }

    @Override
    public Set<GuestId> attendingGuestIds(WeddingId wedding) {
        return rsvp.attendingGuestIds(wedding);
    }

    private static RsvpStatus status(Attendance attendance) {
        return switch (attendance) {
            case ATTENDING -> RsvpStatus.ATTENDING;
            case DECLINED -> RsvpStatus.DECLINED;
            case NO_ANSWER -> RsvpStatus.NO_ANSWER;
        };
    }
}
