package com.weddingflow.invitation.internal.app;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.weddingflow.guest.GuestQueries;
import com.weddingflow.guest.GuestQueries.Member;
import com.weddingflow.invitation.internal.persistence.InvitationSql.InvitationRow;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql.PersonalRow;
import com.weddingflow.invitation.internal.persistence.RsvpSql;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * Builds the personal-link entries of the couple's invitation list (D-106, API.md §B6): for each
 * household whose switch is on, one entry per member who may have a personal link (an un-erased
 * adult who isn't a plus-one), with the link's facts when it was issued. Unlocked reads in the
 * caller's transaction; the guest rows come from {@link GuestQueries}, so {@code invitation} reads
 * no {@code guest} table.
 */
@Component
class PersonalLinkReads {

    private final GuestQueries guests;
    private final PersonalInvitationSql personal;
    private final RsvpSql rsvp;

    PersonalLinkReads(GuestQueries guests, PersonalInvitationSql personal, RsvpSql rsvp) {
        this.guests = guests;
        this.personal = personal;
        this.rsvp = rsvp;
    }

    /** Household id → its personal-link entries, for the given invitations whose switch is on. */
    Map<UUID, List<PersonalInvitationView>> views(WeddingId wedding, Collection<InvitationRow> invitations) {
        List<HouseholdId> households = invitations.stream().filter(InvitationRow::personalLinks)
                .map(r -> HouseholdId.of(r.householdId())).toList();
        Map<UUID, List<PersonalInvitationView>> out = new HashMap<>();
        if (households.isEmpty()) {
            return out;
        }
        List<Member> eligible = guests.members(wedding, households).stream()
                .filter(Member::personalLinkEligible).toList();
        Map<UUID, PersonalRow> rows = (households.size() == 1
                ? personal.ofHousehold(wedding.value(), households.getFirst().value())
                : personal.all(wedding.value())).stream()
                .collect(Collectors.toMap(PersonalRow::guestId, Function.identity()));
        Map<UUID, Boolean> attending = rsvp.attendingOf(wedding.value(),
                eligible.stream().map(m -> m.id().value()).toList());
        for (Member m : eligible) {
            out.computeIfAbsent(m.householdId().value(), h -> new ArrayList<>()).add(PersonalInvitationView.of(m,
                    Optional.ofNullable(rows.get(m.id().value())), Optional.ofNullable(attending.get(m.id().value()))));
        }
        return out;
    }
}
