package com.weddingflow.guest.internal.listeners;

import java.time.Clock;
import java.time.Instant;

import org.springframework.context.event.EventListener;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.platform.tx.EndOfTransaction;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.wedding.WeddingDeleted;
import com.weddingflow.wedding.WeddingRetentionDue;

/** The {@code guest} module's reactions to the wedding lifecycle (LLD §4.1, §4.2, §6.7, §6.9). */
@Component
class GuestWeddingListeners {

    /**
     * End-of-transaction order of the guest rows' deletion: after {@code invitation} (1), whose
     * rows reference households, together with {@code seating} (2), before {@code wedding} (3).
     * Both cross-module FKs are deferred, so the order only keeps the lock order: L2 (taken by
     * {@code invitation} when the event arrives) before L3 and L4 here.
     */
    static final int GUEST_END_PHASE_ORDER = 2;

    private final GuestSql sql;
    private final EndOfTransaction endOfTransaction;
    private final TenantContext tenant;
    private final Clock clock;

    GuestWeddingListeners(GuestSql sql, EndOfTransaction endOfTransaction, TenantContext tenant, Clock clock) {
        this.sql = sql;
        this.endOfTransaction = endOfTransaction;
        this.tenant = tenant;
        this.clock = clock;
    }

    /** WED-6 (LLD §6.7): every household, guest, tag link, tag and import batch of the wedding. */
    @EventListener
    void on(WeddingDeleted event) {
        endOfTransaction.run(GUEST_END_PHASE_ORDER, () -> sql.deleteWeddingRows(event.weddingId().value()));
    }

    /**
     * PRV-2 (D-11, D-23; LLD §6.9): anonymizes every guest and household and drops import batches.
     * Durable: the publication is completed only when this commits, and the statements are
     * guarded by {@code anonymized_at IS NULL}, so a re-delivery changes nothing.
     */
    @ApplicationModuleListener
    void on(WeddingRetentionDue event) {
        Instant now = clock.instant();
        tenant.callAs(event.weddingId(), () -> {
            sql.anonymizeAllHouseholds(event.weddingId().value(), now);                    // L3 before L4
            sql.anonymizeAllGuests(event.weddingId().value(), now);
            sql.deleteImportBatches(event.weddingId().value());
            return null;
        });
    }
}
