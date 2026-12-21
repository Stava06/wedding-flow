package com.weddingflow.guest.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.UnaryOperator;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.AuditAction;
import com.weddingflow.guest.GuestDeleted;
import com.weddingflow.guest.GuestDeletionStarting;
import com.weddingflow.guest.GuestHouseholdChanged;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.GuestSeatRequirementChanged;
import com.weddingflow.guest.internal.app.Views.GuestView;
import com.weddingflow.guest.internal.domain.Guest;
import com.weddingflow.guest.internal.domain.GuestFields;
import com.weddingflow.guest.internal.domain.Household;
import com.weddingflow.guest.internal.domain.HouseholdFields;
import com.weddingflow.guest.internal.persistence.GuestRepository;
import com.weddingflow.guest.internal.persistence.HouseholdRepository;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.guest.internal.persistence.GuestSql.GuestRow;
import com.weddingflow.guest.internal.persistence.GuestSql.MoveCandidate;
import com.weddingflow.guest.internal.persistence.GuestSql.TagRef;
import com.weddingflow.platform.tx.ConcurrentMoveDetected;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * Guests (GST-2, GST-8, GST-9, API.md §B4): single edits, bulk tag and delete, and moves between
 * households. Lock protocols of CONCURRENCY §7 and §13 and LLD §6.6; every lock is taken in
 * ascending id order within its level.
 */
@Service
public class GuestService {

    public static final int MAX_BULK = 1000;
    public static final int MAX_MOVE = 100;

    private final WeddingAccess access;
    private final GuestSql sql;
    private final GuestRepository guests;
    private final HouseholdRepository households;
    private final GuestTagging tagging;
    private final HouseholdAnonymization anonymization;
    private final ApplicationEventPublisher events;
    private final GuestAudit audit;
    private final Clock clock;

    GuestService(WeddingAccess access, GuestSql sql, GuestRepository guests, HouseholdRepository households,
                 GuestTagging tagging, HouseholdAnonymization anonymization, ApplicationEventPublisher events,
                 GuestAudit audit, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.guests = guests;
        this.households = households;
        this.tagging = tagging;
        this.anonymization = anonymization;
        this.events = events;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * {@code createGuest}: origin {@code MANUAL}; an unknown household or tag → 404; an anonymized
     * household → 409 {@code ANONYMIZED}. L3 on the household first, so an erasure that would
     * anonymize it (D-78) and this add serialize.
     */
    @RetryOnTransientDbError
    @Transactional
    public GuestView create(WeddingId wedding, HouseholdId household, GuestInput input) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        FieldErrors errors = new FieldErrors();
        GuestFields fields = fields(input, "", errors);
        errors.throwIfAny();
        requireOpenHousehold(wedding, household.value());                                    // L3
        Set<UUID> tags = tagging.requireTags(wedding, input.tagIds() == null ? List.of() : input.tagIds());
        UUID id = Ids.newId();
        // L3 is held: a concurrent household deletion (FOR UPDATE) made requireOpenHousehold wait
        // and then find nothing (404); the FK check can't fail any more.
        guests.saveAndFlush(Guest.create(id, wedding.value(), household.value(), fields, GuestOrigin.MANUAL,
                clock.instant()));
        sql.addTags(wedding.value(), List.of(id), tags);
        return view(wedding, id);
    }

    @Transactional(readOnly = true)
    public GuestView get(WeddingId wedding, GuestId id) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        return view(wedding, id.value());
    }

    /**
     * {@code updateGuest}: L4 {@code FOR NO KEY UPDATE}, version check, then
     * {@link GuestSeatRequirementChanged} when {@code needsSeat} changes (CONCURRENCY §13; the
     * seating listener arrives with slice 7.8). {@code tagIds} replaces the guest's tags; a tag
     * change moves the guest's version too.
     * <p>
     * D-112: L3 on the guest's household comes first (read unlocked, then re-checked under L4, as
     * a deletion does), because a renamed solo guest renames the household too ({@link #followName}).
     */
    @RetryOnTransientDbError
    @Transactional
    public GuestView update(WeddingId wedding, GuestId id, UnaryOperator<GuestInput> patch, long version) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        UUID household = sql.householdOf(wedding.value(), id.value()).orElseThrow(GuestProblems::notFound);
        if (!sql.lockHousehold(wedding.value(), household)                                   // L3
                || !sql.lockGuestInHousehold(wedding.value(), id.value(), household)) {      // L4
            throw new ConcurrentMoveDetected();   // moved or deleted in between: the retry sees which
        }
        Guest guest = guests.findInWedding(wedding.value(), id.value()).orElseThrow(GuestProblems::notFound);
        GuestProblems.requireVersion(version, guest.version());
        if (guest.anonymized()) {
            throw GuestProblems.anonymized();
        }
        GuestFields current = guest.fields();
        GuestInput patched = patch.apply(new GuestInput(current.firstName(), current.lastName(), current.ageGroup(),
                current.needsSeat(), current.email(), current.phone(), current.notes(), null));
        FieldErrors errors = new FieldErrors();
        GuestFields fields = fields(patched, "", errors);
        errors.throwIfAny();
        Instant now = clock.instant();
        if (fields.needsSeat() != current.needsSeat()) {
            events.publishEvent(new GuestSeatRequirementChanged(wedding, id, fields.needsSeat(), now));
        }
        boolean changed = guest.update(fields, now);
        if (patched.tagIds() != null) {
            Set<UUID> tags = tagging.requireTags(wedding, patched.tagIds());
            if (sql.replaceTags(wedding.value(), id.value(), tags) && !changed) {
                guest.touch(now);
                changed = true;
            }
        }
        if (changed) {
            guests.saveAndFlush(guest);
            followName(wedding, household, current, fields, now);
        }
        return view(wedding, id.value());
    }

    /**
     * D-112: a solo guest's household carries the guest's name ({@link HouseholdFields#nameFor})
     * until the couple names it otherwise or it gains a member. Derived, not stored: while this
     * guest is the household's only member and the household's name is still the guest's previous
     * automatic name, renaming the guest renames the household too. Under L3 (taken by
     * {@link #update}) no member can be added, moved in or out, or erased meanwhile.
     */
    private void followName(WeddingId wedding, UUID householdId, GuestFields before, GuestFields after,
                            Instant now) {
        String previous = HouseholdFields.nameFor(before.firstName(), before.lastName());
        String next = HouseholdFields.nameFor(after.firstName(), after.lastName());
        if (previous == null || next == null || previous.equals(next)
                || sql.members(wedding.value(), householdId).size() != 1) {
            return;
        }
        Household household = households.findInWedding(wedding.value(), householdId)
                .orElseThrow(GuestProblems::notFound);
        if (!household.anonymized() && previous.equals(household.fields().displayName())
                && household.update(household.fields().withDisplayName(next), now)) {
            households.saveAndFlush(household);
        }
    }

    /**
     * {@code deleteGuest} (CONCURRENCY §7): the household read unlocked, L3, then L4
     * {@code FOR UPDATE} re-checking that household. 0 rows → the guest moved or was deleted in
     * between: {@link ConcurrentMoveDetected}, and the retry finds the new state (or 404). D-80:
     * a household left with erased members only is anonymized and its link revoked, as after an
     * erasure ({@link #lockHouseholdsToAnonymize}).
     */
    @RetryOnTransientDbError
    @Transactional
    public void delete(WeddingId wedding, GuestId id) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        UUID household = sql.householdOf(wedding.value(), id.value()).orElseThrow(GuestProblems::notFound);
        Instant now = clock.instant();
        Set<UUID> households = Set.of(household);
        Set<UUID> deleted = Set.of(id.value());
        Set<UUID> preLocked = lockHouseholdsToAnonymize(wedding, households, deleted, now);       // L2
        if (!sql.lockHousehold(wedding.value(), household)                                   // L3
                || !sql.lockGuestForDeletion(wedding.value(), id.value(), household)) {      // L4
            throw new ConcurrentMoveDetected();
        }
        List<UUID> toAnonymize = householdsToAnonymize(wedding, households, deleted, preLocked);
        events.publishEvent(new GuestDeleted(wedding, HouseholdId.of(household), id, GuestDeleted.Reason.COUPLE, now));
        sql.deleteGuests(wedding.value(), deleted);
        anonymize(wedding, toAnonymize, now);
        audit.record(wedding, ctx.userId(), AuditAction.GUEST_DELETED, GuestAudit.GUEST, id.value(),
                Map.of("householdId", household), Map.of());
    }

    /**
     * {@code bulkDeleteGuests}: all or nothing; any unknown id → 404. Households L3 ascending,
     * then guests L4 ascending with their household re-checked (CONCURRENCY §7). One audit entry
     * per guest (PRV-5). D-80 as for {@link #delete}.
     */
    @RetryOnTransientDbError
    @Transactional
    public int bulkDelete(WeddingId wedding, List<UUID> guestIds) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Set<UUID> ids = idList(guestIds, "/guestIds", MAX_BULK, true);
        Map<UUID, UUID> householdOf = sql.householdsOf(wedding.value(), ids);
        if (householdOf.size() != ids.size()) {
            throw GuestProblems.notFound();
        }
        Set<UUID> householdIds = new TreeSet<>(householdOf.values());
        Instant now = clock.instant();
        Set<UUID> preLocked = lockHouseholdsToAnonymize(wedding, householdIds, ids, now);           // L2
        if (sql.lockHouseholds(wedding.value(), householdIds).size() != householdIds.size()          // L3
                || sql.lockGuestsForDeletion(wedding.value(), householdOf).size() != ids.size()) {  // L4
            throw new ConcurrentMoveDetected();
        }
        List<UUID> toAnonymize = householdsToAnonymize(wedding, householdIds, ids, preLocked);
        for (UUID id : new TreeSet<>(ids)) {
            events.publishEvent(new GuestDeleted(wedding, HouseholdId.of(householdOf.get(id)), GuestId.of(id),
                    GuestDeleted.Reason.COUPLE, now));
        }
        sql.deleteGuests(wedding.value(), ids);
        anonymize(wedding, toAnonymize, now);
        for (UUID id : new TreeSet<>(ids)) {
            audit.record(wedding, ctx.userId(), AuditAction.GUEST_DELETED, GuestAudit.GUEST, id,
                    Map.of("householdId", householdOf.get(id)), Map.of());
        }
        return ids.size();
    }

    /**
     * D-80, first step (D-35 rule): read unlocked which households the deletion may leave with
     * erased members only, and have {@code invitation} lock their invitations (L2, ascending)
     * through {@link GuestDeletionStarting} before any L3. Returns the households pre-locked.
     */
    private Set<UUID> lockHouseholdsToAnonymize(WeddingId wedding, Set<UUID> households, Set<UUID> deleted,
                                                Instant now) {
        List<UUID> candidates = sql.householdsLeftWithOnlyErasedMembers(wedding.value(), households, deleted);
        if (!candidates.isEmpty()) {
            events.publishEvent(new GuestDeletionStarting(wedding,
                    candidates.stream().map(HouseholdId::of).toList(), now));
        }
        return Set.copyOf(candidates);
    }

    /**
     * D-80, D-83, under L3: the decision, re-read now that no member can be erased, added, moved
     * in or moved out ({@code guests} are the ones leaving: deleted or moved).
     * A household that qualifies only now (a member erased or moved out after the unlocked read)
     * has no L2 yet, and taking it now would go back up the lock order: {@link ConcurrentMoveDetected},
     * and the retry pre-locks it.
     */
    private List<UUID> householdsToAnonymize(WeddingId wedding, Set<UUID> households, Set<UUID> leaving,
                                             Set<UUID> preLocked) {
        List<UUID> qualifying = sql.householdsLeftWithOnlyErasedMembers(wedding.value(), households, leaving);
        if (!preLocked.containsAll(qualifying)) {
            throw new ConcurrentMoveDetected();
        }
        return qualifying;
    }

    /** D-80, D-83: after the delete or move, the same anonymization and link revocation as an erasure (D-77, D-78). */
    private void anonymize(WeddingId wedding, List<UUID> households, Instant now) {
        for (UUID household : households) {
            anonymization.anonymizeIfNoUnerasedMember(wedding, household, now);
        }
    }

    /**
     * {@code bulkTagGuests} (GST-4, GST-8): link rows only, no versions (API.md §B4); all or
     * nothing; an unknown tag or guest → 404. Returns how many guests gained or lost a tag.
     */
    @RetryOnTransientDbError
    @Transactional
    public int bulkTag(WeddingId wedding, List<UUID> guestIds, List<UUID> addTagIds, List<UUID> removeTagIds) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Set<UUID> ids = idList(guestIds, "/guestIds", MAX_BULK, false);
        FieldErrors errors = new FieldErrors();
        GuestTagging.checkIds(addTagIds, "/addTagIds", errors);
        GuestTagging.checkIds(removeTagIds, "/removeTagIds", errors);
        errors.throwIfAny();
        Set<UUID> add = new HashSet<>(addTagIds == null ? List.of() : addTagIds);
        Set<UUID> remove = new HashSet<>(removeTagIds == null ? List.of() : removeTagIds);
        if (add.stream().anyMatch(remove::contains)) {
            throw FieldErrors.single("/removeTagIds", FieldErrorCode.DUPLICATE_VALUE,
                    "A tag can't be added and removed at once.");
        }
        Set<UUID> allTags = new HashSet<>(add);
        allTags.addAll(remove);
        tagging.requireTags(wedding, allTags);
        if (sql.keyShareGuests(wedding.value(), ids).size() != ids.size()) {
            throw GuestProblems.notFound();
        }
        Set<UUID> changed = new HashSet<>(sql.addTags(wedding.value(), ids, add));
        changed.addAll(sql.removeTags(wedding.value(), ids, remove));
        return changed.size();
    }

    /** One item of {@code moveGuests}: the guest, the version and household the client saw. */
    public record MoveItem(UUID guestId, long version, UUID fromHouseholdId) {
    }

    /**
     * {@code moveGuests} (GST-8, D-27, D-38; LLD §6.6): {@link GuestHouseholdChanged} first
     * ({@code invitation} takes L2 on every involved invitation and bumps {@code rsvp_version}),
     * then L3 on the target and every source household ascending (D-83), L4 ascending, the
     * version and household of every item checked (any mismatch → 409 {@code stale-version} with
     * {@code staleIds}), the move, and one audit entry. D-83: a source household the move leaves
     * with erased members and no un-erased one is anonymized and its link revoked, as after an
     * erasure (D-78) or a deletion (D-80); an emptied live-only household stays usable.
     */
    @RetryOnTransientDbError
    @Transactional
    public List<GuestView> move(WeddingId wedding, HouseholdId target, List<MoveItem> items) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (items == null || items.isEmpty()) {
            throw FieldErrors.single("/guests", FieldErrorCode.TOO_FEW_ITEMS, "At least one guest is required.");
        }
        if (items.size() > MAX_MOVE) {
            throw FieldErrors.single("/guests", FieldErrorCode.TOO_MANY_ITEMS, "At most 100 guests per move.");
        }
        Map<UUID, MoveItem> byGuest = new LinkedHashMap<>();
        FieldErrors errors = new FieldErrors();
        boolean targetIsSource = false;
        for (int i = 0; i < items.size(); i++) {
            MoveItem item = items.get(i);
            if (byGuest.putIfAbsent(item.guestId(), item) != null) {
                errors.add("/guests/" + i + "/id", FieldErrorCode.DUPLICATE_VALUE);
            }
            targetIsSource |= item.fromHouseholdId().equals(target.value());
        }
        if (targetIsSource) {   // PROBLEM_TYPES §5: reported once, on the target
            errors.add("/targetHouseholdId", FieldErrorCode.MOVE_TARGET_IS_SOURCE);
        }
        errors.throwIfAny();
        if (!sql.householdExists(wedding.value(), target.value())) {
            throw GuestProblems.notFound();
        }
        Instant now = clock.instant();
        List<GuestHouseholdChanged.Move> moves = byGuest.values().stream()
                .sorted((a, b) -> a.guestId().compareTo(b.guestId()))
                .map(i -> new GuestHouseholdChanged.Move(GuestId.of(i.guestId()), HouseholdId.of(i.fromHouseholdId())))
                .toList();
        events.publishEvent(new GuestHouseholdChanged(wedding, target, moves, now));       // L2 in invitation
        Set<UUID> sources = new TreeSet<>();
        byGuest.values().forEach(i -> sources.add(i.fromHouseholdId()));
        Set<UUID> households = new TreeSet<>(sources);
        households.add(target.value());
        // Result ignored on purpose: a vanished household surfaces at L4 below as stale-version or 404.
        sql.lockHouseholds(wedding.value(), households);                                    // L3 ascending
        requireOpenHousehold(wedding, target.value());                                      // (L3 held) open?
        List<MoveCandidate> locked = sql.lockGuestsForMove(wedding.value(), byGuest.keySet()); // L4 ascending
        if (locked.size() != byGuest.size()) {
            throw GuestProblems.notFound();
        }
        List<UUID> stale = new ArrayList<>();
        for (MoveCandidate candidate : locked) {
            MoveItem item = byGuest.get(candidate.id());
            if (candidate.version() != item.version() || !candidate.householdId().equals(item.fromHouseholdId())) {
                stale.add(candidate.id());
            }
        }
        if (!stale.isEmpty()) {
            throw GuestProblems.staleGuests(stale);
        }
        if (locked.stream().anyMatch(MoveCandidate::anonymized)) {
            throw GuestProblems.anonymized();
        }
        // D-83: every source's invitation is already L2-locked through GuestHouseholdChanged (a
        // source other than the declared one is 409 stale above), so all of them count as pre-locked.
        List<UUID> toAnonymize = householdsToAnonymize(wedding, sources, byGuest.keySet(), sources);
        sql.moveGuests(wedding.value(), byGuest.keySet(), target.value(), now);
        anonymize(wedding, toAnonymize, now);
        audit.record(wedding, ctx.userId(), AuditAction.GUESTS_MOVED, GuestAudit.HOUSEHOLD, target.value(),
                Map.of(), Map.of("guests", byGuest.size()));
        return views(wedding, byGuest.keySet());
    }

    /**
     * L3 on a household receiving a guest, then API.md §B4: an anonymized household is read-only
     * except for deletion (409 {@code conflict}, {@code ANONYMIZED}). Unknown → 404.
     */
    private void requireOpenHousehold(WeddingId wedding, UUID household) {
        boolean anonymized = sql.lockHouseholdForNewMember(wedding.value(), household)
                .orElseThrow(GuestProblems::notFound);
        if (anonymized) {
            throw GuestProblems.anonymized();
        }
    }

    GuestView view(WeddingId wedding, UUID id) {
        List<GuestView> found = views(wedding, List.of(id));
        if (found.isEmpty()) {
            throw GuestProblems.notFound();
        }
        return found.getFirst();
    }

    private List<GuestView> views(WeddingId wedding, java.util.Collection<UUID> ids) {
        List<GuestRow> rows = sql.guestsById(wedding.value(), ids);
        Map<UUID, List<TagRef>> tags = sql.tagsOf(wedding.value(), ids);
        return rows.stream().map(r -> new GuestView(r, tags.getOrDefault(r.id(), List.of()))).toList();
    }

    static GuestFields fields(GuestInput input, String prefix, FieldErrors errors) {
        GuestTagging.checkIds(input.tagIds(), prefix + "/tagIds", errors);
        return GuestFields.of(input.firstName(), input.lastName(), input.ageGroup(), input.needsSeat(), input.email(),
                input.phone(), input.notes(), prefix, errors);
    }

    /** 1..{@code max} ids under {@code pointer}; duplicates rejected or merged. */
    private static Set<UUID> idList(List<UUID> ids, String pointer, int max, boolean distinct) {
        if (ids == null || ids.isEmpty()) {
            throw FieldErrors.single(pointer, FieldErrorCode.TOO_FEW_ITEMS, "At least one id is required.");
        }
        if (ids.size() > max) {
            throw FieldErrors.single(pointer, FieldErrorCode.TOO_MANY_ITEMS, "Too many ids.");
        }
        if (ids.contains(null)) {
            throw FieldErrors.single(pointer, FieldErrorCode.REQUIRED, "Ids must not be null.");
        }
        Set<UUID> set = new HashSet<>(ids);
        if (distinct && set.size() != ids.size()) {
            throw FieldErrors.single(pointer, FieldErrorCode.DUPLICATE_VALUE, "Ids must be distinct.");
        }
        return set;
    }
}
