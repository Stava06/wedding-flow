package com.weddingflow.platform.web;

import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.web.header.writers.CrossOriginResourcePolicyHeaderWriter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;

/**
 * API.md §A12, {@code /api/**} column, shared by both filter chains (the BFF chain in
 * {@code identity}, the public RSVP chain in {@code invitation}): CSP, {@code no-referrer}, CORP,
 * {@code X-Robots-Tag}; Spring's defaults keep nosniff, {@code X-Frame-Options: DENY} and the
 * no-store cache headers. HSTS is Caddy's (it sees TLS), so the app's writer is off.
 */
public final class ApiSecurityHeaders {

    public static final String API_CSP = "default-src 'none'; frame-ancestors 'none'; base-uri 'none'";

    private ApiSecurityHeaders() {
    }

    public static void apply(HeadersConfigurer<HttpSecurity> headers) {
        headers.httpStrictTransportSecurity(h -> h.disable())
                .contentSecurityPolicy(csp -> csp.policyDirectives(API_CSP))
                .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                .crossOriginResourcePolicy(c -> c.policy(
                        CrossOriginResourcePolicyHeaderWriter.CrossOriginResourcePolicy.SAME_ORIGIN))
                .addHeaderWriter(new StaticHeadersWriter("X-Robots-Tag", "noindex"))
                .frameOptions(Customizer.withDefaults());
    }
}
