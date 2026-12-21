package com.weddingflow.seating.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.weddingflow.shared.FieldErrors;

/** The table input checks, collected under a pointer prefix for requests with several tables (D-110). */
class TableFieldsTest {

    @Test
    void validInputGivesFieldsAndNoErrors() {
        FieldErrors errors = new FieldErrors();
        TableFields fields = TableFields.of(" Family ", 10, TableShape.ROUND, 0, 200, true, 90, "/tables/0", errors);
        assertThat(errors.isEmpty()).isTrue();
        assertThat(fields).isEqualTo(new TableFields("Family", 10, TableShape.ROUND, 0, 200, true, 90));
    }

    @Test
    void problemsAreCollectedUnderThePrefixAndNoFieldsAreReturned() {
        FieldErrors errors = new FieldErrors();
        errors.add("/tables/0/number", com.weddingflow.shared.FieldErrorCode.OUT_OF_RANGE);
        TableFields fields = TableFields.of("", 31, null, 0, 100_001, false, 360, "/tables/1", errors);
        assertThat(fields).isNull();
        assertThat(errors.items()).extracting(item -> item.get("pointer"))
                .containsExactly("/tables/0/number", "/tables/1/name", "/tables/1/capacity", "/tables/1/shape",
                        "/tables/1/posY", "/tables/1/rotation");
    }

    @Test
    void aNullNameIsAutomatic() {
        FieldErrors errors = new FieldErrors();
        assertThat(TableFields.of(null, 8, TableShape.RECT, 0, 0, false, 0, "/tables/0", errors).automaticName())
                .isTrue();
    }
}
