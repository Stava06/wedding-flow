package com.weddingflow.guest.internal.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.weddingflow.guest.RelationCategory;
import com.weddingflow.guest.internal.domain.GuestRelations;

/**
 * The statements of D-116 on {@code guest.relation_type}, {@code guest.guest_link} and the
 * relation columns of {@code guest.guest}. Constant SQL with bind parameters only (TENANCY §3.5),
 * every statement scoped by {@code wedding_id} (US-02), only {@code guest.*} referenced.
 * Locks (CONCURRENCY §7a): relation types and links sit below L4 (guest), like tags: a statement
 * that locks guests does so first, in ascending id, then touches a type or a link.
 */
@Repository
public class GuestRelationSql {

    private final JdbcClient jdbc;

    GuestRelationSql(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- relation types -------------------------------------------------------------------------

    public record RelationTypeRow(UUID id, String name, RelationCategory category, long version, int guestCount) {
    }

    private static final String TYPES = """
            SELECT t.id, t.name, t.category, t.version,
                   (SELECT count(*) FROM guest.guest g
                     WHERE g.wedding_id = t.wedding_id AND g.relation_type_id = t.id)
              FROM guest.relation_type t
             WHERE t.wedding_id = :wedding
            """;

    /** listRelationTypes: every type with its guest count, by name (≤ 50 per wedding). */
    public List<RelationTypeRow> relationTypes(UUID wedding) {
        return jdbc.sql(TYPES + " ORDER BY lower(t.name), t.id")
                .param("wedding", wedding)
                .query((rs, n) -> typeRow(rs))
                .list();
    }

    public Optional<RelationTypeRow> relationType(UUID wedding, UUID type) {
        return jdbc.sql(TYPES + " AND t.id = :type")
                .param("wedding", wedding)
                .param("type", type)
                .query((rs, n) -> typeRow(rs))
                .optional();
    }

    /**
     * The type's category, {@code FOR KEY SHARE} so a concurrent deletion can't remove it before a
     * guest referencing it commits (the tag pattern); empty when the wedding has no such type.
     */
    public Optional<RelationCategory> keyShareRelationType(UUID wedding, UUID type) {
        return jdbc.sql("""
                SELECT category FROM guest.relation_type WHERE wedding_id = :wedding AND id = :type FOR KEY SHARE
                """)
                .param("wedding", wedding)
                .param("type", type)
                .query((rs, n) -> RelationCategory.valueOf(rs.getString(1)))
                .optional();
    }

    /**
     * deleteRelationType (D-116): the type's guests keep its category as their built-in relation
     * ("Army" FRIENDS → FRIENDS), versions bumped. L4 {@code FOR NO KEY UPDATE} on those guests in
     * ascending id first, then the type row (CONCURRENCY §7a), so a guest edit (L4, then
     * {@code FOR KEY SHARE} on the type) can't deadlock with it. Returns the deleted type count.
     */
    public int deleteRelationType(UUID wedding, UUID type, Instant now) {
        jdbc.sql("""
                SELECT id FROM guest.guest WHERE wedding_id = :wedding AND relation_type_id = :type
                 ORDER BY id FOR NO KEY UPDATE
                """)
                .param("wedding", wedding)
                .param("type", type)
                .query(UUID.class)
                .list();
        jdbc.sql("""
                UPDATE guest.guest g
                   SET relation = t.category, relation_type_id = NULL, version = g.version + 1, updated_at = :now
                  FROM guest.relation_type t
                 WHERE g.wedding_id = :wedding AND g.relation_type_id = :type
                   AND t.wedding_id = g.wedding_id AND t.id = g.relation_type_id
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("type", type)
                .update();
        return jdbc.sql("DELETE FROM guest.relation_type WHERE wedding_id = :wedding AND id = :type")
                .param("wedding", wedding)
                .param("type", type)
                .update();
    }

    /** The wedding's relation types by lower-cased name (the CSV import's lookup). */
    public Map<String, UUID> keyShareRelationTypesByName(UUID wedding, Collection<String> names) {
        Map<String, UUID> out = new java.util.HashMap<>();
        if (names.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT lower(t.name), t.id
                  FROM guest.relation_type t
                 WHERE t.wedding_id = :wedding AND lower(t.name) = ANY (CAST(:names AS text[]))
                 ORDER BY t.id FOR KEY SHARE OF t
                """)
                .param("wedding", wedding)
                .param("names", names.stream().map(n -> n.toLowerCase(java.util.Locale.ROOT)).toArray(String[]::new))
                .query(rs -> {
                    out.put(rs.getString(1), rs.getObject(2, UUID.class));
                });
        return out;
    }

    public java.util.Set<String> relationTypeKeys(UUID wedding) {
        return new java.util.HashSet<>(jdbc.sql("SELECT lower(name) FROM guest.relation_type WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query(String.class)
                .list());
    }

    // ---- guests' relations ------------------------------------------------------------------------

    /**
     * L4 {@code FOR NO KEY UPDATE}, ascending id, each guest with its own household's predicate
     * (bulkSetRelations, after L3 on the households). Returns the ids locked with whether each is
     * anonymized; a missing one moved or was deleted.
     */
    public Map<UUID, Boolean> lockGuestsForEdit(UUID wedding, Map<UUID, UUID> householdByGuest) {
        UUID[] guests = householdByGuest.keySet().stream().sorted().toArray(UUID[]::new);
        UUID[] households = java.util.Arrays.stream(guests).map(householdByGuest::get).toArray(UUID[]::new);
        Map<UUID, Boolean> out = new java.util.LinkedHashMap<>();
        jdbc.sql("""
                SELECT g.id, g.anonymized_at IS NOT NULL FROM guest.guest g
                  JOIN unnest(:guests, :households) AS x(guest_id, household_id)
                    ON x.guest_id = g.id AND x.household_id = g.household_id
                 WHERE g.wedding_id = :wedding
                 ORDER BY g.id FOR NO KEY UPDATE OF g
                """)
                .param("wedding", wedding)
                .param("guests", guests)
                .param("households", households)
                .query(rs -> {
                    out.put(rs.getObject(1, UUID.class), rs.getBoolean(2));
                });
        return out;
    }

    /**
     * bulkSetRelations (D-116): sets the chosen parts on every listed guest (the caller holds their
     * L4); only guests whose values change get a new version. Returns the guests changed.
     */
    public List<UUID> setRelations(UUID wedding, Collection<UUID> guests, boolean setSide, boolean setRelation,
                                   boolean setCloseness, GuestRelations values, Instant now) {
        return jdbc.sql("""
                WITH target AS (
                  SELECT g.id,
                         CASE WHEN :setSide THEN CAST(:side AS text) ELSE g.side END AS side,
                         CASE WHEN :setRelation THEN CAST(:relation AS text) ELSE g.relation END AS relation,
                         CASE WHEN :setRelation THEN CAST(:type AS uuid) ELSE g.relation_type_id END AS relation_type_id,
                         CASE WHEN :setCloseness THEN CAST(:closeness AS text) ELSE g.closeness END AS closeness
                    FROM guest.guest g
                   WHERE g.wedding_id = :wedding AND g.id = ANY (:ids)
                )
                UPDATE guest.guest g
                   SET side = t.side, relation = t.relation, relation_type_id = t.relation_type_id,
                       closeness = t.closeness, version = g.version + 1, updated_at = :now
                  FROM target t
                 WHERE g.wedding_id = :wedding AND g.id = t.id
                   AND (g.side, g.relation, g.relation_type_id, g.closeness)
                       IS DISTINCT FROM (t.side, t.relation, t.relation_type_id, t.closeness)
                RETURNING g.id
                """)
                .param("setSide", setSide)
                .param("side", values.side() == null ? null : values.side().name())
                .param("setRelation", setRelation)
                .param("relation", values.relation() == null ? null : values.relation().name())
                .param("type", values.relationTypeId())
                .param("setCloseness", setCloseness)
                .param("closeness", values.closeness() == null ? null : values.closeness().name())
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("ids", guests.stream().sorted().toArray(UUID[]::new))
                .query(UUID.class)
                .list();
    }

    // ---- links ------------------------------------------------------------------------------------

    /** A link with both guests' names (members see names anyway; never logged). */
    public record LinkRow(UUID id, UUID guestAId, String guestAName, UUID guestBId, String guestBName, String label,
                          long version, Instant createdAt) {

        @Override
        public String toString() {
            return "LinkRow[id=" + id + "]";
        }
    }

    private static final String LINKS = """
            SELECT l.id, l.guest_a_id, concat_ws(' ', a.first_name, a.last_name),
                   l.guest_b_id, concat_ws(' ', b.first_name, b.last_name), l.label, l.version, l.created_at
              FROM guest.guest_link l
              JOIN guest.guest a ON a.wedding_id = l.wedding_id AND a.id = l.guest_a_id
              JOIN guest.guest b ON b.wedding_id = l.wedding_id AND b.id = l.guest_b_id
             WHERE l.wedding_id = :wedding
            """;

    /** The wedding's links, or one guest's ({@code guest} non-null), by creation then id. */
    public List<LinkRow> links(UUID wedding, UUID guest) {
        return jdbc.sql(LINKS + " AND (CAST(:guest AS uuid) IS NULL OR :guest IN (l.guest_a_id, l.guest_b_id))"
                        + " ORDER BY l.created_at, l.id")
                .param("wedding", wedding)
                .param("guest", guest)
                .query((rs, n) -> linkRow(rs))
                .list();
    }

    public Optional<LinkRow> link(UUID wedding, UUID link) {
        return jdbc.sql(LINKS + " AND l.id = :link")
                .param("wedding", wedding)
                .param("link", link)
                .query((rs, n) -> linkRow(rs))
                .optional();
    }

    public int countLinks(UUID wedding) {
        return jdbc.sql("SELECT count(*) FROM guest.guest_link WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query(Integer.class)
                .single();
    }

    /** {@code FOR KEY SHARE} on the guests in ascending id (L4 order): they exist until the link is inserted. */
    public List<UUID> keyShareGuests(UUID wedding, Collection<UUID> guests) {
        return jdbc.sql("""
                SELECT id FROM guest.guest WHERE wedding_id = :wedding AND id = ANY (:ids)
                 ORDER BY id FOR KEY SHARE
                """)
                .param("wedding", wedding)
                .param("ids", guests.stream().sorted().toArray(UUID[]::new))
                .query(UUID.class)
                .list();
    }

    /** The pair is stored once, lower id first ({@code ck_guest_link_order}). */
    public void insertLink(UUID id, UUID wedding, UUID a, UUID b, String label, Instant now) {
        UUID first = a.compareTo(b) < 0 ? a : b;
        UUID second = first == a ? b : a;
        jdbc.sql("""
                INSERT INTO guest.guest_link (id, wedding_id, guest_a_id, guest_b_id, label, created_at, updated_at)
                VALUES (:id, :wedding, :a, :b, :label, :now, :now)
                """)
                .param("id", id)
                .param("wedding", wedding)
                .param("a", first)
                .param("b", second)
                .param("label", label)
                .param("now", utc(now))
                .update();
    }

    /** Optimistic label edit: 0 rows = gone or another version (the caller tells which). */
    public int updateLinkLabel(UUID wedding, UUID link, String label, long version, Instant now) {
        return jdbc.sql("""
                UPDATE guest.guest_link SET label = :label, version = version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND id = :link AND version = :version
                """)
                .param("label", label)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("link", link)
                .param("version", version)
                .update();
    }

    public int deleteLink(UUID wedding, UUID link) {
        return jdbc.sql("DELETE FROM guest.guest_link WHERE wedding_id = :wedding AND id = :link")
                .param("wedding", wedding)
                .param("link", link)
                .update();
    }

    /** The links among the listed guests (both ends listed), for seating (D-116 d). */
    public List<UUID[]> linksAmong(UUID wedding, Collection<UUID> guests) {
        if (guests.isEmpty()) {
            return List.of();
        }
        UUID[] ids = guests.stream().sorted().toArray(UUID[]::new);
        return jdbc.sql("""
                SELECT guest_a_id, guest_b_id FROM guest.guest_link
                 WHERE wedding_id = :wedding AND guest_a_id = ANY (:ids) AND guest_b_id = ANY (:ids)
                 ORDER BY guest_a_id, guest_b_id
                """)
                .param("wedding", wedding)
                .param("ids", ids)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)})
                .list();
    }

    // ---- mapping ----------------------------------------------------------------------------------

    private static RelationTypeRow typeRow(ResultSet rs) throws SQLException {
        return new RelationTypeRow(rs.getObject(1, UUID.class), rs.getString(2),
                RelationCategory.valueOf(rs.getString(3)), rs.getLong(4), rs.getInt(5));
    }

    private static LinkRow linkRow(ResultSet rs) throws SQLException {
        return new LinkRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), rs.getLong(7),
                rs.getObject(8, OffsetDateTime.class).toInstant());
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
