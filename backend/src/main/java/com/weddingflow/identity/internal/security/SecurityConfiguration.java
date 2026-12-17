package com.weddingflow.identity.internal.security;

import java.time.Clock;

import jakarta.servlet.DispatcherType;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.client.oidc.session.OidcSessionRegistry;
import org.springframework.security.oauth2.client.oidc.web.logout.OidcClientInitiatedLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.header.writers.CrossOriginResourcePolicyHeaderWriter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;

import com.weddingflow.identity.internal.app.UserProvisioning;
import com.weddingflow.platform.web.ProblemResponseWriter;
import com.weddingflow.shared.TenantContext;

/**
 * The two filter chains of LLD §9.1 (ADR-004, HLD §7).
 *
 * <ol>
 *   <li><b>Public RSVP</b> ({@code /api/v1/public/**}): stateless, never reads or writes the
 *       session, no CSRF, every failure is the generic 404 {@code invalid-invitation}. A stub in
 *       slice 7.1: the {@code InvitationTokenFilter} arrives with slice 7.5, so every request is
 *       refused for now.</li>
 *   <li><b>BFF</b> (everything else): {@code oauth2Login} with no stored tokens, back-channel
 *       logout deleting JDBC sessions, RP-initiated logout, {@code csrf.spa()} with the
 *       {@code __Host-XSRF-TOKEN} cookie (D-45), 401 Problems for the API, the absolute session
 *       lifetime and per-request provisioning and tenant binding.</li>
 * </ol>
 * The Bearer chain for mobile (Phase 11) is not registered.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfiguration {

    static final String CSRF_COOKIE = "__Host-XSRF-TOKEN";
    static final String API_CSP = "default-src 'none'; frame-ancestors 'none'; base-uri 'none'";

    @Bean
    @Order(1)
    SecurityFilterChain publicRsvpChain(HttpSecurity http, ProblemResponseWriter problems) throws Exception {
        InvalidInvitationEntryPoint invalidInvitation = new InvalidInvitationEntryPoint(problems);
        http.securityMatcher("/api/v1/public/**")
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .securityContext(c -> c.securityContextRepository(new RequestAttributeSecurityContextRepository()))
                .requestCache(c -> c.requestCache(new NullRequestCache()))
                .csrf(c -> c.disable())
                .headers(SecurityConfiguration::apiHeaders)
                .authorizeHttpRequests(a -> a.anyRequest().denyAll())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(invalidInvitation)
                        .accessDeniedHandler(invalidInvitation));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain bffChain(HttpSecurity http, ClientRegistrationRepository clientRegistrations,
                                 OidcSessionRegistry oidcSessionRegistry,
                                 FindByIndexNameSessionRepository<? extends Session> sessions,
                                 UserProvisioning provisioning, TenantContext tenantContext,
                                 ProblemResponseWriter problems, AuthProperties properties, Clock clock,
                                 @Value("${springdoc.api-docs.enabled:false}") boolean apiDocsEnabled)
            throws Exception {
        OidcClientInitiatedLogoutSuccessHandler rpLogout =
                new OidcClientInitiatedLogoutSuccessHandler(clientRegistrations);
        // {baseUrl} is resolved from the request's scheme and host (and, once trusted, forwarded
        // headers); no client-supplied redirect parameter is used (AT-16). Keycloak's exact
        // post.logout.redirect.uris list is the real guard against a forged host.
        // TODO(deploy slice): behind Caddy set server.request.header.forwarded.strategy=web-server
        // and server.tomcat.remoteip.internal-proxies (HLD §9.2, API.md §A8), or {baseUrl} comes
        // out as http:// and Keycloak rejects both this URI and the login redirect_uri.
        // D-68: sign-out lands on the SPA's fixed signed-out confirmation (UX.md §2.2 `/signed-out`).
        rpLogout.setPostLogoutRedirectUri("{baseUrl}/signed-out");

        http.securityMatcher("/**")
                .authorizeHttpRequests(a -> {
                    a.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll();
                    a.requestMatchers("/oauth2/authorization/**", "/login/oauth2/code/**").permitAll();
                    a.requestMatchers(HttpMethod.POST, "/logout/connect/back-channel/**").permitAll();
                    if (apiDocsEnabled) {
                        // Contract generation only; springdoc.api-docs.enabled is off by default.
                        a.requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs.yaml").permitAll();
                    }
                    a.requestMatchers("/api/v1/**").authenticated();
                    a.anyRequest().denyAll();   // the SPA is served by Caddy, not by the app
                })
                .oauth2Login(o -> o
                        // Disables the generated login page: login starts only by top-level navigation.
                        .loginPage("/oauth2/authorization/" + KeycloakClientRegistration.REGISTRATION_ID)
                        .authorizedClientRepository(new NoOpAuthorizedClientRepository())
                        .successHandler(new LoginSuccessHandler(provisioning, clock))
                        .failureHandler(new SimpleUrlAuthenticationFailureHandler("/")))
                .oidcLogout(o -> o
                        .oidcSessionRegistry(oidcSessionRegistry)
                        .backChannel(b -> b.logoutHandler(
                                new SessionDeletingBackChannelLogoutHandler(oidcSessionRegistry, sessions))))
                .logout(l -> l
                        .logoutUrl("/logout")
                        .logoutSuccessHandler(rpLogout))
                // spa() resolves a header token as plain but a _csrf form field as XOR-masked, which
                // the SPA can't produce from the cookie; logout is a top-level form POST (API.md
                // §A10). So both are compared plain against the cookie (double submit). The token is
                // never rendered into a response body, so BREACH masking buys nothing here.
                .csrf(c -> c.spa()
                        .csrfTokenRepository(csrfTokenRepository())
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
                .sessionManagement(s -> s.sessionFixation(f -> f.changeSessionId()))
                .requestCache(c -> c.requestCache(new NullRequestCache()))
                .headers(SecurityConfiguration::apiHeaders)
                .exceptionHandling(e -> e
                        .defaultAuthenticationEntryPointFor(new ProblemAuthenticationEntryPoint(problems),
                                PathPatternRequestMatcher.withDefaults().matcher("/api/**"))
                        .accessDeniedHandler(new ProblemAccessDeniedHandler(problems)))
                .addFilterAfter(new AbsoluteSessionLifetimeFilter(clock, properties.absoluteSessionLifetime()),
                        SecurityContextHolderFilter.class)
                // Before Spring's back-channel logout filter (registered just before CsrfFilter).
                .addFilterAfter(new BackChannelLogoutErrorFilter(), HeaderWriterFilter.class)
                .addFilterAfter(new CsrfCookieFilter(), CsrfFilter.class)
                .addFilterAfter(new ProvisioningFilter(provisioning, tenantContext, problems),
                        AuthorizationFilter.class);
        return http.build();
    }

    /** D-45: {@code __Host-XSRF-TOKEN}, Secure, {@code Path=/}, no Domain; readable by the SPA. */
    static CookieCsrfTokenRepository csrfTokenRepository() {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieName(CSRF_COOKIE);
        repository.setCookieCustomizer(cookie -> cookie.secure(true).path("/"));
        return repository;
    }

    /**
     * API.md §A12, {@code /api/**} column: CSP, {@code no-referrer}, CORP, {@code X-Robots-Tag};
     * Spring's defaults keep nosniff, {@code X-Frame-Options: DENY} and the no-store cache
     * headers. HSTS is Caddy's (it sees TLS), so the app's writer is off.
     */
    private static void apiHeaders(HeadersConfigurer<HttpSecurity> headers) {
        headers.httpStrictTransportSecurity(h -> h.disable())
                .contentSecurityPolicy(csp -> csp.policyDirectives(API_CSP))
                .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                .crossOriginResourcePolicy(c -> c.policy(
                        CrossOriginResourcePolicyHeaderWriter.CrossOriginResourcePolicy.SAME_ORIGIN))
                .addHeaderWriter(new StaticHeadersWriter("X-Robots-Tag", "noindex"))
                .frameOptions(Customizer.withDefaults());
    }
}
