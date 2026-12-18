package com.weddingflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.EvaluationResult;

/**
 * Checks that {@link ArchitectureTest}'s custom conditions catch what they claim to, on fixtures
 * that never ship: a rule that can't fail protects nothing.
 */
class ArchitectureRulesSelfTest {

    record CleanEvent(UUID weddingId, Optional<UUID> userId, List<UUID> ids, Instant occurredAt) {
    }

    record OptionalStringEvent(UUID weddingId, Optional<String> email, Instant occurredAt) {
    }

    record ListOfStringsEvent(UUID weddingId, List<String> names, Instant occurredAt) {
    }

    record PlainStringEvent(UUID weddingId, String name, Instant occurredAt) {
    }

    /** Not an event (no occurredAt): strings are fine. */
    record NotAnEvent(String name) {
    }

    @Test
    void r10RejectsStringsInsideOptionalsAndCollections() {
        assertThat(violations(OptionalStringEvent.class)).singleElement().asString()
                .contains("OptionalStringEvent.email has type java.util.Optional");
        assertThat(violations(ListOfStringsEvent.class)).singleElement().asString()
                .contains("ListOfStringsEvent.names");
        assertThat(violations(PlainStringEvent.class)).singleElement().asString()
                .contains("PlainStringEvent.name has type java.lang.String");
    }

    @Test
    void r10AcceptsIdsTimesAndOptionalsOfThem() {
        assertThat(violations(NotAnEvent.class)).isEmpty();
        // List itself isn't on the allow-list: collections of ids are flagged by their raw type.
        assertThat(violations(CleanEvent.class)).singleElement().asString().contains("CleanEvent.ids");
    }

    private static List<String> violations(Class<?> fixture) {
        JavaClasses classes = new ClassFileImporter().importClasses(fixture);
        EvaluationResult result = ArchitectureTest.event_records_carry_no_free_text.evaluate(classes);
        return result.getFailureReport().getDetails();
    }
}
