package com.weddingflow.identity.internal.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;

import com.weddingflow.support.AbstractPostgresIT;

/**
 * D-65: Actuator health is served on the separate management port only, status only; the metrics
 * endpoint is readable there too (OPERATIONS §7.3), and nothing else is reachable; on the
 * application port {@code /actuator/**} stays blocked.
 */
class ManagementPortIT extends AbstractPostgresIT {

    private static final String UP = "{\"status\":\"UP\"}";

    private final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @LocalManagementPort
    int managementPort;

    @LocalServerPort
    int serverPort;

    @Test
    void theManagementPortIsSeparate() {
        assertThat(managementPort).isPositive().isNotEqualTo(serverPort);
    }

    @Test
    void healthIsUpOnTheManagementPortWithoutDetails() throws Exception {
        HttpResponse<String> response = get(managementPort, "/actuator/health");

        assertThat(response.statusCode()).isEqualTo(200);
        // Status and the probe group names only: no components, no details.
        assertThat(response.body()).isEqualTo("{\"groups\":[\"liveness\",\"readiness\"],\"status\":\"UP\"}");
        assertThat(response.headers().allValues("Set-Cookie")).isEmpty();   // stateless
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/health/liveness", "/actuator/health/readiness"})
    void theProbeGroupsAreUpWithoutDetails(String path) throws Exception {
        HttpResponse<String> response = get(managementPort, path);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(UP);
        assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator", "/actuator/", "/actuator/health/db", "/actuator/health/diskSpace",
            "/actuator/info", "/actuator/env", "/actuator/beans", "/actuator/configprops", "/actuator/prometheus",
            "/actuator/mappings", "/actuator/loggers", "/actuator/heapdump", "/actuator/threaddump",
            "/actuator/scheduledtasks", "/actuator/sessions", "/actuator/modulith", "/actuator/shutdown",
            "/api/v1/users/me", "/oauth2/authorization/keycloak", "/v3/api-docs", "/", "/error"})
    void nothingElseIsReachableOnTheManagementPort(String path) throws Exception {
        HttpResponse<String> response = get(managementPort, path);

        assertThat(response.statusCode()).as(path).isIn(403, 404);
        assertThat(response.headers().firstValue("Location")).as(path).isEmpty();   // no login redirect
        assertThat(response.headers().allValues("Set-Cookie")).as(path).isEmpty();
        assertThat(response.body()).as(path).doesNotContain("\"status\":\"UP\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator/health", "/actuator/metrics", "/actuator/metrics/jvm.threads.live"})
    void readableEndpointsAcceptOnlyGet(String path) throws Exception {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(uri(managementPort, path))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());

        assertThat(response.statusCode()).as(path).isEqualTo(403);
    }

    /** OPERATIONS §7.3: the application's own meters are listed next to Boot's HTTP, JVM and pool ones. */
    @Test
    void metricsAreReadableOnTheManagementPort() throws Exception {
        HttpResponse<String> response = get(managementPort, "/actuator/metrics");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"weddingflow.ratelimit.rejections\"", "\"events.incomplete.count\"",
                "\"hikaricp.connections.active\"", "\"jvm.memory.used\"");
        assertThat(response.headers().allValues("Set-Cookie")).isEmpty();
    }

    /** A gauge backed by a query answers; tags are limit names, never ids (no UUID anywhere). */
    @ParameterizedTest
    @ValueSource(strings = {"events.incomplete.count", "weddingflow.ratelimit.rejections"})
    void aMeterIsReadableWithLowCardinalityTags(String name) throws Exception {
        HttpResponse<String> response = get(managementPort, "/actuator/metrics/" + name);

        assertThat(response.statusCode()).as(name).isEqualTo(200);
        assertThat(response.body()).as(name).contains("\"name\":\"" + name + "\"")
                .doesNotContainPattern("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/actuator", "/actuator/health", "/actuator/health/liveness", "/actuator/info",
            "/actuator/env", "/actuator/metrics", "/actuator/metrics/jvm.memory.used"})
    void actuatorStaysBlockedOnTheApplicationPort(String path) throws Exception {
        HttpResponse<String> response = get(serverPort, path);

        // The BFF chain's denyAll(): the 401 Problem every unauthenticated request gets.
        assertThat(response.statusCode()).as(path).isEqualTo(401);
        assertThat(response.body()).as(path).contains("\"code\":\"UNAUTHENTICATED\"").doesNotContain("UP");
    }

    private HttpResponse<String> get(int port, String path) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(uri(port, path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static URI uri(int port, String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }
}
