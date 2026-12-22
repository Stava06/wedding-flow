package com.weddingflow.seating.internal.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.seating.internal.domain.suggest.UnplacedReason;
import com.weddingflow.seating.internal.persistence.SeatingSql.PlanRow;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;

/**
 * D-118 (#110 review): a hall limit that is set, 150 included, is reported the same way when a
 * table is added (409 {@code hall-table-limit-reached}) and when a draft has no room
 * ({@code HALL_FULL}); without a hall limit the plan cap of 150 is a 400 {@code LIMIT_REACHED}.
 */
class TableRoomTest {

    private static PlanRow plan(Integer maxTables) {
        return new PlanRow(UUID.randomUUID(), 10, maxTables, 0);
    }

    @Test
    void aHallLimitOf150IsAHallLimit() {
        assertThatThrownBy(() -> TableService.requireTableRoom(plan(150), 150, 1))
                .isInstanceOfSatisfying(DomainProblem.class,
                        p -> assertThat(p.type()).isEqualTo(ProblemType.HALL_TABLE_LIMIT_REACHED));
        assertThat(UnplacedReason.NO_ROOM.inHall(150, 150)).isEqualTo(UnplacedReason.HALL_FULL);
    }

    @Test
    void withoutAHallLimitThePlanCapIsALimitReached() {
        assertThatThrownBy(() -> TableService.requireTableRoom(plan(null), 150, 1))
                .isInstanceOfSatisfying(DomainProblem.class,
                        p -> assertThat(p.type()).isEqualTo(ProblemType.VALIDATION_FAILED));
        assertThat(UnplacedReason.NO_ROOM.inHall(null, 150)).isEqualTo(UnplacedReason.NO_ROOM);
    }

    @Test
    void aSmallerHallLimitStopsAtIt() {
        assertThatCode(() -> TableService.requireTableRoom(plan(3), 2, 1)).doesNotThrowAnyException();
        assertThatThrownBy(() -> TableService.requireTableRoom(plan(3), 3, 1))
                .isInstanceOfSatisfying(DomainProblem.class,
                        p -> assertThat(p.type()).isEqualTo(ProblemType.HALL_TABLE_LIMIT_REACHED));
    }
}
