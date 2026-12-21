package com.weddingflow.seating.internal.app;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.function.UnaryOperator;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.platform.tx.RetryOnTransientDbError;
import com.weddingflow.seating.internal.domain.VenueItem;
import com.weddingflow.seating.internal.domain.VenueItemFields;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.PlanRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.VenueItemRow;
import com.weddingflow.seating.internal.persistence.VenueItemRepository;
import com.weddingflow.shared.AccessIntent;
import com.weddingflow.shared.Ids;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.wedding.WeddingAccess;

/**
 * Venue items on the floor map (D-99, SEAT-16; API.md §B9): dance floor, stage, bar, entrance.
 * No invariant spans rows, so edits rely on {@code @Version} only; creation takes the plan's L5a
 * lock so the per-plan cap is exact (SEAT-16).
 */
@Service
public class VenueItemService {

    private final WeddingAccess access;
    private final SeatingSql sql;
    private final VenueItemRepository items;
    private final Clock clock;

    VenueItemService(WeddingAccess access, SeatingSql sql, VenueItemRepository items, Clock clock) {
        this.access = access;
        this.sql = sql;
        this.items = items;
        this.clock = clock;
    }

    @RetryOnTransientDbError
    @Transactional
    public VenueItemRow create(WeddingId wedding, VenueItemFields fields) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        Instant now = clock.instant();
        PlanRow plan = sql.lockPlan(wedding.value(), Ids.newId(), now);                              // L5a
        if (sql.venueItemCount(wedding.value()) + 1 > VenueItem.MAX_PER_PLAN) {
            throw SeatingProblems.limitReached("venue items", VenueItem.MAX_PER_PLAN);
        }
        UUID id = Ids.newId();
        items.saveAndFlush(VenueItem.create(id, wedding.value(), plan.id(), fields, now));
        return sql.venueItem(wedding.value(), id).orElseThrow();
    }

    @RetryOnTransientDbError
    @Transactional
    public VenueItemRow update(WeddingId wedding, UUID id, UnaryOperator<VenueItemFields> patch, long version) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        VenueItem item = items.findInWedding(wedding.value(), id).orElseThrow(SeatingProblems::notFound);
        SeatingProblems.requireVersion(version, item.version());
        if (item.update(patch.apply(item.fields()), clock.instant())) {
            items.saveAndFlush(item);
        }
        return sql.venueItem(wedding.value(), id).orElseThrow(SeatingProblems::notFound);
    }

    @RetryOnTransientDbError
    @Transactional
    public void delete(WeddingId wedding, UUID id) {
        access.require(wedding, WeddingRole.EDITOR, AccessIntent.WRITE);
        if (sql.deleteVenueItem(wedding.value(), id) == 0) {
            throw SeatingProblems.notFound();
        }
    }
}
