package com.weddingflow.guest.internal.app;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.internal.persistence.GuestRelationSql;
import com.weddingflow.guest.internal.persistence.GuestSeatingSql;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/** {@link GuestSeating} (LLD §3.3): joins the caller's transaction ({@code MANDATORY}, LLD §7.1). */
@Service
class GuestSeatingService implements GuestSeating {

    private final GuestSeatingSql sql;
    private final GuestSql guests;
    private final GuestRelationSql relations;

    GuestSeatingService(GuestSeatingSql sql, GuestSql guests, GuestRelationSql relations) {
        this.sql = sql;
        this.guests = guests;
        this.relations = relations;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<HouseholdId> householdOf(WeddingId wedding, GuestId guest) {
        return sql.householdOf(wedding.value(), guest.value()).map(HouseholdId::of);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<SeatRequirement> lockSeatRequirement(WeddingId wedding, GuestId guest) {
        return sql.lockSeatRequirement(wedding.value(), guest.value())                          // L4 FOR SHARE
                .map(r -> new SeatRequirement(guest, HouseholdId.of(r.household()), r.needsSeat(),
                        r.infant()));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<GuestId, SeatingGuest> seatingGuests(WeddingId wedding, Collection<GuestId> ids) {
        List<UUID> raw = ids.stream().map(GuestId::value).distinct().toList();
        List<GuestSeatingSql.SeatingGuestRow> rows = sql.seatingGuests(wedding.value(), raw);
        Map<UUID, List<GuestSql.TagRef>> tags = guests.tagsOf(wedding.value(),
                rows.stream().map(GuestSeatingSql.SeatingGuestRow::id).toList());
        Map<GuestId, SeatingGuest> out = new LinkedHashMap<>();
        for (GuestSeatingSql.SeatingGuestRow r : rows) {
            out.put(GuestId.of(r.id()), new SeatingGuest(GuestId.of(r.id()), r.firstName(),
                    Optional.ofNullable(r.lastName()), HouseholdId.of(r.householdId()), r.householdName(),
                    r.ageGroup(), r.needsSeat(), tags.getOrDefault(r.id(), List.of()).stream()
                    .map(t -> new TagRef(t.id(), t.name())).toList(),
                    Optional.ofNullable(r.broughtByGuestId()).map(GuestId::of), Optional.ofNullable(r.broughtByName()),
                    new Relations(r.side(), r.relation(), r.relationTypeId(), r.closeness())));
        }
        return out;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<HouseholdId, List<GuestId>> householdMembers(WeddingId wedding, Collection<HouseholdId> households) {
        Map<HouseholdId, List<GuestId>> out = new LinkedHashMap<>();
        sql.householdMembers(wedding.value(), households.stream().map(HouseholdId::value).distinct().toList())
                .forEach(r -> {
                    List<GuestId> members = out.computeIfAbsent(HouseholdId.of(r.household()), h -> new ArrayList<>());
                    if (r.guest() != null) {
                        members.add(GuestId.of(r.guest()));
                    }
                });
        return out;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<HouseholdId, List<FamilyMember>> families(WeddingId wedding, Collection<HouseholdId> households) {
        Map<HouseholdId, List<FamilyMember>> out = new LinkedHashMap<>();
        sql.families(wedding.value(), households.stream().map(HouseholdId::value).distinct().toList())
                .forEach(r -> {
                    List<FamilyMember> members = out.computeIfAbsent(HouseholdId.of(r.household()),
                            h -> new ArrayList<>());
                    if (r.guest() != null) {
                        members.add(new FamilyMember(GuestId.of(r.guest()), r.infant()));
                    }
                });
        return out;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<GuestId, Membership> memberships(WeddingId wedding, Collection<GuestId> ids) {
        Map<GuestId, Membership> out = new LinkedHashMap<>();
        sql.memberships(wedding.value(), ids.stream().map(GuestId::value).distinct().toList())
                .forEach(r -> out.put(GuestId.of(r.guest()),
                        new Membership(GuestId.of(r.guest()), HouseholdId.of(r.household()), r.infant())));
        return out;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<TaggedGuests> taggedGuests(WeddingId wedding, UUID tag) {
        return sql.tagName(wedding.value(), tag).map(name -> {
            Map<GuestId, HouseholdId> guests = new LinkedHashMap<>();
            sql.taggedGuests(wedding.value(), tag).forEach(r ->
                    guests.put(GuestId.of(r.guest()), HouseholdId.of(r.household())));
            return new TaggedGuests(name, guests);
        });
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<GuestId, SeatRequirement> lockSeatRequirements(WeddingId wedding, Collection<GuestId> ids) {
        Map<GuestId, SeatRequirement> out = new LinkedHashMap<>();
        sql.lockSeatRequirements(wedding.value(), ids.stream().map(GuestId::value).distinct().toList())   // L4 asc
                .forEach(r -> out.put(GuestId.of(r.guest()),
                        new SeatRequirement(GuestId.of(r.guest()), HouseholdId.of(r.household()), r.needsSeat(),
                                r.infant())));
        return out;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<UUID, String> tagNames(WeddingId wedding, Collection<UUID> tags) {
        return sql.tagNames(wedding.value(), tags.stream().distinct().toList());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<HouseholdId, String> householdNames(WeddingId wedding, Collection<HouseholdId> households) {
        Map<HouseholdId, String> out = new LinkedHashMap<>();
        sql.householdNames(wedding.value(), households.stream().map(HouseholdId::value).distinct().toList())
                .forEach((id, name) -> out.put(HouseholdId.of(id), name));
        return out;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<GuestLink> linksAmong(WeddingId wedding, Collection<GuestId> ids) {
        return relations.linksAmong(wedding.value(), ids.stream().map(GuestId::value).distinct().toList()).stream()
                .map(pair -> new GuestLink(GuestId.of(pair[0]), GuestId.of(pair[1]))).toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<UUID, String> relationTypeNames(WeddingId wedding, Collection<UUID> types) {
        return sql.relationTypeNames(wedding.value(), types.stream().distinct().toList());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Set<GuestId> seatTakingGuestIds(WeddingId wedding) {
        return sql.seatTakingGuestIds(wedding.value()).stream().map(GuestId::of).collect(Collectors.toSet());
    }
}
