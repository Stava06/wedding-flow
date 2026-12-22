package com.weddingflow.seating.internal.domain.suggest;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** D-118: {@code NO_ROOM} reads as {@code HALL_FULL} only when the hall's table limit is set and reached. */
class UnplacedReasonTest {

    @Test
    void noRoomBecomesHallFullOnlyAtASetLimit() {
        assertThat(UnplacedReason.NO_ROOM.inHall(3, 3)).isEqualTo(UnplacedReason.HALL_FULL);
        assertThat(UnplacedReason.NO_ROOM.inHall(3, 4)).isEqualTo(UnplacedReason.HALL_FULL);
        assertThat(UnplacedReason.NO_ROOM.inHall(3, 2)).isEqualTo(UnplacedReason.NO_ROOM);
        assertThat(UnplacedReason.NO_ROOM.inHall(null, 150)).isEqualTo(UnplacedReason.NO_ROOM);
        for (UnplacedReason other : new UnplacedReason[] {UnplacedReason.RULE_CONFLICT, UnplacedReason.NOT_PLACEABLE,
                UnplacedReason.TABLE_GONE}) {
            assertThat(other.inHall(3, 3)).isEqualTo(other);
        }
    }
}
