package com.weddingflow.seating.internal.app;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.simple.JdbcClient;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * Test stand-in for the RSVP answers until {@code invitation} exposes {@code RsvpQueries}: answers are
 * scripted per guest, and {@link #lockForSeating} takes the real L2 {@code FOR SHARE} on the
 * household's invitation (V8) before reading, as the adapter will, so the lock order of the
 * seating protocols is exercised for real. Unscripted guests have no answer.
 */
public class ScriptedAttendance implements SeatingAttendance {

    private final Map<UUID, RsvpStatus> answers = new ConcurrentHashMap<>();
    private final JdbcClient jdbc;

    public ScriptedAttendance(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void answer(UUID guest, RsvpStatus status) {
        answers.put(guest, status);
    }

    public void attending(Collection<UUID> guests) {
        guests.forEach(g -> answers.put(g, RsvpStatus.ATTENDING));
    }

    @Override
    public RsvpStatus lockForSeating(WeddingId wedding, HouseholdId household, GuestId guest) {
        jdbc.sql("SELECT 1 FROM invitation.invitation WHERE wedding_id = :wedding AND household_id = :household "
                        + "FOR SHARE")
                .param("wedding", wedding.value())
                .param("household", household.value())
                .query(Integer.class)
                .optional();
        return answers.getOrDefault(guest.value(), RsvpStatus.NO_ANSWER);
    }

    @Override
    public Map<GuestId, RsvpStatus> statuses(WeddingId wedding, Collection<GuestId> guests) {
        return guests.stream().distinct().collect(Collectors.toMap(Function.identity(),
                g -> answers.getOrDefault(g.value(), RsvpStatus.NO_ANSWER)));
    }

    /** Across weddings: the caller keeps only the wedding's guests (they're read scoped by wedding). */
    @Override
    public Set<GuestId> attendingGuestIds(WeddingId wedding) {
        return answers.entrySet().stream().filter(e -> e.getValue() == RsvpStatus.ATTENDING)
                .map(e -> GuestId.of(e.getKey())).collect(Collectors.toSet());
    }
}
