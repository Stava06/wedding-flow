package com.weddingflow.support;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.weddingflow.platform.ratelimit.ClientAddress;
import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;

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

    @Autowired
    private RateLimiter rateLimiter;

    /**
     * Every real-HTTP login of the run comes from the loopback address, so the shared context's
     * L1/L2 buckets (API.md §A8: 20 per IP) start full for each test. Tests that check the limits
     * use their own addresses through MockMvc.
     */
    @BeforeEach
    void forgetLoopbackLoginBuckets() {
        for (String loopback : new String[] {"127.0.0.1", "::1"}) {
            rateLimiter.forget(RateLimit.L1, ClientAddress.key(loopback));
            rateLimiter.forget(RateLimit.L2, ClientAddress.key(loopback));
        }
    }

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
