package com.weddingflow.invitation.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.audit.Actor;
import com.weddingflow.audit.AuditAction;
import com.weddingflow.audit.AuditDetails;
import com.weddingflow.audit.AuditEntry;
import com.weddingflow.audit.AuditLog;
import com.weddingflow.audit.TargetRef;
import com.weddingflow.guest.GuestQueries;
import com.weddingflow.guest.GuestQueries.HouseholdContact;
import com.weddingflow.guest.GuestQueries.HouseholdSummary;
import com.weddingflow.invitation.internal.app.SendSummary.SkipReason;
import com.weddingflow.invitation.internal.app.SendSummary.Skipped;
import com.weddingflow.invitation.internal.persistence.InvitationSql;
import com.weddingflow.invitation.internal.persistence.InvitationSql.InvitationRow;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql.PersonalRow;
import com.weddingflow.invitation.internal.persistence.RsvpSql;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.EmailRequest;
import com.weddingflow.notification.OutboundEmails;
import com.weddingflow.platform.crypto.TokenCodec;
import com.weddingflow.platform.idempotency.IdempotencyKey;
import com.weddingflow.platform.idempotency.IdempotentExecutor;
import com.weddingflow.platform.idempotency.IdempotentExecutor.StoredResponse;
import com.weddingflow.platform.idempotency.RequestFingerprint;
import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.tx.ConcurrentMoveDetected;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.Page;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.MemberNames;
import com.weddingflow.wedding.PublicWeddingDetails;
import com.weddingflow.wedding.WeddingAccess;
import com.weddingflow.wedding.WeddingQueries;

/**
 * The couple's side of invitations (API.md §B6; INV-3…INV-7, J3). Every use case starts with
 * {@code WeddingAccess.require} in its own transaction, so the tenant is always the caller's
 * membership, never an id from the request (US-02). Lock order (CONCURRENCY §0.2): L0 idempotency
 * → L2 invitations (ascending id) → L8 email queue; the guest rows are read without locks.
 * Plaintext tokens exist only in memory, in {@link #revealLink} and the email renderer.
 */
@Service
public class InvitationService {

    static final int MAX_SEND = 500;
    static final String SEND_ROUTE = "/api/v1/weddings/{weddingId}/invitations/send";
    static final String INVITATION = "INVITATION";
    static final String PERSONAL_INVITATION = "PERSONAL_INVITATION";

    private final WeddingAccess access;
    private final WeddingQueries weddings;
    private final GuestQueries guests;
    private final InvitationSql sql;
    private final RsvpSql rsvp;
    private final JsonMapper json;
    private final OutboundEmails emails;
    private final IdempotentExecutor idempotency;
    private final TokenCodec tokens;
    private final AuditLog audit;
    private final Clock clock;
    private final String appBaseUrl;
    private final RateLimiter limits;
    private final PersonalInvitationSql personal;
    private final PersonalLinkReads personalReads;
    private final PersonalInvitationService personalLinks;
    private final MemberNames memberNames;

    InvitationService(WeddingAccess access, WeddingQueries weddings, GuestQueries guests, InvitationSql sql,
                      RsvpSql rsvp, JsonMapper json, OutboundEmails emails, IdempotentExecutor idempotency,
                      TokenCodec tokens, AuditLog audit, Clock clock,
                      @Value("${weddingflow.app.base-url}") String appBaseUrl, RateLimiter limits,
                      PersonalInvitationSql personal, PersonalLinkReads personalReads,
                      PersonalInvitationService personalLinks, MemberNames memberNames) {
        this.memberNames = memberNames;
        this.limits = limits;
        this.personal = personal;
        this.personalReads = personalReads;
        this.personalLinks = personalLinks;
        this.access = access;
        this.weddings = weddings;
        this.guests = guests;
        this.sql = sql;
        this.rsvp = rsvp;
        this.json = json;
        this.emails = emails;
        this.idempotency = idempotency;
        this.tokens = tokens;
        this.audit = audit;
        this.clock = clock;
        this.appBaseUrl = stripSlash(appBaseUrl);
    }

    /** A filter of the invitation list: display states (empty = all), one household, a name query. */
    public record ListQuery(Set<DisplayState> states, Optional<UUID> householdId, Optional<String> nameQuery) {
    }

    /** {@code listInvitations}, {@code searchInvitations}: filtered and sorted in memory (≤ ~500 rows, DBD §5). */
    @Transactional(readOnly = true)
    public Page<InvitationView> list(WeddingId wedding, ListQuery query, InvitationSort sort, int page, int size) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        Map<UUID, HouseholdSummary> households = guests.householdSummaries(wedding, query.nameQuery()).stream()
                .collect(Collectors.toMap(h -> h.id().value(), Function.identity()));
        Map<UUID, Integer> attending = attendingCounts(wedding);
        List<InvitationRow> rows = sql.all(wedding.value()).stream()
                .filter(r -> households.containsKey(r.householdId()))
                .filter(r -> query.householdId().map(r.householdId()::equals).orElse(true))
                .toList();
        Map<UUID, List<PersonalInvitationView>> personalViews = personalReads.views(wedding, rows);   // D-106
        List<InvitationView> matching = rows.stream()
                .map(r -> InvitationView.of(r, households.get(r.householdId()),
                        attending.getOrDefault(r.householdId(), 0),
                        personalViews.getOrDefault(r.householdId(), List.of())))
                .filter(v -> query.states().isEmpty() || query.states().contains(v.displayState()))
                .sorted(comparator(sort))
                .toList();
        int from = (int) Math.min((long) page * size, matching.size());
        int to = Math.min(from + size, matching.size());
        return new Page<>(matching.subList(from, to), page, size, matching.size());
    }

    /** {@code getInvitation}. */
    @Transactional(readOnly = true)
    public InvitationView get(WeddingId wedding, UUID id) {
        access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        return view(wedding, sql.find(wedding.value(), id).orElseThrow(InvitationService::notFound));
    }

    /**
     * One RSVP history entry (RSVP-9); {@code changes} is empty once scrubbed (PRV-3).
     * {@code personalGuestId}: D-106, whose personal link answered; empty = the household link.
     * {@code recordedBy}: D-125, the member who recorded it in the portal; empty = the guest answered.
     */
    public record SubmissionView(UUID id, Instant submittedAt, int tokenGeneration, Optional<List<Change>> changes,
                                 Optional<UUID> personalGuestId, Optional<RecordedBy> recordedBy) {
    }

    /**
     * D-125: who recorded an answer. {@code displayName} only while they are a member of the wedding
     * (empty also when their account has no name); {@code formerMember} once they no longer are.
     */
    public record RecordedBy(UUID userId, Optional<String> displayName, boolean formerMember) {

        /** Never the name (HLD §9.1). */
        @Override
        public String toString() {
            return "RecordedBy[userId=" + userId + ", formerMember=" + formerMember + "]";
        }
    }

    public record Change(UUID guestId, String field, String from, String to) {
    }

    /**
     * {@code listRsvpSubmissions} (RSVP-9), newest first. For a {@code VIEWER} the
     * {@code dietaryNotes} entries are left out in SQL (D-57, D-67).
     */
    @Transactional(readOnly = true)
    public Page<SubmissionView> submissions(WeddingId wedding, UUID id, int page, int size) {
        WeddingContext ctx = access.require(wedding, WeddingRole.VIEWER, AccessIntent.READ);
        sql.find(wedding.value(), id).orElseThrow(InvitationService::notFound);
        boolean notes = ctx.role() != WeddingRole.VIEWER;
        List<RsvpSql.SubmissionRow> rows = rsvp.submissions(wedding.value(), id, notes, size, (long) page * size);
        Map<UserId, Optional<String>> members = memberNames.currentMembers(wedding, rows.stream()
                .map(RsvpSql.SubmissionRow::recordedByUserId).filter(Objects::nonNull).map(UserId::of)
                .collect(Collectors.toSet()));
        List<SubmissionView> items = rows.stream()
                .map(r -> new SubmissionView(r.id(), r.submittedAt(), r.tokenGeneration(),
                        Optional.ofNullable(r.changesJson()).map(this::changes),
                        Optional.ofNullable(r.personalGuestId()),
                        Optional.ofNullable(r.recordedByUserId()).map(UserId::of).map(user -> new RecordedBy(
                                user.value(), members.getOrDefault(user, Optional.empty()),
                                !members.containsKey(user)))))
                .toList();
        return new Page<>(items, page, size, rsvp.countSubmissions(wedding.value(), id));
    }

    private List<Change> changes(String changesJson) {
        return List.of(json.readValue(changesJson, Change[].class));
    }

    /**
     * {@code sendInvitations} (INV-4, CONCURRENCY §8, LLD §6.3): L0 idempotency row, then L2 on the
     * invitations ascending, then per invitation {@code SENDING} and one queued email keyed
     * {@code inv:{id}:{requestId}} (L8). Revoked invitations, invitations failed with
     * {@code LINK_UNREADABLE} (D-86: they need a regenerate, not a re-send), households without a
     * contact email and invitations already {@code SENDING} are skipped and reported. The emails go out
     * asynchronously; their outcome moves the invitation to {@code SENT} or {@code FAILED}. A first
     * execution takes a W2 token (API.md §A8: 30 an hour per wedding); a replay of a stored
     * response doesn't, so the SPA's same-key retries (§A7) are free.
     */
    @RetryOnTransientDbError
    @Transactional
    public SendSummary send(WeddingId wedding, IdempotencyKey key, List<UUID> invitationIds) {
        return send(wedding, key, invitationIds, null);
    }

    /**
     * As {@link #send(WeddingId, IdempotencyKey, List)}, plus personal links (D-106) by guest id: the
     * households' L2 for both kinds in one ascending pass, then the personal rows (issued now for a
     * person who never had one) {@code FOR UPDATE} ascending (CONCURRENCY §5a, §8). A person whose
     * household's switch is off, or who isn't an un-erased adult who isn't a plus-one, is skipped as
     * {@code NOT_ELIGIBLE}; one without an email address as {@code NO_CONTACT_EMAIL}. The email goes
     * to the person, as kind {@code INVITATION} with the personal invitation's id.
     */
    @RetryOnTransientDbError
    @Transactional
    public SendSummary send(WeddingId wedding, IdempotencyKey key, List<UUID> invitationIds, List<UUID> guestIds) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Set<UUID> ids = new HashSet<>();
        Set<UUID> people = new HashSet<>();
        validateSendIds(invitationIds, guestIds, ids, people);
        String canonical = "invitationIds=" + ids.stream().sorted().toList()
                + (people.isEmpty() ? "" : ";guestIds=" + people.stream().sorted().toList());
        return idempotency.execute(wedding, key, "POST " + SEND_ROUTE,
                        RequestFingerprint.of("POST", SEND_ROUTE, canonical), SendSummary.class,
                        () -> new StoredResponse<>(202, doSend(ctx, ids, people)))
                .response().body();
    }

    private SendSummary doSend(WeddingContext ctx, Set<UUID> ids, Set<UUID> people) {
        requirePlanning(ctx);
        limits.consume(RateLimit.W2, ctx.weddingId().value().toString());
        WeddingId wedding = ctx.weddingId();
        // D-106: the people's households (unlocked; re-checked under L2 below) and their invitations.
        Map<UUID, UUID> personalInvitationOf = new HashMap<>();
        for (UUID guest : people) {
            UUID household = guests.member(wedding, GuestId.of(guest)).map(m -> m.householdId().value())
                    .orElseThrow(InvitationService::notFound);
            personalInvitationOf.put(guest, sql.findByHousehold(wedding.value(), household)
                    .map(InvitationRow::id).orElseThrow(InvitationService::notFound));
        }
        Set<UUID> toLock = new HashSet<>(ids);
        toLock.addAll(personalInvitationOf.values());
        List<InvitationRow> allLocked = sql.lockForSend(wedding.value(), toLock);                 // L2 asc
        if (allLocked.size() != toLock.size()) {
            throw notFound();
        }
        List<InvitationRow> locked = allLocked.stream().filter(r -> ids.contains(r.id())).toList();
        Map<HouseholdId, HouseholdContact> contacts = guests.contactsOf(wedding,
                locked.stream().map(r -> HouseholdId.of(r.householdId())).toList());
        Locale locale = weddings.publicDetails(wedding).map(PublicWeddingDetails::locale)
                .orElseThrow(InvitationService::notFound);
        UUID requestId = Ids.newId();
        Instant now = clock.instant();
        List<UUID> queued = new ArrayList<>();
        List<Skipped> skipped = new ArrayList<>();
        for (InvitationRow row : locked) {
            Optional<String> email = Optional.ofNullable(contacts.get(HouseholdId.of(row.householdId())))
                    .flatMap(HouseholdContact::email);
            if (row.linkDead()) {
                skipped.add(new Skipped(row.id(), SkipReason.REVOKED));
            } else if (row.linkUnreadable()) {
                skipped.add(new Skipped(row.id(), SkipReason.LINK_UNREADABLE));
            } else if (email.isEmpty()) {
                skipped.add(new Skipped(row.id(), SkipReason.NO_CONTACT_EMAIL));
            } else if (row.deliveryStatus().equals("SENDING")) {
                skipped.add(new Skipped(row.id(), SkipReason.ALREADY_SENDING));
            } else {
                sql.markSending(wedding.value(), row.id(), requestId, now);
                emails.enqueue(new EmailRequest.Keyed(wedding, EmailKind.INVITATION, row.id(), email.get(), locale,
                        "inv:" + row.id() + ":" + requestId, OptionalLong.of(row.tokenGeneration()),
                        Optional.of(requestId)));                                                // L8
                queued.add(row.id());
            }
        }
        List<UUID> queuedGuests = people.isEmpty() ? List.of()
                : sendPersonal(wedding, allLocked, personalInvitationOf, locale, requestId, now, skipped);
        return new SendSummary(requestId, queued, skipped, queuedGuests);
    }

    /** D-106: the personal half of {@link #doSend}; the households' L2 is held. */
    private List<UUID> sendPersonal(WeddingId wedding, List<InvitationRow> locked, Map<UUID, UUID> invitationOf,
                                    Locale locale, UUID requestId, Instant now, List<Skipped> skipped) {
        Map<UUID, InvitationRow> byId = locked.stream().collect(Collectors.toMap(InvitationRow::id, r -> r));
        Map<UUID, GuestQueries.Member> eligible = new HashMap<>();
        for (UUID guest : new java.util.TreeSet<>(invitationOf.keySet())) {
            InvitationRow household = byId.get(invitationOf.get(guest));
            GuestQueries.Member member = guests.member(wedding, GuestId.of(guest))
                    .orElseThrow(InvitationService::notFound);
            if (!member.householdId().value().equals(household.householdId())) {
                throw new ConcurrentMoveDetected();          // moved before our L2: the retry reads it again
            }
            if (!household.personalLinks() || !member.personalLinkEligible()) {
                skipped.add(new Skipped(household.id(), SkipReason.NOT_ELIGIBLE, guest));
                continue;
            }
            if (personal.findByGuest(wedding.value(), guest).isEmpty()) {
                personalLinks.issue(wedding, household, guest);                       // a new row, ours
            }
            eligible.put(guest, member);
        }
        List<UUID> queued = new ArrayList<>();
        for (PersonalRow row : personal.lockForSend(wedding.value(), eligible.keySet())) {          // asc
            GuestQueries.Member member = eligible.get(row.guestId());
            UUID invitation = invitationOf.get(row.guestId());
            if (row.linkDead()) {
                skipped.add(new Skipped(invitation, SkipReason.REVOKED, row.guestId()));
            } else if (row.linkUnreadable()) {
                skipped.add(new Skipped(invitation, SkipReason.LINK_UNREADABLE, row.guestId()));
            } else if (member.email().isEmpty()) {
                skipped.add(new Skipped(invitation, SkipReason.NO_CONTACT_EMAIL, row.guestId()));
            } else if (row.deliveryStatus().equals("SENDING")) {
                skipped.add(new Skipped(invitation, SkipReason.ALREADY_SENDING, row.guestId()));
            } else {
                personal.markSending(wedding.value(), row.id(), requestId, now);
                emails.enqueue(new EmailRequest.Keyed(wedding, EmailKind.INVITATION, row.id(),
                        member.email().get(), locale, "inv:" + row.id() + ":" + requestId,
                        OptionalLong.of(row.tokenGeneration()), Optional.of(requestId)));            // L8
                queued.add(row.guestId());
            }
        }
        queued.sort(null);
        return queued;
    }

    /** The household's link, decrypted in memory (INV-5): never stored, logged or cached. */
    public record RevealedLink(String url, int tokenGeneration) {

        @Override
        public String toString() {
            return "RevealedLink[url redacted, tokenGeneration=" + tokenGeneration + "]";
        }
    }

    /**
     * {@code revealInvitationLink} (INV-5, HLD §9.1): {@code EDITOR}+, decrypted in memory, audited
     * as {@code LINK_REVEALED} in the same transaction. A revoked link → 409
     * {@code invitation-revoked}; a wedding no longer in planning → 409 (the link is dead, INV-7).
     * W5 (API.md §A8): 300 an hour per user, then 429.
     */
    @RetryOnTransientDbError
    @Transactional
    public RevealedLink revealLink(WeddingId wedding, UUID id) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        requirePlanning(ctx);
        limits.consume(RateLimit.W5, ctx.userId().value().toString());
        InvitationRow row = sql.find(wedding.value(), id).orElseThrow(InvitationService::notFound);
        InvitationSql.SealedToken sealed = sql.tokenOf(wedding.value(), id)
                .orElseThrow(() -> revoked(id));
        TokenCodec.RawToken token = tokens.open(sealed.keyId(), sealed.ciphertext(), wedding.value(), id)
                .orElseThrow(() -> new IllegalStateException("an invitation link can't be decrypted"));
        record(ctx, AuditAction.LINK_REVEALED, row);
        return new RevealedLink(appBaseUrl + "/rsvp#" + token.encoded(), sealed.generation());
    }

    /**
     * {@code revokeInvitationLink} (INV-6, CONCURRENCY §16): token columns nulled and
     * {@code revoked_at} set in one {@code UPDATE} under L2, so the old link stops resolving at
     * once; a pending send goes back to {@code NOT_SENT} and its queued email is cancelled (L8, LLD
     * §3.4). Already revoked → the invitation as it is (200), nothing audited.
     */
    @RetryOnTransientDbError
    @Transactional
    public InvitationView revoke(WeddingId wedding, UUID id) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        InvitationRow row = sql.lock(wedding.value(), id).orElseThrow(InvitationService::notFound);   // L2
        if (row.linkDead()) {
            return view(wedding, row);
        }
        sql.revoke(wedding.value(), id, clock.instant());
        emails.cancel(wedding, EmailKind.INVITATION, id);                                        // L8
        record(ctx, AuditAction.LINK_REVOKED, row);
        return view(wedding, sql.find(wedding.value(), id).orElseThrow());
    }

    /**
     * {@code regenerateInvitationLink} (INV-6, CONCURRENCY §16): a new token in one {@code UPDATE}
     * under L2 ({@code token_generation + 1}, {@code revoked_at} cleared). It waits for an in-flight
     * RSVP holding L2; one that locks afterwards sees the new generation. A pending send goes back
     * to {@code NOT_SENT} and its queued email is cancelled (L8). A link anonymized for good
     * (PRV-2, D-77) can't be regenerated: 409 {@code conflict} ({@code ANONYMIZED}).
     */
    @RetryOnTransientDbError
    @Transactional
    public InvitationView regenerate(WeddingId wedding, UUID id) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        requirePlanning(ctx);
        InvitationRow row = sql.lock(wedding.value(), id).orElseThrow(InvitationService::notFound);   // L2
        if (row.anonymizedAt() != null) {
            throw new DomainProblem(ProblemType.CONFLICT,
                    "This household's link was removed for good and can't be regenerated.",
                    Map.of("code", "ANONYMIZED"));
        }
        TokenCodec.RawToken token = tokens.newToken();
        TokenCodec.Sealed sealed = tokens.seal(token, wedding.value(), id);
        sql.regenerate(wedding.value(), id, tokens.hash(token), sealed.ciphertext(), sealed.keyId(), clock.instant());
        emails.cancel(wedding, EmailKind.INVITATION, id);                                        // L8
        record(ctx, AuditAction.LINK_REGENERATED, row);
        return view(wedding, sql.find(wedding.value(), id).orElseThrow());
    }

    /**
     * {@code setPersonalLinks} (D-106): the household's switch "each adult answers separately",
     * under L2 ({@code FOR UPDATE}, CONCURRENCY §5a). On: the household's adults can be given
     * personal links (issued lazily by reveal, send or regenerate); the wedding must be in planning.
     * Off: every personal link of the household is deleted, so it stops working at once, and its
     * queued invitation emails and pending confirmations are cancelled (L8); answers already given
     * stay. The household link is untouched either way. Audited
     * ({@code PERSONAL_LINKS_ENABLED}/{@code DISABLED}); no change → as it is.
     * An anonymized household → 409 {@code conflict} ({@code ANONYMIZED}).
     */
    @RetryOnTransientDbError
    @Transactional
    public InvitationView setPersonalLinks(WeddingId wedding, UUID id, boolean enabled) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        InvitationRow row = sql.lock(wedding.value(), id).orElseThrow(InvitationService::notFound);    // L2
        if (row.personalLinks() == enabled) {
            return view(wedding, row);
        }
        if (enabled) {
            requirePlanning(ctx);
            if (row.anonymizedAt() != null) {
                throw new DomainProblem(ProblemType.CONFLICT,
                        "This household's links were removed for good.", Map.of("code", "ANONYMIZED"));
            }
        }
        sql.setPersonalLinks(wedding.value(), id, enabled, clock.instant());
        if (!enabled) {
            // L8: the links' queued invitation emails and their pending coalesced confirmations, as
            // the move and household-deletion paths do (InvitationGuestListeners): a confirmation
            // rendered after this would find its personal link gone and cancel itself anyway.
            for (UUID p : personal.deleteOfHousehold(wedding.value(), row.householdId())) {
                emails.cancel(wedding, EmailKind.INVITATION, p);
                emails.cancel(wedding, EmailKind.RSVP_CONFIRMATION, p);
            }
        }
        record(ctx, enabled ? AuditAction.PERSONAL_LINKS_ENABLED : AuditAction.PERSONAL_LINKS_DISABLED, row);
        return view(wedding, sql.find(wedding.value(), id).orElseThrow());
    }

    // ---- helpers ------------------------------------------------------------------------------

    private InvitationView view(WeddingId wedding, InvitationRow row) {
        HouseholdSummary household = guests.householdSummary(wedding, HouseholdId.of(row.householdId()))
                .orElseThrow(InvitationService::notFound);
        return InvitationView.of(row, household, attendingCounts(wedding).getOrDefault(row.householdId(), 0),
                personalReads.views(wedding, List.of(row)).getOrDefault(row.householdId(), List.of()));
    }

    /** G-5: per household, the un-erased members answered attending (D-84). */
    private Map<UUID, Integer> attendingCounts(WeddingId wedding) {
        return rsvp.attendingCounts(wedding.value(),
                guests.erasedGuestIds(wedding).stream().map(com.weddingflow.shared.GuestId::value).toList());
    }

    private void record(WeddingContext ctx, AuditAction action, InvitationRow row) {
        audit.record(new AuditEntry(Optional.of(ctx.weddingId()), new Actor.User(ctx.userId()), action,
                Optional.of(new TargetRef(INVITATION, row.id())),
                new AuditDetails(Map.of("householdId", row.householdId()), Map.of())));
    }

    /** INV-7: links are dead once the wedding is {@code COMPLETED} (read-only states fail earlier, WED-4). */
    private static void requirePlanning(WeddingContext ctx) {
        if (ctx.status() != WeddingStatus.PLANNING) {
            throw new DomainProblem(ProblemType.WEDDING_NOT_PLANNING, "The wedding is no longer in planning.",
                    Map.of("weddingStatus", ctx.status().name()));
        }
    }

    /**
     * 1–500 ids in all, distinct within each list. {@code invitationIds} is required unless
     * {@code guestIds} (D-106) has an item, so a pre-D-106 client's errors are unchanged.
     */
    private static void validateSendIds(List<UUID> invitationIds, List<UUID> guestIds, Set<UUID> ids,
                                        Set<UUID> people) {
        boolean anyGuests = guestIds != null && !guestIds.isEmpty();
        if (invitationIds == null && !anyGuests) {
            throw FieldErrors.single("/invitationIds", FieldErrorCode.REQUIRED, "Required.");
        }
        List<UUID> invitations = invitationIds == null ? List.of() : invitationIds;
        List<UUID> guestList = guestIds == null ? List.of() : guestIds;
        if (invitations.isEmpty() && !anyGuests) {
            throw FieldErrors.single("/invitationIds", FieldErrorCode.TOO_FEW_ITEMS,
                    "At least one invitation is required.");
        }
        if (invitations.size() + guestList.size() > MAX_SEND) {
            throw FieldErrors.single(invitations.size() > MAX_SEND || guestList.isEmpty() ? "/invitationIds"
                    : "/guestIds", FieldErrorCode.TOO_MANY_ITEMS, "At most 500 invitations per request.");
        }
        FieldErrors errors = new FieldErrors();
        collect(invitations, "/invitationIds/", ids, errors);
        collect(guestList, "/guestIds/", people, errors);
        errors.throwIfAny();
    }

    private static void collect(List<UUID> raw, String pointer, Set<UUID> into, FieldErrors errors) {
        for (int i = 0; i < raw.size(); i++) {
            UUID id = raw.get(i);
            if (id == null) {
                errors.add(pointer + i, FieldErrorCode.REQUIRED);
            } else if (!into.add(id)) {
                errors.add(pointer + i, FieldErrorCode.DUPLICATE_VALUE);
            }
        }
    }

    private static Comparator<InvitationView> comparator(InvitationSort sort) {
        Comparator<InvitationView> byName = Comparator
                .comparing((InvitationView v) -> v.householdName().toLowerCase(Locale.ROOT))
                .thenComparing(InvitationView::householdId);
        return switch (sort) {
            case HOUSEHOLD_NAME_ASC -> byName;
            case HOUSEHOLD_NAME_DESC -> Comparator
                    .comparing((InvitationView v) -> v.householdName().toLowerCase(Locale.ROOT)).reversed()
                    .thenComparing(InvitationView::householdId);
            case LAST_SENT_AT_ASC -> nullsLast(InvitationView::lastSentAt, false).thenComparing(byName);
            case LAST_SENT_AT_DESC -> nullsLast(InvitationView::lastSentAt, true).thenComparing(byName);
            case LAST_RESPONDED_AT_ASC -> nullsLast(InvitationView::lastRespondedAt, false).thenComparing(byName);
            case LAST_RESPONDED_AT_DESC -> nullsLast(InvitationView::lastRespondedAt, true).thenComparing(byName);
        };
    }

    private static Comparator<InvitationView> nullsLast(Function<InvitationView, Instant> key, boolean descending) {
        Comparator<Instant> order = descending ? Comparator.reverseOrder() : Comparator.naturalOrder();
        return Comparator.comparing(key, Comparator.nullsLast(order));
    }

    static DomainProblem notFound() {
        return new DomainProblem(ProblemType.NOT_FOUND, "Not found.");
    }

    private static DomainProblem revoked(UUID id) {
        return new DomainProblem(ProblemType.INVITATION_REVOKED, "This link was revoked.",
                Map.of("invitationId", id.toString()));
    }

    static String stripSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
