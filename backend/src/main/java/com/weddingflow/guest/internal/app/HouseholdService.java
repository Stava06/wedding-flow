package com.weddingflow.guest.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.AuditAction;
import com.weddingflow.guest.GuestAnswerProvider;
import com.weddingflow.guest.GuestAnswerProvider.GuestAnswer;
import com.weddingflow.guest.GuestDeleted;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.HouseholdCreated;
import com.weddingflow.guest.HouseholdDeleted;
import com.weddingflow.guest.internal.app.Views.GuestView;
import com.weddingflow.guest.internal.app.Views.HouseholdDetailView;
import com.weddingflow.guest.internal.app.Views.MemberView;
import com.weddingflow.guest.internal.domain.Guest;
import com.weddingflow.guest.internal.domain.GuestFields;
import com.weddingflow.guest.internal.domain.Household;
import com.weddingflow.guest.internal.domain.HouseholdFields;
import com.weddingflow.guest.internal.domain.SearchTerm;
import com.weddingflow.guest.internal.persistence.GuestRepository;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.guest.internal.persistence.GuestSql.GuestRow;
import com.weddingflow.guest.internal.persistence.GuestSql.HouseholdRow;
import com.weddingflow.guest.internal.persistence.GuestSql.HouseholdSort;
import com.weddingflow.guest.internal.persistence.GuestSql.TagRef;
import com.weddingflow.guest.internal.persistence.HouseholdRepository;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.Page;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * Households (GST-1, API.md §B4). Creation inserts the household, publishes
 * {@link HouseholdCreated} (the invitation, INV-1, D-34) and its first members in one
 * transaction. Deletion follows CONCURRENCY §7: {@link HouseholdDeleted} first (L2 in
 * {@code invitation}), then L3 {@code FOR UPDATE}, the members L4 ascending, one
 * {@link GuestDeleted} per member, the deletes and the audit entry.
 */
@Service
public class HouseholdService {

    /** API.md §B4: a household is created with 0–20 members. */
    public static final int MAX_NEW_MEMBERS = 20;

    private final WeddingAccess access;
    private final GuestSql sql;
    private final HouseholdRepository households;
    private final GuestRepository guests;
    private final GuestTagging tagging;
    private final GuestRelating relating;
    private final ObjectProvider<GuestAnswerProvider> answers;
    private final ApplicationEventPublisher events;
    private final GuestAudit audit;
    private final Clock clock;

    HouseholdService(WeddingAccess access, GuestSql sql, HouseholdRepository households, GuestRepository guests,
                     GuestTagging tagging, GuestRelating relating, ObjectProvider<GuestAnswerProvider> answers,
                     ApplicationEventPublisher events, GuestAudit audit, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.households = households;
        this.guests = guests;
        this.tagging = tagging;
        this.relating = relating;
        this.answers = answers;
        this.events = events;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * {@code listHouseholds} and {@code searchHouseholds}. The name search matches the normalized
     * display name in Java (households have no stored name key; ≤ 1,000 per wedding, A-03), then
     * pages in SQL over the matching ids.
     */
    @Transactional(readOnly = true)
    public Page<HouseholdRow> list(WeddingId wedding, Optional<SearchTerm> term, HouseholdSort sort,
                                   PageRequest page) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        Optional<Set<UUID>> restrict = term.map(t -> sql.householdNames(wedding.value()).entrySet().stream()
                .filter(e -> t.matches(e.getValue()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet()));
        List<HouseholdRow> items = sql.households(wedding.value(), restrict, sort, page.size(), page.offset());
        long total = sql.countHouseholds(wedding.value(), restrict);
        return new Page<>(items, page.page(), page.size(), total);
    }

    @RetryOnTransientDbError
    @Transactional
    public HouseholdDetailView create(WeddingId wedding, HouseholdInput input, List<GuestInput> members) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        FieldErrors errors = new FieldErrors();
        HouseholdFields fields = fields(soloName(input, members), errors);
        List<GuestFields> memberFields = new ArrayList<>();
        List<Integer> allowances = new ArrayList<>();
        if (members.size() > MAX_NEW_MEMBERS) {
            errors.add("/guests", FieldErrorCode.TOO_MANY_ITEMS);
        } else {
            for (int i = 0; i < members.size(); i++) {
                GuestFields f = GuestService.fields(members.get(i), "/guests/" + i, errors);
                memberFields.add(f);
                allowances.add(GuestService.plusOneAllowance(members.get(i).plusOneAllowance(), 0, f,
                        GuestOrigin.MANUAL, "/guests/" + i, errors));
            }
        }
        errors.throwIfAny();
        Set<UUID> allTags = new HashSet<>();
        members.forEach(m -> allTags.addAll(tagIds(m)));
        tagging.requireTags(wedding, allTags);

        Instant now = clock.instant();
        UUID id = Ids.newId();
        households.saveAndFlush(Household.create(id, wedding.value(), fields, now));
        events.publishEvent(new HouseholdCreated(wedding, HouseholdId.of(id), now));
        for (int i = 0; i < memberFields.size(); i++) {
            UUID guestId = Ids.newId();
            Guest guest = Guest.create(guestId, wedding.value(), id, memberFields.get(i), GuestOrigin.MANUAL,
                    allowances.get(i), null, now);
            if (members.get(i).relations() != null) {                                            // D-116
                guest.updateRelations(relating.require(wedding, members.get(i).relations()), now);
            }
            guests.saveAndFlush(guest);
            sql.addTags(wedding.value(), List.of(guestId), tagIds(members.get(i)));
        }
        return detail(wedding, id, ctx.role());
    }

    @Transactional(readOnly = true)
    public HouseholdDetailView get(WeddingId wedding, HouseholdId id) {
        WeddingContext ctx = access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        return detail(wedding, id.value(), ctx.role());
    }

    /**
     * {@code updateHousehold}: L3 {@code FOR NO KEY UPDATE} first, so the plus-one count can't
     * change under the allowance check (an RSVP adding a plus-one takes the same lock, CONC §5
     * test e).
     */
    @RetryOnTransientDbError
    @Transactional
    public HouseholdRow update(WeddingId wedding, HouseholdId id, UnaryOperator<HouseholdInput> patch, long version) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (!sql.lockHousehold(wedding.value(), id.value())) {                               // L3
            throw GuestProblems.notFound();
        }
        Household household = households.findInWedding(wedding.value(), id.value())
                .orElseThrow(GuestProblems::notFound);
        GuestProblems.requireVersion(version, household.version());
        if (household.anonymized()) {
            throw GuestProblems.anonymized();
        }
        HouseholdFields current = household.fields();
        HouseholdInput patched = patch.apply(new HouseholdInput(current.displayName(), current.contactEmail(),
                current.contactPhone(), current.plusOneAllowance(), current.notes()));
        FieldErrors errors = new FieldErrors();
        HouseholdFields fields = fields(patched, errors);
        errors.throwIfAny();
        if (fields.plusOneAllowance() < current.plusOneAllowance()
                && fields.plusOneAllowance() < sql.countPlusOnes(wedding.value(), id.value())) {
            throw GuestProblems.allowanceBelowPlusOnes();
        }
        if (household.update(fields, clock.instant())) {
            households.saveAndFlush(household);
        }
        return sql.household(wedding.value(), id.value()).orElseThrow(GuestProblems::notFound);
    }

    @RetryOnTransientDbError
    @Transactional
    public void delete(WeddingId wedding, HouseholdId id) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (!sql.householdExists(wedding.value(), id.value())) {
            throw GuestProblems.notFound();
        }
        Instant now = clock.instant();
        events.publishEvent(new HouseholdDeleted(wedding, id, now));                       // L2 in invitation
        if (!sql.lockHouseholdForDeletion(wedding.value(), id.value())) {                    // L3
            throw GuestProblems.notFound();
        }
        List<UUID> members = sql.lockMembersForDeletion(wedding.value(), id.value());       // L4 ascending
        for (UUID member : members) {
            events.publishEvent(new GuestDeleted(wedding, id, GuestId.of(member), GuestDeleted.Reason.HOUSEHOLD_DELETED,
                    now));
        }
        sql.deleteGuests(wedding.value(), members);
        sql.deleteHousehold(wedding.value(), id.value());
        audit.record(wedding, ctx.userId(), AuditAction.HOUSEHOLD_DELETED, GuestAudit.HOUSEHOLD, id.value(),
                Map.of(), Map.of("guests", members.size()));
    }

    private HouseholdDetailView detail(WeddingId wedding, UUID id, WeddingRole role) {
        HouseholdRow household = sql.household(wedding.value(), id).orElseThrow(GuestProblems::notFound);
        List<GuestRow> rows = sql.members(wedding.value(), id);
        Map<UUID, List<TagRef>> tags = sql.tagsOf(wedding.value(), rows.stream().map(GuestRow::id).toList());
        boolean notes = role.atLeast(WeddingRole.EDITOR);                                    // D-57
        GuestAnswerProvider provider = answers.getIfAvailable();
        Map<GuestId, GuestAnswer> found = provider == null || rows.isEmpty() ? Map.of()
                : provider.answers(wedding, rows.stream().map(r -> GuestId.of(r.id())).collect(Collectors.toSet()),
                        notes);
        List<MemberView> members = rows.stream()
                .map(r -> new MemberView(new GuestView(r, tags.getOrDefault(r.id(), List.of())),
                        Optional.ofNullable(found.get(GuestId.of(r.id()))), !notes))
                .toList();
        return new HouseholdDetailView(household, members);
    }

    /**
     * D-112, "Add guest": a household created for exactly one guest without a display name (blank
     * or absent) is named after that guest ({@link HouseholdFields#nameFor}). Otherwise the input
     * is unchanged, and a missing name stays a {@code REQUIRED} error.
     */
    static HouseholdInput soloName(HouseholdInput input, List<GuestInput> members) {
        boolean blank = input.displayName() == null || input.displayName().isBlank();
        if (!blank || members.size() != 1 || members.getFirst() == null) {
            return input;
        }
        GuestInput only = members.getFirst();
        return new HouseholdInput(HouseholdFields.nameFor(only.firstName(), only.lastName()), input.contactEmail(),
                input.contactPhone(), input.plusOneAllowance(), input.notes());
    }

    static HouseholdFields fields(HouseholdInput input, FieldErrors errors) {
        return HouseholdFields.of(input.displayName(), input.contactEmail(), input.contactPhone(),
                input.plusOneAllowance(), input.notes(), "", errors);
    }

    private static List<UUID> tagIds(GuestInput input) {
        return input.tagIds() == null ? List.of() : input.tagIds();
    }
}
