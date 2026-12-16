package com.weddingflow.support;

import javax.sql.DataSource;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Test-profile startup check (TENANCY §7, MIGRATIONS §5.2): the application context fails to
 * start unless the runtime {@link DataSource} connects as {@code wf_app}. A suite running as the
 * container superuser or as {@code wf_owner} (BYPASSRLS) would pass every RLS test vacuously.
 */
@TestConfiguration(proxyBeanMethods = false)
public class RuntimeRoleGuard {

    public static final String EXPECTED_RUNTIME_ROLE = "wf_app";

    @Bean
    SmartInitializingSingleton runtimeRoleIsWfApp(DataSource dataSource) {
        return () -> {
            String role = JdbcClient.create(dataSource).sql("SELECT current_user").query(String.class).single();
            if (!EXPECTED_RUNTIME_ROLE.equals(role)) {
                throw new IllegalStateException(
                        "Runtime DataSource connects as '" + role + "', expected '" + EXPECTED_RUNTIME_ROLE + "'");
            }
        };
    }
}
