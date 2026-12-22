package com.weddingflow.guest.internal.listeners;

import java.time.Clock;
import java.time.Instant;

import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.wedding.WeddingDeleted;
import com.weddingflow.wedding.WeddingRetentionDue;

/** The {@code guest} module's reactions to the wedding lifecycle (LLD §4.1, §4.2, §6.7, §6.9). */
@Component
class GuestWeddingListeners {

    /**
     * Position among the {@code WeddingDeleted} listeners (LLD §4.2): after {@code invitation}
     * (1), which takes L2 on every invitation, before {@code seating} (3).
     */
    static final int WEDDING_DELETED_LISTENER_ORDER = 2;

    private final GuestSql sql;
    private final TenantContext tenant;
    private final Clock clock;

    GuestWeddingListeners(GuestSql sql, TenantContext tenant, Clock clock) {
        this.sql = sql;
        this.tenant = tenant;
        this.clock = clock;
    }

    /**
     * WED-6 (LLD §4.2, §6.7): L3 then L4 immediately, then every household, guest, tag link, tag
     * and import batch of the wedding. Immediately, not in the end phase: the end-phase actions
     * of {@code invitation} (answers and history, L5, from slice 7.5) and {@code seating} (L6,
     * L7) lock levels below this one, so running them first would invert the hierarchy (D-35).
     * The cross-module FKs to the deleted rows are deferred (D-20), so the order of the deletes
     * themselves doesn't matter.
     */
    @EventListener
    @Order(WEDDING_DELETED_LISTENER_ORDER)
    void on(WeddingDeleted event) {
        sql.deleteWeddingRows(event.weddingId().value());
    }

    /**
     * PRV-2 (D-11, D-23; LLD §6.9): anonymizes every guest and household and drops import batches
     * and guest links (D-116).
     * Durable: the publication is completed only when this commits, and the statements are
     * guarded by {@code anonymized_at IS NULL}, so a re-delivery changes nothing.
     */
    @ApplicationModuleListener
    void on(WeddingRetentionDue event) {
        Instant now = clock.instant();
        tenant.callAs(event.weddingId(), () -> {
            sql.anonymizeAllHouseholds(event.weddingId().value(), now);                    // L3 before L4
            sql.anonymizeAllGuests(event.weddingId().value(), now);
            sql.deleteAllLinks(event.weddingId().value());                                     // D-116
            sql.deleteImportBatches(event.weddingId().value());
            return null;
        });
    }
}
