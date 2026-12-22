package com.weddingflow.identity.internal.security;

import static com.weddingflow.support.TestBrowser.location;
import static com.weddingflow.support.TestBrowser.queryParameters;
import static com.weddingflow.support.TestBrowser.setCookie;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.oidc.session.OidcSessionInformation;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.FakeOidcProvider;
import com.weddingflow.support.MutableClock;
import com.weddingflow.support.TestBrowser;

/**
 * The BFF login, session and logout flow over real HTTP against {@link FakeOidcProvider}
 * (ADR-004, LLD §6.1, §9). Covers the parts of spikes S6, S7, S10 and S12 that are verifiable
 * without a real Keycloak: PKCE + nonce + exact redirect URI, session rotation and cookie
 * attributes, no tokens in {@code platform.spring_session_attributes}, CSRF cookie bootstrap,
 * RP-initiated logout, the 7-day absolute lifetime, and back-channel logout deleting JDBC sessions.
 */
class BffLoginFlowIT extends AbstractPostgresIT {

    private static final FakeOidcProvider IDP = FakeOidcProvider.get();

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    FindByIndexNameSessionRepository<? extends Session> sessionRepository;

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    // ---- login (LLD §6.1, HLD §7.1) -----------------------------------------------------------

    @Test
    void authorizationRequestUsesPkceS256NonceAndTheExactRedirectUri() {
        TestBrowser browser = new TestBrowser(port);
        // Redirect parameters from the client are ignored (AT-16).
        HttpResponse<String> start = browser.get("/oauth2/authorization/keycloak?redirect_uri=https://evil.example/");

        assertThat(start.statusCode()).isEqualTo(302);
        String authorize = location(start);
        assertThat(authorize).startsWith(IDP.authorizationEndpoint() + "?");
        Map<String, String> params = queryParameters(authorize);
        assertThat(params).containsEntry("response_type", "code")
                .containsEntry("client_id", FakeOidcProvider.CLIENT_ID)
                .containsEntry("code_challenge_method", "S256")
                .containsEntry("redirect_uri", browser.baseUrl() + "/login/oauth2/code/keycloak")
                .containsKeys("state", "nonce", "code_challenge");
        assertThat(params.get("scope").split(" ")).containsExactlyInAnyOrder("openid", "profile", "email");
        // The pre-auth session (state, nonce, PKCE verifier) lives in Spring Session.
        assertThat(browser.cookie("__Host-SESSION")).isPresent();
    }

    @Test
    void loginRotatesTheSessionSetsAHostCookieAndLandsOnApp() {
        TestBrowser browser = new TestBrowser(port);
        String subject = "login-" + UUID.randomUUID();
        Login login = startLogin(browser);
        String preAuthCookie = browser.cookie("__Host-SESSION").orElseThrow();

        HttpResponse<String> callback = completeLogin(browser, login, subject, "sid-" + UUID.randomUUID());

        assertThat(callback.statusCode()).isEqualTo(302);
        assertThat(location(callback)).isEqualTo("/app");
        String sessionCookie = setCookie(callback, "__Host-SESSION").orElseThrow();
        assertThat(sessionCookie.split(";\\s*")).contains("Path=/", "Secure", "HttpOnly", "SameSite=Lax");
        assertThat(sessionCookie).doesNotContainIgnoringCase("Domain=");
        assertThat(browser.cookie("__Host-SESSION").orElseThrow()).isNotEqualTo(preAuthCookie);

        // D-24 idle timeout 24 h on the row; principal index = sub (LLD §9.1).
        assertThat(jdbc.sql("SELECT max_inactive_interval FROM platform.spring_session WHERE principal_name = :sub")
                .param("sub", subject).query(Integer.class).single()).isEqualTo(86_400);
        assertThat(sessionAttributeNames(subject)).contains("WF_USER_ID", "WF_AUTH_TIME", "SPRING_SECURITY_CONTEXT");

        HttpResponse<String> me = browser.get("/api/v1/users/me");
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(me.body()).contains("\"email\":\"" + subject + "@example.test\"");
    }

    /** Spike S6: with the no-op authorized-client repository no access or refresh token is stored. */
    @Test
    void noAccessOrRefreshTokenIsStoredInTheSession() {
        TestBrowser browser = new TestBrowser(port);
        String subject = "s6-" + UUID.randomUUID();
        completeLogin(browser, startLogin(browser), subject, "sid-" + UUID.randomUUID());
        assertThat(browser.get("/api/v1/users/me").statusCode()).isEqualTo(200);

        assertThat(sessionAttributeNames(subject))
                .noneMatch(name -> name.contains("OAuth2AuthorizedClient") || name.contains("AUTHORIZED_CLIENT"));
        List<byte[]> values = jdbc.sql("""
                SELECT a.attribute_bytes FROM platform.spring_session_attributes a
                  JOIN platform.spring_session s ON s.primary_id = a.session_primary_id
                 WHERE s.principal_name = :sub
                """).param("sub", subject).query(byte[].class).list();
        assertThat(values).isNotEmpty();
        for (byte[] value : values) {
            String text = new String(value, StandardCharsets.ISO_8859_1);
            assertThat(text).doesNotContain(FakeOidcProvider.ACCESS_TOKEN_PREFIX, FakeOidcProvider.REFRESH_TOKEN_PREFIX,
                    "OAuth2AuthorizedClient", "OAuth2RefreshToken");
        }
    }

    @Test
    void failedCallbackDoesNotAuthenticate() {
        TestBrowser browser = new TestBrowser(port);
        startLogin(browser);
        HttpResponse<String> callback = browser.get("/login/oauth2/code/keycloak?code=unknown&state=forged");
        assertThat(callback.statusCode()).isEqualTo(302);
        assertThat(location(callback)).isEqualTo("/");
        assertThat(browser.get("/api/v1/users/me").statusCode()).isEqualTo(401);
    }

    // ---- CSRF bootstrap (spike S10, D-45) -----------------------------------------------------

    @Test
    void getMeBootstrapsTheHostCsrfCookieAndTheHeaderPassesCsrf() {
        TestBrowser browser = new TestBrowser(port);
        completeLogin(browser, startLogin(browser), "s10-" + UUID.randomUUID(), "sid-" + UUID.randomUUID());

        // S10 (2): login rotates the token (CsrfAuthenticationStrategy); by the time getMe has
        // answered, the SPA holds a fresh __Host-XSRF-TOKEN cookie (set on the callback or on getMe).
        assertThat(browser.get("/api/v1/users/me").statusCode()).isEqualTo(200);
        String csrfCookie = browser.lastSetCookie("__Host-XSRF-TOKEN").orElseThrow();
        assertThat(csrfCookie.split(";\\s*")).contains("Path=/", "Secure", "SameSite=Lax");
        assertThat(csrfCookie).doesNotContain("HttpOnly").doesNotContainIgnoringCase("Domain=");
        String token = browser.cookie("__Host-XSRF-TOKEN").orElseThrow();

        // S10 (3): an unsafe request with the cookie value echoed in X-XSRF-TOKEN passes CSRF
        // (405: there is no POST on this path), without it it is refused.
        assertThat(browser.postForm("/api/v1/users/me", Map.of(), Map.of("X-XSRF-TOKEN", token)).statusCode())
                .isEqualTo(405);
        assertThat(browser.postForm("/api/v1/users/me", Map.of(), Map.of()).statusCode()).isEqualTo(403);
    }

    // ---- logout (IAM-7, ADR-004 §6) -------------------------------------------------------------

    @Test
    void logoutEndsTheSessionAndRedirectsToTheEndSessionEndpointWithIdTokenHint() {
        TestBrowser browser = new TestBrowser(port);
        String subject = "logout-" + UUID.randomUUID();
        completeLogin(browser, startLogin(browser), subject, "sid-" + UUID.randomUUID());
        browser.get("/api/v1/users/me");
        String token = browser.cookie("__Host-XSRF-TOKEN").orElseThrow();

        assertThat(browser.postForm("/logout", Map.of(), Map.of()).statusCode()).isEqualTo(403);
        assertThat(sessionCount(subject)).isEqualTo(1);

        // API.md §A10: logout is a top-level form POST whose hidden _csrf field carries the
        // cookie value (the SPA can't produce Spring's XOR-masked form).
        assertThat(browser.postForm("/logout", Map.of("_csrf", "forged"), Map.of()).statusCode()).isEqualTo(403);
        HttpResponse<String> logout = browser.postForm("/logout", Map.of("_csrf", token), Map.of());
        assertThat(logout.statusCode()).isEqualTo(302);
        String endSession = location(logout);
        assertThat(endSession).startsWith(IDP.endSessionEndpoint() + "?");
        assertThat(queryParameters(endSession))
                .containsEntry("post_logout_redirect_uri", browser.baseUrl() + "/signed-out")
                .containsKey("id_token_hint");
        assertThat(sessionCount(subject)).isZero();
        assertThat(browser.cookie("__Host-SESSION")).isEmpty();

        // S10 (2), after logout: the 401 response hands out a fresh CSRF cookie.
        HttpResponse<String> after = browser.get("/api/v1/users/me");
        assertThat(after.statusCode()).isEqualTo(401);
        assertThat(setCookie(after, "__Host-XSRF-TOKEN")).isPresent();
    }

    // ---- absolute lifetime (D-24) ---------------------------------------------------------------

    @Test
    void sessionsEndSevenDaysAfterLoginWhateverTheActivity() {
        TestBrowser browser = new TestBrowser(port);
        String subject = "absolute-" + UUID.randomUUID();
        completeLogin(browser, startLogin(browser), subject, "sid-" + UUID.randomUUID());

        clock.advance(Duration.ofDays(7).minusMinutes(1));
        assertThat(browser.get("/api/v1/users/me").statusCode()).isEqualTo(200);

        clock.advance(Duration.ofMinutes(2));
        HttpResponse<String> expired = browser.get("/api/v1/users/me");
        assertThat(expired.statusCode()).isEqualTo(401);
        assertThat(expired.body()).contains("\"code\":\"UNAUTHENTICATED\"");
        assertThat(sessionCount(subject)).isZero();
    }

    // ---- back-channel logout (D-24, LLD §9.2, spike S7) -----------------------------------------

    @Test
    void backChannelLogoutWithSidEndsOnlyThatSession() {
        String subject = "bc-sid-" + UUID.randomUUID();
        String sid1 = "sid-" + UUID.randomUUID();
        TestBrowser first = new TestBrowser(port);
        TestBrowser second = new TestBrowser(port);
        completeLogin(first, startLogin(first), subject, sid1);
        completeLogin(second, startLogin(second), subject, "sid-" + UUID.randomUUID());
        assertThat(sessionCount(subject)).isEqualTo(2);

        // S7 (5): no CSRF token, no cookie: server to server.
        HttpResponse<String> response = new TestBrowser(port).postForm("/logout/connect/back-channel/keycloak",
                Map.of("logout_token", IDP.signLogoutToken(subject, sid1)), Map.of());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sessionCount(subject)).isEqualTo(1);
        assertThat(first.get("/api/v1/users/me").statusCode()).isEqualTo(401);    // S7 (1): next XHR is 401
        assertThat(second.get("/api/v1/users/me").statusCode()).isEqualTo(200);   // S7 (2): only the matching sid
    }

    @Test
    void backChannelLogoutWithoutSidEndsEverySessionOfTheSubjectInOneCall() {
        String subject = "bc-sub-" + UUID.randomUUID();
        TestBrowser first = new TestBrowser(port);
        TestBrowser second = new TestBrowser(port);
        completeLogin(first, startLogin(first), subject, "sid-" + UUID.randomUUID());
        completeLogin(second, startLogin(second), subject, "sid-" + UUID.randomUUID());
        String other = "bc-other-" + UUID.randomUUID();
        TestBrowser bystander = new TestBrowser(port);
        completeLogin(bystander, startLogin(bystander), other, "sid-" + UUID.randomUUID());

        HttpResponse<String> response = new TestBrowser(port).postForm("/logout/connect/back-channel/keycloak",
                Map.of("logout_token", IDP.signLogoutToken(subject, null)), Map.of());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sessionCount(subject)).isZero();
        assertThat(first.get("/api/v1/users/me").statusCode()).isEqualTo(401);
        assertThat(second.get("/api/v1/users/me").statusCode()).isEqualTo(401);
        assertThat(bystander.get("/api/v1/users/me").statusCode()).isEqualTo(200);
    }

    @Test
    void backChannelLogoutRejectsATokenNotSignedByTheRealm() {
        String subject = "bc-forged-" + UUID.randomUUID();
        TestBrowser browser = new TestBrowser(port);
        completeLogin(browser, startLogin(browser), subject, "sid-" + UUID.randomUUID());

        HttpResponse<String> response = new TestBrowser(port).postForm("/logout/connect/back-channel/keycloak",
                Map.of("logout_token", IDP.signLogoutTokenWithForeignKey(subject, null)), Map.of());

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(sessionCount(subject)).isEqualTo(1);
        assertThat(browser.get("/api/v1/users/me").statusCode()).isEqualTo(200);
    }

    /**
     * Logout-token validation (OIDC Back-Channel Logout 1.0 §2.6, LLD §9.2): each broken token
     * is refused with 400 and ends nothing.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("brokenLogoutTokens")
    void backChannelLogoutRejectsAnInvalidToken(String name, String claim, Object value) {
        String subject = "bc-invalid-" + UUID.randomUUID();
        TestBrowser browser = new TestBrowser(port);
        completeLogin(browser, startLogin(browser), subject, "sid-" + UUID.randomUUID());

        HttpResponse<String> response = new TestBrowser(port).postForm("/logout/connect/back-channel/keycloak",
                Map.of("logout_token", IDP.signLogoutTokenWith(subject, claim, value)), Map.of());

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(sessionCount(subject)).isEqualTo(1);
        assertThat(browser.get("/api/v1/users/me").statusCode()).isEqualTo(200);
    }

    /** Control for the cases above: the rebuilt token with only a fresh jti is accepted. */
    @Test
    void backChannelLogoutAcceptsTheRebuiltTokenWhenNothingIsBroken() {
        String subject = "bc-control-" + UUID.randomUUID();
        TestBrowser browser = new TestBrowser(port);
        completeLogin(browser, startLogin(browser), subject, "sid-" + UUID.randomUUID());

        HttpResponse<String> response = new TestBrowser(port).postForm("/logout/connect/back-channel/keycloak",
                Map.of("logout_token", IDP.signLogoutTokenWith(subject, "jti", UUID.randomUUID().toString())), Map.of());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(sessionCount(subject)).isZero();
    }

    static Stream<Arguments> brokenLogoutTokens() {
        return Stream.of(
                Arguments.of("wrong iss", "iss", "https://other-issuer.example/realms/weddingflow"),
                Arguments.of("missing iss", "iss", null),
                Arguments.of("wrong aud", "aud", List.of("another-client")),
                Arguments.of("missing events", "events", null),
                Arguments.of("events as a string", "events", "http://schemas.openid.net/event/backchannel-logout"),
                Arguments.of("nonce present", "nonce", "n-" + UUID.randomUUID()));
    }

    /**
     * S7 (4), by construction: the registry keeps nothing in memory, so a fresh instance (as after
     * a restart) resolves the sessions from the database alone.
     */
    @Test
    void aFreshRegistryFindsSessionsCreatedBeforeIt() {
        String subject = "bc-restart-" + UUID.randomUUID();
        String sid = "sid-" + UUID.randomUUID();
        TestBrowser browser = new TestBrowser(port);
        completeLogin(browser, startLogin(browser), subject, sid);

        var fresh = new SpringSessionOidcSessionRegistry(sessionRepository);
        var logoutToken = org.springframework.security.oauth2.client.oidc.authentication.logout.OidcLogoutToken
                .withTokenValue("t").issuer(IDP.issuer()).subject(subject).sessionId(sid)
                .audience(List.of(FakeOidcProvider.CLIENT_ID)).jti(UUID.randomUUID().toString())
                .issuedAt(java.time.Instant.now()).build();
        Iterable<OidcSessionInformation> found = fresh.removeSessionInformation(logoutToken);

        assertThat(found).hasSize(1);
        assertThat(found.iterator().next().getPrincipal().getSubject()).isEqualTo(subject);
    }

    // ---- helpers ----------------------------------------------------------------------------------

    private record Login(Map<String, String> authorizationParams) { }

    private static Login startLogin(TestBrowser browser) {
        HttpResponse<String> start = browser.get("/oauth2/authorization/keycloak");
        assertThat(start.statusCode()).isEqualTo(302);
        return new Login(queryParameters(location(start)));
    }

    private static HttpResponse<String> completeLogin(TestBrowser browser, Login login, String subject, String sid) {
        Map<String, String> params = login.authorizationParams();
        String code = "code-" + UUID.randomUUID();
        IDP.issueCode(code, params.get("code_challenge"), params.get("redirect_uri"),
                IDP.idTokenClaims(subject, sid, params.get("nonce"), subject + "@example.test", "Test User"));
        HttpResponse<String> callback = browser.get("/login/oauth2/code/keycloak?code=" + code + "&state="
                + java.net.URLEncoder.encode(params.get("state"), StandardCharsets.UTF_8));
        assertThat(callback.statusCode()).isEqualTo(302);
        assertThat(location(callback)).isEqualTo("/app");
        return callback;
    }

    private long sessionCount(String subject) {
        return jdbc.sql("SELECT count(*) FROM platform.spring_session WHERE principal_name = :sub")
                .param("sub", subject).query(Long.class).single();
    }

    private List<String> sessionAttributeNames(String subject) {
        return jdbc.sql("""
                SELECT a.attribute_name FROM platform.spring_session_attributes a
                  JOIN platform.spring_session s ON s.primary_id = a.session_primary_id
                 WHERE s.principal_name = :sub
                """).param("sub", subject).query(String.class).list();
    }
}
