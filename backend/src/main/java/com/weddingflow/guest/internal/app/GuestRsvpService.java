package com.weddingflow.guest.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestDeleted;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.GuestRsvp;
import com.weddingflow.guest.GuestSeatRequirementChanged;
import com.weddingflow.guest.internal.domain.Guest;
import com.weddingflow.guest.internal.domain.GuestFields;
import com.weddingflow.guest.internal.domain.GuestRelations;
import com.weddingflow.guest.internal.persistence.GuestRepository;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.guest.internal.persistence.GuestSql.GuestRow;
import com.weddingflow.guest.internal.persistence.GuestSql.HouseholdRow;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.WeddingId;

/**
 * {@link GuestRsvp} (LLD §3.3, CONCURRENCY §5 step 5–6, §7): joins the public RSVP's transaction
 * ({@code MANDATORY}, LLD §7.1). The household lock is L3; the plus-one locks are L4, taken by the
 * caller in ascending id order.
 */
@Service
class GuestRsvpService implements GuestRsvp {

    private final GuestSql sql;
    private final GuestRepository guests;
    private final GuestRelating relating;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    GuestRsvpService(GuestSql sql, GuestRepository guests, GuestRelating relating, ApplicationEventPublisher events,
                     Clock clock) {
        this.sql = sql;
        this.guests = guests;
        this.relating = relating;
        this.events = events;
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<RsvpHousehold> household(WeddingId wedding, HouseholdId household) {
        return read(wedding, household);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<RsvpHousehold> lockHousehold(WeddingId wedding, HouseholdId household) {
        if (sql.lockHouseholdForNewMember(wedding.value(), household.value()).isEmpty()) {           // L3
            return Optional.empty();
        }
        return read(wedding, household);                     // new statements: everything committed before the lock
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public GuestId addPlusOne(WeddingId wedding, HouseholdId household, PlusOneDetails details) {
        return addPlusOne(wedding, household, details, Optional.empty());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public GuestId addPlusOne(WeddingId wedding, HouseholdId household, PlusOneDetails details,
                              Optional<GuestId> broughtBy) {
        UUID id = Ids.newId();
        Instant now = clock.instant();
        // The bringer FK (V15) keeps the bringer in this household; the caller holds L3.
        Guest guest = Guest.create(id, wedding.value(), household.value(), fields(details, null),
                GuestOrigin.PLUS_ONE, 0, broughtBy.map(GuestId::value).orElse(null), now);
        // D-122: the host's side, relation and closeness (a pool plus-one: the adults' shared ones).
        GuestRelations inherited = relating.inheritedBy(wedding, household.value(), broughtBy.map(GuestId::value));
        if (!inherited.equals(GuestRelations.NONE)) {
            guest.updateRelations(inherited, now);
        }
        guests.saveAndFlush(guest);
        return GuestId.of(id);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean updatePlusOne(WeddingId wedding, HouseholdId household, GuestId id, PlusOneDetails details) {
        if (!sql.lockPlusOne(wedding.value(), id.value(), household.value(), false)) {             // L4
            return false;
        }
        Guest guest = guests.findInWedding(wedding.value(), id.value()).orElseThrow();
        GuestFields current = guest.fields();
        GuestFields next = fields(details, current);
        Instant now = clock.instant();
        boolean infant = next.ageGroup() == AgeGroup.INFANT;
        if (next.needsSeat() != current.needsSeat() || infant != (current.ageGroup() == AgeGroup.INFANT)) {
            events.publishEvent(new GuestSeatRequirementChanged(wedding, household, id, next.needsSeat(), infant,
                    now));
        }
        if (guest.update(next, now)) {
            guests.saveAndFlush(guest);
        }
        return true;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean removePlusOne(WeddingId wedding, HouseholdId household, GuestId id) {
        if (!sql.lockPlusOne(wedding.value(), id.value(), household.value(), true)) {              // L4
            return false;
        }
        events.publishEvent(new GuestDeleted(wedding, household, id, GuestDeleted.Reason.PLUS_ONE_REMOVED,
                clock.instant()));                                                                  // L5, L7
        sql.deleteGuests(wedding.value(), List.of(id.value()));
        return true;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<String> contactOf(WeddingId wedding, GuestId guest) {
        return sql.guestsById(wedding.value(), List.of(guest.value())).stream().findFirst()
                .filter(g -> !g.anonymized())
                .flatMap(g -> Optional.ofNullable(g.email()));
    }

    private Optional<RsvpHousehold> read(WeddingId wedding, HouseholdId household) {
        Optional<HouseholdRow> row = sql.household(wedding.value(), household.value());
        if (row.isEmpty()) {
            return Optional.empty();
        }
        List<RsvpMember> members = sql.members(wedding.value(), household.value()).stream()
                .map(GuestRsvpService::member)
                .toList();
        HouseholdRow h = row.get();
        return Optional.of(new RsvpHousehold(household, h.displayName(), h.plusOneAllowance(),
                Optional.ofNullable(h.contactEmail()), h.anonymized(), members));
    }

    private static RsvpMember member(GuestRow g) {
        return new RsvpMember(GuestId.of(g.id()), g.firstName(), Optional.ofNullable(g.lastName()), g.ageGroup(),
                g.origin(), g.anonymized(), g.plusOneAllowance(),
                Optional.ofNullable(g.broughtByGuestId()).map(GuestId::of));
    }

    /**
     * D-19: anyone but an infant needs a seat; a new infant doesn't, an existing infant keeps what
     * the couple set. Contact details and notes the couple added stay as they are.
     */
    private static GuestFields fields(PlusOneDetails d, GuestFields current) {
        boolean needsSeat = d.ageGroup() != AgeGroup.INFANT
                || (current != null && current.ageGroup() == AgeGroup.INFANT && current.needsSeat());
        return new GuestFields(d.firstName(), d.lastName().orElse(null), d.ageGroup(), needsSeat,
                current == null ? null : current.email(), current == null ? null : current.phone(),
                current == null ? null : current.notes());
    }
}
