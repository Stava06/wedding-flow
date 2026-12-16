package com.weddingflow;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import jakarta.persistence.Embeddable;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;

import org.springframework.data.repository.Repository;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcOperations;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;

/**
 * ArchUnit baseline for LLD §11.2. The modules are empty, so the structural rules below pass
 * vacuously today ({@code allowEmptyShould}) and start biting as soon as code lands.
 *
 * <p>Implemented here: no cycles between top-level packages (complements R1), R3, R4 (location
 * part), R6 (location part), R8, and LLD §2.1 (the shared kernel has no Spring or JPA types).
 *
 * <p>TODO (LLD §11.2), added with the first code that can violate them:
 * <ul>
 *   <li>R4 (second part): no controller method returns or accepts an {@code @Entity} type.</li>
 *   <li>R5: only {@code invitation.internal.publicweb} maps {@code /api/v1/public/**}.</li>
 *   <li>R6 (second part): SQL text references only the module's own schema (SQL-text scan).</li>
 *   <li>R7: {@code JdbcClient.sql(…)} arguments are compile-time constants.</li>
 *   <li>R9: every {@code Update*Request}/{@code Patch*Request} has a {@code long version}.</li>
 *   <li>R10: event records hold only ids, enums, numbers, booleans, time types (allow-list).</li>
 *   <li>R11: no {@code set_config(…, false)}, {@code SET app.}, {@code SET ROLE} (SQL-text scan).</li>
 *   <li>R12: {@code @Retryable} only on transactional public methods in {@code ..internal..app..}.</li>
 *   <li>R13: {@code MANDATORY} propagation on the API implementations of LLD §7.1.</li>
 *   <li>R14: {@code *Token*} types override {@code toString} without the value.</li>
 *   <li>R15: {@code AccessIntent.DELETE}/{@code MEMBERSHIP} referenced only by the listed services.</li>
 * </ul>
 */
@AnalyzeClasses(packages = "com.weddingflow", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    /** Complements R1 (Modulith verify) at the package level, including shared and platform. */
    @ArchTest
    static final ArchRule top_level_packages_are_free_of_cycles = slices()
            .matching("com.weddingflow.(*)..")
            .should().beFreeOfCycles()
            .allowEmptyShould(true);

    /** R3: no {@code @Entity}, {@code @Embeddable} or repository in a module's API package. */
    @ArchTest
    static final ArchRule no_persistence_types_in_module_api_packages = noClasses()
            .that().resideInAPackage("com.weddingflow.*")
            .should().beAnnotatedWith(Entity.class)
            .orShould().beAnnotatedWith(Embeddable.class)
            .orShould().beAssignableTo(Repository.class)
            .allowEmptyShould(true);

    /** R4 (location part): controllers live in {@code ..internal.web..} or {@code ..internal.publicweb..}. */
    @ArchTest
    static final ArchRule controllers_live_in_web_packages = classes()
            .that().areAnnotatedWith(Controller.class)
            .or().areMetaAnnotatedWith(Controller.class)
            .should().resideInAnyPackage("..internal.web..", "..internal.publicweb..")
            .allowEmptyShould(true);

    /** R6 (location part): JDBC and EntityManager access only in persistence packages and platform. */
    @ArchTest
    static final ArchRule data_access_only_in_persistence_and_platform = noClasses()
            .that().resideOutsideOfPackages("..internal..persistence..", "com.weddingflow.platform..")
            .should().dependOnClassesThat(assignableTo(JdbcClient.class)
                    .or(assignableTo(JdbcOperations.class))
                    .or(assignableTo(NamedParameterJdbcOperations.class))
                    .or(assignableTo(EntityManager.class)))
            .allowEmptyShould(true);

    /** R8: {@code @Transactional} (incl. meta-annotations) only in app, listeners and platform.idempotency. */
    @ArchTest
    static final ArchRule transactional_methods_only_in_allowed_packages = methods()
            .that().areAnnotatedWith(Transactional.class)
            .or().areMetaAnnotatedWith(Transactional.class)
            .should().beDeclaredInClassesThat().resideInAnyPackage(
                    "..internal..app..", "..internal..listeners..", "com.weddingflow.platform.idempotency..")
            .allowEmptyShould(true);

    /** R8, class-level annotations. */
    @ArchTest
    static final ArchRule transactional_classes_only_in_allowed_packages = classes()
            .that().areAnnotatedWith(Transactional.class)
            .or().areMetaAnnotatedWith(Transactional.class)
            .should().resideInAnyPackage(
                    "..internal..app..", "..internal..listeners..", "com.weddingflow.platform.idempotency..")
            .allowEmptyShould(true);

    /** LLD §2.1: the shared kernel holds value types only, no Spring beans and no JPA types. */
    @ArchTest
    static final ArchRule shared_kernel_has_no_framework_dependencies = noClasses()
            .that().resideInAPackage("com.weddingflow.shared..")
            .and().doNotHaveSimpleName("package-info")   // its @ApplicationModule metadata is fine
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework..", "jakarta.persistence..", "org.hibernate..")
            .allowEmptyShould(true);
}
