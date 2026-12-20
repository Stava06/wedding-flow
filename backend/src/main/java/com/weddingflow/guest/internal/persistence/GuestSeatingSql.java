package com.weddingflow.guest.internal.persistence;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.weddingflow.guest.AgeGroup;

/**
 * The guest module's statements for {@code seating} (slice 7.8; CONCURRENCY §2): the unlocked
 * household read, the L4 {@code FOR SHARE} seat-requirement lock and the canvas rows. Only
 * {@code guest.*} is referenced, every statement is scoped by {@code wedding_id} (US-02).
 */
@Repository
public class GuestSeatingSql {

    private final JdbcClient jdbc;

    GuestSeatingSql(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<UUID> householdOf(UUID wedding, UUID guest) {
        return jdbc.sql("SELECT household_id FROM guest.guest WHERE wedding_id = :wedding AND id = :guest")
                .param("wedding", wedding)
                .param("guest", guest)
                .query(UUID.class)
                .optional();
    }

    public record SeatRequirementRow(UUID household, boolean needsSeat) {
    }

    /** L4 {@code FOR SHARE} (CONCURRENCY §2 step 3): conflicts with an edit's {@code FOR NO KEY UPDATE} (§13). */
    public Optional<SeatRequirementRow> lockSeatRequirement(UUID wedding, UUID guest) {
        return jdbc.sql("""
                SELECT household_id, needs_seat FROM guest.guest
                 WHERE wedding_id = :wedding AND id = :guest FOR SHARE
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .query((rs, row) -> new SeatRequirementRow(rs.getObject(1, UUID.class), rs.getBoolean(2)))
                .optional();
    }

    public record SeatingGuestRow(UUID id, String firstName, String lastName, UUID householdId, String householdName,
                                  AgeGroup ageGroup, boolean needsSeat) {
    }

    /** The listed guests with their household's name, by household name, then last and first name, then id. */
    public List<SeatingGuestRow> seatingGuests(UUID wedding, Collection<UUID> guests) {
        if (guests.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT g.id, g.first_name, g.last_name, g.household_id, h.display_name, g.age_group, g.needs_seat
                  FROM guest.guest g
                  JOIN guest.household h ON h.wedding_id = g.wedding_id AND h.id = g.household_id
                 WHERE g.wedding_id = :wedding AND g.id = ANY (:ids)
                 ORDER BY lower(h.display_name), h.id, lower(g.last_name) NULLS FIRST, lower(g.first_name), g.id
                """)
                .param("wedding", wedding)
                .param("ids", guests.stream().sorted().toArray(UUID[]::new))
                .query((rs, row) -> new SeatingGuestRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class), rs.getString(5), AgeGroup.valueOf(rs.getString(6)),
                        rs.getBoolean(7)))
                .list();
    }
}
