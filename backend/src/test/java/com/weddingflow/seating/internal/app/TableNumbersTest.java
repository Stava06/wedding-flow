package com.weddingflow.seating.internal.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** D-98 free numbers and D-110's restore numbering. */
class TableNumbersTest {

    @Test
    void freeNumbersFillTheGapsFirst() {
        assertThat(TableNumbers.free(List.of(1, 2, 4), 3)).containsExactly(3, 5, 6);
    }

    @Test
    void aRestoreKeepsEveryRequestedNumberThatIsStillFree() {
        assertThat(TableNumbers.keepOrFree(List.of(), List.of(4, 1, 7))).containsExactly(4, 1, 7);
    }

    @Test
    void aRestoredNumberTakenMeanwhileGetsTheSmallestFreeOne() {
        // A partner created table 1 and 2 after the reset; the restore asks for 1, 2 and 3.
        // Table 3 keeps its number; 1 and 2 get the next free ones.
        assertThat(TableNumbers.keepOrFree(List.of(1, 2), List.of(1, 2, 3))).containsExactly(4, 5, 3);
        // The fallback never takes a number a later table of the same restore keeps.
        assertThat(TableNumbers.keepOrFree(List.of(1), List.of(1, 2))).containsExactly(3, 2);
    }
}
