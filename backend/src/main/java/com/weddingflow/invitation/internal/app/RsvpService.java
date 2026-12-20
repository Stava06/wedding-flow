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
import com.weddingflow.invitation.internal.persistence.RsvpSql;
import com.weddingflow.invitation.internal.persistence.RsvpSql.ResponseRow;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.EmailRequest;
import com.weddingflow.notification.EnqueueResult;
import com.weddingflow.notification.OutboundEmails;
import com.weddingflow.platform.crypto.TokenCodec;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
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
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.PublicWeddingDetails;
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
    static final int MAX_PLUS_ONES = 10;

    private final InvitationSql invitations;
    private final RsvpSql rsvp;
    private final GuestRsvp guests;
    private final WeddingQueries weddings;
    private final OutboundEmails emails;
    private final TokenCodec tokens;
    private final TenantContext tenant;
    private final ApplicationEventPublisher events;
    private final JsonMapper json;
    private final Clock clock;

    RsvpService(InvitationSql invitations, RsvpSql rsvp, GuestRsvp guests, WeddingQueries weddings,
                OutboundEmails emails, TokenCodec tokens, TenantContext tenant, ApplicationEventPublisher events,
                JsonMapper json, Clock clock) {
        this.invitations = invitations;
        this.rsvp = rsvp;
        this.guests = guests;
        this.weddings = weddings;
        this.emails = emails;
        this.tokens = tokens;
        this.tenant = tenant;
        this.events = events;
        this.json = json;
        this.clock = clock;
    }

    /**
     * LLD §9.3 steps 1–2: the {@code Authorization} header's token, decoded (43 base64url
     * characters → 32 bytes, else no DB lookup) and resolved by its SHA-256. Empty for every
     * cause of an unusable link. Outside any transaction; the token is dropped here.
     */
    public Optional<InvitationPrincipal> resolve(String encodedToken) {
        return tokens.decode(encodedToken)
                .flatMap(token -> invitations.resolve(tokens.hash(token)))
                .map(RsvpService::principal);
    }

    /**
     * {@code getPublicRsvp}: the page, read-only once the deadline passed (RSVP-5). The first
     * successful load sets {@code first_opened_at} (INV-3 {@code OPENED}).
     */
    @RetryOnTransientDbError
    @Transactional
    public RsvpPage page(InvitationPrincipal principal) {
        WeddingId wedding = bind(principal);
        InvitationRow row = invitations.find(wedding.value(), principal.invitationId())
                .filter(r -> usable(r, principal))
                .orElseThrow(RsvpService::invalid);
        PublicWeddingDetails details = planningDetails(wedding);
        if (row.firstOpenedAt() == null) {
            invitations.markOpened(wedding.value(), row.id(), clock.instant());
        }
        RsvpHousehold household = guests.household(wedding, HouseholdId.of(principal.householdId()))
                .filter(h -> !h.anonymized())
                .orElseThrow(RsvpService::invalid);
        return build(wedding, details, household, row.rsvpVersion());
    }

    /** {@code submitPublicRsvp} (CONCURRENCY §5, LLD §6.4). */
    @RetryOnTransientDbError
    @Transactional
    public RsvpPage submit(InvitationPrincipal principal, RsvpSubmission request) {
        Validated input = validate(request);
        WeddingId wedding = bind(principal);
        HouseholdId householdId = HouseholdId.of(principal.householdId());
        InvitationRow row = invitations.lock(wedding.value(), principal.invitationId())                 // L2
                .filter(r -> usable(r, principal))
                .orElseThrow(RsvpService::invalid);
        PublicWeddingDetails details = planningDetails(wedding);
        if (closed(details)) {
            throw new DomainProblem(ProblemType.RSVP_CLOSED, "Answers can no longer be changed.",
                    Map.of("deadline", details.rsvpDeadline().orElseThrow().toString()));
        }
        if (row.rsvpVersion() != input.rsvpVersion()) {
            throw stale(row.rsvpVersion());
        }
        // D-78: an anonymized household's link is revoked, and it takes no new plus-one either.
        RsvpHousehold household = guests.lockHousehold(wedding, householdId)                          // L3
                .filter(h -> !h.anonymized())
                .orElseThrow(RsvpService::invalid);
        Members members = Members.of(household);
        if (!members.regular().keySet().equals(input.answers().keySet())
                || !members.plusOnes().keySet().containsAll(input.keptPlusOnes())) {
            throw stale(row.rsvpVersion());
        }
        FieldErrors errors = new FieldErrors();
        if (input.plusOnes().size() > members.allowance()) {
            errors.add("/plusOnes", FieldErrorCode.TOO_MANY_PLUS_ONES);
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
                diffPerson(changes, id, Optional.of(member), Optional.empty());
                diffAnswer(changes, id, Optional.ofNullable(before.get(id)), Optional.empty());
                if (!guests.removePlusOne(wedding, householdId, GuestId.of(id))) {
                    throw stale(row.rsvpVersion());
                }
            } else {
                diffPerson(changes, id, Optional.of(member), Optional.of(next.details()));
                diffAnswer(changes, id, Optional.ofNullable(before.get(id)), Optional.of(next.answer()));
                if (!guests.updatePlusOne(wedding, householdId, GuestId.of(id), next.details())) {
                    throw stale(row.rsvpVersion());
                }
                answers.put(id, next.answer());
            }
        }
        for (ValidPlusOne added : input.plusOnes()) {
            if (added.existingId().isEmpty()) {
                UUID id = guests.addPlusOne(wedding, householdId, added.details()).value();
                diffPerson(changes, id, Optional.empty(), Optional.of(added.details()));
                diffAnswer(changes, id, Optional.empty(), Optional.of(added.answer()));
                answers.put(id, added.answer());
            }
        }

        // L5: answers and history; then the invitation's version (L2 held).
        UUID submission = Ids.newId();
        answers.forEach((guest, a) -> rsvp.upsert(wedding.value(), householdId.value(), guest, a.attending(),
                a.mealOptionId().orElse(null), a.dietaryNotes().orElse(null), submission, now));
        long version = invitations.recordResponse(wedding.value(), row.id(), now);
        rsvp.insertSubmission(submission, wedding.value(), row.id(), now, principal.tokenGeneration(), version,
                json.writeValueAsString(changes));

        // L8 (D-18): one summary email per household, coalesced over quick edits; no link in it.
        boolean confirmation = household.contactEmail().map(email -> emails.enqueue(new EmailRequest.Coalesced(
                wedding, EmailKind.RSVP_CONFIRMATION, householdId.value(), email, details.locale(),
                RsvpConfirmationEmailContent.coalesceKey(householdId.value()))))
                .map(result -> result == EnqueueResult.ENQUEUED || result == EnqueueResult.COALESCED)
                .orElse(false);
        events.publishEvent(new RsvpSubmitted(wedding, InvitationId.of(row.id()), householdId, submission,
                answers.keySet().stream().map(GuestId::of).collect(Collectors.toSet()), now));

        RsvpHousehold saved = guests.household(wedding, householdId).orElseThrow(RsvpService::invalid);
        return build(wedding, details, saved, version).withConfirmation(confirmation);
    }

    // ---- page ---------------------------------------------------------------------------------

    private RsvpPage build(WeddingId wedding, PublicWeddingDetails details, RsvpHousehold household, long version) {
        Map<UUID, ResponseRow> responses = rsvp.householdResponses(wedding.value(), household.id().value()).stream()
                .collect(Collectors.toMap(ResponseRow::guestId, r -> r));
        Members members = Members.of(household);
        List<RsvpPage.Member> visible = household.members().stream()
                .filter(m -> !m.erased())
                .map(m -> new RsvpPage.Member(m.id().value(), m.firstName(), m.lastName(), m.ageGroup(), m.origin(),
                        Optional.ofNullable(responses.get(m.id().value())).map(r -> new RsvpPage.Answer(r.attending(),
                                Optional.ofNullable(r.mealOptionId()), Optional.ofNullable(r.dietaryNotes())))))
                .toList();
        List<RsvpPage.MealOption> meals = weddings.mealOptions(wedding).stream().filter(MealOptionRef::active)
                .map(o -> new RsvpPage.MealOption(o.id(), o.name())).toList();
        return new RsvpPage(details, closed(details), details.rsvpDeadline(), household.displayName(),
                members.allowance(), version, visible, meals, Optional.empty());
    }

    /**
     * The household's live members split by role. Erased members (PRV-3) aren't on the form and
     * aren't touched by it; an erased plus-one still takes one of the allowance's slots (RSVP-4).
     */
    private record Members(Map<UUID, RsvpMember> regular, Map<UUID, RsvpMember> plusOnes, int allowance) {

        static Members of(RsvpHousehold household) {
            Map<UUID, RsvpMember> regular = new HashMap<>();
            Map<UUID, RsvpMember> plusOnes = new HashMap<>();
            int erasedPlusOnes = 0;
            for (RsvpMember m : household.members()) {
                if (m.erased()) {
                    erasedPlusOnes += m.origin() == GuestOrigin.PLUS_ONE ? 1 : 0;
                } else if (m.origin() == GuestOrigin.PLUS_ONE) {
                    plusOnes.put(m.id().value(), m);
                } else {
                    regular.put(m.id().value(), m);
                }
            }
            return new Members(regular, plusOnes, Math.max(0, household.plusOneAllowance() - erasedPlusOnes));
        }
    }

    // ---- validation (no DB) ---------------------------------------------------------------------

    private record ValidAnswer(boolean attending, Optional<UUID> mealOptionId, Optional<String> dietaryNotes,
                               String pointer) {
    }

    private record ValidPlusOne(Optional<UUID> existingId, PlusOneDetails details, ValidAnswer answer) {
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
                plusOnes.add(new ValidPlusOne(Optional.ofNullable(p.existingId()), details.get(), answer));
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

    private static void diffPerson(List<Map<String, String>> changes, UUID guest, Optional<RsvpMember> from,
                                   Optional<PlusOneDetails> to) {
        change(changes, guest, "firstName", from.map(RsvpMember::firstName), to.map(PlusOneDetails::firstName));
        change(changes, guest, "lastName", from.flatMap(RsvpMember::lastName), to.flatMap(PlusOneDetails::lastName));
        change(changes, guest, "ageGroup", from.map(m -> m.ageGroup().name()), to.map(d -> d.ageGroup().name()));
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

    /** CONCURRENCY §5 step 2, §16: not revoked or anonymized, and still the generation the token resolved to. */
    private static boolean usable(InvitationRow row, InvitationPrincipal principal) {
        return !row.linkDead() && row.tokenGeneration() == principal.tokenGeneration()
                && row.householdId().equals(principal.householdId());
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

    static DomainProblem invalid() {
        return new DomainProblem(ProblemType.INVALID_INVITATION, INVALID_DETAIL);
    }

    private static DomainProblem stale(long current) {
        return new DomainProblem(ProblemType.STALE_RSVP, "The answers changed since the form was loaded. Please reload.",
                Map.of("currentRsvpVersion", current));
    }
}
