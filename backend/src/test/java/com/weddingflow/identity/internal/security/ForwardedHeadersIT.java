package com.weddingflow.identity.internal.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

import com.weddingflow.support.AbstractPostgresIT;

/**
 * Forwarded headers (HLD §9.2, API.md §A8, THREAT_MODEL TM-S6/AT-11): {@code X-Forwarded-*} change
 * the request's scheme and host, and so the OIDC {@code redirect_uri} the BFF sends to Keycloak,
 * only when the TCP peer is a trusted proxy ({@code WF_TRUSTED_PROXIES}). By default nobody is
 * trusted, so a client that sends the headers straight to the app port changes nothing.
 */
class ForwardedHeadersIT {

    private static final HttpClient CLIENT =
            HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    /** Forged by a client that talks to the app directly. */
    private static final String[] FORWARDED = {
            "X-Forwarded-Proto", "https",
            "X-Forwarded-Host", "app.weddingflow.invalid",
            "X-Forwarded-Port", "443",
            "X-Forwarded-For", "203.0.113.9",
    };

    /** The shared test context: no trusted proxy configured (the default). */
    @Nested
    class NoTrustedProxy extends AbstractPostgresIT {

        @LocalServerPort
        int port;

        @Test
        void forwardedHeadersFromAnUntrustedPeerAreIgnored() throws Exception {
            assertThat(redirectUri(port, FORWARDED))
                    .isEqualTo("http://localhost:" + port + "/login/oauth2/code/keycloak");
        }
    }

    /** A context that trusts the loopback peer, as the stack's app trusts Caddy's address. */
    @Nested
    @TestPropertySource(properties = "server.tomcat.remoteip.internal-proxies=127.0.0.1/32,::1/128")
    @DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
    class TrustedProxy extends AbstractPostgresIT {

        @LocalServerPort
        int port;

        @Test
        void forwardedHeadersFromTheTrustedProxyDecideTheExternalOrigin() throws Exception {
            assertThat(redirectUri(port, FORWARDED))
                    .isEqualTo("https://app.weddingflow.invalid/login/oauth2/code/keycloak");
        }

        @Test
        void withoutForwardedHeadersTheDirectOriginIsKept() throws Exception {
            assertThat(redirectUri(port)).isEqualTo("http://localhost:" + port + "/login/oauth2/code/keycloak");
        }
    }

    /** Starts the login and returns the {@code redirect_uri} the BFF sends to the identity provider. */
    static String redirectUri(int port, String... headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + "/oauth2/authorization/keycloak")).GET();
        if (headers.length > 0) {
            request.headers(headers);
        }
        HttpResponse<Void> response = CLIENT.send(request.build(), HttpResponse.BodyHandlers.discarding());

        assertThat(response.statusCode()).isEqualTo(302);
        String location = response.headers().firstValue("Location").orElseThrow();
        return Arrays.stream(URI.create(location).getRawQuery().split("&"))
                .filter(parameter -> parameter.startsWith("redirect_uri="))
                .map(parameter -> URLDecoder.decode(parameter.substring("redirect_uri=".length()), StandardCharsets.UTF_8))
                .findFirst()
                .orElseThrow();
    }
}
