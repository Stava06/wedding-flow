package com.weddingflow;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.domain.JavaParameterizedType;
import com.tngtech.archunit.core.domain.JavaType;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;

import org.flywaydb.core.api.migration.JavaMigration;
import org.springframework.data.repository.Repository;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Controller;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.filter.AbstractRequestLoggingFilter;

import com.weddingflow.shared.AccessIntent;

/**
 * ArchUnit baseline for LLD §11.2. Every rule has subject classes since slice 7.2, so none allows
 * an empty match (ArchUnit's default {@code failOnEmptyShould}): a rename can't make a rule pass
 * vacuously. A rule added before its first class lands uses {@code allowEmptyShould(true)} with a
 * comment, and drops it with that class.
 *
 * <p>Implemented here: no cycles between top-level packages (complements R1), R3, R4 (both
 * parts), R6 (location part), R8, LLD §2.1 (the shared kernel has no Spring or JPA types), and
 * the SQL-only migration rule (MIGRATIONS §2).
 *
 * <p>TODO (LLD §11.2), added with the first code that can violate them:
 * <ul>
 *   <li>R5: only {@code invitation.internal.publicweb} maps {@code /api/v1/public/**}.</li>
 *   <li>R6 (second part): SQL text references only the module's own schema (SQL-text scan).</li>
 *   <li>R7: {@code JdbcClient.sql(…)} arguments are compile-time constants.</li>
 *   <li>R11: no {@code set_config(…, false)}, {@code SET app.}, {@code SET ROLE} (SQL-text scan).</li>
 *   <li>R13: {@code MANDATORY} propagation on the API implementations of LLD §7.1 (each module
 *       asserts its own in its module test; a generic rule needs the API-to-implementation map).</li>
 * </ul>
 */
@AnalyzeClasses(packages = "com.weddingflow", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    /** Complements R1 (Modulith verify) at the package level, including shared and platform. */
    @ArchTest
    static final ArchRule top_level_packages_are_free_of_cycles = slices()
            .matching("com.weddingflow.(*)..")
            .should().beFreeOfCycles();

    /** R3: no {@code @Entity}, {@code @Embeddable} or repository in a module's API package. */
    @ArchTest
    static final ArchRule no_persistence_types_in_module_api_packages = noClasses()
            .that().resideInAPackage("com.weddingflow.*")
            .should().beAnnotatedWith(Entity.class)
            .orShould().beAnnotatedWith(Embeddable.class)
            .orShould().beAssignableTo(Repository.class);

    /** R4 (location part): controllers live in {@code ..internal.web..} or {@code ..internal.publicweb..}. */
    @ArchTest
    static final ArchRule controllers_live_in_web_packages = classes()
            .that().areAnnotatedWith(Controller.class)
            .or().areMetaAnnotatedWith(Controller.class)
            .should().resideInAnyPackage("..internal.web..", "..internal.publicweb..");

    /** R4 (second part): no controller method returns or accepts an {@code @Entity} type. */
    @ArchTest
    static final ArchRule controllers_expose_no_entities = methods()
            .that().areDeclaredInClassesThat().areMetaAnnotatedWith(Controller.class)
            .or().areDeclaredInClassesThat().areAnnotatedWith(Controller.class)
            .should(new com.tngtech.archunit.lang.ArchCondition<JavaMethod>("neither return nor accept an @Entity") {
                @Override
                public void check(JavaMethod method, ConditionEvents events) {
                    Stream.concat(Stream.of(method.getRawReturnType()), method.getRawParameterTypes().stream())
                            .filter(type -> type.isAnnotatedWith(Entity.class))
                            .forEach(type -> events.add(SimpleConditionEvent.violated(method,
                                    method.getFullName() + " exposes entity " + type.getName())));
                }
            });

    /**
     * MIGRATIONS §2: every migration is SQL under {@code db/migration/<module>/}. A Java migration
     * registered as a bean would bypass CI's migration guard, which only sees SQL files.
     */
    @ArchTest
    static final ArchRule no_java_migrations = noClasses()
            .should().implement(JavaMigration.class)
            .orShould().beAssignableTo(JavaMigration.class);

    /** R6 (location part): JDBC and EntityManager access only in persistence packages and platform. */
    @ArchTest
    static final ArchRule data_access_only_in_persistence_and_platform = noClasses()
            .that().resideOutsideOfPackages("..internal..persistence..", "com.weddingflow.platform..")
            .should().dependOnClassesThat(assignableTo(JdbcClient.class)
                    .or(assignableTo(JdbcOperations.class))
                    .or(assignableTo(NamedParameterJdbcOperations.class))
                    .or(assignableTo(EntityManager.class)));

    /** R8: {@code @Transactional} (incl. meta-annotations) only in app, listeners and platform.idempotency. */
    @ArchTest
    static final ArchRule transactional_methods_only_in_allowed_packages = methods()
            .that().areAnnotatedWith(Transactional.class)
            .or().areMetaAnnotatedWith(Transactional.class)
            .should().beDeclaredInClassesThat().resideInAnyPackage(
                    "..internal..app..", "..internal..listeners..", "com.weddingflow.platform.idempotency..");

    /** R8, class-level annotations. */
    @ArchTest
    static final ArchRule transactional_classes_only_in_allowed_packages = classes()
            .that().areAnnotatedWith(Transactional.class)
            .or().areMetaAnnotatedWith(Transactional.class)
            .should().resideInAnyPackage(
                    "..internal..app..", "..internal..listeners..", "com.weddingflow.platform.idempotency..");

    /** LLD §2.1: the shared kernel holds value types only, no Spring beans and no JPA types. */
    @ArchTest
    static final ArchRule shared_kernel_has_no_framework_dependencies = noClasses()
            .that().resideInAPackage("com.weddingflow.shared..")
            .and().doNotHaveSimpleName("package-info")   // its @ApplicationModule metadata is fine
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework..", "jakarta.persistence..", "org.hibernate..");

    /** R9 (API.md §A5): every merge-patch request record carries a primitive {@code long version}. */
    @ArchTest
    static final ArchRule patch_requests_carry_a_version = classes()
            .that().haveSimpleNameStartingWith("Update").and().haveSimpleNameEndingWith("Request")
            .or().haveSimpleNameStartingWith("Patch").and().haveSimpleNameEndingWith("Request")
            .should(new ArchCondition<JavaClass>("declare a long version field") {
                @Override
                public void check(JavaClass type, ConditionEvents events) {
                    boolean ok = type.getAllFields().stream().anyMatch(f -> f.getName().equals("version")
                            && f.getRawType().isEquivalentTo(long.class));
                    if (!ok) {
                        events.add(SimpleConditionEvent.violated(type, type.getName() + " has no long version"));
                    }
                }
            });

    /**
     * R10 (LLD §4.3, §11.2): event records (records with an {@code occurredAt}) carry only ids, enums,
     * numbers, booleans, time types, optionals and lists or sets of them, and records nested in the event
 * that hold only those: no names, emails or free text. Generic
     * types are checked with their type arguments, so {@code Optional<String>} fails like
     * {@code String} does. The only strings are LLD §11.2's allow-list ({@link #EVENT_STRING_ALLOW_LIST}).
     */
    @ArchTest
    static final ArchRule event_records_carry_no_free_text = classes()
            .that().areRecords()
            .should(new ArchCondition<JavaClass>("hold only allow-listed component types if an event") {
                @Override
                public void check(JavaClass type, ConditionEvents events) {
                    if (type.getAllFields().stream().noneMatch(f -> f.getName().equals("occurredAt"))) {
                        return;
                    }
                    type.getFields().stream().filter(f -> !f.getModifiers().contains(JavaModifier.STATIC))
                            .filter(f -> !allowedInEvents(f.getType()))
                            .filter(f -> !EVENT_STRING_ALLOW_LIST.contains(type.getName() + "." + f.getName()))
                            .forEach(f -> events.add(SimpleConditionEvent.violated(type,
                                    type.getName() + "." + f.getName() + " has type " + f.getType().getName())));
                }
            });

    /**
     * LLD §11.2 R10's explicit allow-list of strings in events: the opaque provider id.
     * ({@code EmailFailed.reasonCode} is an enum since #33; {@code AccountDeleted.subject} joins
     * the list with the account-deletion slice.)
     */
    static final Set<String> EVENT_STRING_ALLOW_LIST = Set.of(
            "com.weddingflow.notification.EmailDispatched.providerMessageId");

    /** R12 (LLD §7.2): retries only around transactional public application-service methods. */
    @ArchTest
    static final ArchRule retries_only_on_transactional_app_methods = methods()
            .that().areMetaAnnotatedWith(Retryable.class).or().areAnnotatedWith(Retryable.class)
            .should().bePublic()
            .andShould().beAnnotatedWith(Transactional.class)
            .andShould().beDeclaredInClassesThat().resideInAPackage("..internal..app..");

    /**
     * HLD §9.1, TM-I2, TM-I10 (OPERATIONS §7.2): no request-logging filter. Spring's
     * {@code CommonsRequestLoggingFilter} and its siblings can log headers ({@code Authorization:
     * Invitation <token>}, {@code Cookie}), query strings and bodies (names, notes, AI
     * instructions). The trace id filter is the only per-request logging hook.
     */
    @ArchTest
    static final ArchRule no_request_logging_filters = noClasses()
            .should().beAssignableTo(AbstractRequestLoggingFilter.class)
            .orShould().dependOnClassesThat().areAssignableTo(AbstractRequestLoggingFilter.class);

    /** R14 (HLD §9.1): token holders override {@code toString}, so a log line never prints a token. */
    @ArchTest
    static final ArchRule token_holders_redact_to_string = classes()
            .that(new DescribedPredicate<JavaClass>("end with Token or hold a token field") {
                @Override
                public boolean test(JavaClass type) {
                    return !type.isInterface() && !type.isEnum() && (type.getSimpleName().endsWith("Token")
                            || type.getFields().stream().anyMatch(f -> f.getName().equals("token")
                                    && f.getRawType().isEquivalentTo(String.class)));
                }
            })
            .should(new ArchCondition<JavaClass>("declare toString") {
                @Override
                public void check(JavaClass type, ConditionEvents events) {
                    if (type.getMethods().stream().noneMatch(m -> m.getName().equals("toString")
                            && m.getRawParameterTypes().isEmpty())) {
                        events.add(SimpleConditionEvent.violated(type, type.getName() + " doesn't redact toString"));
                    }
                }
            });

    /** R15 (D-37, D-47): the intents that pass read-only weddings are used only where designed. */
    @ArchTest
    static final ArchRule membership_intent_only_in_membership_service = noClasses()
            .that().doNotHaveFullyQualifiedName("com.weddingflow.wedding.internal.app.MembershipService")
            .and().doNotHaveFullyQualifiedName("com.weddingflow.wedding.internal.app.WeddingAccessService")
            .and().doNotBelongToAnyOf(AccessIntent.class)   // the enum's own $values()
            .should().accessField(AccessIntent.class, "MEMBERSHIP");

    /** R15: {@code DELETE} only for the privacy and lifecycle duties of D-37 (list grows per slice). */
    @ArchTest
    static final ArchRule delete_intent_only_in_listed_services = noClasses()
            .that().doNotHaveFullyQualifiedName("com.weddingflow.wedding.internal.app.WeddingDeletionService")
            .and().doNotHaveFullyQualifiedName("com.weddingflow.wedding.internal.app.WeddingAccessService")
            .and().doNotHaveFullyQualifiedName("com.weddingflow.guest.internal.app.GuestErasureService")
            .and().doNotBelongToAnyOf(AccessIntent.class)   // the enum's own $values()
            .should().accessField(AccessIntent.class, "DELETE");

    /** A generic type is allowed when its erasure and every type argument are (recursively). */
    private static boolean allowedInEvents(JavaType type) {
        if (type instanceof JavaParameterizedType parameterized) {
            return allowedInEvents(parameterized.toErasure())
                    && parameterized.getActualTypeArguments().stream().allMatch(ArchitectureTest::allowedInEvents);
        }
        return allowedInEvents(type.toErasure());
    }

    private static boolean allowedInEvents(JavaClass type) {
        return type.isPrimitive() || type.isEnum()
                || type.getPackageName().equals("com.weddingflow.shared")
                || Stream.of(UUID.class, Instant.class, LocalDate.class, Long.class, Integer.class, Boolean.class,
                        Optional.class, OptionalLong.class, OptionalInt.class, List.class, Set.class)
                        .anyMatch(type::isEquivalentTo)
                || isAllowedNestedRecord(type);
    }

    /**
     * A record nested in an event record (such as {@code GuestHouseholdChanged.Move}) is allowed
     * when its own components are, so a batch event can carry a list of id pairs. A record nested
     * in any other class isn't: an event can't borrow another class's value types.
     */
    private static boolean isAllowedNestedRecord(JavaClass type) {
        return type.isRecord() && type.getEnclosingClass().filter(JavaClass::isRecord).isPresent()
                && type.getFields().stream().filter(f -> !f.getModifiers().contains(JavaModifier.STATIC))
                        .allMatch(f -> allowedInEvents(f.getType()));
    }
}
