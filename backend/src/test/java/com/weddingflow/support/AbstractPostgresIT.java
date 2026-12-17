package com.weddingflow.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base class for tests that need the real database. All subclasses share the singleton
 * container and, through Spring's context cache, one application context: Flyway migrates the
 * empty database once (as {@code wf_owner}) and the runtime pool connects as {@code wf_app}.
 *
 * <p>The context runs a real server on a random port (login-flow tests drive it over HTTP) and
 * also offers MockMvc. The OIDC client points at {@link FakeOidcProvider}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({RuntimeRoleGuard.class, TestBeans.class})
public abstract class AbstractPostgresIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        register(registry);
    }

    /** The test database and fake IdP properties, also for contexts that can't extend this class. */
    public static void register(DynamicPropertyRegistry registry) {
        registry.add("weddingflow.db.url", PostgresTestContainer::weddingflowJdbcUrl);
        registry.add("spring.datasource.password", () -> PostgresTestContainer.APP_PASSWORD);
        registry.add("spring.flyway.password", () -> PostgresTestContainer.OWNER_PASSWORD);
        registry.add("weddingflow.auth.issuer-uri", () -> FakeOidcProvider.get().issuer());
        registry.add("weddingflow.auth.client-secret", () -> FakeOidcProvider.CLIENT_SECRET);
    }
}
