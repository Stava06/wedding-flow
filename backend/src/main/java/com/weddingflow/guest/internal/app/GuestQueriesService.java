package com.weddingflow.guest.internal.app;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestQueries;
import com.weddingflow.guest.internal.domain.SearchTerm;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/** {@link GuestQueries} (LLD §3.3): joins the caller's transaction ({@code MANDATORY}, LLD §7.1). */
@Service
class GuestQueriesService implements GuestQueries {

    private final GuestSql sql;

    GuestQueriesService(GuestSql sql) {
        this.sql = sql;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<HouseholdSummary> householdSummaries(WeddingId wedding, Optional<String> nameQuery) {
        Optional<SearchTerm> term = nameQuery.map(SearchTerm::of);
        return sql.householdSummaries(wedding.value()).stream()
                .filter(r -> term.isEmpty() || term.get().matches(r.displayName()))
                .map(r -> new HouseholdSummary(HouseholdId.of(r.id()), r.displayName(), r.hasContactEmail(),
                        r.memberCount()))
                .toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<HouseholdSummary> householdSummary(WeddingId wedding, HouseholdId household) {
        return sql.householdSummary(wedding.value(), household.value())
                .map(r -> new HouseholdSummary(HouseholdId.of(r.id()), r.displayName(), r.hasContactEmail(),
                        r.memberCount()));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<HouseholdId, HouseholdContact> contactsOf(WeddingId wedding, Collection<HouseholdId> households) {
        Map<HouseholdId, HouseholdContact> contacts = new HashMap<>();
        sql.householdContacts(wedding.value(), households.stream().map(HouseholdId::value).toList())
                .forEach(r -> contacts.put(HouseholdId.of(r.id()), new HouseholdContact(HouseholdId.of(r.id()),
                        r.displayName(), Optional.ofNullable(r.contactEmail()))));
        return contacts;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public java.util.Set<GuestId> erasedGuestIds(WeddingId wedding) {
        return sql.erasedGuestIds(wedding.value()).stream().map(GuestId::of)
                .collect(java.util.stream.Collectors.toSet());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public GuestCounts guestCounts(WeddingId wedding, Collection<GuestId> attending) {
        return sql.guestCounts(wedding.value(), attending.stream().map(GuestId::value).toList());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<GuestExportRow> exportRows(WeddingId wedding) {
        return sql.exportRows(wedding.value()).stream()
                .map(r -> new GuestExportRow(GuestId.of(r.guestId()), HouseholdId.of(r.householdId()), r.household(),
                        r.firstName(), Optional.ofNullable(r.lastName()), r.ageGroup(), r.needsSeat(),
                        Optional.ofNullable(r.email()), Optional.ofNullable(r.phone()), r.tags(),
                        Optional.ofNullable(r.householdEmail()), Optional.ofNullable(r.householdPhone()),
                        r.plusOneAllowance(), Optional.ofNullable(r.notes()), r.origin(), r.guestPlusOneAllowance(),
                        Optional.ofNullable(r.broughtByName()), Optional.ofNullable(r.side()),
                        Optional.ofNullable(r.relationTypeName() != null ? r.relationTypeName()
                                : r.relation() == null ? null : r.relation().name()),
                        Optional.ofNullable(r.closeness())))
                .toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<Member> members(WeddingId wedding, Collection<HouseholdId> households) {
        return sql.membersOf(wedding.value(), households.stream().map(HouseholdId::value).toList()).stream()
                .map(GuestQueriesService::member)
                .toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<Member> member(WeddingId wedding, GuestId guest) {
        return sql.guestsById(wedding.value(), List.of(guest.value())).stream().findFirst()
                .map(GuestQueriesService::member);
    }

    private static Member member(GuestSql.GuestRow g) {
        return new Member(GuestId.of(g.id()), HouseholdId.of(g.householdId()), g.firstName(),
                Optional.ofNullable(g.lastName()), g.ageGroup(), g.origin(), g.anonymized(),
                Optional.ofNullable(g.email()), g.plusOneAllowance());
    }
}
