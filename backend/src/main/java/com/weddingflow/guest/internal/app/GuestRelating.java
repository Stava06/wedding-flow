package com.weddingflow.guest.internal.app;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.internal.domain.GuestRelations;
import com.weddingflow.guest.internal.persistence.GuestRelationSql;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.guest.internal.persistence.GuestSql.GuestRow;
import com.weddingflow.shared.WeddingId;

/**
 * D-116: the relation-type check shared by the guest commands. D-122: a plus-one inherits its
 * host's side, relation (or relation type) and closeness, when it is created and whenever the
 * host's values change.
 */
@Component
class GuestRelating {

    private final GuestRelationSql sql;
    private final GuestSql guestSql;

    GuestRelating(GuestRelationSql sql, GuestSql guestSql) {
        this.sql = sql;
        this.guestSql = guestSql;
    }

    /**
     * The relation type, if any, must be one of this wedding's (else 404, US-02); it is held
     * {@code FOR KEY SHARE} until commit, so a concurrent {@code deleteRelationType} can't remove
     * it before the guest row referencing it is written (CONCURRENCY §7a).
     */
    GuestRelations require(WeddingId wedding, GuestRelations relations) {
        if (relations != null && relations.relationTypeId() != null) {
            keyShareType(wedding, relations.relationTypeId());
        }
        return checked(relations);
    }

    /**
     * {@link #require} for many guests at once: each distinct relation type is checked and held
     * {@code FOR KEY SHARE} once, in ascending id order, and the result holds, per element (nulls
     * kept), the value {@code require} would have returned for it.
     */
    List<GuestRelations> requireAll(WeddingId wedding, List<GuestRelations> relations) {
        SortedSet<UUID> types = new TreeSet<>();
        for (GuestRelations r : relations) {
            if (r != null && r.relationTypeId() != null) {
                types.add(r.relationTypeId());
            }
        }
        types.forEach(type -> keyShareType(wedding, type));
        List<GuestRelations> result = new ArrayList<>(relations.size());
        relations.forEach(r -> result.add(checked(r)));
        return result;
    }

    private void keyShareType(WeddingId wedding, UUID type) {
        if (sql.keyShareRelationType(wedding.value(), type).isEmpty()) {
            throw GuestProblems.notFound();
        }
    }

    /** The value a command writes once the type has been checked (today the input itself). */
    private static GuestRelations checked(GuestRelations relations) {
        return relations;
    }

    // ---- D-122: plus-ones follow their host --------------------------------------------------------

    /** Which parts of the relations a change writes: side, relation (with the type), closeness. */
    record Parts(boolean side, boolean relation, boolean closeness) {

        static Parts changed(GuestRelations before, GuestRelations after) {
            return new Parts(!Objects.equals(before.side(), after.side()),
                    !Objects.equals(before.relation(), after.relation())
                            || !Objects.equals(before.relationTypeId(), after.relationTypeId()),
                    !Objects.equals(before.closeness(), after.closeness()));
        }

        boolean any() {
            return side || relation || closeness;
        }
    }

    /**
     * D-122: the plus-ones the given guests brought, with their household (always the bringer's,
     * {@code fk_guest_brought_by}), the given guests themselves left out. Read under the
     * households' L3: no plus-one can then be added, removed or moved, so the set is final and the
     * caller can take every L4 at once in ascending id (CONCURRENCY §7a).
     */
    Map<UUID, UUID> plusOnesOf(WeddingId wedding, Collection<UUID> hosts) {
        Map<UUID, UUID> out = new TreeMap<>(guestSql.plusOnesOf(wedding.value(), hosts));
        out.keySet().removeAll(hosts);
        return out;
    }

    /**
     * L4 {@code FOR NO KEY UPDATE} on the given guests in ascending id, each re-checked in its
     * household; returns the guests found, with whether each is erased.
     */
    Map<UUID, Boolean> lockForEdit(WeddingId wedding, Map<UUID, UUID> householdByGuest) {
        return sql.lockGuestsForEdit(wedding.value(), householdByGuest);
    }

    /**
     * D-122: writes the host's new values for the given parts to its plus-ones (the caller holds
     * their L4; erased ones are left out by the caller). Only rows that change get a new version.
     * {@code values} went through {@link #require} already (its type is {@code KEY SHARE}d).
     */
    void followHost(WeddingId wedding, Collection<UUID> plusOnes, Parts parts, GuestRelations values, Instant now) {
        if (!plusOnes.isEmpty() && parts.any()) {
            sql.setRelations(wedding.value(), plusOnes, parts.side(), parts.relation(), parts.closeness(), values, now);
        }
    }

    /**
     * D-122: what a new plus-one starts with. Brought by a member: that member's values. From the
     * household's pool: the values every un-erased adult of the household who isn't a plus-one
     * shares, or nothing when they differ (or there is no such adult). The caller holds the
     * household's L3, so the members can't change; a relation type in the result is held
     * {@code FOR KEY SHARE} (a type deleted meanwhile → the members are read again, now with its
     * category, CONCURRENCY §7a).
     */
    GuestRelations inheritedBy(WeddingId wedding, UUID household, Optional<UUID> bringer) {
        Supplier<GuestRelations> read = () -> inherited(guestSql.members(wedding.value(), household), bringer);
        GuestRelations values = read.get();
        if (values.relationTypeId() != null
                && sql.keyShareRelationType(wedding.value(), values.relationTypeId()).isEmpty()) {
            values = read.get();
            if (values.relationTypeId() != null
                    && sql.keyShareRelationType(wedding.value(), values.relationTypeId()).isEmpty()) {
                values = new GuestRelations(values.side(), null, null, values.closeness());
            }
        }
        return values;
    }

    /** D-122, the rule of {@link #inheritedBy} over the household's members. */
    static GuestRelations inherited(List<GuestRow> members, Optional<UUID> bringer) {
        if (bringer.isPresent()) {
            return members.stream().filter(m -> m.id().equals(bringer.get())).findFirst()
                    .map(GuestRelating::relations).orElse(GuestRelations.NONE);
        }
        List<GuestRelations> adults = members.stream()
                .filter(m -> !m.anonymized() && m.origin() != GuestOrigin.PLUS_ONE && m.ageGroup() == AgeGroup.ADULT)
                .map(GuestRelating::relations)
                .distinct()
                .toList();
        return adults.size() == 1 ? adults.getFirst() : GuestRelations.NONE;
    }

    private static GuestRelations relations(GuestRow row) {
        return new GuestRelations(row.side(), row.relationTypeId() == null ? row.relation() : null,
                row.relationTypeId(), row.closeness());
    }
}
