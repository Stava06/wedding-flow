package com.weddingflow.wedding.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OidcLoginRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;

/**
 * {@code getMe} (IAM-3, IAM-4; API.md §B1) and the BFF chain's API behaviour that doesn't need a
 * real login: 401 Problems, CSRF on unsafe methods, security headers, no CORS, the guest-token
 * and public-chain rows of the authorization matrix (THREAT_MODEL §5, AT-01, AT-02, AT-05, AT-06).
 * Sessions here come from {@code oidcLogin()}; the full OIDC flow is in {@code BffLoginFlowIT}.
 *
 * <p>CSRF tokens are the real double submit the SPA does (D-45, D-62): the cookie the server
 * handed out, echoed in {@code X-XSRF-TOKEN} or {@code _csrf}. Never spring-security-test's
 * {@code csrf()}: it swaps the shared context's {@code CsrfFilter} repository for a
 * session-backed one, and every later test in the JVM gets no {@code __Host-XSRF-TOKEN} cookie
 * ({@code TestCodeArchitectureTest} bans it).
 */
class MeEndpointIT extends AbstractPostgresIT {

    static final String ISSUER = "https://issuer.example/realms/weddingflow";
    static final String CSRF_COOKIE = "__Host-XSRF-TOKEN";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    com.weddingflow.shared.TenantContext tenantContext;

    @Test
    void firstCallProvisionsAndReturnsTheExactMeShape() throws Exception {
        String subject = "me-" + UUID.randomUUID();
        MockHttpServletResponse response = mvc.perform(get("/api/v1/users/me").with(user(subject, "he-IL")))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", MediaType.APPLICATION_JSON_VALUE))
                .andReturn().getResponse();

        UUID userId = jdbc.sql("SELECT id FROM identity.app_user WHERE issuer = :iss AND subject = :sub")
                .param("iss", ISSUER).param("sub", subject).query(UUID.class).single();
        UUID workspaceId = PostgresTestContainer.superuserJdbc().sql("SELECT id FROM identity.workspace WHERE personal_for_user_id = :id")
                .param("id", userId).query(UUID.class).single();

        JsonNode me = json.readTree(response.getContentAsString());
        assertThat(fieldNames(me)).containsExactly("user", "workspaces", "weddings");
        assertThat(fieldNames(me.get("user")))
                .containsExactlyInAnyOrder("id", "displayName", "email", "emailVerified", "locale");
        assertThat(me.get("user").get("id").asString()).isEqualTo(userId.toString());
        assertThat(me.get("user").get("displayName").asString()).isEqualTo("Dana Example");
        assertThat(me.get("user").get("email").asString()).isEqualTo("dana@example.test");
        assertThat(me.get("user").get("emailVerified").asBoolean()).isTrue();
        assertThat(me.get("user").get("locale").asString()).isEqualTo("he");

        assertThat(me.get("workspaces")).hasSize(1);
        JsonNode workspace = me.get("workspaces").get(0);
        assertThat(fieldNames(workspace)).containsExactlyInAnyOrder("id", "name", "kind", "role");
        assertThat(workspace.get("id").asString()).isEqualTo(workspaceId.toString());
        assertThat(workspace.get("kind").asString()).isEqualTo("PERSONAL");
        assertThat(workspace.get("role").asString()).isEqualTo("OWNER");
        assertThat(me.get("weddings").isArray()).isTrue();
        assertThat(me.get("weddings")).isEmpty();
    }

    @Test
    void absentProfileFieldsArePresentAsNull() throws Exception {
        String body = mvc.perform(get("/api/v1/users/me").with(oidcLogin().idToken(t -> t
                        .issuer(ISSUER).subject("bare-" + UUID.randomUUID()))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode user = json.readTree(body).get("user");
        assertThat(user.has("displayName") && user.get("displayName").isNull()).isTrue();
        assertThat(user.has("email") && user.get("email").isNull()).isTrue();
        assertThat(user.get("emailVerified").asBoolean()).isFalse();
        assertThat(user.get("locale").asString()).isEqualTo("en");
    }

    @Test
    void repeatedCallsReuseTheSameProfile() throws Exception {
        String subject = "again-" + UUID.randomUUID();
        String first = mvc.perform(get("/api/v1/users/me").with(user(subject, "en")))
                .andReturn().getResponse().getContentAsString();
        String second = mvc.perform(get("/api/v1/users/me").with(user(subject, "en")))
                .andReturn().getResponse().getContentAsString();
        assertThat(json.readTree(second).get("user").get("id")).isEqualTo(json.readTree(first).get("user").get("id"));
        assertThat(jdbc.sql("SELECT count(*) FROM identity.app_user WHERE subject = :sub")
                .param("sub", subject).query(Long.class).single()).isEqualTo(1L);
    }

    /**
     * ProvisioningFilter's finally (TENANCY §6.2): MockMvc runs the filter chain on this thread,
     * so a leaked thread-local would be visible here after the request, successful or failed.
     */
    @Test
    void tenantContextIsClearedAfterEachRequest() throws Exception {
        tenantContext.clear();
        mvc.perform(get("/api/v1/users/me").with(user("ctx-" + UUID.randomUUID(), "en")))
                .andExpect(status().isOk());
        assertThat(tenantContext.user()).isEmpty();
        assertThat(tenantContext.wedding()).isEmpty();

        mvc.perform(get("/api/v1/nothing-here").with(user("ctx-" + UUID.randomUUID(), "en")))
                .andExpect(status().isNotFound());
        assertThat(tenantContext.user()).isEmpty();
    }

    // ---- authorization matrix rows for 7.1 (THREAT_MODEL §5) -------------------------------

    @Test
    void anonymousGetsA401ProblemNotARedirect() throws Exception {
        MockHttpServletResponse response = mvc.perform(get("/api/v1/users/me")
                        .header("X-Requested-With", "XMLHttpRequest"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Session realm=\"weddingflow\""))
                .andExpect(header().string("Content-Type", "application/problem+json"))
                .andReturn().getResponse();
        assertProblem(response, "unauthenticated", 401, "UNAUTHENTICATED", "/api/v1/users/me");
    }

    @Test
    void aGuestTokenOnABffRouteIsIgnoredAnd401() throws Exception {
        mvc.perform(get("/api/v1/users/me").header("Authorization", "Invitation " + "A".repeat(43)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void unsafeMethodsNeedTheCsrfToken() throws Exception {
        String subject = "csrf-" + UUID.randomUUID();
        MockHttpServletResponse denied = mvc.perform(post("/api/v1/users/me").with(user(subject, "en")))
                .andExpect(status().isForbidden())
                .andReturn().getResponse();
        assertProblem(denied, "forbidden", 403, "CSRF", "/api/v1/users/me");

        // With the cookie echoed in the header the request passes CSRF and reaches MVC, which
        // has no POST here.
        Cookie csrf = csrfCookie();
        MockHttpServletResponse withToken = mvc.perform(post("/api/v1/users/me").with(user(subject, "en"))
                        .cookie(csrf).header("X-XSRF-TOKEN", csrf.getValue()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "GET"))
                .andReturn().getResponse();
        assertProblem(withToken, "method-not-allowed", 405, "METHOD_NOT_ALLOWED", "/api/v1/users/me");

        // A header that doesn't match the cookie is refused, and so is a cookie without the header.
        mvc.perform(post("/api/v1/users/me").with(user(subject, "en"))
                        .cookie(csrf).header("X-XSRF-TOKEN", "forged"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/users/me").with(user(subject, "en")).cookie(csrf))
                .andExpect(status().isForbidden());
    }

    @Test
    void logoutWithoutCsrfIs403EvenAnonymously() throws Exception {
        assertProblem(mvc.perform(post("/logout")).andExpect(status().isForbidden()).andReturn().getResponse(),
                "forbidden", 403, "CSRF", "/logout");
    }

    @Test
    void anonymousLogoutWithCsrfRedirectsToTheRoot() throws Exception {
        // API.md §A10: the sign-out form's _csrf field carries the cookie value, compared plain (D-62).
        Cookie csrf = csrfCookie();
        mvc.perform(post("/logout").cookie(csrf).param("_csrf", csrf.getValue()))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/"));
    }

    @Test
    void unknownApiRouteIsANotFoundProblem() throws Exception {
        assertProblem(mvc.perform(get("/api/v1/nothing-here").with(user("nf-" + UUID.randomUUID(), "en")))
                        .andExpect(status().isNotFound()).andReturn().getResponse(),
                "not-found", 404, "NOT_FOUND", "/api/v1/nothing-here");
    }

    @Test
    void pathsOutsideTheApiAreDenied() throws Exception {
        mvc.perform(get("/actuator/health").with(user("deny-" + UUID.randomUUID(), "en")))
                .andExpect(status().isForbidden());
        // Anonymous non-HTML request: a 401 Problem, not a redirect to the IdP.
        mvc.perform(get("/index.html")).andExpect(status().isUnauthorized());
    }

    /** Public chain stub (slice 7.5 adds the token filter): generic 404, session ignored (AT-02). */
    @Test
    void publicChainAnswersTheGenericInvalidInvitationWithoutTouchingTheSession() throws Exception {
        MockHttpServletResponse response = mvc.perform(get("/api/v1/public/rsvp")
                        .with(user("pub-" + UUID.randomUUID(), "en"))
                        .header("Authorization", "Invitation " + "A".repeat(43)))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist("WWW-Authenticate"))
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andReturn().getResponse();
        assertProblem(response, "invalid-invitation", 404, "INVALID_INVITATION", "/api/v1/public/rsvp");
        assertThat(response.getContentAsString()).contains(
                "\"detail\":\"This invitation link is not valid. Please ask the couple for a new link.\"");
    }

    // ---- headers (API.md §A12, §A13; AT-05, AT-06) ------------------------------------------

    @Test
    void apiResponsesCarryTheSecurityHeaders() throws Exception {
        for (MockHttpServletResponse response : List.of(
                mvc.perform(get("/api/v1/users/me").with(user("hdr-" + UUID.randomUUID(), "en"))).andReturn().getResponse(),
                mvc.perform(get("/api/v1/users/me")).andReturn().getResponse())) {
            assertThat(response.getHeader("Content-Security-Policy"))
                    .isEqualTo("default-src 'none'; frame-ancestors 'none'; base-uri 'none'");
            assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
            assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(response.getHeader("X-Frame-Options")).isEqualTo("DENY");
            assertThat(response.getHeader("Cross-Origin-Resource-Policy")).isEqualTo("same-origin");
            assertThat(response.getHeader("X-Robots-Tag")).isEqualTo("noindex");
            assertThat(response.getHeader("Cache-Control")).contains("no-store");
            assertThat(response.getHeader("Strict-Transport-Security")).isNull();   // Caddy's job
            assertThat(response.getHeader("X-Trace-Id")).matches("[0-9a-f]{32}");
        }
    }

    @Test
    void problemsCarryTheTraceIdOfTheResponse() throws Exception {
        MockHttpServletResponse response = mvc.perform(get("/api/v1/users/me")).andReturn().getResponse();
        assertThat(json.readTree(response.getContentAsString()).get("traceId").asString())
                .isEqualTo(response.getHeader("X-Trace-Id"));
    }

    @Test
    void noCorsHeadersForCrossOriginRequests() throws Exception {
        MockHttpServletResponse preflight = mvc.perform(options("/api/v1/users/me")
                        .header("Origin", "https://evil.example")
                        .header("Access-Control-Request-Method", "GET"))
                .andReturn().getResponse();
        assertThat(preflight.getHeader("Access-Control-Allow-Origin")).isNull();
        MockHttpServletResponse simple = mvc.perform(get("/api/v1/users/me")
                        .with(user("cors-" + UUID.randomUUID(), "en"))
                        .header("Origin", "https://evil.example"))
                .andReturn().getResponse();
        assertThat(simple.getHeader("Access-Control-Allow-Origin")).isNull();
    }

    // ---- helpers ----------------------------------------------------------------------------

    /** The {@code __Host-XSRF-TOKEN} cookie the server hands out, as the SPA bootstraps it (spike S10). */
    private Cookie csrfCookie() throws Exception {
        Cookie cookie = mvc.perform(get("/api/v1/users/me")).andReturn().getResponse().getCookie(CSRF_COOKIE);
        assertThat(cookie).as("Set-Cookie " + CSRF_COOKIE + " on an anonymous getMe").isNotNull();
        return new Cookie(CSRF_COOKIE, cookie.getValue());
    }

    static OidcLoginRequestPostProcessor user(String subject, String locale) {
        return oidcLogin().idToken(t -> t
                .issuer(ISSUER)
                .subject(subject)
                .claim("email", "dana@example.test")
                .claim("email_verified", true)
                .claim("name", "Dana Example")
                .claim("locale", locale));
    }

    private void assertProblem(MockHttpServletResponse response, String slug, int status, String code, String instance)
            throws Exception {
        assertThat(response.getContentType()).isEqualTo("application/problem+json");
        JsonNode problem = json.readTree(response.getContentAsString());
        assertThat(problem.get("type").asString()).isEqualTo("https://weddingflow.invalid/problems/" + slug);
        assertThat(problem.get("status").asInt()).isEqualTo(status);
        assertThat(problem.get("code").asString()).isEqualTo(code);
        assertThat(problem.get("instance").asString()).isEqualTo(instance);
        assertThat(problem.get("title").asString()).isNotBlank();
        assertThat(problem.get("traceId").asString()).matches("[0-9a-f]{32}");
        assertThat(response.getContentAsString()).doesNotContain("Exception", "org.", "java.");
    }

    private static List<String> fieldNames(JsonNode node) {
        List<String> names = new ArrayList<>();
        node.propertyNames().forEach(names::add);
        return names;
    }
}
