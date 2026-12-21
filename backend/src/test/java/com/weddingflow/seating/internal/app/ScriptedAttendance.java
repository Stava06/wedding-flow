package com.weddingflow.seating.internal.app;

import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.weddingflow.invitation.RsvpQueries;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * Test double over the real {@link RsvpAttendance}: answers scripted per guest override the stored
 * ones, so seating tests needn't drive the public RSVP for every guest. Unscripted guests fall
 * through to the stored answers, and {@link #lockForSeating} always runs the real
 * {@code lockAttendanceForSeating} first, so the L2 {@code FOR SHARE} of the seating protocols
 * (D-29) is taken for real.
 */
public class ScriptedAttendance implements SeatingAttendance {

    private final Map<UUID, RsvpStatus> answers = new ConcurrentHashMap<>();
    private final RsvpAttendance real;

    public ScriptedAttendance(RsvpQueries rsvp) {
        this.real = new RsvpAttendance(rsvp);
    }

    public void answer(UUID guest, RsvpStatus status) {
        answers.put(guest, status);
    }

    public void attending(Collection<UUID> guests) {
        guests.forEach(g -> answers.put(g, RsvpStatus.ATTENDING));
    }

    @Override
    public RsvpStatus lockForSeating(WeddingId wedding, HouseholdId household, GuestId guest) {
        RsvpStatus stored = real.lockForSeating(wedding, household, guest);
        return answers.getOrDefault(guest.value(), stored);
    }

    @Override
    public Map<GuestId, RsvpStatus> lockForSeating(WeddingId wedding, Collection<HouseholdId> households,
                                                   Collection<GuestId> guests) {
        Map<GuestId, RsvpStatus> stored = real.lockForSeating(wedding, households, guests);
        stored.replaceAll((g, s) -> answers.getOrDefault(g.value(), s));
        return stored;
    }

    @Override
    public Map<GuestId, RsvpStatus> statuses(WeddingId wedding, Collection<GuestId> guests) {
        Map<GuestId, RsvpStatus> statuses = real.statuses(wedding, guests);
        statuses.replaceAll((g, stored) -> answers.getOrDefault(g.value(), stored));
        return statuses;
    }

    /** Scripted ones are across weddings: the caller keeps only the wedding's guests (read scoped by wedding). */
    @Override
    public Set<GuestId> attendingGuestIds(WeddingId wedding) {
        Set<GuestId> attending = new HashSet<>(real.attendingGuestIds(wedding));
        answers.forEach((g, s) -> {
            if (s == RsvpStatus.ATTENDING) {
                attending.add(GuestId.of(g));
            } else {
                attending.remove(GuestId.of(g));
            }
        });
        return attending;
    }
}
