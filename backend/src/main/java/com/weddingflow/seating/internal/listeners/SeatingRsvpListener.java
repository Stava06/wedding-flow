package com.weddingflow.seating.internal.listeners;

import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import com.weddingflow.invitation.RsvpSubmitted;
import com.weddingflow.seating.internal.app.AttentionReconciler;
import com.weddingflow.shared.TenantContext;

/**
 * The D-15 consumer (LLD §4.1, CONCURRENCY §6; SEAT-7, US-07): after an RSVP commits, each listed
 * guest's seat is flagged when the answer is a decline and unflagged otherwise, from current state
 * under the household's L2 {@code FOR SHARE}, so duplicate and out-of-order deliveries converge.
 * D-124: a guest whose answer became attending after their family was seated is seated at the
 * family's table when it has room, else waits unseated ("Waiting for a seat").
 * Durable: a failure leaves the publication incomplete and the registry resubmits it.
 */
@Component
class SeatingRsvpListener {

    private final AttentionReconciler reconciler;
    private final TenantContext tenant;

    SeatingRsvpListener(AttentionReconciler reconciler, TenantContext tenant) {
        this.reconciler = reconciler;
        this.tenant = tenant;
    }

    @ApplicationModuleListener
    void on(RsvpSubmitted event) {
        tenant.callAs(event.weddingId(),
                () -> reconciler.reconcile(event.weddingId(), event.householdId(), event.guestIds(),
                        event.newlyAttending()));
    }
}
