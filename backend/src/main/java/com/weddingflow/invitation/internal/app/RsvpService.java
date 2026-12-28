package com.weddingflow.invitation.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.guest.GuestRsvp;
import com.weddingflow.guest.GuestRsvp.PlusOneDetails;
import com.weddingflow.guest.GuestRsvp.RsvpHousehold;
import com.weddingflow.guest.GuestRsvp.RsvpMember;
import com.weddingflow.invitation.RsvpSubmitted;
import com.weddingflow.invitation.internal.app.RsvpSubmission.AnswerInput;
import com.weddingflow.invitation.internal.app.RsvpSubmission.PlusOneInput;
import com.weddingflow.invitation.internal.persistence.InvitationSql;
import com.weddingflow.invitation.internal.persistence.InvitationSql.InvitationRow;
import com.weddingflow.invitation.internal.persistence.InvitationSql.ResolvedToken;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql.PersonalRow;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql.ResolvedPersonalToken;
import com.weddingflow.invitation.internal.persistence.RsvpSql;
import com.weddingflow.invitation.internal.persistence.RsvpSql.ResponseRow;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.EmailRequest;
import com.weddingflow.notification.EnqueueResult;
import com.weddingflow.notification.OutboundEmails;
import com.weddingflow.platform.crypto.TokenCodec;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.InvitationId;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.TextInput;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.PublicWeddingDetails;
import com.weddingflow.wedding.WeddingAccess;
import com.weddingflow.wedding.WeddingQueries;
import com.weddingflow.wedding.WeddingQueries.MealOptionRef;

/**
 * The public RSVP (API.md §B7; RSVP-1…10, US-05, D-22): the household's page and its answers.
 * The tenant comes only from the token (resolved by the definer lookup, TENANCY §4.1) and is bound
 * inside each transaction. Every unusable-link cause (revoked, regenerated in between, the
 * wedding no longer {@code PLANNING}, the household gone) is the same generic 404
 * {@code invalid-invitation} (RSVP-7, PROBLEM_TYPES §3).
 *
 * <p>Submit follows CONCURRENCY §5: L2 invitation {@code FOR UPDATE} with the generation re-check →
 * window → version → L3 household → L4 plus-ones (removals and edits ascending id, then additions)
 * → L5 answers and history → invitation {@code rsvp_version + 1} → L8 coalesced confirmation
 * (D-18) → {@link RsvpSubmitted}.
 */
@Service
public class RsvpService {

    /** PROBLEM_TYPES §3: the one detail of every invalid-link response. */
    public static final String INVALID_DETAIL = "This invitation link is not valid. Please ask the couple for a new link.";

    static final int NOTES_MAX = 500;
    static final int MAX_ANSWERS = 200;
    /**
     * A request-size guard, not the allowance: the real limits (each bringer's own allowance, the
     * household pool for the rest; RSVP-4, D-106) are checked under L3. 100 covers the pool (≤ 10)
     * plus nine adults at the maximum of 10 each; a household whose allowances add up to more is
     * refused here with {@code TOO_MANY_PLUS_ONES} (accepted: far beyond a real household).
     */
    static final int MAX_PLUS_ONES = 100;

    private final InvitationSql invitations;
    private final PersonalInvitationSql personal;
    private final RsvpSql rsvp;
    private final GuestRsvp guests;
    private final WeddingQueries weddings;
    private final OutboundEmails emails;
    private final TokenCodec tokens;
    private final TenantContext tenant;
    private final ApplicationEventPublisher events;
    private final JsonMapper json;
    private final Clock clock;
    private final WeddingAccess access;

    RsvpService(InvitationSql invitations, PersonalInvitationSql personal, RsvpSql rsvp, GuestRsvp guests,
                WeddingQueries weddings, OutboundEmails emails, TokenCodec tokens, TenantContext tenant,
                ApplicationEventPublisher events, JsonMapper json, Clock clock, WeddingAccess access) {
        this.invitations = invitations;
        this.personal = personal;
        this.rsvp = rsvp;
        this.guests = guests;
        this.weddings = weddings;
        this.emails = emails;
        this.tokens = tokens;
        this.tenant = tenant;
        this.events = events;
        this.json = json;
        this.clock = clock;
        this.access = access;
    }

    /**
     * LLD §9.3 steps 1–2: the {@code Authorization} header's token, decoded (43 base64url
     * characters → 32 bytes, else no DB lookup) and resolved by its SHA-256: a household link
     * first, then a personal link (D-106). Empty for every cause of an unusable link. Outside any
     * transaction; the token is dropped here.
     */
    public Optional<InvitationPrincipal> resolve(String encodedToken) {
        return tokens.decode(encodedToken)
                .map(tokens::hash)
                .flatMap(hash -> invitations.resolve(hash).map(RsvpService::principal)
                        .or(() -> personal.resolve(hash).map(RsvpService::principal)));
    }

    /**
     * {@code getPublicRsvp}: the page, read-only once the deadline passed (RSVP-5). The first
     * successful load sets {@code first_opened_at} (INV-3 {@code OPENED}) on the link that was used.
     */
    @RetryOnTransientDbError
    @Transactional
    public RsvpPage page(InvitationPrincipal principal) {
        WeddingId wedding = bind(principal);
        InvitationRow row = invitations.find(wedding.value(), principal.invitationId())
                .filter(r -> usable(r, principal))
                .orElseThrow(RsvpService::invalid);
        Optional<PersonalRow> link = personalLink(wedding, principal, row);
        PublicWeddingDetails details = planningDetails(wedding);
        RsvpHousehold household = guests.household(wedding, HouseholdId.of(principal.householdId()))
                .filter(h -> !h.anonymized())
                .orElseThrow(RsvpService::invalid);
        Optional<RsvpMember> self = self(principal, household);
        Instant now = clock.instant();
        if (link.isPresent()) {
            if (link.get().firstOpenedAt() == null) {
                personal.markOpened(wedding.value(), link.get().id(), now);
            }
        } else if (row.firstOpenedAt() == null) {
            invitations.markOpened(wedding.value(), row.id(), now);
        }
        return build(wedding, details, household, self,
                link.map(PersonalRow::rsvpVersion).orElse(row.rsvpVersion()));
    }

    /** {@code submitPublicRsvp} (CONCURRENCY §5, §5a; LLD §6.4). */
    @RetryOnTransientDbError
    @Transactional
    public RsvpPage submit(InvitationPrincipal principal, RsvpSubmission request) {
        return save(principal, Optional.empty(), request);
    }

    /**
     * {@code getRecordedRsvp} (D-125): the household's form for a member who records an answer the
     * couple got by phone or in person. EDITOR or OWNER (the form carries dietary notes, D-57); the
     * whole household (scope {@code HOUSEHOLD}), also with personal links on (D-106); {@code closed}
     * says the deadline passed, which doesn't stop the couple. Marks nothing opened.
     */
    @Transactional(readOnly = true)
    public RsvpPage recordForm(WeddingId wedding, UUID invitationId) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.READ);
        InvitationRow row = invitations.find(wedding.value(), invitationId).orElseThrow(RsvpService::notFound);
        if (row.anonymizedAt() != null) {
            throw anonymized();
        }
        PublicWeddingDetails details = weddings.publicDetails(wedding).orElseThrow(RsvpService::notFound);
        RsvpHousehold household = guests.household(wedding, HouseholdId.of(row.householdId()))
                .filter(h -> !h.anonymized())
                .orElseThrow(RsvpService::anonymized);
        return build(wedding, details, household, Optional.empty(), row.rsvpVersion());
    }

    /**
     * {@code recordRsvp} (D-125, amends D-54): a member records or changes the household's answers.
     * The tenant and the member come from the session (never from the body); EDITOR or OWNER, on a
     * wedding in {@code PLANNING}. The same save as the household link (CONCURRENCY §5): the same
     * validation, locks, history and {@link RsvpSubmitted}, so the dashboard and seating react as to
     * a guest's answer, with three differences: the deadline doesn't apply, the link's state
     * (revoked, regenerated) doesn't matter, and no confirmation email goes to the guests. The
     * history entry names the member ({@code recorded_by_user_id}, V24).
     */
    @RetryOnTransientDbError
    @Transactional
    public RsvpPage record(WeddingId wedding, UUID invitationId, RsvpSubmission request) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (ctx.status() != WeddingStatus.PLANNING) {
            throw new DomainProblem(ProblemType.WEDDING_NOT_PLANNING, "The wedding is no longer in planning.",
                    Map.of("weddingStatus", ctx.status().name()));
        }
        InvitationRow row = invitations.find(wedding.value(), invitationId).orElseThrow(RsvpService::notFound);
        return save(new InvitationPrincipal(wedding.value(), row.id(), row.householdId(), row.tokenGeneration()),
                Optional.of(ctx.userId()), request);
    }

    /**
     * The one save of both paths. {@code recordedBy} empty = the guest's own link (household or
     * personal); present = a member in the portal (D-125), always the household scope.
     */
    private RsvpPage save(InvitationPrincipal principal, Optional<UserId> recordedBy, RsvpSubmission request) {
        boolean recorded = recordedBy.isPresent();
        Validated input = validate(request);
        WeddingId wedding = bind(principal);
        HouseholdId householdId = HouseholdId.of(principal.householdId());
        InvitationRow row = invitations.lock(wedding.value(), principal.invitationId())                 // L2
                .filter(r -> recorded ? r.householdId().equals(principal.householdId()) : usable(r, principal))
                .orElseThrow(recorded ? RsvpService::notFound : RsvpService::invalid);
        if (recorded && row.anonymizedAt() != null) {
            throw anonymized();
        }
        Optional<PersonalRow> link = personalLink(wedding, principal, row);       // read under the household's L2
        long current = link.map(PersonalRow::rsvpVersion).orElse(row.rsvpVersion());
        PublicWeddingDetails details = recorded
                ? weddings.publicDetails(wedding).orElseThrow(RsvpService::notFound)
                : planningDetails(wedding);
        if (!recorded && closed(details)) {
            throw new DomainProblem(ProblemType.RSVP_CLOSED, "Answers can no longer be changed.",
                    Map.of("deadline", details.rsvpDeadline().orElseThrow().toString()));
        }
        if (current != input.rsvpVersion()) {
            throw stale(current);
        }
        // D-78: an anonymized household's link is revoked, and it takes no new plus-one either.
        RsvpHousehold household = guests.lockHousehold(wedding, householdId)                          // L3
                .filter(h -> !h.anonymized())
                .orElseThrow(recorded ? RsvpService::anonymized : RsvpService::invalid);
        Optional<RsvpMember> self = self(principal, household);   // D-106: re-checked under L3
        Members members = Members.of(household, self);
        if (!members.regular().keySet().equals(input.answers().keySet())
                || !members.plusOnes().keySet().containsAll(input.keptPlusOnes())) {
            throw stale(current);
        }
        FieldErrors errors = new FieldErrors();
        Map<UUID, UUID> bringerOf = bringers(input, members, self, errors);
        if (errors.items().isEmpty()) {
            checkAllowances(input, members, bringerOf, errors);
        }
        Set<UUID> activeMeals = weddings.mealOptions(wedding).stream().filter(MealOptionRef::active)
                .map(MealOptionRef::id).collect(Collectors.toSet());
        input.answers().forEach((guest, a) -> checkMeal(a, activeMeals, errors));
        input.plusOnes().forEach(p -> checkMeal(p.answer(), activeMeals, errors));
        errors.throwIfAny();

        Instant now = clock.instant();
        Map<UUID, ResponseRow> before = rsvp.householdResponses(wedding.value(), householdId.value()).stream()
                .collect(Collectors.toMap(ResponseRow::guestId, r -> r));
        List<Map<String, String>> changes = new ArrayList<>();
        Map<UUID, ValidAnswer> answers = new LinkedHashMap<>();
        for (Map.Entry<UUID, ValidAnswer> e : input.answers().entrySet()) {
            answers.put(e.getKey(), e.getValue());
            diffAnswer(changes, e.getKey(), Optional.ofNullable(before.get(e.getKey())), Optional.of(e.getValue()));
        }

        // L4: existing plus-ones ascending (removals and edits), then the new ones (CONCURRENCY §7).
        Map<UUID, ValidPlusOne> kept = input.plusOnes().stream().filter(p -> p.existingId().isPresent())
                .collect(Collectors.toMap(p -> p.existingId().get(), p -> p));
        for (Map.Entry<UUID, RsvpMember> e : new TreeMap<>(members.plusOnes()).entrySet()) {
            UUID id = e.getKey();
            RsvpMember member = e.getValue();
            ValidPlusOne next = kept.get(id);
            if (next == null) {
                diffPerson(changes, id, Optional.of(member), Optional.empty(), Optional.empty());
                diffAnswer(changes, id, Optional.ofNullable(before.get(id)), Optional.empty());
                if (!guests.removePlusOne(wedding, householdId, GuestId.of(id))) {
                    throw stale(current);
                }
            } else {
                diffPerson(changes, id, Optional.of(member), Optional.of(next.details()),
                        member.broughtBy().map(GuestId::value));
                diffAnswer(changes, id, Optional.ofNullable(before.get(id)), Optional.of(next.answer()));
                if (!guests.updatePlusOne(wedding, householdId, GuestId.of(id), next.details())) {
                    throw stale(current);
                }
                answers.put(id, next.answer());
            }
        }
        for (int i = 0; i < input.plusOnes().size(); i++) {
            ValidPlusOne added = input.plusOnes().get(i);
            if (added.existingId().isEmpty()) {
                Optional<UUID> bringer = Optional.ofNullable(bringerOf.get(newKey(i)));
                UUID id = guests.addPlusOne(wedding, householdId, added.details(), bringer.map(GuestId::of)).value();
                diffPerson(changes, id, Optional.empty(), Optional.of(added.details()), bringer);
                diffAnswer(changes, id, Optional.empty(), Optional.of(added.answer()));
                answers.put(id, added.answer());
            }
        }

        // L5: answers and history; then the versions (L2 held).
        UUID submission = Ids.newId();
        answers.forEach((guest, a) -> rsvp.upsert(wedding.value(), householdId.value(), guest, a.attending(),
                a.mealOptionId().orElse(null), a.dietaryNotes().orElse(null), submission, now));
        long version;
        if (link.isPresent()) {
            version = personal.recordResponse(wedding.value(), link.get().id(), now);
            invitations.recordMemberResponse(wedding.value(), row.id(), now);    // the household form is stale
        } else {
            // D-125: a recorded answer leaves first_opened_at alone; nobody opened the link.
            version = recorded ? invitations.recordMemberResponse(wedding.value(), row.id(), now)
                    : invitations.recordResponse(wedding.value(), row.id(), now);
            personal.bumpVersions(wedding.value(), scopesChanged(changes, members, bringerOf), now);
        }
        rsvp.insertSubmission(submission, wedding.value(), row.id(), now,
                recorded ? row.tokenGeneration() : principal.tokenGeneration(), version,
                json.writeValueAsString(changes), principal.guestId().orElse(null),
                recordedBy.map(UserId::value).orElse(null));

        // L8 (D-18): one summary email, coalesced over quick edits; no link in it. A personal link's
        // goes to the person (their own answers only), never to the household's contact (D-106).
        // D-125: an answer the couple records sends none (the guests told the couple themselves).
        Optional<String> recipient = recorded ? Optional.empty() : link.isPresent()
                ? guests.contactOf(wedding, GuestId.of(principal.guestId().orElseThrow()))
                : household.contactEmail();
        UUID contentRef = link.map(PersonalRow::id).orElse(householdId.value());
        boolean confirmation = recipient.map(email -> emails.enqueue(new EmailRequest.Coalesced(
                wedding, EmailKind.RSVP_CONFIRMATION, contentRef, email, details.locale(),
                RsvpConfirmationEmailContent.coalesceKey(contentRef))))
                .map(result -> result == EnqueueResult.ENQUEUED || result == EnqueueResult.COALESCED)
                .orElse(false);
        events.publishEvent(new RsvpSubmitted(wedding, InvitationId.of(row.id()), householdId, submission,
                answers.keySet().stream().map(GuestId::of).collect(Collectors.toSet()), now));

        RsvpHousehold saved = guests.household(wedding, householdId).orElseThrow(RsvpService::invalid);
        return build(wedding, details, saved, self(principal, saved), version).withConfirmation(confirmation);
    }

    // ---- page ---------------------------------------------------------------------------------

    private RsvpPage build(WeddingId wedding, PublicWeddingDetails details, RsvpHousehold household,
                           Optional<RsvpMember> self, long version) {
        Map<UUID, ResponseRow> responses = rsvp.householdResponses(wedding.value(), household.id().value()).stream()
                .collect(Collectors.toMap(ResponseRow::guestId, r -> r));
        Members members = Members.of(household, self);
        List<RsvpPage.Member> visible = household.members().stream()
                .filter(m -> !m.erased())
                .filter(m -> members.regular().containsKey(m.id().value()) || members.plusOnes().containsKey(m.id().value()))
                .map(m -> new RsvpPage.Member(m.id().value(), m.firstName(), m.lastName(), m.ageGroup(), m.origin(),
                        Optional.ofNullable(responses.get(m.id().value())).map(r -> new RsvpPage.Answer(r.attending(),
                                Optional.ofNullable(r.mealOptionId()), Optional.ofNullable(r.dietaryNotes()))),
                        members.allowanceOf(m.id().value()), m.broughtBy().map(GuestId::value)))
                .toList();
        List<RsvpPage.MealOption> meals = weddings.mealOptions(wedding).stream().filter(MealOptionRef::active)
                .map(o -> new RsvpPage.MealOption(o.id(), o.name())).toList();
        String name = self.map(m -> m.firstName() + m.lastName().map(l -> " " + l).orElse(""))
                .orElse(household.displayName());
        int allowance = self.map(m -> members.allowanceOf(m.id().value())).orElse(members.pool());
        return new RsvpPage(details, closed(details), details.rsvpDeadline(), name, allowance, version, visible, meals,
                Optional.empty(), self.isPresent() ? RsvpPage.Scope.PERSONAL : RsvpPage.Scope.HOUSEHOLD);
    }

    /**
     * The form's members split by role, and the plus-one slots (RSVP-4, D-106). Erased members
     * (PRV-3) aren't on the form and aren't touched by it; an erased plus-one still takes one slot,
     * of its bringer's allowance or of the household's pool. With {@code self} (a personal link)
     * the form holds only that person and the plus-ones they brought.
     */
    private record Members(Map<UUID, RsvpMember> regular, Map<UUID, RsvpMember> plusOnes, int pool,
                           Map<UUID, Integer> allowances) {

        static Members of(RsvpHousehold household, Optional<RsvpMember> self) {
            Map<UUID, RsvpMember> regular = new HashMap<>();
            Map<UUID, RsvpMember> plusOnes = new HashMap<>();
            Map<UUID, Integer> erasedOf = new HashMap<>();
            int erasedPool = 0;
            Optional<UUID> only = self.map(m -> m.id().value());
            for (RsvpMember m : household.members()) {
                Optional<UUID> bringer = m.broughtBy().map(GuestId::value);
                boolean inScope = only.isEmpty() || only.get().equals(m.id().value()) || bringer.equals(only);
                if (m.erased()) {
                    if (m.origin() == GuestOrigin.PLUS_ONE) {
                        if (bringer.isPresent()) {
                            erasedOf.merge(bringer.get(), 1, Integer::sum);
                        } else {
                            erasedPool++;
                        }
                    }
                } else if (inScope && m.origin() == GuestOrigin.PLUS_ONE) {
                    plusOnes.put(m.id().value(), m);
                } else if (inScope) {
                    regular.put(m.id().value(), m);
                }
            }
            Map<UUID, Integer> allowances = new HashMap<>();
            for (RsvpMember m : household.members()) {
                if (m.origin() != GuestOrigin.PLUS_ONE) {
                    allowances.put(m.id().value(),
                            Math.max(0, m.plusOneAllowance() - erasedOf.getOrDefault(m.id().value(), 0)));
                }
            }
            int pool = only.isPresent() ? 0 : Math.max(0, household.plusOneAllowance() - erasedPool);
            return new Members(regular, plusOnes, pool, allowances);
        }

        /** The plus-ones this member may still name (erased ones counted as used); 0 for plus-ones. */
        int allowanceOf(UUID member) {
            return allowances.getOrDefault(member, 0);
        }
    }

    /**
     * D-106: each plus-one's bringer ({@code existingId} or {@link #newKey} → bringer; absent = the
     * pool). An existing plus-one keeps its bringer; a new one is brought by the named member,
     * which must be a non-erased member who isn't a plus-one (else the household changed under the
     * form: {@code stale-rsvp}); a personal link's new plus-ones are always its own person's.
     */
    private Map<UUID, UUID> bringers(Validated input, Members members, Optional<RsvpMember> self,
                                     FieldErrors errors) {
        Map<UUID, UUID> out = new HashMap<>();
        for (int i = 0; i < input.plusOnes().size(); i++) {
            ValidPlusOne p = input.plusOnes().get(i);
            String pointer = "/plusOnes/" + i + "/broughtByGuestId";
            if (p.existingId().isPresent()) {
                Optional<UUID> current = members.plusOnes().get(p.existingId().get()).broughtBy().map(GuestId::value);
                if (p.broughtBy().isPresent() && !p.broughtBy().equals(current)) {
                    errors.add(pointer, FieldErrorCode.UNKNOWN_VALUE);          // a bringer can't change
                }
                current.ifPresent(b -> out.put(p.existingId().get(), b));
            } else if (self.isPresent()) {
                UUID person = self.get().id().value();
                if (p.broughtBy().isPresent() && !p.broughtBy().get().equals(person)) {
                    errors.add(pointer, FieldErrorCode.UNKNOWN_VALUE);
                }
                out.put(newKey(i), person);
            } else if (p.broughtBy().isPresent()) {
                if (!members.regular().containsKey(p.broughtBy().get())) {
                    throw stale(input.rsvpVersion());
                }
                out.put(newKey(i), p.broughtBy().get());
            }
        }
        return out;
    }

    /** RSVP-4, D-106: every bringer within its own allowance, the rest within the household's pool. */
    private static void checkAllowances(Validated input, Members members, Map<UUID, UUID> bringerOf,
                                        FieldErrors errors) {
        Map<UUID, Integer> perBringer = new HashMap<>();
        int pool = 0;
        for (int i = 0; i < input.plusOnes().size(); i++) {
            ValidPlusOne p = input.plusOnes().get(i);
            UUID bringer = bringerOf.get(p.existingId().orElse(newKey(i)));
            if (bringer == null) {
                pool++;
            } else {
                perBringer.merge(bringer, 1, Integer::sum);
            }
        }
        boolean over = pool > members.pool()
                || perBringer.entrySet().stream().anyMatch(e -> e.getValue() > members.allowanceOf(e.getKey()));
        if (over) {
            errors.add("/plusOnes", FieldErrorCode.TOO_MANY_PLUS_ONES);
        }
    }

    /** A placeholder key for the i-th plus-one of the request when it is new (it has no id yet). */
    private static UUID newKey(int index) {
        return new UUID(0L, index);
    }

    /**
     * CONCURRENCY §5a: after a household-link save, the personal links whose scope changed (a
     * member's own answer, or a plus-one they brought) get {@code rsvp_version + 1}.
     */
    private static Set<UUID> scopesChanged(List<Map<String, String>> changes, Members members,
                                           Map<UUID, UUID> bringerOf) {
        Set<UUID> owners = new HashSet<>();
        for (Map<String, String> change : changes) {
            UUID guest = UUID.fromString(change.get("guestId"));
            if (members.regular().containsKey(guest)) {
                owners.add(guest);
            } else if (members.plusOnes().containsKey(guest)) {
                members.plusOnes().get(guest).broughtBy().map(GuestId::value).ifPresent(owners::add);
            } else if ("broughtByGuestId".equals(change.get("field")) && change.get("to") != null) {
                owners.add(UUID.fromString(change.get("to")));                    // a new plus-one's bringer
            }
        }
        return owners;
    }

    // ---- validation (no DB) ---------------------------------------------------------------------

    private record ValidAnswer(boolean attending, Optional<UUID> mealOptionId, Optional<String> dietaryNotes,
                               String pointer) {
    }

    private record ValidPlusOne(Optional<UUID> existingId, PlusOneDetails details, ValidAnswer answer,
                                Optional<UUID> broughtBy) {
    }

    private record Validated(long rsvpVersion, Map<UUID, ValidAnswer> answers, List<ValidPlusOne> plusOnes) {

        Set<UUID> keptPlusOnes() {
            return plusOnes.stream().flatMap(p -> p.existingId().stream()).collect(Collectors.toSet());
        }
    }

    private static Validated validate(RsvpSubmission request) {
        FieldErrors errors = new FieldErrors();
        if (request.rsvpVersion() == null) {
            errors.add("/rsvpVersion", FieldErrorCode.REQUIRED);
        }
        List<AnswerInput> answerInputs = request.answers() == null ? List.of() : request.answers();
        List<PlusOneInput> plusOneInputs = request.plusOnes() == null ? List.of() : request.plusOnes();
        if (request.answers() == null) {
            errors.add("/answers", FieldErrorCode.REQUIRED);
        } else if (answerInputs.size() > MAX_ANSWERS) {
            throw FieldErrors.single("/answers", FieldErrorCode.TOO_MANY_ITEMS, "Too many answers.");
        }
        if (plusOneInputs.size() > MAX_PLUS_ONES) {
            throw FieldErrors.single("/plusOnes", FieldErrorCode.TOO_MANY_PLUS_ONES, "Too many plus-ones.");
        }
        Map<UUID, ValidAnswer> answers = new LinkedHashMap<>();
        for (int i = 0; i < answerInputs.size(); i++) {
            AnswerInput a = answerInputs.get(i);
            String pointer = "/answers/" + i;
            if (a == null) {
                errors.add(pointer, FieldErrorCode.REQUIRED);
                continue;
            }
            ValidAnswer answer = answer(a.attending(), a.mealOptionId(), a.dietaryNotes(), pointer, errors);
            if (a.guestId() == null) {
                errors.add(pointer + "/guestId", FieldErrorCode.REQUIRED);
            } else if (answers.containsKey(a.guestId())) {
                errors.add(pointer + "/guestId", FieldErrorCode.DUPLICATE_VALUE);
            } else if (answer != null) {
                answers.put(a.guestId(), answer);
            }
        }
        List<ValidPlusOne> plusOnes = new ArrayList<>();
        Set<UUID> existing = new HashSet<>();
        for (int i = 0; i < plusOneInputs.size(); i++) {
            PlusOneInput p = plusOneInputs.get(i);
            String pointer = "/plusOnes/" + i;
            if (p == null) {
                errors.add(pointer, FieldErrorCode.REQUIRED);
                continue;
            }
            if (p.existingId() != null && !existing.add(p.existingId())) {
                errors.add(pointer + "/existingId", FieldErrorCode.DUPLICATE_VALUE);
            }
            Optional<PlusOneDetails> details = PlusOneDetails.of(p.firstName(), p.lastName(), p.ageGroup(), pointer,
                    errors);
            ValidAnswer answer = answer(p.attending(), p.mealOptionId(), p.dietaryNotes(), pointer, errors);
            if (details.isPresent() && answer != null) {
                plusOnes.add(new ValidPlusOne(Optional.ofNullable(p.existingId()), details.get(), answer,
                        Optional.ofNullable(p.broughtByGuestId())));
            }
        }
        errors.throwIfAny();
        return new Validated(request.rsvpVersion(), answers, plusOnes);
    }

    /** RSVP-3: meal and notes only when attending (the DB CHECKs); notes ≤ 500, multi-line. */
    private static ValidAnswer answer(Boolean attending, UUID meal, String rawNotes, String pointer,
                                      FieldErrors errors) {
        int before = errors.items().size();
        if (attending == null) {
            errors.add(pointer + "/attending", FieldErrorCode.REQUIRED);
        }
        String notes = TextInput.normalize(rawNotes);
        if (notes != null && notes.isEmpty()) {
            notes = null;
        }
        boolean yes = Boolean.TRUE.equals(attending);
        if (meal != null && !yes) {
            errors.add(pointer + "/mealOptionId", FieldErrorCode.ONLY_WHEN_ATTENDING);
        }
        if (notes != null) {
            if (!yes) {
                errors.add(pointer + "/dietaryNotes", FieldErrorCode.ONLY_WHEN_ATTENDING);
            } else if (notes.codePointCount(0, notes.length()) > NOTES_MAX) {
                errors.add(pointer + "/dietaryNotes", FieldErrorCode.TOO_LONG);
            } else if (TextInput.hasForbiddenControlCharacters(notes, true)) {
                errors.add(pointer + "/dietaryNotes", FieldErrorCode.INVALID_CHARACTERS);
            }
        }
        if (errors.items().size() != before) {
            return null;
        }
        return new ValidAnswer(yes, Optional.ofNullable(meal), Optional.ofNullable(notes), pointer);
    }

    /** RSVP-3: only an active option of this wedding (retiring one never invalidates old answers). */
    private static void checkMeal(ValidAnswer answer, Set<UUID> activeMeals, FieldErrors errors) {
        answer.mealOptionId().filter(id -> !activeMeals.contains(id))
                .ifPresent(id -> errors.add(answer.pointer() + "/mealOptionId", FieldErrorCode.MEAL_NOT_ACTIVE));
    }

    // ---- history diff (RSVP-9, LLD §3.4): one entry per changed field ----------------------------

    private static void diffAnswer(List<Map<String, String>> changes, UUID guest, Optional<ResponseRow> from,
                                   Optional<ValidAnswer> to) {
        change(changes, guest, "attending", from.map(r -> String.valueOf(r.attending())),
                to.map(a -> String.valueOf(a.attending())));
        change(changes, guest, "mealOptionId", from.map(ResponseRow::mealOptionId).map(UUID::toString),
                to.flatMap(ValidAnswer::mealOptionId).map(UUID::toString));
        change(changes, guest, "dietaryNotes", from.map(ResponseRow::dietaryNotes),
                to.flatMap(ValidAnswer::dietaryNotes));
    }

    /** {@code bringer}: D-106, the plus-one's bringer after the change (it never changes for an existing one). */
    private static void diffPerson(List<Map<String, String>> changes, UUID guest, Optional<RsvpMember> from,
                                   Optional<PlusOneDetails> to, Optional<UUID> bringer) {
        change(changes, guest, "firstName", from.map(RsvpMember::firstName), to.map(PlusOneDetails::firstName));
        change(changes, guest, "lastName", from.flatMap(RsvpMember::lastName), to.flatMap(PlusOneDetails::lastName));
        change(changes, guest, "ageGroup", from.map(m -> m.ageGroup().name()), to.map(d -> d.ageGroup().name()));
        change(changes, guest, "broughtByGuestId",
                from.flatMap(RsvpMember::broughtBy).map(b -> b.value().toString()),
                to.isPresent() ? bringer.map(UUID::toString) : Optional.empty());
    }

    private static void change(List<Map<String, String>> changes, UUID guest, String field, Optional<String> from,
                               Optional<String> to) {
        if (!Objects.equals(from.orElse(null), to.orElse(null))) {
            Map<String, String> entry = new LinkedHashMap<>();
            entry.put("guestId", guest.toString());
            entry.put("field", field);
            entry.put("from", from.orElse(null));
            entry.put("to", to.orElse(null));
            changes.add(entry);
        }
    }

    // ---- helpers ------------------------------------------------------------------------------

    private WeddingId bind(InvitationPrincipal principal) {
        WeddingId wedding = WeddingId.of(principal.weddingId());
        tenant.bindWedding(wedding);
        return wedding;
    }

    /**
     * CONCURRENCY §5 step 2, §16: not revoked or anonymized, and still the generation the token
     * resolved to. For a personal link (D-106) the household's invitation must only still be this
     * household's: its own link's state doesn't matter, the personal link's does ({@link #personalLink}).
     */
    private static boolean usable(InvitationRow row, InvitationPrincipal principal) {
        if (!row.householdId().equals(principal.householdId())) {
            return false;
        }
        return principal.personal() || (!row.linkDead() && row.tokenGeneration() == principal.tokenGeneration());
    }

    /**
     * D-106: a personal principal's link, read under the caller's view of the household invitation
     * (L2 on submit): the switch on, the link alive, the same generation, household and person.
     * Empty for a household principal; an unusable personal link → the generic 404.
     */
    private Optional<PersonalRow> personalLink(WeddingId wedding, InvitationPrincipal principal, InvitationRow row) {
        if (!principal.personal()) {
            return Optional.empty();
        }
        PersonalRow link = personal.find(wedding.value(), principal.personalInvitationId().orElseThrow())
                .filter(p -> row.personalLinks() && !p.linkDead()
                        && p.tokenGeneration() == principal.tokenGeneration()
                        && p.householdId().equals(principal.householdId())
                        && Optional.of(p.guestId()).equals(principal.guestId()))
                .orElseThrow(RsvpService::invalid);
        return Optional.of(link);
    }

    /**
     * D-106: a personal principal's person among the household's members, still allowed a personal
     * link (an un-erased adult who isn't a plus-one), else the generic 404. Empty for a household
     * principal.
     */
    private static Optional<RsvpMember> self(InvitationPrincipal principal, RsvpHousehold household) {
        if (principal.guestId().isEmpty()) {
            return Optional.empty();
        }
        UUID guest = principal.guestId().get();
        return Optional.of(household.members().stream()
                .filter(m -> m.id().value().equals(guest) && !m.erased() && m.ageGroup() == AgeGroup.ADULT
                        && m.origin() != GuestOrigin.PLUS_ONE)
                .findFirst()
                .orElseThrow(RsvpService::invalid));
    }

    /** INV-7: links work only while the wedding is {@code PLANNING}. */
    private PublicWeddingDetails planningDetails(WeddingId wedding) {
        return weddings.publicDetails(wedding).filter(d -> d.status() == WeddingStatus.PLANNING)
                .orElseThrow(RsvpService::invalid);
    }

    /** RSVP-5: open while today, in the wedding's zone, is on or before the deadline. */
    private boolean closed(PublicWeddingDetails details) {
        LocalDate today = LocalDate.ofInstant(clock.instant(), details.zone());
        return details.rsvpDeadline().map(today::isAfter).orElse(false);
    }

    private static InvitationPrincipal principal(ResolvedToken t) {
        return new InvitationPrincipal(t.weddingId(), t.invitationId(), t.householdId(), t.tokenGeneration());
    }

    private static InvitationPrincipal principal(ResolvedPersonalToken t) {
        return new InvitationPrincipal(t.weddingId(), t.invitationId(), t.householdId(), t.tokenGeneration(),
                Optional.of(t.personalInvitationId()), Optional.of(t.guestId()));
    }

    private static DomainProblem notFound() {
        return new DomainProblem(ProblemType.NOT_FOUND, "Not found.");
    }

    /** D-125: an erased or retained household (PRV-2/3) takes no recorded answer either. */
    private static DomainProblem anonymized() {
        return new DomainProblem(ProblemType.CONFLICT, "This household's details were removed for good.",
                Map.of("code", "ANONYMIZED"));
    }

    static DomainProblem invalid() {
        return new DomainProblem(ProblemType.INVALID_INVITATION, INVALID_DETAIL);
    }

    private static DomainProblem stale(long current) {
        return new DomainProblem(ProblemType.STALE_RSVP, "The answers changed since the form was loaded. Please reload.",
                Map.of("currentRsvpVersion", current));
    }
}
