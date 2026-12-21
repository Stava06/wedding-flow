package com.weddingflow.invitation.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.Actor;
import com.weddingflow.audit.AuditAction;
import com.weddingflow.audit.AuditDetails;
import com.weddingflow.audit.AuditEntry;
import com.weddingflow.audit.AuditLog;
import com.weddingflow.audit.TargetRef;
import com.weddingflow.guest.GuestQueries;
import com.weddingflow.guest.GuestQueries.Member;
import com.weddingflow.invitation.internal.app.InvitationService.RevealedLink;
import com.weddingflow.invitation.internal.persistence.InvitationSql;
import com.weddingflow.invitation.internal.persistence.InvitationSql.InvitationRow;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql.PersonalRow;
import com.weddingflow.invitation.internal.persistence.RsvpSql;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.OutboundEmails;
import com.weddingflow.platform.crypto.TokenCodec;
import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.WeddingAccess;

/**
 * The couple's side of personal links (D-106, API.md §B6): copy, regenerate and revoke one adult's
 * link. Every use case starts with {@code WeddingAccess.require} and then takes the household
 * invitation's L2 ({@code FOR UPDATE}) before the personal row (CONCURRENCY §5a, §16), so it
 * serializes with the household's and the person's RSVP submissions, the switch and the sends.
 * A member whose link was never issued gets one here, lazily: a fresh 256-bit token, stored hashed
 * and sealed exactly as a household link (INV-2), the plaintext only in memory. Revealing is
 * {@code W5} (API.md §A8) and audited as {@code LINK_REVEALED}, like the household link.
 */
@Service
public class PersonalInvitationService {

    private final WeddingAccess access;
    private final GuestQueries guests;
    private final InvitationSql invitations;
    private final PersonalInvitationSql personal;
    private final RsvpSql rsvp;
    private final OutboundEmails emails;
    private final TokenCodec tokens;
    private final AuditLog audit;
    private final RateLimiter limits;
    private final Clock clock;
    private final String appBaseUrl;

    PersonalInvitationService(WeddingAccess access, GuestQueries guests, InvitationSql invitations,
                              PersonalInvitationSql personal, RsvpSql rsvp, OutboundEmails emails, TokenCodec tokens,
                              AuditLog audit, RateLimiter limits, Clock clock,
                              @Value("${weddingflow.app.base-url}") String appBaseUrl) {
        this.access = access;
        this.guests = guests;
        this.invitations = invitations;
        this.personal = personal;
        this.rsvp = rsvp;
        this.emails = emails;
        this.tokens = tokens;
        this.audit = audit;
        this.limits = limits;
        this.clock = clock;
        this.appBaseUrl = InvitationService.stripSlash(appBaseUrl);
    }

    /**
     * {@code revealPersonalInvitationLink}: EDITOR+, the wedding in planning (INV-7), W5, then L2 and
     * the person's link (issued now when it never was). A revoked link → 409
     * {@code invitation-revoked}; the switch off → 409 {@code conflict} ({@code PERSONAL_LINKS_OFF});
     * a child, an infant, a plus-one or an erased member → 409 {@code conflict} ({@code NOT_ELIGIBLE}).
     */
    @RetryOnTransientDbError
    @Transactional
    public RevealedLink revealLink(WeddingId wedding, UUID invitationId, UUID guestId) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        requirePlanning(ctx);
        limits.consume(RateLimit.W5, ctx.userId().value().toString());
        InvitationRow household = lockEligible(wedding, invitationId, guestId);                      // L2
        PersonalRow row = personal.lockByGuest(wedding.value(), guestId)
                .orElseGet(() -> issue(wedding, household, guestId));
        InvitationSql.SealedToken sealed = personal.tokenOf(wedding.value(), row.id())
                .orElseThrow(() -> revoked(row.id()));
        TokenCodec.RawToken token = tokens.open(sealed.keyId(), sealed.ciphertext(), wedding.value(), row.id())
                .orElseThrow(() -> new IllegalStateException("a personal link can't be decrypted"));
        record(ctx, AuditAction.LINK_REVEALED, row);
        return new RevealedLink(appBaseUrl + "/rsvp#" + token.encoded(), sealed.generation());
    }

    /**
     * {@code regeneratePersonalInvitationLink}: a new token in one {@code UPDATE} (INV-6, CONC §16),
     * or the first one when the link was never issued; a queued email is cancelled. A link
     * anonymized for good (erasure, PRV-2) → 409 {@code conflict} ({@code ANONYMIZED}).
     */
    @RetryOnTransientDbError
    @Transactional
    public PersonalInvitationView regenerate(WeddingId wedding, UUID invitationId, UUID guestId) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        requirePlanning(ctx);
        InvitationRow household = lockEligible(wedding, invitationId, guestId);                      // L2
        Optional<PersonalRow> existing = personal.lockByGuest(wedding.value(), guestId);
        PersonalRow row;
        if (existing.isEmpty()) {
            row = issue(wedding, household, guestId);
        } else {
            row = existing.get();
            if (row.anonymizedAt() != null) {
                throw new DomainProblem(ProblemType.CONFLICT,
                        "This person's link was removed for good and can't be regenerated.",
                        Map.of("code", "ANONYMIZED"));
            }
            TokenCodec.RawToken token = tokens.newToken();
            TokenCodec.Sealed sealed = tokens.seal(token, wedding.value(), row.id());
            personal.regenerate(wedding.value(), row.id(), tokens.hash(token), sealed.ciphertext(), sealed.keyId(),
                    clock.instant());
            emails.cancel(wedding, EmailKind.INVITATION, row.id());                                   // L8
        }
        record(ctx, AuditAction.LINK_REGENERATED, row);
        return view(wedding, guestId);
    }

    /**
     * {@code revokePersonalInvitationLink}: the link stops at once (INV-6) and a queued email is
     * cancelled. Never issued or already revoked → the entry as it is, nothing audited. Allowed
     * whatever the switch and the person's eligibility.
     */
    @RetryOnTransientDbError
    @Transactional
    public PersonalInvitationView revoke(WeddingId wedding, UUID invitationId, UUID guestId) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        InvitationRow household = invitations.lock(wedding.value(), invitationId)                    // L2
                .orElseThrow(InvitationService::notFound);
        Member member = guests.member(wedding, GuestId.of(guestId))
                .filter(m -> m.householdId().value().equals(household.householdId()))
                .orElseThrow(InvitationService::notFound);
        Optional<PersonalRow> row = personal.lockByGuest(wedding.value(), guestId);
        if (row.isPresent() && !row.get().linkDead()) {
            personal.revoke(wedding.value(), row.get().id(), clock.instant());
            emails.cancel(wedding, EmailKind.INVITATION, row.get().id());                            // L8
            record(ctx, AuditAction.LINK_REVOKED, row.get());
        }
        return view(wedding, member);
    }

    // ---- helpers ------------------------------------------------------------------------------

    /**
     * L2 on the household invitation, then the switch and the person checked under it. The person
     * is read after the lock: a move holds the same L2 (CONCURRENCY §5a), so it can't slip in.
     */
    private InvitationRow lockEligible(WeddingId wedding, UUID invitationId, UUID guestId) {
        InvitationRow household = invitations.lock(wedding.value(), invitationId)                    // L2
                .orElseThrow(InvitationService::notFound);
        Member member = guests.member(wedding, GuestId.of(guestId))
                .filter(m -> m.householdId().value().equals(household.householdId()))
                .orElseThrow(InvitationService::notFound);
        if (!household.personalLinks()) {
            throw new DomainProblem(ProblemType.CONFLICT,
                    "Each adult answering separately is switched off for this household.",
                    Map.of("code", "PERSONAL_LINKS_OFF"));
        }
        if (!member.personalLinkEligible()) {
            throw new DomainProblem(ProblemType.CONFLICT,
                    "Only adults who aren't somebody's plus-one get a personal link.",
                    Map.of("code", "NOT_ELIGIBLE"));
        }
        return household;
    }

    /** D-106: the person's first link (the household's L2 is held), a fresh token stored hashed and sealed. */
    PersonalRow issue(WeddingId wedding, InvitationRow household, UUID guestId) {
        UUID id = Ids.newId();
        TokenCodec.RawToken token = tokens.newToken();
        TokenCodec.Sealed sealed = tokens.seal(token, wedding.value(), id);
        Instant now = clock.instant();
        personal.insert(id, wedding.value(), household.householdId(), guestId, tokens.hash(token), sealed.ciphertext(),
                sealed.keyId(), now);
        return personal.find(wedding.value(), id).orElseThrow();
    }

    private PersonalInvitationView view(WeddingId wedding, UUID guestId) {
        return view(wedding, guests.member(wedding, GuestId.of(guestId)).orElseThrow(InvitationService::notFound));
    }

    private PersonalInvitationView view(WeddingId wedding, Member member) {
        UUID guestId = member.id().value();
        return PersonalInvitationView.of(member, personal.findByGuest(wedding.value(), guestId),
                Optional.ofNullable(rsvp.attendingOf(wedding.value(), java.util.List.of(guestId)).get(guestId)));
    }

    private void record(WeddingContext ctx, AuditAction action, PersonalRow row) {
        audit.record(new AuditEntry(Optional.of(ctx.weddingId()), new Actor.User(ctx.userId()), action,
                Optional.of(new TargetRef(InvitationService.PERSONAL_INVITATION, row.id())),
                new AuditDetails(Map.of("householdId", row.householdId(), "guestId", row.guestId()), Map.of())));
    }

    private static void requirePlanning(WeddingContext ctx) {
        if (ctx.status() != WeddingStatus.PLANNING) {
            throw new DomainProblem(ProblemType.WEDDING_NOT_PLANNING, "The wedding is no longer in planning.",
                    Map.of("weddingStatus", ctx.status().name()));
        }
    }

    private static DomainProblem revoked(UUID id) {
        return new DomainProblem(ProblemType.INVITATION_REVOKED, "This link was revoked.",
                Map.of("invitationId", id.toString()));
    }
}
