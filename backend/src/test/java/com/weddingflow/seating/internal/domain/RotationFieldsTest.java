package com.weddingflow.seating.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.weddingflow.shared.FieldErrors;

/** D-108: a table's and a venue item's rotation is a whole number of degrees, 0–359. */
class RotationFieldsTest {

    @ParameterizedTest
    @ValueSource(ints = {0, 15, 90, 359})
    void anAngleFromZeroTo359IsKept(int angle) {
        assertThat(TableFields.of(null, 8, TableShape.RECT, 0, 0, false, angle).rotation()).isEqualTo(angle);
        assertThat(VenueItemFields.of(VenueItemKind.STAGE, null, 0, 0, 400, 150, angle).rotation()).isEqualTo(angle);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 360, 720})
    void anAngleOutsideTheRangeIsOutOfRange(int angle) {
        assertThat(errors(angle)).containsExactly(Map.of("pointer", "/rotation", "code", "OUT_OF_RANGE",
                "detail", "Invalid value."));
    }

    @Test
    void noAngleIsRequired() {
        assertThat(errors(null)).extracting(e -> e.get("code")).containsExactly("REQUIRED");
    }

    @Test
    void sameFieldsWithAnotherAngleAreAChange() {
        TableFields a = TableFields.of(null, 8, TableShape.RECT, 0, 0, false, 0);
        assertThat(a).isNotEqualTo(TableFields.of(null, 8, TableShape.RECT, 0, 0, false, 90));
    }

    private static List<Map<String, Object>> errors(Integer angle) {
        FieldErrors errors = new FieldErrors();
        TableFields.checkRotation(angle, "/rotation", errors);
        return errors.items();
    }
}
