package com.weddingflow.identity.internal.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

import com.weddingflow.identity.internal.domain.OidcIdentity;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.UserId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;

/**
 * First-login provisioning (IAM-3), US-01 and CONCURRENCY §1's test: concurrent first requests
 * converge on exactly one profile, one personal workspace and one OWNER membership; a later login
 * creates nothing and refreshes the profile copy.
 */
class ProvisioningIT extends AbstractPostgresIT {

    private static final String ISSUER = "https://issuer.example/realms/weddingflow";

    @Autowired
    UserProvisioning provisioning;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    TransactionTemplate transactions;

    @Autowired
    TenantContext tenantContext;

    @ParameterizedTest(name = "{0} threads")
    @ValueSource(ints = {2, 8})
    void concurrentFirstRequestsCreateExactlyOneProfileAndWorkspace(int threads) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int iteration = 0; iteration < 100; iteration++) {
                OidcIdentity identity = identity("race-" + UUID.randomUUID(), "race@example.test", "Race");
                CountDownLatch start = new CountDownLatch(1);
                List<Future<UserId>> results = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    results.add(pool.submit(() -> {
                        start.await();
                        return provisioning.ensureProvisioned(identity);
                    }));
                }
                start.countDown();
                Set<UserId> ids = ConcurrentHashMap.newKeySet();
                for (Future<UserId> result : results) {
                    ids.add(result.get(30, TimeUnit.SECONDS));
                }

                assertThat(ids).as("iteration %d", iteration).hasSize(1);
                assertExactlyOneOfEach(ids.iterator().next(), identity.subject().subject());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aSecondLoginCreatesNothingAndRefreshesTheProfileCopy() {
        String subject = "relogin-" + UUID.randomUUID();
        UserId first = provisioning.ensureProvisioned(identity(subject, "old@example.test", "Old Name"));
        Instant firstLogin = lastLogin(first);

        UserId second = provisioning.ensureProvisioned(identity(subject, "new@example.test", "New Name"));

        assertThat(second).isEqualTo(first);
        assertExactlyOneOfEach(first, subject);
        assertThat(jdbc.sql("SELECT email || '|' || display_name FROM identity.app_user WHERE id = :id")
                .param("id", first.value()).query(String.class).single())
                .isEqualTo("new@example.test|New Name");
        assertThat(lastLogin(second)).isAfterOrEqualTo(firstLogin);
    }

    @Test
    void personalWorkspaceIsOwnedByTheUserWithTheFixedName() {
        UserId user = provisioning.ensureProvisioned(identity("ws-" + UUID.randomUUID(), null, null));

        assertThat(PostgresTestContainer.superuserJdbc().sql("""
                SELECT w.kind || '|' || w.name || '|' || m.role
                  FROM identity.workspace w JOIN identity.workspace_member m ON m.workspace_id = w.id
                 WHERE w.personal_for_user_id = :id AND m.user_id = :id
                """).param("id", user.value()).query(String.class).single())
                .isEqualTo("PERSONAL|Personal workspace|OWNER");
    }

    /** LLD §6.1 / TENANCY §6.2: app.user_id is bound inside the transaction once the id is known. */
    @Test
    void bindsTheUserIdInsideTheProvisioningTransaction() {
        String inTransaction = transactions.execute(status -> {
            UserId user = provisioning.ensureProvisioned(identity("bind-" + UUID.randomUUID(), null, null));
            String setting = jdbc.sql("SELECT current_setting('app.user_id', true)").query(String.class).single();
            return setting + "=" + user.value();
        });
        String[] parts = inTransaction.split("=");
        assertThat(parts[0]).isEqualTo(parts[1]);
        // Restored after completion: nothing leaks to the thread's next transaction.
        assertThat(tenantContext.user()).isEmpty();
        assertThat(inTx(status ->
                jdbc.sql("SELECT coalesce(current_setting('app.user_id', true), '')").query(String.class).single()))
                .isEmpty();
    }

    private void assertExactlyOneOfEach(UserId user, String subject) {
        assertThat(jdbc.sql("SELECT count(*) FROM identity.app_user WHERE issuer = :iss AND subject = :sub")
                .param("iss", ISSUER).param("sub", subject).query(Long.class).single()).isEqualTo(1L);
        assertThat(PostgresTestContainer.superuserJdbc().sql("SELECT count(*) FROM identity.workspace WHERE personal_for_user_id = :id")
                .param("id", user.value()).query(Long.class).single()).isEqualTo(1L);
        assertThat(PostgresTestContainer.superuserJdbc().sql("SELECT count(*) FROM identity.workspace_member WHERE user_id = :id AND role = 'OWNER'")
                .param("id", user.value()).query(Long.class).single()).isEqualTo(1L);
    }

    private Instant lastLogin(UserId user) {
        return jdbc.sql("SELECT last_login_at FROM identity.app_user WHERE id = :id")
                .param("id", user.value()).query(java.time.OffsetDateTime.class).single().toInstant();
    }

    private static OidcIdentity identity(String subject, String email, String name) {
        return OidcIdentity.fromClaims(ISSUER, subject, email, true, name, "en");
    }

    private String inTx(org.springframework.transaction.support.TransactionCallback<String> work) {
        return transactions.execute(work);
    }
}
