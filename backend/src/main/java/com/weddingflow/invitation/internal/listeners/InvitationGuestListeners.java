package com.weddingflow.invitation.internal.listeners;

import java.time.Clock;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

import com.weddingflow.guest.GuestDeleted;
import com.weddingflow.guest.GuestDeletionStarting;
import com.weddingflow.guest.GuestErased;
import com.weddingflow.guest.GuestErasureStarting;
import com.weddingflow.guest.GuestHouseholdChanged;
import com.weddingflow.guest.HouseholdAnonymized;
import com.weddingflow.guest.HouseholdCreated;
import com.weddingflow.guest.HouseholdDeleted;
import com.weddingflow.invitation.internal.persistence.InvitationSql;
import com.weddingflow.invitation.internal.persistence.PersonalInvitationSql;
import com.weddingflow.invitation.internal.persistence.RsvpSql;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.OutboundEmails;
import com.weddingflow.platform.crypto.TokenCodec;
import com.weddingflow.platform.tx.EndOfTransaction;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.wedding.WeddingDeleted;
import com.weddingflow.wedding.WeddingRetentionDue;

/**
 * The invitation's life with its household (D-34; LLD §4.2): created with the household (INV-1),
 * versioned when guests move (D-27; the answers go with the guests, D-100), deleted with the
 * household or the wedding (D-35), and its token destroyed by retention (PRV-2). All in-transaction listeners run in the producer's
 * transaction; locks follow CONCURRENCY §0.2 (L2 before the producer's L3/L4).
 *
 * <p>D-106: the personal links follow their person. A deleted guest's link is deleted; an erased
 * guest's, or an anonymized household's, stops for good; a moved guest's goes with them when the
 * target household has personal links on, and is deleted otherwise. Their queued emails are
 * cancelled in the end phase (L8 last).
 */
@Component
class InvitationGuestListeners {

    /**
     * {@code invitation} is the first listener of every event it shares with other modules (LLD
     * §4.2): its L2 comes before the guest rows (L3, L4) and before {@code seating} (L6, L7).
     * Fixed with {@code @Order}, so a listener added in a later slice can't run before it.
     */
    static final int FIRST = 1;

    /**
     * End-of-transaction order of the queued invitation email's cancellation after a household is
     * anonymized (D-78, D-80). The same position as household deletion's end-phase action (1): after this module's
     * own answer and history work in the immediate phase, before {@code wedding}'s actions.
     */
    static final int ERASURE_END_PHASE_ORDER = 1;

    private final InvitationSql sql;
    private final PersonalInvitationSql personal;
    private final RsvpSql rsvp;
    private final TokenCodec tokens;
    private final OutboundEmails emails;
    private final EndOfTransaction endOfTransaction;
    private final TenantContext tenant;
    private final Clock clock;

    InvitationGuestListeners(InvitationSql sql, PersonalInvitationSql personal, RsvpSql rsvp, TokenCodec tokens,
                             OutboundEmails emails, EndOfTransaction endOfTransaction, TenantContext tenant,
                             Clock clock) {
        this.sql = sql;
        this.personal = personal;
        this.rsvp = rsvp;
        this.tokens = tokens;
        this.emails = emails;
        this.endOfTransaction = endOfTransaction;
        this.tenant = tenant;
        this.clock = clock;
    }

    /** INV-1: one invitation per household (D-07) with a fresh 256-bit token, stored hashed and sealed (D-14). */
    @EventListener
    void on(HouseholdCreated event) {
        UUID id = Ids.newId();
        UUID wedding = event.weddingId().value();
        TokenCodec.RawToken token = tokens.newToken();
        TokenCodec.Sealed sealed = tokens.seal(token, wedding, id);
        sql.insert(id, wedding, event.householdId().value(), tokens.hash(token), sealed.ciphertext(), sealed.keyId(),
                event.occurredAt());
    }

    /**
     * GST-1, D-35: L2 now (the producer publishes before its L3), the delete and the cancellation
     * of the invitation's queued email (L8) in the end phase.
     */
    @EventListener
    @Order(FIRST)
    void on(HouseholdDeleted event) {
        UUID wedding = event.weddingId().value();
        Optional<UUID> invitation = sql.lockForDeletion(wedding, event.householdId().value());    // L2
        invitation.ifPresent(id -> endOfTransaction.run(HouseholdDeleted.INVITATION_END_PHASE_ORDER, () -> {
            List<UUID> links = personal.deleteOfHousehold(wedding, event.householdId().value());   // D-106
            emails.cancel(event.weddingId(), EmailKind.INVITATION, id);                          // L8
            emails.cancel(event.weddingId(), EmailKind.RSVP_CONFIRMATION, event.householdId().value());
            cancelPersonal(event.weddingId(), links);
            sql.delete(wedding, id);                                     // cascades the history (L5)
        }));
    }

    /**
     * D-27 (LLD §6.6): every source household's invitation and the target's, L2 ascending,
     * {@code rsvp_version + 1}, so open RSVP forms of both get {@code stale-rsvp}. D-100: the moved
     * guests' answers go with them, re-attached to the target household in the end phase (L5,
     * after the move's L3/L4), so the D-32 FK holds at commit. The source's history stays as is.
     */
    @EventListener
    @Order(FIRST)
    void on(GuestHouseholdChanged event) {
        Set<UUID> households = new LinkedHashSet<>();
        households.add(event.targetHouseholdId().value());
        event.moves().forEach(m -> households.add(m.fromHouseholdId().value()));
        UUID wedding = event.weddingId().value();
        UUID target = event.targetHouseholdId().value();
        sql.bumpRsvpVersions(wedding, households, event.occurredAt());                          // L2
        personal.bumpHouseholdVersions(wedding, households, event.occurredAt());                // D-106, §5a
        List<UUID> moved = event.moves().stream().map(m -> m.guestId().value()).toList();
        // D-106: a personal link follows its person when the target answers per person, else it goes.
        // Done now, under the L2 just taken (the FK to the guest is deferred), so a source household
        // anonymized by this move (D-83) doesn't take the moved person's link with it.
        boolean targetPersonal = sql.findByHousehold(wedding, target)
                .map(InvitationSql.InvitationRow::personalLinks).orElse(false);
        List<UUID> dropped = List.of();
        if (targetPersonal) {
            personal.moveTo(wedding, moved, target, event.occurredAt());
        } else {
            dropped = personal.deleteOfGuests(wedding, moved);
        }
        List<UUID> droppedLinks = dropped;
        endOfTransaction.run(GuestHouseholdChanged.INVITATION_END_PHASE_ORDER, () -> {
            rsvp.moveResponses(wedding, moved, target, event.occurredAt());                    // L5
            cancelPersonal(event.weddingId(), droppedLinks);                                   // L8
        });
    }

    /**
     * GST-9, CONCURRENCY §7: a deleted guest (by the couple, a removed plus-one, or with its
     * household) leaves no answer behind (L5; the producer holds L3/L4, and L2 when the RSVP removes
     * a plus-one).
     */
    @EventListener
    @Order(FIRST)
    void on(GuestDeleted event) {
        rsvp.deleteResponse(event.weddingId().value(), event.guestId().value());
        personal.deleteOfGuest(event.weddingId().value(), event.guestId().value())               // D-106
                .ifPresent(id -> endOfTransaction.run(ERASURE_END_PHASE_ORDER,
                        () -> cancelPersonal(event.weddingId(), List.of(id))));                  // L8
    }

    /**
     * PRV-3 (DATABASE_DESIGN §6): the erased guest's dietary notes are removed (attendance and meal
     * stay for the aggregates), and the household's RSVP history loses its names and free text.
     */
    @EventListener
    @Order(FIRST)
    void on(GuestErased event) {
        UUID wedding = event.weddingId().value();
        rsvp.clearNotes(wedding, event.guestId().value());                                       // L5
        sql.findByHousehold(wedding, event.householdId().value())
                .ifPresent(i -> rsvp.scrubHistory(wedding, i.id(), event.occurredAt()));
        personal.anonymizeOfGuest(wedding, event.guestId().value(), event.occurredAt())          // D-106
                .ifPresent(id -> endOfTransaction.run(ERASURE_END_PHASE_ORDER,
                        () -> cancelPersonal(event.weddingId(), List.of(id))));                  // L8
    }

    /** PRV-3, D-77: L2 on the household's invitation before {@code guest} takes L3 (the link may be revoked below). */
    @EventListener
    @Order(FIRST)
    void on(GuestErasureStarting event) {
        sql.lockForUpdate(event.weddingId().value(), event.householdId().value());                // L2
    }

    /** D-80: L2 on the invitations of the households a guest deletion may anonymize, before {@code guest} takes L3. */
    @EventListener
    @Order(FIRST)
    void on(GuestDeletionStarting event) {
        sql.lockForUpdate(event.weddingId().value(),
                event.householdIds().stream().map(HouseholdId::value).toList());                // L2 asc
    }

    /**
     * PRV-3, D-77, D-78, D-80, D-83: the household has no un-erased member left (after an erasure,
     * a deletion or a move out), so its link is revoked for good now (L2 is already held, through
     * {@link GuestErasureStarting}, {@link GuestDeletionStarting} or {@link GuestHouseholdChanged}),
     * and its queued invitation
     * email is cancelled (L8) in the end phase, as household deletion does.
     */
    @EventListener
    @Order(FIRST)
    void on(HouseholdAnonymized event) {
        UUID wedding = event.weddingId().value();
        UUID household = event.householdId().value();
        List<UUID> links = personal.anonymizeOfHousehold(wedding, household, event.occurredAt());   // D-106
        if (!links.isEmpty()) {
            endOfTransaction.run(ERASURE_END_PHASE_ORDER, () -> cancelPersonal(event.weddingId(), links));
        }
        sql.anonymize(wedding, household, event.occurredAt())
                .ifPresent(id -> endOfTransaction.run(ERASURE_END_PHASE_ORDER, () -> {
                    rsvp.scrubHistory(wedding, id, event.occurredAt());                          // L5
                    emails.cancel(event.weddingId(), EmailKind.INVITATION, id);                   // L8
                    emails.cancel(event.weddingId(), EmailKind.RSVP_CONFIRMATION, household);
                }));
    }

    /**
     * WED-6 (LLD §4.2, §6.7): L2 on every invitation now, before {@code guest}'s L3/L4 (listener
     * order 2); the deletes in the end phase (order 1); answers and history cascade with the invitations (L5).
     */
    @EventListener
    @Order(FIRST)
    void on(WeddingDeleted event) {
        UUID wedding = event.weddingId().value();
        sql.lockAllForDeletion(wedding);                                                         // L2
        endOfTransaction.run(1, () -> sql.deleteAll(wedding));
    }

    /**
     * PRV-2: the wedding's links stop working for good, the dietary notes are removed and the RSVP
     * history deleted (DATABASE_DESIGN §6). Guarded or idempotent, so a re-delivery changes nothing.
     */
    @ApplicationModuleListener
    void on(WeddingRetentionDue event) {
        tenant.callAs(event.weddingId(), () -> {
            int anonymized = sql.anonymizeAll(event.weddingId().value(), clock.instant());       // L2
            personal.anonymizeAll(event.weddingId().value(), clock.instant());                   // D-106
            rsvp.retain(event.weddingId().value());                                              // L5
            return anonymized;
        });
    }

    /** D-106: a personal link's queued invitation and coalesced confirmation emails (L8). */
    private void cancelPersonal(WeddingId wedding, List<UUID> links) {
        for (UUID id : links) {
            emails.cancel(wedding, EmailKind.INVITATION, id);
            emails.cancel(wedding, EmailKind.RSVP_CONFIRMATION, id);
        }
    }
}
