package com.weddingflow.invitation.internal.listeners;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import com.weddingflow.invitation.internal.persistence.InvitationSql;
import com.weddingflow.notification.EmailCancelled;
import com.weddingflow.notification.EmailDispatched;
import com.weddingflow.notification.EmailFailed;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.OutboundEmails;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.WeddingStatusChanged;

/**
 * Delivery facts from durable events (INV-3, INV-7; LLD §5.2, HLD §6.1). Every update is
 * conditional, so a re-delivered or stale event changes nothing:
 * <ul>
 *   <li>{@link EmailDispatched}: {@code SENDING → SENT} for the request that queued the email;</li>
 *   <li>{@link EmailFailed} (permanent only): {@code SENDING → FAILED} with the G-2 code;</li>
 *   <li>{@link EmailCancelled} (the renderer cancelled the email, CONCURRENCY §15.3):
 *       {@code SENDING → NOT_SENT} for that request, so the row doesn't stay "Sending" for good;</li>
 *   <li>{@link WeddingStatusChanged} away from {@code PLANNING}: {@code SENDING → NOT_SENT} (L2)
 *       and the queued invitation emails cancelled (L8); the links themselves are dead from now
 *       on by the status check (INV-7).</li>
 * </ul>
 */
@Component
class InvitationDeliveryListeners {

    private final InvitationSql sql;
    private final OutboundEmails emails;
    private final TenantContext tenant;
    private final Clock clock;

    InvitationDeliveryListeners(InvitationSql sql, OutboundEmails emails, TenantContext tenant, Clock clock) {
        this.sql = sql;
        this.emails = emails;
        this.tenant = tenant;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(EmailDispatched event) {
        if (event.kind() != EmailKind.INVITATION || event.requestRef().isEmpty()) {
            return;
        }
        tenant.callAs(event.weddingId(), () -> sql.markSent(event.weddingId().value(), event.contentRef(),
                event.requestRef().get(), event.occurredAt()));
    }

    /** Transient failures ({@code permanent = false}) are retried by the queue and ignored here (LLD §3.6). */
    @ApplicationModuleListener
    void on(EmailFailed event) {
        if (event.kind() != EmailKind.INVITATION || !event.permanent() || event.requestRef().isEmpty()) {
            return;
        }
        tenant.callAs(event.weddingId(), () -> sql.markFailed(event.weddingId().value(), event.contentRef(),
                event.requestRef().get(), event.reasonCode().orElseThrow().name(), event.occurredAt()));
    }

    /** L2 only (one conditional {@code UPDATE}); the cancelled email row is already final. */
    @ApplicationModuleListener
    void on(EmailCancelled event) {
        if (event.kind() != EmailKind.INVITATION || event.requestRef().isEmpty()) {
            return;
        }
        tenant.callAs(event.weddingId(), () -> sql.markNotSent(event.weddingId().value(), event.contentRef(),
                event.requestRef().get(), event.occurredAt()));
    }

    @ApplicationModuleListener
    void on(WeddingStatusChanged event) {
        if (event.to() == WeddingStatus.PLANNING) {
            return;
        }
        tenant.callAs(event.weddingId(), () -> {
            List<UUID> stopped = sql.stopSending(event.weddingId().value(), clock.instant());     // L2 asc
            stopped.forEach(id -> emails.cancel(event.weddingId(), EmailKind.INVITATION, id));   // L8
            return stopped.size();
        });
    }
}
