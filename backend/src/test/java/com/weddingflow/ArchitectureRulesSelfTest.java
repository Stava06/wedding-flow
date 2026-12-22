package com.weddingflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.web.filter.CommonsRequestLoggingFilter;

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

    record BatchEvent(UUID weddingId, List<Item> items, Instant occurredAt) {

        record Item(UUID id, Optional<UUID> from) {
        }
    }

    record BatchWithNamesEvent(UUID weddingId, List<Item> items, Instant occurredAt) {

        record Item(UUID id, String name) {
        }
    }

    /** A record nested in a class that isn't an event record. */
    static final class Holder {

        record Item(UUID id) {
        }
    }

    record ForeignItemEvent(UUID weddingId, List<Holder.Item> items, Instant occurredAt) {
    }

    /** Not an event (no occurredAt): strings are fine. */
    record NotAnEvent(String name) {
    }

    /** A request-logging filter that would log headers and payloads. */
    static final class HeaderLoggingFilter extends CommonsRequestLoggingFilter {

        HeaderLoggingFilter() {
            setIncludeHeaders(true);
            setIncludePayload(true);
        }
    }

    /** Registers Spring's filter as a bean without subclassing it. */
    static final class LoggingFilterConfiguration {

        Object requestLogging() {
            return new CommonsRequestLoggingFilter();
        }
    }

    @Test
    void requestLoggingFiltersAreRejected() {
        JavaClasses classes = new ClassFileImporter().importClasses(HeaderLoggingFilter.class,
                LoggingFilterConfiguration.class, NotAnEvent.class);
        EvaluationResult result = ArchitectureTest.no_request_logging_filters.evaluate(classes);
        assertThat(result.getFailureReport().getDetails())
                .anySatisfy(line -> assertThat(line).contains("HeaderLoggingFilter"))
                .anySatisfy(line -> assertThat(line).contains("LoggingFilterConfiguration"))
                .noneSatisfy(line -> assertThat(line).contains("NotAnEvent"));
    }

    @Test
    void r10RejectsStringsInsideOptionalsAndCollections() {
        assertThat(violations(OptionalStringEvent.class)).singleElement().asString()
                .contains("OptionalStringEvent.email has type java.util.Optional");
        assertThat(violations(ListOfStringsEvent.class)).singleElement().asString()
                .contains("ListOfStringsEvent.names");
        assertThat(violations(PlainStringEvent.class)).singleElement().asString()
                .contains("PlainStringEvent.name has type java.lang.String");
        // A nested record is checked component by component: a name in it fails the event.
        assertThat(violations(BatchWithNamesEvent.class)).singleElement().asString()
                .contains("BatchWithNamesEvent.items");
        // Only records nested in an event record count as part of the event.
        assertThat(violations(ForeignItemEvent.class, Holder.Item.class)).singleElement().asString()
                .contains("ForeignItemEvent.items");
    }

    @Test
    void r10AcceptsIdsTimesAndOptionalsOfThem() {
        assertThat(violations(NotAnEvent.class)).isEmpty();
        // Lists and sets of allowed types, and nested records of them, pass (GuestHouseholdChanged.moves).
        assertThat(violations(CleanEvent.class)).isEmpty();
        assertThat(violations(BatchEvent.class)).isEmpty();
    }

    private static List<String> violations(Class<?> fixture, Class<?>... extra) {
        List<Class<?>> types = new java.util.ArrayList<>(List.of(fixture.getDeclaredClasses()));
        types.addAll(List.of(extra));
        types.add(fixture);
        JavaClasses classes = new ClassFileImporter().importClasses(types);
        EvaluationResult result = ArchitectureTest.event_records_carry_no_free_text.evaluate(classes);
        return result.getFailureReport().getDetails();
    }
}
