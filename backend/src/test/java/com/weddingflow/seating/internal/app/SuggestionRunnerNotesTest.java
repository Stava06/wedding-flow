package com.weddingflow.seating.internal.app;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.weddingflow.seating.internal.domain.TableShape;

/** D-120 (c): a table note never claims a shape the draft doesn't give the table. */
class SuggestionRunnerNotesTest {

    @Test
    void a_note_calling_a_round_table_rectangular_is_left_out() {
        assertThat(SuggestionRunner.claimsWrongShape("The friends table, rectangular as requested.", TableShape.ROUND))
                .isTrue();
        assertThat(SuggestionRunner.claimsWrongShape("Friends sit at a long table.", TableShape.ROUND)).isTrue();
        assertThat(SuggestionRunner.claimsWrongShape("The friends table, rectangular as requested.", TableShape.RECT))
                .isFalse();
        assertThat(SuggestionRunner.claimsWrongShape("Household Cohen sits together.", TableShape.ROUND)).isFalse();
        assertThat(SuggestionRunner.claimsWrongShape(null, TableShape.ROUND)).isFalse();
    }
}
