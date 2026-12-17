package com.weddingflow;

import static com.tngtech.archunit.core.domain.JavaCall.Predicates.target;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.name;
import static com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.security.test.web.support.WebTestUtils;

/**
 * Rules for the test code itself, which {@link ArchitectureTest} doesn't import.
 */
@AnalyzeClasses(packages = "com.weddingflow", importOptions = ImportOption.OnlyIncludeTests.class)
class TestCodeArchitectureTest {

    /**
     * spring-security-test's {@code csrf()} (also used inside {@code SecurityMockMvcRequestBuilders}'
     * {@code formLogin()} and {@code logout()}) replaces the {@code CsrfFilter}'s token repository,
     * by reflection, with a session-backed test repository, and never puts the original back. All
     * ITs share one cached context, so after one such call every later real-HTTP request gets no
     * {@code __Host-XSRF-TOKEN} cookie and the result depends on the class order. Send the real
     * double submit instead: the server's cookie, echoed in {@code X-XSRF-TOKEN} or {@code _csrf}.
     */
    @ArchTest
    static final ArchRule no_test_replaces_the_csrf_token_repository = noClasses()
            .should().callMethod(SecurityMockMvcRequestPostProcessors.class, "csrf")
            // By name: a class literal here would make this rule its own violation.
            .orShould().dependOnClassesThat().haveFullyQualifiedName(
                    "org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders")
            .orShould().callMethodWhere(target(name("setCsrfTokenRepository"))
                    .and(target(owner(equivalentTo(WebTestUtils.class)))))
            .because("csrf() swaps the shared context's CSRF token repository for every later test");
}
