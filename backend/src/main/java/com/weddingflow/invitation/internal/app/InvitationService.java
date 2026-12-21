package com.weddingflow.invitation.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.Page;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;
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

    InvitationService(WeddingAccess access, WeddingQueries weddings, GuestQueries guests, InvitationSql sql,
                      RsvpSql rsvp, JsonMapper json, OutboundEmails emails, IdempotentExecutor idempotency,
                      TokenCodec tokens, AuditLog audit, Clock clock,
                      @Value("${weddingflow.app.base-url}") String appBaseUrl, RateLimiter limits) {
        this.limits = limits;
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
        List<InvitationView> matching = sql.all(wedding.value()).stream()
                .filter(r -> households.containsKey(r.householdId()))
                .filter(r -> query.householdId().map(r.householdId()::equals).orElse(true))
                .map(r -> InvitationView.of(r, households.get(r.householdId()),
                        attending.getOrDefault(r.householdId(), 0)))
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

    /** One RSVP history entry (RSVP-9); {@code changes} is empty once scrubbed (PRV-3). */
    public record SubmissionView(UUID id, Instant submittedAt, int tokenGeneration, Optional<List<Change>> changes) {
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
        List<SubmissionView> items = rsvp.submissions(wedding.value(), id, notes, size, (long) page * size).stream()
                .map(r -> new SubmissionView(r.id(), r.submittedAt(), r.tokenGeneration(),
                        Optional.ofNullable(r.changesJson()).map(this::changes)))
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
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Set<UUID> ids = validateSendIds(invitationIds);
        String canonical = "invitationIds=" + ids.stream().sorted().toList();
        return idempotency.execute(wedding, key, "POST " + SEND_ROUTE,
                        RequestFingerprint.of("POST", SEND_ROUTE, canonical), SendSummary.class,
                        () -> new StoredResponse<>(202, doSend(ctx, ids)))
                .response().body();
    }

    private SendSummary doSend(WeddingContext ctx, Set<UUID> ids) {
        requirePlanning(ctx);
        limits.consume(RateLimit.W2, ctx.weddingId().value().toString());
        WeddingId wedding = ctx.weddingId();
        List<InvitationRow> locked = sql.lockForSend(wedding.value(), ids);                      // L2 asc
        if (locked.size() != ids.size()) {
            throw notFound();
        }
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
        return new SendSummary(requestId, queued, skipped);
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

    // ---- helpers ------------------------------------------------------------------------------

    private InvitationView view(WeddingId wedding, InvitationRow row) {
        HouseholdSummary household = guests.householdSummary(wedding, HouseholdId.of(row.householdId()))
                .orElseThrow(InvitationService::notFound);
        return InvitationView.of(row, household, attendingCounts(wedding).getOrDefault(row.householdId(), 0));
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

    private static Set<UUID> validateSendIds(List<UUID> invitationIds) {
        if (invitationIds == null) {
            throw FieldErrors.single("/invitationIds", FieldErrorCode.REQUIRED, "Required.");
        }
        if (invitationIds.isEmpty()) {
            throw FieldErrors.single("/invitationIds", FieldErrorCode.TOO_FEW_ITEMS,
                    "At least one invitation is required.");
        }
        if (invitationIds.size() > MAX_SEND) {
            throw FieldErrors.single("/invitationIds", FieldErrorCode.TOO_MANY_ITEMS,
                    "At most 500 invitations per request.");
        }
        Set<UUID> ids = new HashSet<>();
        FieldErrors errors = new FieldErrors();
        for (int i = 0; i < invitationIds.size(); i++) {
            UUID id = invitationIds.get(i);
            if (id == null) {
                errors.add("/invitationIds/" + i, FieldErrorCode.REQUIRED);
            } else if (!ids.add(id)) {
                errors.add("/invitationIds/" + i, FieldErrorCode.DUPLICATE_VALUE);
            }
        }
        errors.throwIfAny();
        return ids;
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

    private static DomainProblem notFound() {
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
