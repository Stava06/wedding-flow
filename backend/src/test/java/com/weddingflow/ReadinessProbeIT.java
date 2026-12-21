package com.weddingflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import com.weddingflow.support.AbstractPostgresIT;

/**
 * The probe groups on the management port (D-65): readiness includes the database, liveness
 * doesn't. A database outage takes the app out of rotation (readiness {@code DOWN}, 503) without
 * getting it restarted (liveness stays {@code UP}), and neither probe says why: status only.
 *
 * <p>The outage is simulated at the application's {@link DataSource}: a test-only wrapper that,
 * once cut, fails every {@code getConnection} the way Hikari does when the server can't be reached
 * ({@link SQLTransientConnectionException}). Stopping or reconfiguring the shared Testcontainers
 * database would break every other test that shares it, and the health contributor only sees what
 * {@code getConnection} returns. This class has its own application context (the extra bean).
 */
@Import(ReadinessProbeIT.CuttableDatabase.class)
class ReadinessProbeIT extends AbstractPostgresIT {

    private final HttpClient client = HttpClient.newHttpClient();

    @LocalManagementPort
    int managementPort;

    /** Only this class's context wraps its pool with it (see {@link CuttableDatabase}). */
    static final AtomicBoolean databaseCut = new AtomicBoolean();

    @AfterEach
    void reconnect() {
        databaseCut.set(false);
    }

    @Test
    void bothProbesAreUpWhileTheDatabaseAnswers() throws Exception {
        assertThat(get("/actuator/health/readiness")).isEqualTo(200);
        assertThat(get("/actuator/health/liveness")).isEqualTo(200);
    }

    @Test
    void readinessIsDownAndLivenessUpWhenTheDatabaseIsUnreachable() throws Exception {
        databaseCut.set(true);

        HttpResponse<String> readiness = response("/actuator/health/readiness");
        assertThat(readiness.statusCode()).isEqualTo(503);
        assertThat(readiness.body()).isEqualTo("{\"status\":\"DOWN\"}");   // no component, no error text

        HttpResponse<String> liveness = response("/actuator/health/liveness");
        assertThat(liveness.statusCode()).isEqualTo(200);
        assertThat(liveness.body()).isEqualTo("{\"status\":\"UP\"}");

        // The aggregate includes the database too, and stays status-only.
        HttpResponse<String> health = response("/actuator/health");
        assertThat(health.statusCode()).isEqualTo(503);
        assertThat(health.body()).doesNotContain("db", "SQL", "Exception", "postgres");
    }

    @Test
    void readinessRecoversWhenTheDatabaseIsBack() throws Exception {
        databaseCut.set(true);
        assertThat(get("/actuator/health/readiness")).isEqualTo(503);

        databaseCut.set(false);
        assertThat(get("/actuator/health/readiness")).isEqualTo(200);
    }

    private int get(String path) throws IOException, InterruptedException {
        return response(path).statusCode();
    }

    private HttpResponse<String> response(String path) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + managementPort + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /** Wraps the application's pool so a test can make the database unreachable and back. */
    @TestConfiguration(proxyBeanMethods = false)
    static class CuttableDatabase {

        @Bean
        static BeanPostProcessor cuttableDataSource() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (!(bean instanceof DataSource dataSource) || !"dataSource".equals(beanName)) {
                        return bean;
                    }
                    return new DelegatingDataSource(dataSource) {
                        @Override
                        public Connection getConnection() throws SQLException {
                            check();
                            return super.getConnection();
                        }

                        @Override
                        public Connection getConnection(String username, String password) throws SQLException {
                            check();
                            return super.getConnection(username, password);
                        }

                        private void check() throws SQLTransientConnectionException {
                            if (databaseCut.get()) {
                                throw new SQLTransientConnectionException("test: database unreachable");
                            }
                        }
                    };
                }
            };
        }
    }
}
