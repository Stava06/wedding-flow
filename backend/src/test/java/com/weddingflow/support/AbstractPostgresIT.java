package com.weddingflow.support;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base class for tests that need the real database. All subclasses share the singleton
 * container and, through Spring's context cache, one application context: Flyway migrates the
 * empty database once (as {@code wf_owner}) and the runtime pool connects as {@code wf_app}.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(RuntimeRoleGuard.class)
public abstract class AbstractPostgresIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("weddingflow.db.url", PostgresTestContainer::weddingflowJdbcUrl);
        registry.add("spring.datasource.password", () -> PostgresTestContainer.APP_PASSWORD);
        registry.add("spring.flyway.password", () -> PostgresTestContainer.OWNER_PASSWORD);
    }
}
