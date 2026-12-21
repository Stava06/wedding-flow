package com.weddingflow.guest.internal.persistence;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.GuestQueries;
import com.weddingflow.guest.GuestSide;
import com.weddingflow.guest.RelationCategory;

/**
 * Every hand-written statement of the {@code guest} schema (LLD §1.2): lists and searches, the
 * lock-protocol statements (L3 household, L4 guest; CONCURRENCY §0.2, §7, §13; LLD §6.6), tag
 * links, bulk operations, erasure, retention and wedding deletion. Constant SQL with bind
 * parameters only (TENANCY §3.5): optional filters are empty arrays or empty strings, never
 * concatenated text, and the sort is one of a fixed set of statements. Only {@code guest.*} is
 * referenced (LLD §11.2 R6). Every statement is scoped by {@code wedding_id} (US-02).
 */
@Repository
public class GuestSql {

    private final JdbcClient jdbc;

    GuestSql(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---- households -----------------------------------------------------------------------------

    public record HouseholdRow(UUID id, String displayName, String contactEmail, String contactPhone,
                               int plusOneAllowance, String notes, boolean anonymized, long version,
                               Instant createdAt, Instant updatedAt, int memberCount) {
    }

    public enum HouseholdSort { DISPLAY_NAME_ASC, DISPLAY_NAME_DESC, CREATED_AT_ASC, CREATED_AT_DESC }

    private static final String HOUSEHOLD_SELECT = """
            SELECT h.id, h.display_name, h.contact_email, h.contact_phone, h.plus_one_allowance, h.notes,
                   h.anonymized_at, h.version, h.created_at, h.updated_at,
                   (SELECT count(*) FROM guest.guest g
                     WHERE g.wedding_id = h.wedding_id AND g.household_id = h.id
                       AND g.anonymized_at IS NULL) AS member_count
              FROM guest.household h
             WHERE h.wedding_id = :wedding
               AND (NOT :restrict OR h.id = ANY (:ids))
            """;
    private static final String HOUSEHOLD_COUNT = """
            SELECT count(*) FROM guest.household h
             WHERE h.wedding_id = :wedding
               AND (NOT :restrict OR h.id = ANY (:ids))
            """;
    private static final String PAGE = " LIMIT :limit OFFSET :offset";

    /**
     * One page of households (listHouseholds, searchHouseholds). {@code restrictTo} empty = all;
     * otherwise only those ids (the name search's matches).
     */
    public List<HouseholdRow> households(UUID wedding, Optional<Set<UUID>> restrictTo, HouseholdSort sort,
                                         int limit, long offset) {
        String sql = switch (sort) {
            case DISPLAY_NAME_ASC -> HOUSEHOLD_SELECT + " ORDER BY lower(h.display_name) ASC, h.id ASC" + PAGE;
            case DISPLAY_NAME_DESC -> HOUSEHOLD_SELECT + " ORDER BY lower(h.display_name) DESC, h.id ASC" + PAGE;
            case CREATED_AT_ASC -> HOUSEHOLD_SELECT + " ORDER BY h.created_at ASC, h.id ASC" + PAGE;
            case CREATED_AT_DESC -> HOUSEHOLD_SELECT + " ORDER BY h.created_at DESC, h.id ASC" + PAGE;
        };
        return jdbc.sql(sql)
                .param("wedding", wedding)
                .param("restrict", restrictTo.isPresent())
                .param("ids", ids(restrictTo.orElse(Set.of())))
                .param("limit", limit)
                .param("offset", offset)
                .query((rs, row) -> householdRow(rs))
                .list();
    }

    public long countHouseholds(UUID wedding, Optional<Set<UUID>> restrictTo) {
        return jdbc.sql(HOUSEHOLD_COUNT)
                .param("wedding", wedding)
                .param("restrict", restrictTo.isPresent())
                .param("ids", ids(restrictTo.orElse(Set.of())))
                .query(Long.class)
                .single();
    }

    public Optional<HouseholdRow> household(UUID wedding, UUID household) {
        return jdbc.sql(HOUSEHOLD_SELECT + " AND h.id = :household")
                .param("wedding", wedding)
                .param("restrict", false)
                .param("ids", new UUID[0])
                .param("household", household)
                .query((rs, row) -> householdRow(rs))
                .optional();
    }

    /**
     * {@code GuestQueries.householdSummaries} (G-5, invitation list): one row per household. The
     * member count leaves out erased (anonymized) members (D-84), like {@link HouseholdRow}'s.
     */
    public record HouseholdSummaryRow(UUID id, String displayName, boolean hasContactEmail, int memberCount) {
    }

    private static final String HOUSEHOLD_SUMMARY_SELECT = """
            SELECT h.id, h.display_name, h.contact_email IS NOT NULL AS has_email,
                   (SELECT count(*) FROM guest.guest g
                     WHERE g.wedding_id = h.wedding_id AND g.household_id = h.id
                       AND g.anonymized_at IS NULL) AS member_count
              FROM guest.household h
             WHERE h.wedding_id = :wedding
            """;

    public List<HouseholdSummaryRow> householdSummaries(UUID wedding) {
        return jdbc.sql(HOUSEHOLD_SUMMARY_SELECT)
                .param("wedding", wedding)
                .query(GuestSql::householdSummary)
                .list();
    }

    /** {@code GuestQueries.householdSummary}: one household's row, e.g. to show one invitation. */
    public Optional<HouseholdSummaryRow> householdSummary(UUID wedding, UUID household) {
        return jdbc.sql(HOUSEHOLD_SUMMARY_SELECT + "   AND h.id = :household\n")
                .param("wedding", wedding)
                .param("household", household)
                .query(GuestSql::householdSummary)
                .optional();
    }

    private static HouseholdSummaryRow householdSummary(ResultSet rs, int rowNum) throws SQLException {
        return new HouseholdSummaryRow(rs.getObject("id", UUID.class), rs.getString("display_name"),
                rs.getBoolean("has_email"), rs.getInt("member_count"));
    }

    /** {@code GuestQueries.contactsOf}: the households' display names and contact emails, unlocked. */
    public record HouseholdContactRow(UUID id, String displayName, String contactEmail) {

        @Override
        public String toString() {
            return "HouseholdContactRow[id=" + id + "]";
        }
    }

    public List<HouseholdContactRow> householdContacts(UUID wedding, Collection<UUID> households) {
        return jdbc.sql("""
                SELECT id, display_name, contact_email FROM guest.household
                 WHERE wedding_id = :wedding AND id = ANY (:ids)
                """)
                .param("wedding", wedding)
                .param("ids", ids(households))
                .query((rs, n) -> new HouseholdContactRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)))
                .list();
    }

    /** Every household's id and display name, for the name search (matched in Java, NormalizedKeys). */
    public Map<UUID, String> householdNames(UUID wedding) {
        Map<UUID, String> names = new LinkedHashMap<>();
        jdbc.sql("SELECT id, display_name FROM guest.household WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .query(rs -> {
                    names.put(rs.getObject(1, UUID.class), rs.getString(2));
                });
        return names;
    }

    public boolean householdExists(UUID wedding, UUID household) {
        return jdbc.sql("SELECT count(*) FROM guest.household WHERE wedding_id = :wedding AND id = :household")
                .param("wedding", wedding)
                .param("household", household)
                .query(Long.class)
                .single() > 0;
    }

    /** L3 {@code FOR NO KEY UPDATE}: household edits and guest deletion (CONCURRENCY §5 test e, §7). */
    public boolean lockHousehold(UUID wedding, UUID household) {
        return jdbc.sql("SELECT 1 FROM guest.household WHERE wedding_id = :wedding AND id = :household FOR NO KEY UPDATE")
                .param("wedding", wedding)
                .param("household", household)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    /**
     * L3 {@code FOR NO KEY UPDATE} on a household that is about to receive a guest
     * ({@code createGuest}, the target of {@code moveGuests}): empty when it doesn't exist,
     * otherwise whether it is anonymized. The lock serializes the add with an erasure that may
     * anonymize the household once no un-erased member is left (D-78): the FK check's
     * {@code FOR KEY SHARE} alone wouldn't conflict with the erasure's lock.
     */
    public Optional<Boolean> lockHouseholdForNewMember(UUID wedding, UUID household) {
        return jdbc.sql("""
                SELECT anonymized_at IS NOT NULL FROM guest.household
                 WHERE wedding_id = :wedding AND id = :household FOR NO KEY UPDATE
                """)
                .param("wedding", wedding)
                .param("household", household)
                .query(Boolean.class)
                .optional();
    }

    /**
     * L3 {@code FOR UPDATE}: household deletion. Taken at the strength the {@code DELETE} needs, so
     * the lock is never upgraded later (an upgrade could deadlock with a concurrent guest insert's
     * {@code FOR KEY SHARE} from its FK check).
     */
    public boolean lockHouseholdForDeletion(UUID wedding, UUID household) {
        return jdbc.sql("SELECT 1 FROM guest.household WHERE wedding_id = :wedding AND id = :household FOR UPDATE")
                .param("wedding", wedding)
                .param("household", household)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    /** L3 on several households, ascending id (bulk guest deletion, CONCURRENCY §7). Returns the ids locked. */
    public List<UUID> lockHouseholds(UUID wedding, Collection<UUID> households) {
        return jdbc.sql("""
                SELECT id FROM guest.household WHERE wedding_id = :wedding AND id = ANY (:ids)
                 ORDER BY id FOR NO KEY UPDATE
                """)
                .param("wedding", wedding)
                .param("ids", ids(households))
                .query(UUID.class)
                .list();
    }

    /** The household pool's plus-ones (D-106: those not brought by a member). */
    public int countPlusOnes(UUID wedding, UUID household) {
        return jdbc.sql("""
                SELECT count(*) FROM guest.guest
                 WHERE wedding_id = :wedding AND household_id = :household AND origin = 'PLUS_ONE'
                   AND brought_by_guest_id IS NULL
                """)
                .param("wedding", wedding)
                .param("household", household)
                .query(Integer.class)
                .single();
    }

    /** D-106: the plus-ones this member brought (any state, erased ones included: they keep their slot). */
    public int countPlusOnesOf(UUID wedding, UUID bringer) {
        return jdbc.sql("""
                SELECT count(*) FROM guest.guest
                 WHERE wedding_id = :wedding AND brought_by_guest_id = :bringer
                """)
                .param("wedding", wedding)
                .param("bringer", bringer)
                .query(Integer.class)
                .single();
    }

    /**
     * D-106: the plus-ones brought by any of the given members, with their household (unlocked;
     * a move re-reads them under L3, CONCURRENCY §7).
     */
    public Map<UUID, UUID> plusOnesOf(UUID wedding, Collection<UUID> bringers) {
        Map<UUID, UUID> out = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT id, household_id FROM guest.guest
                 WHERE wedding_id = :wedding AND brought_by_guest_id = ANY (:bringers) ORDER BY id
                """)
                .param("wedding", wedding)
                .param("bringers", ids(bringers))
                .query(rs -> {
                    out.put(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class));
                });
        return out;
    }

    /**
     * D-106 (as D-38): before a bringer is deleted, the plus-ones it brought and that aren't deleted
     * with it stay in the household as {@code MANUAL} guests, no longer anybody's plus-one. The
     * caller holds the household's L3 (no plus-one can be added) and the bringers' L4.
     */
    public int detachPlusOnes(UUID wedding, Collection<UUID> bringers, Instant now) {
        return jdbc.sql("""
                UPDATE guest.guest
                   SET origin = 'MANUAL', brought_by_guest_id = NULL, version = version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND brought_by_guest_id = ANY (:bringers) AND id <> ALL (:bringers)
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("bringers", ids(bringers))
                .update();
    }

    public int countMembers(UUID wedding, UUID household) {
        return jdbc.sql("SELECT count(*) FROM guest.guest WHERE wedding_id = :wedding AND household_id = :household")
                .param("wedding", wedding)
                .param("household", household)
                .query(Integer.class)
                .single();
    }

    /** Members not yet erased or anonymized (D-78: the household is anonymized once this is 0). */
    public int countUnerasedMembers(UUID wedding, UUID household) {
        return jdbc.sql("""
                SELECT count(*) FROM guest.guest
                 WHERE wedding_id = :wedding AND household_id = :household AND anonymized_at IS NULL
                """)
                .param("wedding", wedding)
                .param("household", household)
                .query(Integer.class)
                .single();
    }

    /**
     * D-80: the households, ascending, that deleting {@code deleted} would leave with no un-erased
     * member although they have (or had, among {@code deleted}) an erased one, and that aren't
     * anonymized yet. A household emptied of live members only is left alone. Read once unlocked,
     * to choose the invitations to lock first (L2), and again under L3 as the decision.
     */
    public List<UUID> householdsLeftWithOnlyErasedMembers(UUID wedding, Collection<UUID> households,
                                                          Collection<UUID> deleted) {
        return jdbc.sql("""
                SELECT h.id FROM guest.household h
                 WHERE h.wedding_id = :wedding AND h.id = ANY (:households) AND h.anonymized_at IS NULL
                   AND EXISTS (SELECT 1 FROM guest.guest g
                                WHERE g.wedding_id = h.wedding_id AND g.household_id = h.id
                                  AND g.anonymized_at IS NOT NULL)
                   AND NOT EXISTS (SELECT 1 FROM guest.guest g
                                    WHERE g.wedding_id = h.wedding_id AND g.household_id = h.id
                                      AND g.anonymized_at IS NULL AND g.id <> ALL (:deleted))
                 ORDER BY h.id
                """)
                .param("wedding", wedding)
                .param("households", ids(households))
                .param("deleted", ids(deleted))
                .query(UUID.class)
                .list();
    }

    public int deleteHousehold(UUID wedding, UUID household) {
        return jdbc.sql("DELETE FROM guest.household WHERE wedding_id = :wedding AND id = :household")
                .param("wedding", wedding)
                .param("household", household)
                .update();
    }

    // ---- guests ---------------------------------------------------------------------------------

    /**
     * {@code plusOneAllowance}, {@code broughtByGuestId} and {@code broughtByName} (the bringer's
     * full name, "Dana Levi" for "Dana Levi +1") are D-106's; the name is {@code null} without a
     * bringer. D-116: {@code relation} is the effective category (the built-in relation, or the
     * relation type's category); {@code relationTypeId} and {@code relationTypeName} are the
     * owner-defined type, if any.
     */
    public record GuestRow(UUID id, UUID householdId, String householdName, String firstName, String lastName,
                           AgeGroup ageGroup, boolean needsSeat, String email, String phone, String notes,
                           GuestOrigin origin, boolean anonymized, long version, Instant createdAt,
                           Instant updatedAt, int plusOneAllowance, UUID broughtByGuestId, String broughtByName,
                           GuestSide side, RelationCategory relation, UUID relationTypeId, String relationTypeName,
                           Closeness closeness) {
    }

    public enum GuestSort {
        LAST_NAME_ASC, LAST_NAME_DESC, FIRST_NAME_ASC, FIRST_NAME_DESC,
        HOUSEHOLD_NAME_ASC, HOUSEHOLD_NAME_DESC, CREATED_AT_ASC, CREATED_AT_DESC
    }

    /**
     * The guest list's filters (API.md §B4); empty arrays and an empty {@code q} mean "no filter".
     * D-116: {@code sides} and {@code relations} hold enum names or {@code NONE} (not set);
     * {@code relations} match the effective category.
     */
    public record GuestFilter(Set<UUID> households, Set<UUID> tags, Set<AgeGroup> ageGroups,
                              Set<GuestOrigin> origins, String nameKeyPart, boolean restrict,
                              Set<UUID> include, Set<UUID> exclude, Set<String> sides, Set<String> relations,
                              Set<UUID> relationTypes) {
    }

    private static final String GUEST_COLUMNS = """
            SELECT g.id, g.household_id, h.display_name AS household_name, g.first_name, g.last_name, g.age_group,
                   g.needs_seat, g.email, g.phone, g.notes, g.origin, g.anonymized_at, g.version, g.created_at,
                   g.updated_at, g.plus_one_allowance, g.brought_by_guest_id,
                   CASE WHEN b.id IS NOT NULL THEN concat_ws(' ', b.first_name, b.last_name) END AS brought_by_name,
                   g.side, coalesce(g.relation, rt.category) AS relation, g.relation_type_id,
                   rt.name AS relation_type_name, g.closeness
            """;
    private static final String GUEST_FROM = """
              FROM guest.guest g
              JOIN guest.household h ON h.wedding_id = g.wedding_id AND h.id = g.household_id
              LEFT JOIN guest.guest b ON b.wedding_id = g.wedding_id AND b.id = g.brought_by_guest_id
              LEFT JOIN guest.relation_type rt ON rt.wedding_id = g.wedding_id AND rt.id = g.relation_type_id
             WHERE g.wedding_id = :wedding
            """;
    private static final String GUEST_FILTER = """
               AND (cardinality(:households) = 0 OR g.household_id = ANY (:households))
               AND (cardinality(:tags) = 0 OR EXISTS (
                     SELECT 1 FROM guest.guest_tag gt
                      WHERE gt.wedding_id = g.wedding_id AND gt.guest_id = g.id AND gt.tag_id = ANY (:tags)))
               AND (cardinality(:ages) = 0 OR g.age_group = ANY (:ages))
               AND (cardinality(:origins) = 0 OR g.origin = ANY (:origins))
               AND (:q = '' OR strpos(g.name_key, :q) > 0)
               AND (NOT :restrict OR g.id = ANY (:include))
               AND g.id <> ALL (:exclude)
               AND (cardinality(:sides) = 0 OR coalesce(g.side, 'NONE') = ANY (:sides))
               AND (cardinality(:relations) = 0 OR coalesce(g.relation, rt.category, 'NONE') = ANY (:relations))
               AND (cardinality(:relationTypes) = 0 OR g.relation_type_id = ANY (:relationTypes))
            """;
    private static final String GUEST_LIST = GUEST_COLUMNS + GUEST_FROM + GUEST_FILTER;

    /** One page of the guest list (listGuests, searchGuests; GST-3). */
    public List<GuestRow> guests(UUID wedding, GuestFilter filter, GuestSort sort, int limit, long offset) {
        String sql = switch (sort) {
            case LAST_NAME_ASC -> GUEST_LIST
                    + " ORDER BY lower(g.last_name) ASC NULLS LAST, lower(g.first_name) ASC, g.id ASC" + PAGE;
            case LAST_NAME_DESC -> GUEST_LIST
                    + " ORDER BY lower(g.last_name) DESC NULLS LAST, lower(g.first_name) DESC, g.id ASC" + PAGE;
            case FIRST_NAME_ASC -> GUEST_LIST
                    + " ORDER BY lower(g.first_name) ASC, lower(g.last_name) ASC NULLS LAST, g.id ASC" + PAGE;
            case FIRST_NAME_DESC -> GUEST_LIST
                    + " ORDER BY lower(g.first_name) DESC, lower(g.last_name) DESC NULLS LAST, g.id ASC" + PAGE;
            case HOUSEHOLD_NAME_ASC -> GUEST_LIST + " ORDER BY lower(h.display_name) ASC, h.id ASC,"
                    + " lower(g.last_name) ASC NULLS LAST, lower(g.first_name) ASC, g.id ASC" + PAGE;
            case HOUSEHOLD_NAME_DESC -> GUEST_LIST + " ORDER BY lower(h.display_name) DESC, h.id ASC,"
                    + " lower(g.last_name) ASC NULLS LAST, lower(g.first_name) ASC, g.id ASC" + PAGE;
            case CREATED_AT_ASC -> GUEST_LIST + " ORDER BY g.created_at ASC, g.id ASC" + PAGE;
            case CREATED_AT_DESC -> GUEST_LIST + " ORDER BY g.created_at DESC, g.id ASC" + PAGE;
        };
        return bindFilter(jdbc.sql(sql), wedding, filter)
                .param("limit", limit)
                .param("offset", offset)
                .query((rs, row) -> guestRow(rs))
                .list();
    }

    public long countGuests(UUID wedding, GuestFilter filter) {
        return bindFilter(jdbc.sql("SELECT count(*)" + GUEST_FROM + GUEST_FILTER), wedding, filter)
                .query(Long.class)
                .single();
    }

    private static JdbcClient.StatementSpec bindFilter(JdbcClient.StatementSpec spec, UUID wedding, GuestFilter f) {
        return spec.param("wedding", wedding)
                .param("households", ids(f.households()))
                .param("tags", ids(f.tags()))
                .param("ages", f.ageGroups().stream().map(Enum::name).sorted().toArray(String[]::new))
                .param("origins", f.origins().stream().map(Enum::name).sorted().toArray(String[]::new))
                .param("q", f.nameKeyPart())
                .param("restrict", f.restrict())
                .param("include", ids(f.include()))
                .param("exclude", ids(f.exclude()))
                .param("sides", f.sides().stream().sorted().toArray(String[]::new))
                .param("relations", f.relations().stream().sorted().toArray(String[]::new))
                .param("relationTypes", ids(f.relationTypes()));
    }

    /** Guests by id, in ascending id order (responses after a write; members of a household). */
    public List<GuestRow> guestsById(UUID wedding, Collection<UUID> guests) {
        return jdbc.sql(GUEST_COLUMNS + GUEST_FROM + " AND g.id = ANY (:ids) ORDER BY g.id")
                .param("wedding", wedding)
                .param("ids", ids(guests))
                .query((rs, row) -> guestRow(rs))
                .list();
    }

    /** The members of a household, by last name, first name, id. */
    public List<GuestRow> members(UUID wedding, UUID household) {
        return jdbc.sql(GUEST_COLUMNS + GUEST_FROM
                        + " AND g.household_id = :household"
                        + " ORDER BY lower(g.last_name) ASC NULLS LAST, lower(g.first_name) ASC, g.id ASC")
                .param("wedding", wedding)
                .param("household", household)
                .query((rs, row) -> guestRow(rs))
                .list();
    }

    /**
     * How many members each of the households has now, erased members excluded (D-84), for the
     * guest list's {@code householdMemberCount} (D-112). Households without a live member are absent.
     */
    public Map<UUID, Integer> memberCounts(UUID wedding, Collection<UUID> households) {
        Map<UUID, Integer> out = new HashMap<>();
        if (households.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT household_id, count(*) FROM guest.guest
                 WHERE wedding_id = :wedding AND household_id = ANY (:households) AND anonymized_at IS NULL
                 GROUP BY household_id
                """)
                .param("wedding", wedding)
                .param("households", ids(households))
                .query(rs -> {
                    out.put(rs.getObject(1, UUID.class), rs.getInt(2));
                });
        return out;
    }

    /** D-106: the members of several households, by household, last name, first name, id. */
    public List<GuestRow> membersOf(UUID wedding, Collection<UUID> households) {
        return jdbc.sql(GUEST_COLUMNS + GUEST_FROM
                        + " AND g.household_id = ANY (:households)"
                        + " ORDER BY g.household_id, lower(g.last_name) ASC NULLS LAST, lower(g.first_name) ASC, g.id ASC")
                .param("wedding", wedding)
                .param("households", ids(households))
                .query((rs, row) -> guestRow(rs))
                .list();
    }

    /** The guest's current household, unlocked (CONCURRENCY §2 step 2, §7). */
    public Optional<UUID> householdOf(UUID wedding, UUID guest) {
        return jdbc.sql("SELECT household_id FROM guest.guest WHERE wedding_id = :wedding AND id = :guest")
                .param("wedding", wedding)
                .param("guest", guest)
                .query(UUID.class)
                .optional();
    }

    /** The current household of each of the guests that exist (unlocked). */
    public Map<UUID, UUID> householdsOf(UUID wedding, Collection<UUID> guests) {
        Map<UUID, UUID> out = new LinkedHashMap<>();
        jdbc.sql("SELECT id, household_id FROM guest.guest WHERE wedding_id = :wedding AND id = ANY (:ids) ORDER BY id")
                .param("wedding", wedding)
                .param("ids", ids(guests))
                .query(rs -> {
                    out.put(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class));
                });
        return out;
    }

    /**
     * L4 on a {@code PLUS_ONE} member of the given household (CONCURRENCY §7, the RSVP's plus-one
     * edits): {@code FOR UPDATE} for a removal, {@code FOR NO KEY UPDATE} for an edit. {@code false}
     * when the guest isn't (or no longer is) a plus-one of that household.
     */
    public boolean lockPlusOne(UUID wedding, UUID guest, UUID household, boolean forDelete) {
        return jdbc.sql(forDelete ? """
                        SELECT 1 FROM guest.guest
                         WHERE wedding_id = :wedding AND id = :guest AND household_id = :household AND origin = 'PLUS_ONE'
                           FOR UPDATE
                        """ : """
                        SELECT 1 FROM guest.guest
                         WHERE wedding_id = :wedding AND id = :guest AND household_id = :household AND origin = 'PLUS_ONE'
                           FOR NO KEY UPDATE
                        """)
                .param("wedding", wedding)
                .param("guest", guest)
                .param("household", household)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    /**
     * DSH-1: every guest of the wedding, and the listed (attending) ones by age group, in one scan
     * of the wedding's guests ({@code uq_guest_wedding_id_id}).
     */
    public GuestQueries.GuestCounts guestCounts(UUID wedding, Collection<UUID> attending) {
        return jdbc.sql("""
                SELECT count(*),
                       count(*) FILTER (WHERE id = ANY (:attending) AND age_group = 'ADULT'),
                       count(*) FILTER (WHERE id = ANY (:attending) AND age_group = 'CHILD'),
                       count(*) FILTER (WHERE id = ANY (:attending) AND age_group = 'INFANT')
                  FROM guest.guest WHERE wedding_id = :wedding
                """)
                .param("wedding", wedding)
                .param("attending", ids(attending))
                .query((rs, n) -> new GuestQueries.GuestCounts(rs.getInt(1), rs.getInt(2), rs.getInt(3),
                        rs.getInt(4)))
                .single();
    }

    /** The wedding's erased (anonymized) guests (D-84: they don't count as members). */
    public List<UUID> erasedGuestIds(UUID wedding) {
        return jdbc.sql("SELECT id FROM guest.guest WHERE wedding_id = :wedding AND anonymized_at IS NOT NULL")
                .param("wedding", wedding)
                .query(UUID.class)
                .list();
    }

    /** L4 {@code FOR NO KEY UPDATE}: a guest edit (CONCURRENCY §13). */
    public boolean lockGuest(UUID wedding, UUID guest) {
        return jdbc.sql("SELECT 1 FROM guest.guest WHERE wedding_id = :wedding AND id = :guest FOR NO KEY UPDATE")
                .param("wedding", wedding)
                .param("guest", guest)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    /**
     * L4 {@code FOR NO KEY UPDATE} with the household re-check: a guest edit after L3 on its
     * household (D-112). 0 rows while the guest exists = it moved in between.
     */
    public boolean lockGuestInHousehold(UUID wedding, UUID guest, UUID household) {
        return jdbc.sql("""
                SELECT 1 FROM guest.guest
                 WHERE wedding_id = :wedding AND id = :guest AND household_id = :household FOR NO KEY UPDATE
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .param("household", household)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    /**
     * L4 {@code FOR UPDATE} with the household re-check (CONCURRENCY §7): matches only if the guest
     * is still in {@code household}. 0 rows while the guest exists = it moved in between.
     */
    public boolean lockGuestForDeletion(UUID wedding, UUID guest, UUID household) {
        return jdbc.sql("""
                SELECT 1 FROM guest.guest
                 WHERE wedding_id = :wedding AND id = :guest AND household_id = :household FOR UPDATE
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .param("household", household)
                .query(Integer.class)
                .optional()
                .isPresent();
    }

    /**
     * L4 {@code FOR UPDATE}, ascending id, each guest with its own household's predicate (bulk
     * deletion, CONCURRENCY §7). Returns the ids locked; a missing one moved or was deleted.
     */
    public List<UUID> lockGuestsForDeletion(UUID wedding, Map<UUID, UUID> householdByGuest) {
        UUID[] guests = householdByGuest.keySet().toArray(UUID[]::new);
        UUID[] households = Arrays.stream(guests).map(householdByGuest::get).toArray(UUID[]::new);
        return jdbc.sql("""
                SELECT g.id FROM guest.guest g
                  JOIN unnest(:guests, :households) AS x(guest_id, household_id)
                    ON x.guest_id = g.id AND x.household_id = g.household_id
                 WHERE g.wedding_id = :wedding
                 ORDER BY g.id FOR UPDATE OF g
                """)
                .param("wedding", wedding)
                .param("guests", guests)
                .param("households", households)
                .query(UUID.class)
                .list();
    }

    /** L4 {@code FOR UPDATE} on every guest of a household, ascending id (household deletion, CONCURRENCY §7). */
    public List<UUID> lockMembersForDeletion(UUID wedding, UUID household) {
        return jdbc.sql("""
                SELECT id FROM guest.guest WHERE wedding_id = :wedding AND household_id = :household
                 ORDER BY id FOR UPDATE
                """)
                .param("wedding", wedding)
                .param("household", household)
                .query(UUID.class)
                .list();
    }

    public int deleteGuests(UUID wedding, Collection<UUID> guests) {
        return jdbc.sql("DELETE FROM guest.guest WHERE wedding_id = :wedding AND id = ANY (:ids)")
                .param("wedding", wedding)
                .param("ids", ids(guests))
                .update();
    }

    public record MoveCandidate(UUID id, UUID householdId, long version, boolean anonymized) {
    }

    /**
     * L4 {@code FOR UPDATE}, ascending id (moveGuests, LLD §6.6): the move changes
     * {@code household_id}, a column of an FK-usable unique index, so the update takes
     * {@code FOR UPDATE} anyway.
     */
    public List<MoveCandidate> lockGuestsForMove(UUID wedding, Collection<UUID> guests) {
        return jdbc.sql("""
                SELECT id, household_id, version, anonymized_at IS NOT NULL
                  FROM guest.guest WHERE wedding_id = :wedding AND id = ANY (:ids)
                 ORDER BY id FOR UPDATE
                """)
                .param("wedding", wedding)
                .param("ids", ids(guests))
                .query((rs, row) -> new MoveCandidate(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getLong(3), rs.getBoolean(4)))
                .list();
    }

    /**
     * GST-8, D-38: the guests join {@code target}; a moved plus-one becomes {@code MANUAL}, unless
     * its bringer moves in the same statement (D-106: a bringer's plus-ones move with it and stay
     * its plus-ones; the caller adds them to {@code guests}). One statement, so the bringer FK
     * ({@code fk_guest_brought_by}, checked at its end) holds.
     */
    public int moveGuests(UUID wedding, Collection<UUID> guests, UUID target, Instant now) {
        return jdbc.sql("""
                UPDATE guest.guest
                   SET household_id = :target,
                       origin = CASE WHEN origin = 'PLUS_ONE' AND (brought_by_guest_id IS NULL
                                                                OR brought_by_guest_id <> ALL (:ids))
                                     THEN 'MANUAL' ELSE origin END,
                       brought_by_guest_id = CASE WHEN brought_by_guest_id = ANY (:ids) THEN brought_by_guest_id END,
                       version = version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND id = ANY (:ids)
                """)
                .param("target", target)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("ids", ids(guests))
                .update();
    }

    /**
     * {@code FOR KEY SHARE}, ascending id: the existence check of a bulk tag edit, taken in L4
     * order so its link inserts' FK checks can't deadlock with a bulk deletion's {@code FOR UPDATE}.
     */
    public List<UUID> keyShareGuests(UUID wedding, Collection<UUID> guests) {
        return jdbc.sql("""
                SELECT id FROM guest.guest WHERE wedding_id = :wedding AND id = ANY (:ids)
                 ORDER BY id FOR KEY SHARE
                """)
                .param("wedding", wedding)
                .param("ids", ids(guests))
                .query(UUID.class)
                .list();
    }

    /** Bumps the version of guests whose tags changed in a bulk edit (they are part of the representation). */
    public int touchGuests(UUID wedding, Collection<UUID> guests, Instant now) {
        return jdbc.sql("""
                UPDATE guest.guest SET version = version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND id = ANY (:ids)
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("ids", ids(guests))
                .update();
    }

    // ---- tags -----------------------------------------------------------------------------------

    public record TagRef(UUID id, String name) {
    }

    public record TagRow(UUID id, String name, long version, int guestCount) {
    }

    /** listTags: every tag with its guest count, by name (≤ 200 per wedding). */
    public List<TagRow> tags(UUID wedding) {
        return jdbc.sql("""
                SELECT t.id, t.name, t.version,
                       (SELECT count(*) FROM guest.guest_tag gt WHERE gt.wedding_id = t.wedding_id AND gt.tag_id = t.id)
                  FROM guest.tag t
                 WHERE t.wedding_id = :wedding
                 ORDER BY lower(t.name), t.id
                """)
                .param("wedding", wedding)
                .query((rs, row) -> new TagRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3),
                        rs.getInt(4)))
                .list();
    }

    public Optional<TagRow> tag(UUID wedding, UUID tag) {
        return tags(wedding).stream().filter(t -> t.id().equals(tag)).findFirst();
    }

    /**
     * The given tags that exist in the wedding, {@code FOR KEY SHARE} in ascending id, so a
     * concurrent tag deletion can't remove one between this check and the link inserts.
     */
    public List<UUID> keyShareTags(UUID wedding, Collection<UUID> tags) {
        return jdbc.sql("SELECT id FROM guest.tag WHERE wedding_id = :wedding AND id = ANY (:ids) ORDER BY id FOR KEY SHARE")
                .param("wedding", wedding)
                .param("ids", ids(tags))
                .query(UUID.class)
                .list();
    }

    /** The tags of each guest, by name; guests without tags have no entry. */
    public Map<UUID, List<TagRef>> tagsOf(UUID wedding, Collection<UUID> guests) {
        Map<UUID, List<TagRef>> out = new LinkedHashMap<>();
        if (guests.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                SELECT gt.guest_id, t.id, t.name
                  FROM guest.guest_tag gt
                  JOIN guest.tag t ON t.wedding_id = gt.wedding_id AND t.id = gt.tag_id
                 WHERE gt.wedding_id = :wedding AND gt.guest_id = ANY (:ids)
                 ORDER BY lower(t.name), t.id
                """)
                .param("wedding", wedding)
                .param("ids", ids(guests))
                .query(rs -> {
                    out.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>())
                            .add(new TagRef(rs.getObject(2, UUID.class), rs.getString(3)));
                });
        return out;
    }

    /** Adds links; returns the guests that gained at least one tag. */
    public Set<UUID> addTags(UUID wedding, Collection<UUID> guests, Collection<UUID> tags) {
        if (guests.isEmpty() || tags.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.sql("""
                INSERT INTO guest.guest_tag (wedding_id, guest_id, tag_id)
                SELECT :wedding, g.id, t.id FROM unnest(:guests) AS g(id) CROSS JOIN unnest(:tags) AS t(id)
                ON CONFLICT DO NOTHING
                RETURNING guest_id
                """)
                .param("wedding", wedding)
                .param("guests", ids(guests))
                .param("tags", ids(tags))
                .query(UUID.class)
                .list());
    }

    /** Removes links; returns the guests that lost at least one tag. */
    public Set<UUID> removeTags(UUID wedding, Collection<UUID> guests, Collection<UUID> tags) {
        if (guests.isEmpty() || tags.isEmpty()) {
            return Set.of();
        }
        return Set.copyOf(jdbc.sql("""
                DELETE FROM guest.guest_tag
                 WHERE wedding_id = :wedding AND guest_id = ANY (:guests) AND tag_id = ANY (:tags)
                RETURNING guest_id
                """)
                .param("wedding", wedding)
                .param("guests", ids(guests))
                .param("tags", ids(tags))
                .query(UUID.class)
                .list());
    }

    /** Replaces one guest's tags with exactly {@code tags}; {@code true} when the set changed. */
    public boolean replaceTags(UUID wedding, UUID guest, Collection<UUID> tags) {
        int removed = jdbc.sql("""
                DELETE FROM guest.guest_tag
                 WHERE wedding_id = :wedding AND guest_id = :guest AND tag_id <> ALL (:tags)
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .param("tags", ids(tags))
                .update();
        return removed > 0 | !addTags(wedding, List.of(guest), tags).isEmpty();
    }

    public int deleteTag(UUID wedding, UUID tag) {
        return jdbc.sql("DELETE FROM guest.tag WHERE wedding_id = :wedding AND id = :tag")
                .param("wedding", wedding)
                .param("tag", tag)
                .update();
    }

    // ---- erasure (PRV-3) and retention (PRV-2) ----------------------------------------------------

    /**
     * PRV-3: the guest's PII replaced by placeholders, keys recomputed from them (DATABASE_DESIGN
     * §6). Idempotent: an already anonymized guest changes nothing.
     */
    public int eraseGuest(UUID wedding, UUID guest, Instant now) {
        return jdbc.sql("""
                UPDATE guest.guest
                   SET first_name = 'Guest', last_name = NULL, email = NULL, phone = NULL, notes = NULL,
                       name_key = 'guest', email_key = NULL, phone_key = NULL,
                       anonymized_at = :now, version = version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND id = :guest AND anonymized_at IS NULL
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("guest", guest)
                .update();
    }

    /** D-116: an erased guest's links go (their labels are couple-authored text about the person). */
    public int deleteLinksOf(UUID wedding, UUID guest) {
        return jdbc.sql("""
                DELETE FROM guest.guest_link
                 WHERE wedding_id = :wedding AND (guest_a_id = :guest OR guest_b_id = :guest)
                """)
                .param("wedding", wedding)
                .param("guest", guest)
                .update();
    }

    /** D-116, PRV-2 retention: every link of the wedding. */
    public int deleteAllLinks(UUID wedding) {
        return jdbc.sql("DELETE FROM guest.guest_link WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .update();
    }

    public int anonymizeHousehold(UUID wedding, UUID household, Instant now) {
        return jdbc.sql("""
                UPDATE guest.household
                   SET display_name = 'Household', contact_email = NULL, contact_phone = NULL, notes = NULL,
                       anonymized_at = :now, version = version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND id = :household AND anonymized_at IS NULL
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .param("household", household)
                .update();
    }

    /** PRV-2 retention (CONCURRENCY §11): every guest and household of the wedding; guarded, so a re-run changes 0 rows. */
    public int anonymizeAllGuests(UUID wedding, Instant now) {
        return jdbc.sql("""
                UPDATE guest.guest
                   SET first_name = 'Guest', last_name = NULL, email = NULL, phone = NULL, notes = NULL,
                       name_key = 'guest', email_key = NULL, phone_key = NULL,
                       anonymized_at = :now, version = version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND anonymized_at IS NULL
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .update();
    }

    public int anonymizeAllHouseholds(UUID wedding, Instant now) {
        return jdbc.sql("""
                UPDATE guest.household
                   SET display_name = 'Household', contact_email = NULL, contact_phone = NULL, notes = NULL,
                       anonymized_at = :now, version = version + 1, updated_at = :now
                 WHERE wedding_id = :wedding AND anonymized_at IS NULL
                """)
                .param("now", utc(now))
                .param("wedding", wedding)
                .update();
    }

    public int deleteImportBatches(UUID wedding) {
        return jdbc.sql("DELETE FROM guest.import_batch WHERE wedding_id = :wedding")
                .param("wedding", wedding)
                .update();
    }

    // ---- wedding deletion (LLD §4.2, §6.7) --------------------------------------------------------

    /**
     * Wedding deletion (LLD §4.2, §6.7): L3 then L4, each ascending id, {@code FOR UPDATE}, then
     * every row of the wedding in this schema. Runs when {@code WeddingDeleted} arrives, after
     * {@code invitation}'s L2 and before any end-phase action, so the deletion keeps the lock
     * hierarchy L1 → L2 → L3 → L4 → L5….
     */
    public void deleteWeddingRows(UUID wedding) {
        jdbc.sql("SELECT id FROM guest.household WHERE wedding_id = :wedding ORDER BY id FOR UPDATE")
                .param("wedding", wedding).query(UUID.class).list();
        jdbc.sql("SELECT id FROM guest.guest WHERE wedding_id = :wedding ORDER BY id FOR UPDATE")
                .param("wedding", wedding).query(UUID.class).list();
        jdbc.sql("DELETE FROM guest.guest WHERE wedding_id = :wedding").param("wedding", wedding).update();
        jdbc.sql("DELETE FROM guest.household WHERE wedding_id = :wedding").param("wedding", wedding).update();
        jdbc.sql("DELETE FROM guest.tag WHERE wedding_id = :wedding").param("wedding", wedding).update();
        jdbc.sql("DELETE FROM guest.relation_type WHERE wedding_id = :wedding").param("wedding", wedding).update();
        deleteImportBatches(wedding);
    }

    // ---- export (GST-7) ---------------------------------------------------------------------------

    public record ExportRow(UUID guestId, UUID householdId, String household, String firstName, String lastName,
                            AgeGroup ageGroup, boolean needsSeat, String email, String phone, List<String> tags,
                            String householdEmail, String householdPhone, int plusOneAllowance, String notes,
                            GuestOrigin origin, int guestPlusOneAllowance, String broughtByName, GuestSide side,
                            RelationCategory relation, String relationTypeName, Closeness closeness) {
    }

    public List<ExportRow> exportRows(UUID wedding) {
        return jdbc.sql("""
                SELECT g.id, g.household_id, h.display_name, g.first_name, g.last_name, g.age_group, g.needs_seat,
                       g.email, g.phone,
                       ARRAY(SELECT t.name FROM guest.guest_tag gt
                               JOIN guest.tag t ON t.wedding_id = gt.wedding_id AND t.id = gt.tag_id
                              WHERE gt.wedding_id = g.wedding_id AND gt.guest_id = g.id
                              ORDER BY lower(t.name), t.id) AS tags,
                       h.contact_email, h.contact_phone, h.plus_one_allowance, g.notes, g.origin,
                       g.plus_one_allowance AS guest_plus_one_allowance,
                       CASE WHEN b.id IS NOT NULL THEN concat_ws(' ', b.first_name, b.last_name) END AS brought_by_name,
                       g.side, g.relation, rt.name, g.closeness
                  FROM guest.guest g
                  JOIN guest.household h ON h.wedding_id = g.wedding_id AND h.id = g.household_id
                  LEFT JOIN guest.guest b ON b.wedding_id = g.wedding_id AND b.id = g.brought_by_guest_id
                  LEFT JOIN guest.relation_type rt ON rt.wedding_id = g.wedding_id AND rt.id = g.relation_type_id
                 WHERE g.wedding_id = :wedding
                 ORDER BY lower(h.display_name), h.id, lower(g.last_name) NULLS LAST, lower(g.first_name), g.id
                """)
                .param("wedding", wedding)
                .query((rs, row) -> new ExportRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getString(5), AgeGroup.valueOf(rs.getString(6)),
                        rs.getBoolean(7), rs.getString(8), rs.getString(9), strings(rs.getArray(10)),
                        rs.getString(11), rs.getString(12), rs.getInt(13), rs.getString(14),
                        GuestOrigin.valueOf(rs.getString(15)), rs.getInt(16), rs.getString(17),
                        enumOf(GuestSide.class, rs.getString(18)), enumOf(RelationCategory.class, rs.getString(19)),
                        rs.getString(20), enumOf(Closeness.class, rs.getString(21))))
                .list();
    }

    // ---- mapping ----------------------------------------------------------------------------------

    private static HouseholdRow householdRow(ResultSet rs) throws SQLException {
        return new HouseholdRow(rs.getObject("id", UUID.class), rs.getString("display_name"),
                rs.getString("contact_email"), rs.getString("contact_phone"), rs.getInt("plus_one_allowance"),
                rs.getString("notes"), rs.getObject("anonymized_at") != null, rs.getLong("version"),
                instant(rs, "created_at"), instant(rs, "updated_at"), rs.getInt("member_count"));
    }

    private static GuestRow guestRow(ResultSet rs) throws SQLException {
        return new GuestRow(rs.getObject("id", UUID.class), rs.getObject("household_id", UUID.class),
                rs.getString("household_name"), rs.getString("first_name"), rs.getString("last_name"),
                AgeGroup.valueOf(rs.getString("age_group")), rs.getBoolean("needs_seat"), rs.getString("email"),
                rs.getString("phone"), rs.getString("notes"), GuestOrigin.valueOf(rs.getString("origin")),
                rs.getObject("anonymized_at") != null, rs.getLong("version"), instant(rs, "created_at"),
                instant(rs, "updated_at"), rs.getInt("plus_one_allowance"), rs.getObject("brought_by_guest_id", UUID.class),
                rs.getString("brought_by_name"), enumOf(GuestSide.class, rs.getString("side")),
                enumOf(RelationCategory.class, rs.getString("relation")), rs.getObject("relation_type_id", UUID.class),
                rs.getString("relation_type_name"), enumOf(Closeness.class, rs.getString("closeness")));
    }

    static <E extends Enum<E>> E enumOf(Class<E> type, String value) {
        return value == null ? null : Enum.valueOf(type, value);
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, OffsetDateTime.class).toInstant();
    }

    /** Sorted, so statements that lock or insert row by row do it in ascending id order. */
    private static UUID[] ids(Collection<UUID> ids) {
        return ids.stream().sorted().toArray(UUID[]::new);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
