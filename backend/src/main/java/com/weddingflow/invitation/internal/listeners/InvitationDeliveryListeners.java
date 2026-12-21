package com.weddingflow.invitation.internal.listeners;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import com.weddingflow.invitation.internal.persistence.InvitationSql;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql;
import com.weddingflow.notification.EmailCancelled;
import com.weddingflow.notification.EmailDispatched;
import com.weddingflow.notification.EmailFailed;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.OutboundEmails;
import com.weddingflow.platform.crypto.TokenCodec;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.WeddingStatusChanged;

/**
 * Delivery facts from durable events (INV-3, INV-7; LLD §5.2, HLD §6.1). Every update is
 * conditional, so a re-delivered or stale event changes nothing:
 * <ul>
 *   <li>{@link EmailDispatched}: {@code SENDING → SENT} for the request that queued the email;</li>
 *   <li>{@link EmailFailed} (permanent only): {@code SENDING → FAILED} with the G-2 code;</li>
 *   <li>{@link EmailCancelled} (the renderer cancelled the email, CONCURRENCY §15.3): for that
 *       request, {@code SENDING → FAILED} with {@code LINK_UNREADABLE} when the stored link can't be
 *       decrypted (D-86: only a regeneration helps), else {@code SENDING → NOT_SENT}, so the row
 *       doesn't stay "Sending" for good;</li>
 *   <li>{@link WeddingStatusChanged} away from {@code PLANNING}: {@code SENDING → NOT_SENT} (L2)
 *       and the queued invitation emails cancelled (L8); the links themselves are dead from now
 *       on by the status check (INV-7).</li>
 * </ul>
 * D-106: an invitation email's {@code contentRef} is a household invitation id or a personal
 * invitation id (the ids are UUIDs, so they never collide). Each update runs on both tables; at
 * most one row matches, and the other update changes nothing.
 */
@Component
class InvitationDeliveryListeners {

    /** PROBLEM_TYPES §6 (D-86): the stored link can't be decrypted; the couple must regenerate it. */
    static final String LINK_UNREADABLE = "LINK_UNREADABLE";

    private final InvitationSql sql;
    private final PersonalInvitationSql personal;
    private final OutboundEmails emails;
    private final TokenCodec tokens;
    private final TenantContext tenant;
    private final Clock clock;

    InvitationDeliveryListeners(InvitationSql sql, PersonalInvitationSql personal, OutboundEmails emails,
                                TokenCodec tokens, TenantContext tenant, Clock clock) {
        this.sql = sql;
        this.personal = personal;
        this.emails = emails;
        this.tokens = tokens;
        this.tenant = tenant;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(EmailDispatched event) {
        if (event.kind() != EmailKind.INVITATION || event.requestRef().isEmpty()) {
            return;
        }
        UUID wedding = event.weddingId().value();
        tenant.callAs(event.weddingId(), () -> sql.markSent(wedding, event.contentRef(), event.requestRef().get(),
                event.occurredAt())
                + personal.markSent(wedding, event.contentRef(), event.requestRef().get(), event.occurredAt()));
    }

    /** Transient failures ({@code permanent = false}) are retried by the queue and ignored here (LLD §3.6). */
    @ApplicationModuleListener
    void on(EmailFailed event) {
        if (event.kind() != EmailKind.INVITATION || !event.permanent() || event.requestRef().isEmpty()) {
            return;
        }
        UUID wedding = event.weddingId().value();
        String code = event.reasonCode().orElseThrow().name();
        tenant.callAs(event.weddingId(), () -> sql.markFailed(wedding, event.contentRef(), event.requestRef().get(),
                code, event.occurredAt())
                + personal.markFailed(wedding, event.contentRef(), event.requestRef().get(), code, event.occurredAt()));
    }

    /**
     * L2 only (one conditional {@code UPDATE}); the cancelled email row is already final. The event
     * carries ids only (R10), so the cause is re-derived here: a live link that can't be decrypted
     * is the renderer's {@code LINK_UNREADABLE} (D-86). The decrypted token is dropped at once.
     */
    @ApplicationModuleListener
    void on(EmailCancelled event) {
        if (event.kind() != EmailKind.INVITATION || event.requestRef().isEmpty()) {
            return;
        }
        UUID wedding = event.weddingId().value();
        UUID id = event.contentRef();
        tenant.callAs(event.weddingId(), () -> {
            UUID request = event.requestRef().get();
            if (unreadable(sql.tokenOf(wedding, id), wedding, id)) {
                return sql.markFailed(wedding, id, request, LINK_UNREADABLE, event.occurredAt());
            }
            if (unreadable(personal.tokenOf(wedding, id), wedding, id)) {
                return personal.markFailed(wedding, id, request, LINK_UNREADABLE, event.occurredAt());
            }
            return sql.markNotSent(wedding, id, request, event.occurredAt())
                    + personal.markNotSent(wedding, id, request, event.occurredAt());
        });
    }

    @ApplicationModuleListener
    void on(WeddingStatusChanged event) {
        if (event.to() == WeddingStatus.PLANNING) {
            return;
        }
        tenant.callAs(event.weddingId(), () -> {
            List<UUID> stopped = sql.stopSending(event.weddingId().value(), clock.instant());     // L2 asc
            List<UUID> stoppedPersonal = personal.stopSending(event.weddingId().value(), clock.instant());
            stopped.forEach(id -> emails.cancel(event.weddingId(), EmailKind.INVITATION, id));   // L8
            stoppedPersonal.forEach(id -> emails.cancel(event.weddingId(), EmailKind.INVITATION, id));
            return stopped.size() + stoppedPersonal.size();
        });
    }

    /** A live stored link that can't be decrypted (D-86); the decrypted token is dropped at once. */
    private boolean unreadable(Optional<InvitationSql.SealedToken> sealed, UUID wedding, UUID id) {
        return sealed.map(t -> tokens.open(t.keyId(), t.ciphertext(), wedding, id).isEmpty()).orElse(false);
    }
}
