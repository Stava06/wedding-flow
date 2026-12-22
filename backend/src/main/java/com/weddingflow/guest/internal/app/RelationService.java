package com.weddingflow.guest.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.RelationCategory;
import com.weddingflow.guest.internal.app.Views.GuestView;
import com.weddingflow.guest.internal.domain.Fields;
import com.weddingflow.guest.internal.domain.GuestRelations;
import com.weddingflow.guest.internal.domain.RelationType;
import com.weddingflow.guest.internal.persistence.GuestRelationSql;
import com.weddingflow.guest.internal.persistence.GuestRelationSql.LinkRow;
import com.weddingflow.guest.internal.persistence.GuestRelationSql.RelationTypeRow;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.guest.internal.persistence.RelationTypeRepository;
import com.weddingflow.platform.tx.ConcurrentMoveDetected;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * Guest relations (D-116, API.md §B4a): owner-defined relation types, guest-to-guest links, and
 * the bulk set of side, relation and closeness ("apply to the whole family"). Lock order
 * (CONCURRENCY §7a): L1 for the per-wedding caps, then L3 households and L4 guests ascending,
 * then the type or link rows.
 */
@Service
public class RelationService {

    public static final int MAX_LINKS = 2000;
    public static final int LABEL_MAX = 50;

    private final WeddingAccess access;
    private final GuestRelationSql sql;
    private final GuestSql guestSql;
    private final RelationTypeRepository types;
    private final GuestRelating relating;
    private final GuestService guests;
    private final Clock clock;

    RelationService(WeddingAccess access, GuestRelationSql sql, GuestSql guestSql, RelationTypeRepository types,
                    GuestRelating relating, GuestService guests, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.guestSql = guestSql;
        this.types = types;
        this.relating = relating;
        this.guests = guests;
        this.clock = clock;
    }

    // ---- relation types -------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<RelationTypeRow> listTypes(WeddingId wedding) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        return sql.relationTypes(wedding.value());
    }

    /** At most {@value RelationType#MAX_PER_WEDDING} per wedding, counted under L1 (as tags). */
    @RetryOnTransientDbError
    @Transactional
    public RelationTypeRow createType(WeddingId wedding, String name, RelationCategory category) {
        access.requireUnderWeddingLock(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);         // L1
        String clean = validName(name);
        if (types.countInWedding(wedding.value()) >= RelationType.MAX_PER_WEDDING) {
            throw FieldErrors.single("", FieldErrorCode.LIMIT_REACHED,
                    "A wedding can have at most " + RelationType.MAX_PER_WEDDING + " relation types.");
        }
        UUID id = Ids.newId();
        types.saveAndFlush(RelationType.create(id, wedding.value(), clean,
                category == null ? RelationCategory.OTHER : category, clock.instant()));
        return sql.relationType(wedding.value(), id).orElseThrow(GuestProblems::notFound);
    }

    @RetryOnTransientDbError
    @Transactional
    public RelationTypeRow updateType(WeddingId wedding, UUID id, String name, RelationCategory category,
                                      long version) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        RelationType type = types.findInWedding(wedding.value(), id).orElseThrow(GuestProblems::notFound);
        GuestProblems.requireVersion(version, type.version());
        String newName = name == null ? type.name() : validName(name);
        if (type.update(newName, category == null ? type.category() : category, clock.instant())) {
            types.saveAndFlush(type);
        }
        return sql.relationType(wedding.value(), id).orElseThrow(GuestProblems::notFound);
    }

    /** Its guests keep the type's category as their built-in relation ({@link GuestRelationSql#deleteRelationType}). */
    @RetryOnTransientDbError
    @Transactional
    public void deleteType(WeddingId wedding, UUID id) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (sql.deleteRelationType(wedding.value(), id, clock.instant()) == 0) {
            throw GuestProblems.notFound();
        }
    }

    /**
     * 1–50 characters, no {@code ;} (as tag names, D-73), and not a built-in code: the CSV
     * {@code relation} column reads a built-in code first, so a type named "Family" could never be
     * imported (409 {@code name-taken}).
     */
    static String validName(String raw) {
        FieldErrors errors = new FieldErrors();
        String name = Fields.tagName(raw, "/name", errors);
        errors.throwIfAny();
        if (isBuiltIn(name)) {
            throw new DomainProblem(ProblemType.NAME_TAKEN, "That name is one of the built-in relations.",
                    Map.of("field", "name"));
        }
        return name;
    }

    static boolean isBuiltIn(String name) {
        for (RelationCategory c : RelationCategory.values()) {
            if (c.name().equals(name.strip().toUpperCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    // ---- bulk set -------------------------------------------------------------------------------

    /**
     * {@code bulkSetGuestRelations}: the given parts on every listed guest, all or nothing; an
     * unknown guest or type → 404, an erased guest → 409 {@code ANONYMIZED}. L3 on the guests'
     * households ascending, then L4 ascending with each household re-checked (as an edit, D-112);
     * a guest moved in between → retry. Versions move only for guests that changed.
     *
     * @return the listed guests after the change, ascending id
     */
    @RetryOnTransientDbError
    @Transactional
    public List<GuestView> bulkSet(WeddingId wedding, List<UUID> guestIds, boolean setSide, boolean setRelation,
                                   boolean setCloseness, GuestRelations values) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (guestIds == null || guestIds.isEmpty()) {
            throw FieldErrors.single("/guestIds", FieldErrorCode.TOO_FEW_ITEMS, "At least one id is required.");
        }
        if (guestIds.size() > GuestService.MAX_BULK) {
            throw FieldErrors.single("/guestIds", FieldErrorCode.TOO_MANY_ITEMS, "Too many ids.");
        }
        if (guestIds.contains(null)) {
            throw FieldErrors.single("/guestIds", FieldErrorCode.REQUIRED, "Ids must not be null.");
        }
        if (!setSide && !setRelation && !setCloseness) {
            throw FieldErrors.single("", FieldErrorCode.REQUIRED, "Set at least one of side, relation, closeness.");
        }
        Set<UUID> ids = new HashSet<>(guestIds);
        Map<UUID, UUID> householdOf = guestSql.householdsOf(wedding.value(), ids);
        if (householdOf.size() != ids.size()) {
            throw GuestProblems.notFound();
        }
        Set<UUID> households = new TreeSet<>(householdOf.values());
        if (guestSql.lockHouseholds(wedding.value(), households).size() != households.size()) {      // L3 asc
            throw new ConcurrentMoveDetected();
        }
        // D-122: the plus-ones the listed guests brought get the same parts. They are in their
        // bringer's household (L3 held, so the set is final) and are locked with the guests.
        Map<UUID, UUID> plusOnes = relating.plusOnesOf(wedding, ids);
        Map<UUID, UUID> toLock = new HashMap<>(householdOf);
        toLock.putAll(plusOnes);
        Map<UUID, Boolean> locked = sql.lockGuestsForEdit(wedding.value(), toLock);                 // L4 asc
        if (locked.size() != toLock.size()) {
            throw new ConcurrentMoveDetected();
        }
        if (ids.stream().anyMatch(locked::get)) {
            throw GuestProblems.anonymized();
        }
        relating.require(wedding, values);                                                         // type KEY SHARE
        Instant now = clock.instant();
        sql.setRelations(wedding.value(), ids, setSide, setRelation, setCloseness, values, now);
        List<UUID> followers = plusOnes.keySet().stream().filter(p -> !locked.get(p)).toList();     // erased: skipped
        relating.followHost(wedding, followers, new GuestRelating.Parts(setSide, setRelation, setCloseness), values,
                now);
        return ids.stream().sorted().map(id -> guests.view(wedding, id)).toList();
    }

    // ---- links ----------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public List<LinkRow> listLinks(WeddingId wedding, UUID guest) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        return sql.links(wedding.value(), guest);
    }

    /**
     * {@code createGuestLink}: symmetric (stored once), no self-link (400), both guests of this
     * wedding (else 404), one link per pair (409 {@code LINK_EXISTS}). Under L1 for the cap, then
     * {@code FOR KEY SHARE} on both guests ascending (L4 order), so neither is deleted before the
     * insert.
     */
    @RetryOnTransientDbError
    @Transactional
    public LinkRow createLink(WeddingId wedding, UUID a, UUID b, String label) {
        access.requireUnderWeddingLock(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);         // L1
        if (a.equals(b)) {
            throw FieldErrors.single("/guestBId", FieldErrorCode.DUPLICATE_VALUE, "A guest can't be linked to themselves.");
        }
        String clean = validLabel(label);
        if (sql.keyShareGuests(wedding.value(), List.of(a, b)).size() != 2) {
            throw GuestProblems.notFound();
        }
        if (sql.countLinks(wedding.value()) >= MAX_LINKS) {
            throw FieldErrors.single("", FieldErrorCode.LIMIT_REACHED,
                    "A wedding can have at most " + MAX_LINKS + " guest links.");
        }
        UUID id = Ids.newId();
        sql.insertLink(id, wedding.value(), a, b, clean, clock.instant());
        return sql.link(wedding.value(), id).orElseThrow(GuestProblems::notFound);
    }

    @RetryOnTransientDbError
    @Transactional
    public LinkRow updateLink(WeddingId wedding, UUID id, String label, long version, boolean keepLabel) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (keepLabel) {
            LinkRow current = sql.link(wedding.value(), id).orElseThrow(GuestProblems::notFound);
            GuestProblems.requireVersion(version, current.version());
            return current;
        }
        String clean = validLabel(label);
        if (sql.updateLinkLabel(wedding.value(), id, clean, version, clock.instant()) == 0) {
            LinkRow current = sql.link(wedding.value(), id).orElseThrow(GuestProblems::notFound);
            GuestProblems.requireVersion(version, current.version());
        }
        return sql.link(wedding.value(), id).orElseThrow(GuestProblems::notFound);
    }

    @RetryOnTransientDbError
    @Transactional
    public void deleteLink(WeddingId wedding, UUID id) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (sql.deleteLink(wedding.value(), id) == 0) {
            throw GuestProblems.notFound();
        }
    }

    /** Optional, 1–50 characters, single line; blank → none. */
    private static String validLabel(String raw) {
        FieldErrors errors = new FieldErrors();
        String label = Fields.optional(raw, "/label", LABEL_MAX, false, errors);
        errors.throwIfAny();
        return label;
    }
}
