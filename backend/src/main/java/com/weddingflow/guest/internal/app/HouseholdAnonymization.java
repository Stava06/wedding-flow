package com.weddingflow.guest.internal.app;

import java.time.Instant;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import com.weddingflow.guest.HouseholdAnonymized;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * The one place a household is anonymized because no un-erased member is left (D-77, D-78 after
 * an erasure, D-80 after a deletion, D-83 after a move out). The caller holds L3 on the household,
 * and the household's invitation L2 through {@code GuestErasureStarting},
 * {@code GuestDeletionStarting} or {@code GuestHouseholdChanged}, so the
 * {@link HouseholdAnonymized} listener can revoke the link without going back up the lock order.
 */
@Component
class HouseholdAnonymization {

    private final GuestSql sql;
    private final ApplicationEventPublisher events;

    HouseholdAnonymization(GuestSql sql, ApplicationEventPublisher events) {
        this.sql = sql;
        this.events = events;
    }

    /**
     * Anonymizes the household when it has no un-erased member, and publishes
     * {@link HouseholdAnonymized} when that changed it (an anonymized household stays as it is).
     * Returns whether no un-erased member is left.
     */
    boolean anonymizeIfNoUnerasedMember(WeddingId wedding, UUID household, Instant now) {
        if (sql.countUnerasedMembers(wedding.value(), household) != 0) {
            return false;
        }
        if (sql.anonymizeHousehold(wedding.value(), household, now) == 1) {
            events.publishEvent(new HouseholdAnonymized(wedding, HouseholdId.of(household), now));
        }
        return true;
    }
}
