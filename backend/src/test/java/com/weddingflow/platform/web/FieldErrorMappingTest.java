package com.weddingflow.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.weddingflow.shared.FieldErrorCode;

/** "Never exposed by annotation name" (PROBLEM_TYPES §5): one assertion per constraint type. */
class FieldErrorMappingTest {

    @Test
    void constraintsMapOntoClosedCodes() {
        Map<String, Object> none = Map.of();
        assertThat(FieldErrorMapping.ofConstraint("NotNull", null, none)).isEqualTo(FieldErrorCode.REQUIRED);
        assertThat(FieldErrorMapping.ofConstraint("NotBlank", " ", none)).isEqualTo(FieldErrorCode.REQUIRED);
        assertThat(FieldErrorMapping.ofConstraint("NotEmpty", List.of(), none)).isEqualTo(FieldErrorCode.REQUIRED);
        for (String range : List.of("Min", "Max", "DecimalMin", "DecimalMax", "Positive", "PositiveOrZero",
                "Negative", "NegativeOrZero", "Range")) {
            assertThat(FieldErrorMapping.ofConstraint(range, 99, none)).as(range).isEqualTo(FieldErrorCode.OUT_OF_RANGE);
        }
        assertThat(FieldErrorMapping.ofConstraint("Email", "x", none)).isEqualTo(FieldErrorCode.INVALID_EMAIL);
        assertThat(FieldErrorMapping.ofConstraint("Pattern", "x", none)).isEqualTo(FieldErrorCode.INVALID_FORMAT);
        assertThat(FieldErrorMapping.ofConstraint("SomethingElse", "x", none)).isEqualTo(FieldErrorCode.INVALID_FORMAT);
    }

    @Test
    void sizeDependsOnTheValueAndTheMinimum() {
        Map<String, Object> min2 = Map.of("min", 2, "max", 3);
        assertThat(FieldErrorMapping.ofConstraint("Size", "a", min2)).isEqualTo(FieldErrorCode.TOO_SHORT);
        assertThat(FieldErrorMapping.ofConstraint("Size", "abcd", min2)).isEqualTo(FieldErrorCode.TOO_LONG);
        assertThat(FieldErrorMapping.ofConstraint("Length", "abcd", min2)).isEqualTo(FieldErrorCode.TOO_LONG);
        assertThat(FieldErrorMapping.ofConstraint("Size", List.of(1), min2)).isEqualTo(FieldErrorCode.TOO_FEW_ITEMS);
        assertThat(FieldErrorMapping.ofConstraint("Size", List.of(1, 2, 3, 4), min2))
                .isEqualTo(FieldErrorCode.TOO_MANY_ITEMS);
        assertThat(FieldErrorMapping.ofConstraint("Size", new Object[5], min2)).isEqualTo(FieldErrorCode.TOO_MANY_ITEMS);
    }
}
