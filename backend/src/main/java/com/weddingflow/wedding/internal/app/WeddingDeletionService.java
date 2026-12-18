package com.weddingflow.wedding.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.AuditAction;
import com.weddingflow.platform.tx.EndOfTransaction;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.TextInput;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;
import com.weddingflow.wedding.WeddingDeleted;
import com.weddingflow.wedding.internal.domain.AccessPolicy;
import com.weddingflow.wedding.internal.persistence.WeddingSql;

/**
 * {@code deleteWedding} (WED-6, D-28; LLD §6.7). {@code DELETE} intent, so it works on every
 * status (D-37). L1 {@code FOR UPDATE}, then the in-transaction {@link WeddingDeleted} event for
 * the modules that own rows of the wedding, the audit entry (no FK, it survives, D-20), and in the
 * end phase (order 3, after the listeners') {@code OutboundEmails.cancelAll} (L8) and the delete
 * of the wedding row, which cascades to meal options, members and invites.
 */
@Service
public class WeddingDeletionService {

    private final WeddingAccess access;
    private final WeddingSql sql;
    private final InviteEmails emails;
    private final WeddingAudit audit;
    private final EndOfTransaction endOfTransaction;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    WeddingDeletionService(WeddingAccess access, WeddingSql sql, InviteEmails emails, WeddingAudit audit,
                           EndOfTransaction endOfTransaction, ApplicationEventPublisher events, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.emails = emails;
        this.audit = audit;
        this.endOfTransaction = endOfTransaction;
        this.events = events;
        this.clock = clock;
    }

    @RetryOnTransientDbError
    @Transactional
    public void delete(WeddingId id, String confirmName) {
        WeddingContext ctx = access.require(id, WeddingRole.OWNER, AccessIntent.DELETE);
        WeddingSql.LockedWedding wedding = sql.lockForDeletion(id.value()).orElseThrow(AccessPolicy::notFound); // L1
        String typed = TextInput.normalize(confirmName);
        if (typed == null || !typed.equals(wedding.displayName())) {
            throw FieldErrors.named("/confirmName", FieldErrorCode.CONFIRMATION_MISMATCH,
                    "The confirmation doesn't match the wedding's name.");
        }
        Instant now = clock.instant();
        events.publishEvent(new WeddingDeleted(id, Optional.of(ctx.userId()), now));
        audit.record(id, ctx.userId(), AuditAction.WEDDING_DELETED, WeddingAudit.WEDDING, id.value());
        endOfTransaction.run(WeddingDeleted.WEDDING_END_PHASE_ORDER, () -> {
            emails.deleteAll(id);                                                 // L8
            sql.deleteWedding(id.value());
        });
    }
}
