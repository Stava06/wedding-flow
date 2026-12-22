package com.weddingflow.guest.internal.persistence;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.GuestSide;
import com.weddingflow.guest.RelationCategory;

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

    public record SeatRequirementRow(UUID household, boolean needsSeat, boolean infant) {
    }

    /** L4 {@code FOR SHARE} (CONCURRENCY §2 step 3): conflicts with an edit's {@code FOR NO KEY UPDATE} (§13). */
    public Optional<SeatRequirementRow> lockSeatRequirement(UUID wedding, UUID guest) {
        return jdbc.sql("""
                SELECT household_id, needs_seat, age_group = 'INFANT' FROM guest.guest
                 WHERE wedding_id = :wedding AND id = :guest FOR SHARE
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .query((rs, row) -> new SeatRequirementRow(rs.getObject(1, UUID.class), rs.getBoolean(2),
                        rs.getBoolean(3)))
                .optional();
    }

    /** {@code broughtByGuestId}, {@code broughtByName}: D-106 ("Dana Levi +1"); {@code null} without a bringer. */
    public record SeatingGuestRow(UUID id, String firstName, String lastName, UUID householdId, String householdName,
                                  AgeGroup ageGroup, boolean needsSeat, UUID broughtByGuestId, String broughtByName,
                                  GuestSide side, RelationCategory relation, UUID relationTypeId,
                                  Closeness closeness) {
    }

    /** The listed guests with their household's name, by household name, then last and first name, then id. */
    public List<SeatingGuestRow> seatingGuests(UUID wedding, Collection<UUID> guests) {
        if (guests.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT g.id, g.first_name, g.last_name, g.household_id, h.display_name, g.age_group, g.needs_seat,
                       g.brought_by_guest_id,
                       CASE WHEN b.id IS NOT NULL THEN concat_ws(' ', b.first_name, b.last_name) END,
                       g.side, coalesce(g.relation, rt.category), g.relation_type_id, g.closeness
                  FROM guest.guest g
                  JOIN guest.household h ON h.wedding_id = g.wedding_id AND h.id = g.household_id
                  LEFT JOIN guest.guest b ON b.wedding_id = g.wedding_id AND b.id = g.brought_by_guest_id
                  LEFT JOIN guest.relation_type rt ON rt.wedding_id = g.wedding_id AND rt.id = g.relation_type_id
                 WHERE g.wedding_id = :wedding AND g.id = ANY (:ids)
                 ORDER BY lower(h.display_name), h.id, lower(g.last_name) NULLS FIRST, lower(g.first_name), g.id
                """)
                .param("wedding", wedding)
                .param("ids", guests.stream().sorted().toArray(UUID[]::new))
                .query((rs, row) -> new SeatingGuestRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class), rs.getString(5), AgeGroup.valueOf(rs.getString(6)),
                        rs.getBoolean(7), rs.getObject(8, UUID.class), rs.getString(9),
                        GuestSql.enumOf(GuestSide.class, rs.getString(10)),
                        GuestSql.enumOf(RelationCategory.class, rs.getString(11)), rs.getObject(12, UUID.class),
                        GuestSql.enumOf(Closeness.class, rs.getString(13))))
                .list();
    }

    public record MemberRow(UUID household, UUID guest) {
    }

    /**
     * The listed households of the wedding with their live (not erased) members, unlocked; a
     * household without one yields a row with a {@code null} guest.
     */
    public List<MemberRow> householdMembers(UUID wedding, Collection<UUID> households) {
        if (households.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT h.id, g.id
                  FROM guest.household h
                  LEFT JOIN guest.guest g ON g.wedding_id = h.wedding_id AND g.household_id = h.id
                                         AND g.anonymized_at IS NULL
                 WHERE h.wedding_id = :wedding AND h.id = ANY (:households)
                 ORDER BY h.id, g.id
                """)
                .param("wedding", wedding)
                .param("households", households.stream().sorted().toArray(UUID[]::new))
                .query((rs, row) -> new MemberRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)))
                .list();
    }

    public record FamilyRow(UUID household, UUID guest, boolean infant) {
    }

    /**
     * D-111: the listed households of the wedding with their live (not erased) members and whether
     * each is an infant, unlocked; a household without one yields a row with a {@code null} guest.
     */
    public List<FamilyRow> families(UUID wedding, Collection<UUID> households) {
        if (households.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT h.id, g.id, g.age_group = 'INFANT'
                  FROM guest.household h
                  LEFT JOIN guest.guest g ON g.wedding_id = h.wedding_id AND g.household_id = h.id
                                         AND g.anonymized_at IS NULL
                 WHERE h.wedding_id = :wedding AND h.id = ANY (:households)
                 ORDER BY h.id, g.id
                """)
                .param("wedding", wedding)
                .param("households", households.stream().sorted().toArray(UUID[]::new))
                .query((rs, row) -> new FamilyRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getBoolean(3)))
                .list();
    }

    /**
     * D-111 amendment (the infant attention flag): the listed live (not erased) guests' household
     * and whether each is an infant, unlocked. Erased or gone guests are absent.
     */
    public List<FamilyRow> memberships(UUID wedding, Collection<UUID> guests) {
        if (guests.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT g.household_id, g.id, g.age_group = 'INFANT'
                  FROM guest.guest g
                 WHERE g.wedding_id = :wedding AND g.id = ANY (:guests) AND g.anonymized_at IS NULL
                 ORDER BY g.id
                """)
                .param("wedding", wedding)
                .param("guests", guests.stream().sorted().toArray(UUID[]::new))
                .query((rs, row) -> new FamilyRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getBoolean(3)))
                .list();
    }

    public Optional<String> tagName(UUID wedding, UUID tag) {
        return jdbc.sql("SELECT name FROM guest.tag WHERE wedding_id = :wedding AND id = :tag")
                .param("wedding", wedding)
                .param("tag", tag)
                .query(String.class)
                .optional();
    }

    /** The tag's live guests with their household, unlocked. */
    public List<MemberRow> taggedGuests(UUID wedding, UUID tag) {
        return jdbc.sql("""
                SELECT g.household_id, g.id
                  FROM guest.guest_tag gt
                  JOIN guest.guest g ON g.wedding_id = gt.wedding_id AND g.id = gt.guest_id
                 WHERE gt.wedding_id = :wedding AND gt.tag_id = :tag AND g.anonymized_at IS NULL
                 ORDER BY g.id
                """)
                .param("wedding", wedding)
                .param("tag", tag)
                .query((rs, row) -> new MemberRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)))
                .list();
    }

    public record LockedRequirementRow(UUID guest, UUID household, boolean needsSeat, boolean infant) {
    }

    /**
     * L4 {@code FOR SHARE} on the listed guests in ascending id order (D-29: rows of one level in
     * ascending id). PostgreSQL locks the rows as the sorted result is produced.
     */
    public List<LockedRequirementRow> lockSeatRequirements(UUID wedding, Collection<UUID> guests) {
        if (guests.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT id, household_id, needs_seat, age_group = 'INFANT' FROM guest.guest
                 WHERE wedding_id = :wedding AND id = ANY (:guests)
                 ORDER BY id
                   FOR SHARE
                """)
                .param("wedding", wedding)
                .param("guests", guests.stream().sorted().toArray(UUID[]::new))
                .query((rs, row) -> new LockedRequirementRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getBoolean(3), rs.getBoolean(4)))
                .list();
    }

    public Map<UUID, String> tagNames(UUID wedding, Collection<UUID> tags) {
        Map<UUID, String> names = new HashMap<>();
        if (tags.isEmpty()) {
            return names;
        }
        jdbc.sql("SELECT id, name FROM guest.tag WHERE wedding_id = :wedding AND id = ANY (:tags)")
                .param("wedding", wedding)
                .param("tags", tags.stream().sorted().toArray(UUID[]::new))
                .query(rs -> {
                    names.put(rs.getObject(1, UUID.class), rs.getString(2));
                });
        return names;
    }

    /** The listed households' display names (the AI seating rules' labels, SEAT-21); unknown ones are absent. */
    public Map<UUID, String> householdNames(UUID wedding, Collection<UUID> households) {
        Map<UUID, String> names = new HashMap<>();
        if (households.isEmpty()) {
            return names;
        }
        jdbc.sql("SELECT id, display_name FROM guest.household WHERE wedding_id = :wedding AND id = ANY (:households)")
                .param("wedding", wedding)
                .param("households", households.stream().sorted().toArray(UUID[]::new))
                .query(rs -> {
                    names.put(rs.getObject(1, UUID.class), rs.getString(2));
                });
        return names;
    }

    /** D-116: the listed relation types' names. */
    public Map<UUID, String> relationTypeNames(UUID wedding, Collection<UUID> types) {
        Map<UUID, String> names = new HashMap<>();
        if (types.isEmpty()) {
            return names;
        }
        jdbc.sql("SELECT id, name FROM guest.relation_type WHERE wedding_id = :wedding AND id = ANY (:types)")
                .param("wedding", wedding)
                .param("types", types.stream().sorted().toArray(UUID[]::new))
                .query(rs -> {
                    names.put(rs.getObject(1, UUID.class), rs.getString(2));
                });
        return names;
    }

    /** Live guests who take a seat (D-19). */
    public List<UUID> seatTakingGuestIds(UUID wedding) {
        return jdbc.sql("""
                SELECT id FROM guest.guest WHERE wedding_id = :wedding AND needs_seat AND anonymized_at IS NULL
                """)
                .param("wedding", wedding)
                .query(UUID.class)
                .list();
    }
}
