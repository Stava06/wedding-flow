package com.weddingflow.wedding.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.AuditAction;
import com.weddingflow.identity.CurrentUser;
import com.weddingflow.identity.CurrentUserProvider;
import com.weddingflow.identity.UserDirectory;
import com.weddingflow.platform.crypto.TokenCodec;
import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.MemberInviteId;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.MembershipChanged;
import com.weddingflow.wedding.WeddingAccess;
import com.weddingflow.wedding.internal.domain.AccessPolicy;
import com.weddingflow.wedding.internal.domain.InviteEmailAddress;
import com.weddingflow.wedding.internal.persistence.WeddingMemberRepository;
import com.weddingflow.wedding.internal.persistence.WeddingRepository;
import com.weddingflow.wedding.internal.persistence.WeddingSql;

/**
 * Co-owner invites (IAM-6, D-26; API.md §B2, LLD §5.4). Tokens are 32 random bytes, stored only
 * as a SHA-256 hash and an AES-GCM ciphertext bound to the row (D-14); the plaintext exists in
 * memory while the email is rendered and in the invitee's link. Every failed acceptance is the
 * same 404 {@code invalid-invite}.
 */
@Service
public class MemberInviteService {

    private static final Logger log = LoggerFactory.getLogger(MemberInviteService.class);

    private final WeddingAccess access;
    private final CurrentUserProvider currentUser;
    private final TenantContext tenant;
    private final WeddingSql sql;
    private final WeddingRepository weddings;
    private final WeddingMemberRepository members;
    private final UserDirectory users;
    private final TokenCodec tokens;
    private final InviteEmails emails;
    private final WeddingAudit audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final RateLimiter limits;

    MemberInviteService(WeddingAccess access, CurrentUserProvider currentUser, TenantContext tenant, WeddingSql sql,
                        WeddingRepository weddings, WeddingMemberRepository members, UserDirectory users,
                        TokenCodec tokens, InviteEmails emails, WeddingAudit audit, ApplicationEventPublisher events,
                        Clock clock, RateLimiter limits) {
        this.limits = limits;
        this.access = access;
        this.currentUser = currentUser;
        this.tenant = tenant;
        this.sql = sql;
        this.weddings = weddings;
        this.members = members;
        this.users = users;
        this.tokens = tokens;
        this.emails = emails;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    /** {@code listMemberInvites}: OWNER only (invitee addresses are visible to owners only). */
    @Transactional(readOnly = true)
    public List<MemberInviteView> list(WeddingId wedding) {
        access.require(wedding, WeddingRole.OWNER, AccessIntent.READ);
        Instant now = clock.instant();
        return sql.openInvites(wedding.value()).stream().map(row -> view(row, now)).toList();
    }

    /**
     * {@code createMemberInvite}: revokes any open invite to the same address (L1a), inserts the
     * new one (L1a; a concurrent create to the same address → 409 {@code invite-pending} from the
     * unique index), cancels the old invites' queued emails and queues the new one (L8), audits
     * {@code INVITE_CREATED}. An address that already belongs to a member → 400
     * {@code ALREADY_MEMBER}. A valid request takes a W1 token (API.md §A8: 20 a day per wedding,
     * so the platform can't become a spam relay, TM-A5); none left → 429 before anything changes.
     */
    @RetryOnTransientDbError
    @Transactional
    public MemberInviteView create(WeddingId wedding, String rawEmail, WeddingRole role) {
        WeddingContext ctx = access.require(wedding, WeddingRole.OWNER, AccessIntent.WRITE);
        String email = InviteEmailAddress.normalize(rawEmail)
                .orElseThrow(() -> FieldErrors.single("/email", FieldErrorCode.INVALID_EMAIL,
                        "Enter a valid email address."));
        if (role == WeddingRole.VIEWER) {
            throw FieldErrors.single("/role", FieldErrorCode.UNKNOWN_VALUE, "Invites are for OWNER or EDITOR.");
        }
        if (isMemberAddress(wedding, email)) {
            throw FieldErrors.named("/email", FieldErrorCode.ALREADY_MEMBER,
                    "This address already belongs to a member.");
        }
        limits.consume(RateLimit.W1, wedding.value().toString());
        Instant now = clock.instant();
        List<UUID> replaced = sql.revokeOpenInvitesTo(wedding.value(), email, now);         // L1a
        UUID id = Ids.newId();
        TokenCodec.RawToken token = tokens.newToken();
        TokenCodec.Sealed sealed = tokens.seal(token, wedding.value(), id);
        WeddingSql.InviteRow row = sql.insertInvite(id, wedding.value(), email, role, tokens.hash(token),
                sealed.ciphertext(), sealed.keyId(), ctx.userId().value());                  // L1a
        emails.cancel(wedding, replaced);                                                   // L8
        emails.enqueue(wedding, id, email, weddings.findById(wedding.value())
                .orElseThrow(AccessPolicy::notFound).details().locale());
        audit.record(wedding, ctx.userId(), AuditAction.INVITE_CREATED, WeddingAudit.MEMBER_INVITE, id,
                Map.of(), Map.of("invitesReplaced", replaced.size()));
        return view(row, now);
    }

    /** {@code revokeMemberInvite}: 204 also when already closed; the queued email is cancelled. */
    @RetryOnTransientDbError
    @Transactional
    public void revoke(WeddingId wedding, MemberInviteId invite) {
        WeddingContext ctx = access.require(wedding, WeddingRole.OWNER, AccessIntent.WRITE);
        if (!sql.inviteExists(wedding.value(), invite.value())) {
            throw AccessPolicy.notFound();
        }
        if (sql.revokeInvite(wedding.value(), invite.value(), clock.instant()) == 1) {     // L1a
            emails.cancel(wedding, List.of(invite.value()));                               // L8
            audit.record(wedding, ctx.userId(), AuditAction.INVITE_REVOKED, WeddingAudit.MEMBER_INVITE,
                    invite.value());
        }
    }

    /** What an acceptance returns (API.md §B2 {@code AcceptMemberInviteResponse}). */
    public record Accepted(UUID weddingId, WeddingRole role) {
    }

    /**
     * {@code acceptMemberInvite} (LLD §5.4, TENANCY §4.2, D-26): definer lookup by hash, bind the
     * wedding, refuse a read-only wedding (D-37, D-47), require the signed-in user's verified email
     * to be the invited one, then the single-use conditional update, the membership (keeping the
     * higher role) and the audit entry. Every failure is the same 404 {@code invalid-invite}.
     */
    @RetryOnTransientDbError
    @Transactional
    public Accepted accept(String encodedToken) {
        CurrentUser user = currentUser.current();
        TokenCodec.RawToken token = tokens.decode(encodedToken).orElseThrow(MemberInviteService::invalidInvite);
        WeddingSql.ResolvedInvite resolved = sql.resolveInviteToken(tokens.hash(token))
                .orElseThrow(MemberInviteService::invalidInvite);
        WeddingId wedding = WeddingId.of(resolved.weddingId());
        tenant.bindWedding(wedding);
        WeddingStatus status = sql.status(wedding.value()).orElseThrow(MemberInviteService::invalidInvite);
        if (status.isReadOnly()) {
            throw invalidInvite();
        }
        String invited = sql.inviteEmail(wedding.value(), resolved.inviteId()).orElseThrow(MemberInviteService::invalidInvite);
        Optional<String> verified = user.verifiedEmail().map(e -> e.toLowerCase(Locale.ROOT));
        if (verified.isEmpty() || !verified.get().equals(invited)) {
            log.warn("security_event=INVITE_EMAIL_MISMATCH invite_id={}", resolved.inviteId());
            throw invalidInvite();
        }
        Instant now = clock.instant();
        WeddingRole invitedRole = sql.acceptInvite(wedding.value(), resolved.inviteId(), invited,
                user.id().value(), now).orElseThrow(MemberInviteService::invalidInvite);       // L1a
        WeddingSql.MemberUpsert membership = sql.addOrPromoteMember(wedding.value(), user.id().value(),
                invitedRole, now);
        audit.record(wedding, user.id(), AuditAction.INVITE_ACCEPTED, WeddingAudit.MEMBER_INVITE,
                resolved.inviteId(), Map.of("userId", user.id().value()), Map.of());
        if (membership.changed()) {
            events.publishEvent(new MembershipChanged(wedding, user.id(), Optional.of(membership.role()),
                    membership.inserted() ? MembershipChanged.Change.ADDED : MembershipChanged.Change.ROLE_CHANGED,
                    now));
        }
        return new Accepted(wedding.value(), membership.role());
    }

    private boolean isMemberAddress(WeddingId wedding, String email) {
        var ids = members.listInWedding(wedding.value()).stream()
                .map(m -> UserId.of(m.userId())).collect(java.util.stream.Collectors.toSet());
        return users.summaries(ids).values().stream()
                .anyMatch(summary -> summary.email().map(email::equals).orElse(false));
    }

    private static MemberInviteView view(WeddingSql.InviteRow row, Instant now) {
        return new MemberInviteView(row.id(), row.email(), row.role(),
                row.expiresAt().isAfter(now) ? MemberInviteView.Status.PENDING : MemberInviteView.Status.EXPIRED,
                row.expiresAt(),
                row.createdAt(), row.invitedBy());
    }

    static DomainProblem invalidInvite() {
        return new DomainProblem(ProblemType.INVALID_INVITE,
                "This invite is not valid. Ask the owner to invite this email address.");
    }
}
