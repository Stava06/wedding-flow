package com.weddingflow.seating.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.seating.internal.domain.TableOrdering.Positioned;
import com.weddingflow.seating.internal.domain.TableOrdering.ReadingDirection;

/** D-98: renumber by position, top to bottom, then in the reading direction. */
class TableOrderingTest {

    final Positioned a = new Positioned(id(1), 0, 0);
    final Positioned b = new Positioned(id(2), 200, 30);     // same row as a (within the tolerance)
    final Positioned c = new Positioned(id(3), 400, -20);    // same row, a little higher
    final Positioned d = new Positioned(id(4), 100, 200);    // next row

    @Test
    void leftToRight() {
        assertThat(TableOrdering.byPosition(List.of(d, c, b, a), ReadingDirection.LTR, 100))
                .containsExactly(a.id(), b.id(), c.id(), d.id());
    }

    @Test
    void rightToLeftReadsEachRowFromTheRightWithoutMirroringRows() {
        assertThat(TableOrdering.byPosition(List.of(a, b, c, d), ReadingDirection.RTL, 100))
                .containsExactly(c.id(), b.id(), a.id(), d.id());
    }

    @Test
    void aZeroToleranceMakesEveryDistinctHeightARow() {
        assertThat(TableOrdering.byPosition(List.of(a, b, c, d), ReadingDirection.LTR, 0))
                .containsExactly(c.id(), a.id(), b.id(), d.id());
    }

    @Test
    void emptyIsEmpty() {
        assertThat(TableOrdering.byPosition(List.of(), ReadingDirection.LTR, 100)).isEmpty();
    }

    private static UUID id(int n) {
        return UUID.fromString("00000000-0000-7000-8000-00000000000" + n);
    }
}
