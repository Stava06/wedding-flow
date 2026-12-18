package com.weddingflow.guest.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.audit.AuditAction;
import com.weddingflow.guest.GuestErased;
import com.weddingflow.guest.internal.app.Views.GuestView;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.platform.tx.ConcurrentMoveDetected;
import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * {@code eraseGuest} (PRV-3, DATABASE_DESIGN §6): the guest's personal data replaced by
 * placeholders and the keys recomputed; the household anonymized too when the guest is its only
 * member; {@link GuestErased} for the other modules' copies; audit {@code GUEST_ERASED} (ids only,
 * replayable after a restore, D-31). {@code DELETE} intent, so it works on archived and cancelled
 * weddings (D-37). Idempotent: erasing an erased guest changes nothing and returns it.
 */
@Service
public class GuestErasureService {

    private final WeddingAccess access;
    private final GuestSql sql;
    private final GuestService guests;
    private final ApplicationEventPublisher events;
    private final GuestAudit audit;
    private final Clock clock;

    GuestErasureService(WeddingAccess access, GuestSql sql, GuestService guests, ApplicationEventPublisher events,
                        GuestAudit audit, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.guests = guests;
        this.events = events;
        this.audit = audit;
        this.clock = clock;
    }

    @RetryOnTransientDbError
    @Transactional
    public GuestView erase(WeddingId wedding, GuestId id) {
        WeddingContext ctx = access.require(wedding, WeddingRole.EDITOR, AccessIntent.DELETE);
        UUID household = sql.householdOf(wedding.value(), id.value()).orElseThrow(GuestProblems::notFound);
        // L3 then L4, re-checking the household: the "only member" test must not race a move.
        if (!sql.lockHousehold(wedding.value(), household)
                || !sql.lockGuest(wedding.value(), id.value())
                || !sql.householdOf(wedding.value(), id.value()).map(household::equals).orElse(false)) {
            throw new ConcurrentMoveDetected();
        }
        Instant now = clock.instant();
        if (sql.eraseGuest(wedding.value(), id.value(), now) == 1) {
            if (sql.countMembers(wedding.value(), household) == 1) {
                sql.anonymizeHousehold(wedding.value(), household, now);
            }
            events.publishEvent(new GuestErased(wedding, HouseholdId.of(household), id, now));
            audit.record(wedding, ctx.userId(), AuditAction.GUEST_ERASED, GuestAudit.GUEST, id.value(),
                    Map.of("householdId", household), Map.of());
        }
        return guests.view(wedding, id.value());
    }
}
